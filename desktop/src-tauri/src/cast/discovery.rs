use std::collections::{HashMap, HashSet};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use serde_json::Value;
use tokio::net::{TcpStream, UdpSocket};
use tokio::sync::Semaphore;
use tokio::task::JoinSet;

use super::client::TvCastClient;
use super::models::*;

const SUBNET_MAX_CONCURRENCY: usize = 32;
const SUBNET_TCP_TIMEOUT_MS: u64 = 420;

#[derive(Debug, Clone)]
pub struct LanInterfaceInfo {
    pub name: String,
    pub ip: Ipv4Addr,
    pub broadcast: Option<Ipv4Addr>,
}

pub fn is_excluded_interface(iface_name: &str) -> bool {
    let lower = iface_name.trim().to_ascii_lowercase();
    lower.starts_with("tun")
        || lower.starts_with("tap")
        || lower.starts_with("ppp")
        || lower.starts_with("rmnet")
        || lower.starts_with("ccmni")
        || lower.starts_with("p2p")
        || lower.starts_with("dummy")
        || lower.starts_with("docker")
        || lower.starts_with("veth")
        || lower.starts_with("br-")
        || lower.starts_with("wg")
        || lower.starts_with("lo")
        || lower.starts_with("virbr")
        || lower.starts_with("vmnet")
        || lower.starts_with("vboxnet")
        || lower.starts_with("tailscale")
        || lower.starts_with("utun")
        || lower.starts_with("zt")
        || lower.contains("vethernet")
        || lower.contains("hyper-v")
        || lower.contains("wsl")
        || lower.contains("default switch")
        || lower.contains("loopback")
        || lower.contains("teredo")
        || lower.contains("isatap")
}

pub fn is_rfc1918_private(ip: Ipv4Addr) -> bool {
    let [a, b, _, _] = ip.octets();
    a == 10 || (a == 172 && (16..=31).contains(&b)) || (a == 192 && b == 168)
}

pub fn filter_and_sort_lan_interfaces(mut list: Vec<LanInterfaceInfo>) -> Vec<LanInterfaceInfo> {
    list.retain(|i| {
        !i.ip.is_loopback()
            && !i.ip.is_link_local()
            && !i.ip.is_unspecified()
            && !is_excluded_interface(&i.name)
    });
    list.sort_by_key(|i| {
        let lower = i.name.to_ascii_lowercase();
        let iface_prio = if lower.starts_with("wlan")
            || lower.starts_with("wlp")
            || lower.starts_with("wlx")
            || lower.starts_with("eth")
            || lower.starts_with("en")
            || lower.contains("wi-fi")
            || lower.contains("wifi")
            || lower.contains("ethernet")
        {
            0
        } else {
            1
        };
        let ip_prio = if is_rfc1918_private(i.ip) { 0 } else { 1 };
        (iface_prio, ip_prio)
    });

    let mut seen = HashSet::new();
    list.retain(|i| seen.insert(i.ip));
    list
}

/// Returns active LAN IPv4 interfaces sorted with Wi-Fi / Ethernet + RFC1918 first.
pub fn local_lan_interfaces() -> Vec<LanInterfaceInfo> {
    let Ok(ifaces) = if_addrs::get_if_addrs() else {
        return Vec::new();
    };
    let raw = ifaces
        .into_iter()
        .filter_map(|iface| {
            if iface.is_loopback() {
                return None;
            }
            match iface.addr {
                if_addrs::IfAddr::V4(v4) => {
                    let ip = v4.ip;
                    let mask = v4.netmask;
                    let computed_bc = Ipv4Addr::from(u32::from(ip) | !u32::from(mask));
                    let broadcast = v4.broadcast.or(Some(computed_bc));
                    Some(LanInterfaceInfo {
                        name: iface.name,
                        ip,
                        broadcast,
                    })
                }
                if_addrs::IfAddr::V6(_) => None,
            }
        })
        .collect();
    filter_and_sort_lan_interfaces(raw)
}

pub fn broadcast_targets() -> Vec<Ipv4Addr> {
    let mut targets = Vec::new();
    let mut seen = HashSet::new();
    let global = Ipv4Addr::BROADCAST;
    seen.insert(global);
    targets.push(global);

    for iface in local_lan_interfaces() {
        if let Some(bc) = iface.broadcast {
            if !bc.is_loopback() && !bc.is_unspecified() && seen.insert(bc) {
                targets.push(bc);
            }
        }
    }
    targets
}

pub fn candidate_hosts_for_local_ip(local_ip: Ipv4Addr) -> Vec<String> {
    let [a, b, c, self_octet] = local_ip.octets();
    (1u8..=254u8)
        .filter(|&d| d != self_octet)
        .map(|d| format!("{a}.{b}.{c}.{d}"))
        .collect()
}

pub fn parse_udp_discovery_reply(raw: &[u8], sender_ip: &str) -> Option<DiscoveredTv> {
    if sender_ip.trim().is_empty() {
        return None;
    }
    let text = std::str::from_utf8(raw).ok()?.trim();
    let val: Value = serde_json::from_str(text).ok()?;
    let port_raw = val.get("port").and_then(Value::as_u64)?;
    if port_raw == 0 || port_raw > 65535 {
        return None;
    }
    let port = port_raw as u16;
    let id = val
        .get("id")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| format!("{sender_ip}:{port}"));
    let name = val
        .get("name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| "Mirror TV".to_string());
    let version = val
        .get("v")
        .and_then(Value::as_i64)
        .map(|v| v as i32)
        .unwrap_or(PROTOCOL_VERSION);

    Some(DiscoveredTv {
        device_id: id,
        name,
        host: sender_ip.to_string(),
        port,
        protocol_version: version,
        is_manual: false,
    })
}

pub async fn send_udp_probe_burst(sock: &UdpSocket, udp_port: u16) {
    let payload = DISCOVERY_MAGIC.as_bytes();
    for target in broadcast_targets() {
        let addr = SocketAddr::V4(SocketAddrV4::new(target, udp_port));
        let _ = sock.send_to(payload, addr).await;
    }
    // Also send unicast probes to our own active LAN IP(s) and loopback so
    // locally bridged TV receivers (e.g. Android TV emulator) are found even if
    // the OS or router filters self-directed broadcast packets.
    for iface in local_lan_interfaces() {
        let addr = SocketAddr::V4(SocketAddrV4::new(iface.ip, udp_port));
        let _ = sock.send_to(payload, addr).await;
    }
    let lo_addr = SocketAddr::V4(SocketAddrV4::new(Ipv4Addr::LOCALHOST, udp_port));
    let _ = sock.send_to(payload, lo_addr).await;
}

/// Lightweight one-shot UDP discovery burst used to silently auto-heal a paired TV
/// whose DHCP IP changed without requiring the user to open the Device Picker.
pub async fn udp_probe_once(timeout_ms: u64, udp_port: u16) -> Vec<DiscoveredTv> {
    let Ok(sock) = UdpSocket::bind("0.0.0.0:0").await else {
        return Vec::new();
    };
    let _ = sock.set_broadcast(true);
    send_udp_probe_burst(&sock, udp_port).await;

    let mut found: HashMap<String, DiscoveredTv> = HashMap::new();
    let mut order: Vec<String> = Vec::new();
    let mut buf = [0u8; 1024];
    let deadline = Instant::now() + Duration::from_millis(timeout_ms);
    let mut second_sent = false;

    while Instant::now() < deadline {
        let remaining = deadline.saturating_duration_since(Instant::now());
        let step = remaining.min(Duration::from_millis(280));
        match tokio::time::timeout(step, sock.recv_from(&mut buf)).await {
            Ok(Ok((len, src))) => {
                let host = src.ip().to_string();
                if let Some(tv) = parse_udp_discovery_reply(&buf[..len], &host) {
                    if !found.contains_key(&tv.device_id) {
                        order.push(tv.device_id.clone());
                    }
                    found.insert(tv.device_id.clone(), tv);
                }
            }
            Ok(Err(_)) => break,
            Err(_) => {
                if !second_sent {
                    second_sent = true;
                    send_udp_probe_burst(&sock, udp_port).await;
                }
            }
        }
    }

    order
        .into_iter()
        .filter_map(|id| found.remove(&id))
        .collect()
}

/// Fast bounded-parallel `/24` LAN subnet scanner fallback for routers that block
/// both mDNS multicast and UDP broadcast packets.
/// Uses `JoinSet` + `cancel_flag` so aborting or cancelling immediately terminates every
/// in-flight probe task and suppresses all further callbacks.
pub async fn scan_local_subnet<F, P>(
    client: Arc<TvCastClient>,
    port: u16,
    cancel_flag: Arc<AtomicBool>,
    on_found: F,
    on_progress: P,
) -> usize
where
    F: Fn(DiscoveredTv) + Send + Sync + 'static,
    P: Fn(f32) + Send + Sync + 'static,
{
    let ifaces = local_lan_interfaces();
    let mut candidates = Vec::new();
    let mut seen = HashSet::new();
    for iface in &ifaces {
        // Check our own LAN IP first (costs ~2ms and catches locally bridged TV emulators
        // without failing unit tests for candidate_hosts_for_local_ip).
        let self_ip = iface.ip.to_string();
        if seen.insert(self_ip.clone()) {
            candidates.push(self_ip);
        }
        for host in candidate_hosts_for_local_ip(iface.ip) {
            if seen.insert(host.clone()) {
                candidates.push(host);
            }
        }
    }
    if seen.insert("127.0.0.1".to_string()) {
        candidates.push("127.0.0.1".to_string());
    }

    if candidates.is_empty() {
        if !cancel_flag.load(Ordering::Acquire) {
            on_progress(1.0);
        }
        return 0;
    }

    let total = candidates.len();
    let done = Arc::new(AtomicUsize::new(0));
    let found_count = Arc::new(AtomicUsize::new(0));
    let sem = Arc::new(Semaphore::new(SUBNET_MAX_CONCURRENCY));
    let on_found = Arc::new(on_found);
    let on_progress = Arc::new(on_progress);

    let mut set = JoinSet::new();
    for host in candidates {
        let sem = Arc::clone(&sem);
        let client = Arc::clone(&client);
        let done = Arc::clone(&done);
        let found_count = Arc::clone(&found_count);
        let cancel = Arc::clone(&cancel_flag);
        let on_found = Arc::clone(&on_found);
        let on_progress = Arc::clone(&on_progress);

        set.spawn(async move {
            if cancel.load(Ordering::Acquire) {
                return;
            }
            let _permit = match sem.acquire().await {
                Ok(p) => p,
                Err(_) => return,
            };
            if cancel.load(Ordering::Acquire) {
                return;
            }
            let addr = format!("{host}:{port}");
            let open = tokio::time::timeout(
                Duration::from_millis(SUBNET_TCP_TIMEOUT_MS),
                TcpStream::connect(&addr),
            )
            .await
            .map(|r| r.is_ok())
            .unwrap_or(false);

            if open && !cancel.load(Ordering::Acquire) {
                if let Ok(info) = client.fetch_info(&host, port, None).await {
                    if !cancel.load(Ordering::Acquire) {
                        let device_id = if info.device_id.trim().is_empty() {
                            format!("{host}:{port}")
                        } else {
                            info.device_id
                        };
                        let name = if info.device_name.trim().is_empty() {
                            "Mirror TV".to_string()
                        } else {
                            info.device_name
                        };
                        found_count.fetch_add(1, Ordering::Relaxed);
                        on_found(DiscoveredTv {
                            device_id,
                            name,
                            host,
                            port,
                            protocol_version: info.protocol_version,
                            is_manual: false,
                        });
                    }
                }
            }

            if !cancel.load(Ordering::Acquire) {
                let c = done.fetch_add(1, Ordering::Relaxed) + 1;
                if c % 8 == 0 || c == total {
                    on_progress((c as f32 / total as f32).clamp(0.0, 1.0));
                }
            }
        });
    }

    while set.join_next().await.is_some() {
        if cancel_flag.load(Ordering::Acquire) {
            set.abort_all();
            break;
        }
    }

    found_count.load(Ordering::Relaxed)
}

/// Extracts a human-readable desktop client name (hostname) to show on Mirror TV's
/// Paired Devices screen (max 40 chars).
pub fn desktop_client_name() -> String {
    let raw = std::env::var("COMPUTERNAME")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .or_else(|| std::env::var("HOSTNAME").ok().filter(|s| !s.trim().is_empty()))
        .or_else(|| {
            std::fs::read_to_string("/etc/hostname")
                .ok()
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
        })
        .or_else(|| {
            #[cfg(target_os = "macos")]
            {
                std::process::Command::new("scutil")
                    .args(["--get", "ComputerName"])
                    .output()
                    .ok()
                    .filter(|o| o.status.success())
                    .and_then(|o| String::from_utf8(o.stdout).ok())
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty())
            }
            #[cfg(not(target_os = "macos"))]
            {
                None
            }
        })
        .or_else(|| {
            std::process::Command::new("hostname")
                .output()
                .ok()
                .filter(|o| o.status.success())
                .and_then(|o| String::from_utf8(o.stdout).ok())
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
        })
        .unwrap_or_else(|| "Mirror Desktop".to_string());

    let clean = raw
        .trim()
        .trim_end_matches(".local")
        .trim();
    if clean.is_empty() {
        return "Mirror Desktop".to_string();
    }
    let label = if clean.to_ascii_lowercase().contains("mirror") {
        clean.to_string()
    } else {
        format!("{clean} (Desktop)")
    };
    label.chars().take(40).collect()
}
