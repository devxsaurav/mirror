use std::collections::{HashMap, HashSet};
use std::net::IpAddr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use chrono::Utc;
use tokio::net::UdpSocket;
use tokio::sync::Notify;
use tokio::task::JoinHandle;
use tracing::{debug, info, warn};

use crate::db::{AppDb, SavedTvRecord, WatchProgress};
use crate::events::{emit_typed, EventSink};
use crate::recommend::Recommender;

use super::client::{parse_host_and_port, parse_pairing_uri, CastClientError, TvCastClient};
use super::discovery::{
    parse_udp_discovery_reply, scan_local_subnet, send_udp_probe_burst, udp_probe_once,
    DeviceNameProvider, StaticDeviceNameProvider,
};
use super::models::*;

#[derive(Default)]
struct CastInner {
    saved_tvs: Vec<SavedTvDevice>,
    active_tv: Option<SavedTvRecord>,
    status: CastPlaybackStatus,
    reachable: bool,
    remote_drawer_active: bool,
    token_sync_state: TvTokenSyncState,
    last_emitted: Option<CastSnapshot>,

    discovery_epoch: u64,
    mdns_devices: HashMap<String, (DiscoveredTv, Instant)>,
    mdns_fullname_to_id: HashMap<String, String>,
    udp_devices: HashMap<String, (DiscoveredTv, Instant)>,
    subnet_devices: HashMap<String, (DiscoveredTv, Instant)>,

    mdns_scanning: bool,
    udp_scanning: bool,
    subnet_scan_progress: Option<f32>,
    last_subnet_scan_found: Option<usize>,

    control_seq: u64,
    stop_suppressed_until: Option<Instant>,
    consecutive_failures: u32,
    last_auto_heal_at: Option<Instant>,
    last_history_sync_device_id: String,
    last_history_sync_at: Option<Instant>,
    last_synced_content_id: String,
    last_synced_pos_ms: i64,
    last_synced_at: Option<Instant>,

    synced_tokens_by_device: HashMap<String, String>,
    auto_otp_attempted_by_device: HashMap<String, String>,
    auto_sync_inflight: bool,

    mdns_task: Option<JoinHandle<()>>,
    udp_task: Option<JoinHandle<()>>,
    subnet_task: Option<JoinHandle<()>>,
    subnet_cancel: Option<Arc<AtomicBool>>,
    auto_sync_task: Option<JoinHandle<()>>,
}

impl CastInner {
    fn merged_discovered(&self) -> Vec<DiscoveredTv> {
        // Merge across mDNS, UDP, and subnet maps, keeping the freshest observation per device_id
        // so a newer UDP/subnet IP overrides a stale mDNS cache entry after a TV DHCP IP change.
        let mut freshest_by_id: HashMap<String, (DiscoveredTv, Instant)> = HashMap::new();
        for map in [&self.mdns_devices, &self.udp_devices, &self.subnet_devices] {
            for (tv, seen_at) in map.values() {
                let id_key = if tv.device_id.trim().is_empty() {
                    format!("{}:{}", tv.host, tv.port)
                } else {
                    tv.device_id.clone()
                };
                match freshest_by_id.get(&id_key) {
                    Some((_, prev_at)) if *prev_at >= *seen_at => {}
                    _ => {
                        freshest_by_id.insert(id_key, (tv.clone(), *seen_at));
                    }
                }
            }
        }

        let mut seen_endpoints = HashSet::new();
        let mut entries: Vec<(DiscoveredTv, Instant)> = freshest_by_id.into_values().collect();
        // Keep newest endpoints first when deduplicating overlapping host:port
        entries.sort_by_key(|(_, seen_at)| std::cmp::Reverse(*seen_at));
        let mut out: Vec<DiscoveredTv> = entries
            .into_iter()
            .filter_map(|(tv, _)| {
                let endpoint = format!("{}:{}", tv.host, tv.port);
                if seen_endpoints.insert(endpoint) {
                    Some(tv)
                } else {
                    None
                }
            })
            .collect();
        out.sort_by_key(|tv| tv.name.to_lowercase());
        out
    }

    fn build_snapshot(&self) -> CastSnapshot {
        CastSnapshot {
            saved_tvs: self.saved_tvs.clone(),
            active_tv: self.active_tv.as_ref().map(SavedTvDevice::from),
            discovered_tvs: self.merged_discovered(),
            status: self.status.clone(),
            reachable: self.reachable,
            is_scanning: self.mdns_scanning || self.udp_scanning,
            subnet_scan_progress: self.subnet_scan_progress,
            last_subnet_scan_found: self.last_subnet_scan_found,
            token_sync_state: self.token_sync_state,
        }
    }
}

/// Coordinates LAN Android TV discovery (mDNS + UDP :8788 + /24 subnet fallback),
/// PIN/link pairing, playback handoff, remote control, two-way watch progress sync,
/// DHCP auto-heal, and automatic OTP session synchronization for Mirror Desktop.
pub struct DesktopCastManager {
    db: Arc<AppDb>,
    recommender: Option<Arc<Recommender>>,
    client: Arc<TvCastClient>,
    events: Option<Arc<dyn EventSink>>,
    device_name: Arc<dyn DeviceNameProvider>,
    inner: Mutex<CastInner>,
    poll_wakeup: Notify,
}

impl DesktopCastManager {
    pub fn new(
        db: Arc<AppDb>,
        events: Option<Arc<dyn EventSink>>,
        recommender: Option<Arc<Recommender>>,
        device_name: Arc<dyn DeviceNameProvider>,
    ) -> Arc<Self> {
        let saved_records = db.list_paired_tvs().unwrap_or_default();
        let saved_tvs: Vec<SavedTvDevice> = saved_records.iter().map(SavedTvDevice::from).collect();
        let active_tv = db
            .get_active_tv_id()
            .ok()
            .flatten()
            .and_then(|id| db.find_paired_tv(&id).ok().flatten());

        let inner = CastInner {
            saved_tvs,
            active_tv,
            token_sync_state: TvTokenSyncState::Idle,
            ..Default::default()
        };

        let start_poller = events.is_some();
        let manager = Arc::new(Self {
            db,
            recommender,
            client: Arc::new(TvCastClient::new()),
            events,
            device_name,
            inner: Mutex::new(inner),
            poll_wakeup: Notify::new(),
        });

        // Start adaptive background status poller when running with an active event sink.
        if start_poller {
            let mgr = Arc::clone(&manager);
            tokio::spawn(async move {
                mgr.background_poll_loop().await;
            });
        }

        manager
    }

    pub fn new_headless(db: Arc<AppDb>) -> Arc<Self> {
        Self::new(
            db,
            None,
            None,
            Arc::new(StaticDeviceNameProvider("Mirror Desktop".to_string())),
        )
    }

    fn lock_inner(&self) -> MutexGuard<'_, CastInner> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn current_cast_api_config(&self) -> CastApiConfig {
        self.db
            .get_settings()
            .map(|s| CastApiConfig::from_api_config(&s.api_config))
            .unwrap_or_else(|_| CastApiConfig::desktop_default())
    }

    fn reload_saved_tvs_locked(&self, g: &mut CastInner) {
        let saved_records = self.db.list_paired_tvs().unwrap_or_default();
        g.saved_tvs = saved_records.iter().map(SavedTvDevice::from).collect();
    }

    async fn background_poll_loop(self: Arc<Self>) {
        loop {
            let has_active = {
                let g = self.lock_inner();
                g.active_tv.is_some()
            };

            if !has_active {
                self.poll_wakeup.notified().await;
                continue;
            }

            self.refresh_status().await;

            let interval = {
                let g = self.lock_inner();
                if g.remote_drawer_active {
                    Duration::from_millis(2500)
                } else if g.consecutive_failures >= 6 {
                    Duration::from_secs(30)
                } else if g.consecutive_failures >= 4 {
                    Duration::from_secs(15)
                } else if g.consecutive_failures >= 2 {
                    Duration::from_secs(8)
                } else {
                    Duration::from_millis(4000)
                }
            };
            tokio::select! {
                _ = tokio::time::sleep(interval) => {}
                _ = self.poll_wakeup.notified() => {}
            }
        }
    }

    pub fn snapshot(&self) -> CastSnapshot {
        let g = self.lock_inner();
        g.build_snapshot()
    }

    fn emit_snapshot(&self) {
        let Some(events) = &self.events else {
            return;
        };
        let next = {
            let mut g = self.lock_inner();
            let snap = g.build_snapshot();
            if g.last_emitted.as_ref() == Some(&snap) {
                return;
            }
            g.last_emitted = Some(snap.clone());
            snap
        };
        emit_typed(events.as_ref(), "tv-cast-state", &next);
    }

    fn emit_event(&self, message: impl Into<String>) {
        if let Some(events) = &self.events {
            let msg = message.into();
            emit_typed(events.as_ref(), "tv-cast-event", &msg);
        }
    }

    fn emit_progress_synced(&self) {
        if let Some(rec) = &self.recommender {
            rec.invalidate_shelves_cache();
        }
        if let Some(events) = &self.events {
            events.emit_json("tv-cast-progress-synced", serde_json::Value::Null);
        }
    }

    pub fn flush_active_progress(&self) {
        let active_status = {
            let g = self.lock_inner();
            if g.status.is_active() {
                Some(g.status.clone())
            } else {
                None
            }
        };
        if let Some(st) = active_status {
            self.mirror_tv_progress_to_local(&st, true);
        }
    }

    pub fn set_remote_drawer_active(&self, active: bool) {
        {
            let mut g = self.lock_inner();
            if g.remote_drawer_active == active {
                return;
            }
            g.remote_drawer_active = active;
        }
        if active {
            self.poll_wakeup.notify_one();
        }
    }

    pub fn clear_error_status(&self) {
        let changed = {
            let mut g = self.lock_inner();
            if g.status.is_error() {
                g.status = CastPlaybackStatus::default();
                g.token_sync_state = TvTokenSyncState::Idle;
                true
            } else {
                false
            }
        };
        if changed {
            self.emit_snapshot();
        }
    }

    /// Starts continuous mDNS (`_mirror-tv._tcp.local.`) and UDP (`:8788`) LAN discovery.
    pub fn start_discovery(self: &Arc<Self>) {
        self.stop_discovery_tasks_only();

        let epoch = {
            let mut g = self.lock_inner();
            g.discovery_epoch = g.discovery_epoch.wrapping_add(1);
            g.mdns_devices.clear();
            g.mdns_fullname_to_id.clear();
            g.udp_devices.clear();
            g.last_subnet_scan_found = None;
            g.mdns_scanning = true;
            g.udp_scanning = true;
            g.discovery_epoch
        };
        self.emit_snapshot();

        // Layer 1: mDNS / DNS-SD discovery
        let mgr_mdns = Arc::clone(self);
        let mdns_handle = tokio::spawn(async move {
            mgr_mdns.run_mdns_discovery(epoch).await;
        });

        // Layer 2: UDP LAN broadcast discovery (:8788)
        let mgr_udp = Arc::clone(self);
        let udp_handle = tokio::spawn(async move {
            mgr_udp.run_udp_discovery(epoch).await;
        });

        {
            let mut g = self.lock_inner();
            if g.discovery_epoch == epoch {
                g.mdns_task = Some(mdns_handle);
                g.udp_task = Some(udp_handle);
            } else {
                mdns_handle.abort();
                udp_handle.abort();
            }
        }
    }

    pub fn stop_discovery(&self) {
        self.stop_discovery_tasks_only();
        self.stop_subnet_scan();
        self.emit_snapshot();
    }

    fn stop_discovery_tasks_only(&self) {
        let mut g = self.lock_inner();
        g.discovery_epoch = g.discovery_epoch.wrapping_add(1);
        if let Some(h) = g.mdns_task.take() {
            h.abort();
        }
        if let Some(h) = g.udp_task.take() {
            h.abort();
        }
        g.mdns_scanning = false;
        g.udp_scanning = false;
    }

    async fn run_mdns_discovery(self: Arc<Self>, epoch: u64) {
        let daemon = match mdns_sd::ServiceDaemon::new() {
            Ok(d) => d,
            Err(e) => {
                debug!("mDNS daemon unavailable: {e}");
                let mut g = self.lock_inner();
                if g.discovery_epoch == epoch {
                    g.mdns_scanning = false;
                }
                drop(g);
                self.emit_snapshot();
                return;
            }
        };

        let receiver = match daemon.browse(SERVICE_TYPE_MDNS) {
            Ok(r) => r,
            Err(e) => {
                debug!("mDNS browse failed: {e}");
                std::thread::spawn(move || {
                    let _ = daemon.shutdown();
                });
                let mut g = self.lock_inner();
                if g.discovery_epoch == epoch {
                    g.mdns_scanning = false;
                }
                drop(g);
                self.emit_snapshot();
                return;
            }
        };

        struct MdnsGuard(Option<mdns_sd::ServiceDaemon>);
        impl Drop for MdnsGuard {
            fn drop(&mut self) {
                if let Some(d) = self.0.take() {
                    // Run blocking shutdown off the Tokio worker thread.
                    std::thread::spawn(move || {
                        let _ = d.stop_browse(SERVICE_TYPE_MDNS);
                        let _ = d.shutdown();
                    });
                }
            }
        }
        let _guard = MdnsGuard(Some(daemon));

        while let Ok(event) = receiver.recv_async().await {
            match event {
                mdns_sd::ServiceEvent::ServiceResolved(info) => {
                    let port = info.get_port();
                    if port == 0 {
                        continue;
                    }
                    let host = info
                        .get_addresses()
                        .iter()
                        .find_map(|addr| match addr {
                            IpAddr::V4(v4) if !v4.is_loopback() && !v4.is_link_local() => {
                                Some(v4.to_string())
                            }
                            _ => None,
                        })
                        .or_else(|| {
                            info.get_addresses()
                                .iter()
                                .find(|a| !a.is_loopback())
                                .map(|a| a.to_string())
                        });
                    let Some(host) = host else {
                        continue;
                    };

                    let id = info
                        .get_property_val_str("id")
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .map(str::to_string)
                        .unwrap_or_else(|| format!("{host}:{port}"));

                    let name = info
                        .get_property_val_str("name")
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .map(str::to_string)
                        .unwrap_or_else(|| {
                            let full = info.get_fullname();
                            let instance = full
                                .split("._mirror-tv")
                                .next()
                                .unwrap_or(full)
                                .trim()
                                .trim_start_matches("Mirror TV (")
                                .trim_end_matches(')')
                                .trim();
                            if instance.is_empty() {
                                "Mirror TV".to_string()
                            } else {
                                instance.to_string()
                            }
                        });

                    let version = info
                        .get_property_val_str("v")
                        .and_then(|s| s.trim().parse::<i32>().ok())
                        .unwrap_or(PROTOCOL_VERSION);

                    let tv = DiscoveredTv {
                        device_id: id.clone(),
                        name,
                        host,
                        port,
                        protocol_version: version,
                        is_manual: false,
                    };

                    self.sync_saved_endpoint_if_known(&tv);
                    {
                        let mut g = self.lock_inner();
                        if g.discovery_epoch != epoch {
                            return;
                        }
                        g.mdns_fullname_to_id
                            .insert(info.get_fullname().to_string(), id.clone());
                        g.mdns_devices.insert(id, (tv, Instant::now()));
                    }
                    self.emit_snapshot();
                }
                mdns_sd::ServiceEvent::ServiceRemoved(_ty, fullname) => {
                    let removed = {
                        let mut g = self.lock_inner();
                        if g.discovery_epoch != epoch {
                            return;
                        }
                        if let Some(id) = g.mdns_fullname_to_id.remove(&fullname) {
                            g.mdns_devices.remove(&id).is_some()
                        } else {
                            false
                        }
                    };
                    if removed {
                        self.emit_snapshot();
                    }
                }
                _ => {}
            }
        }
    }

    async fn run_udp_discovery(self: Arc<Self>, epoch: u64) {
        let sock = match UdpSocket::bind("0.0.0.0:0").await {
            Ok(s) => s,
            Err(e) => {
                debug!("UDP discovery socket bind failed: {e}");
                let mut g = self.lock_inner();
                if g.discovery_epoch == epoch {
                    g.udp_scanning = false;
                }
                drop(g);
                self.emit_snapshot();
                return;
            }
        };
        let _ = sock.set_broadcast(true);
        let sock = Arc::new(sock);

        // Sender task: burst at 0ms, 500ms, 1500ms, then every 4s while picker stays open
        let sock_tx = Arc::clone(&sock);
        let tx_task = tokio::spawn(async move {
            let initial_delays = [0u64, 500, 1000];
            for d in initial_delays {
                if d > 0 {
                    tokio::time::sleep(Duration::from_millis(d)).await;
                }
                send_udp_probe_burst(&sock_tx, DISCOVERY_UDP_PORT).await;
            }
            loop {
                tokio::time::sleep(Duration::from_secs(4)).await;
                send_udp_probe_burst(&sock_tx, DISCOVERY_UDP_PORT).await;
            }
        });

        struct TxGuard(JoinHandle<()>);
        impl Drop for TxGuard {
            fn drop(&mut self) {
                self.0.abort();
            }
        }
        let _tx_guard = TxGuard(tx_task);

        let mut buf = [0u8; 1024];
        while let Ok((len, src)) = sock.recv_from(&mut buf).await {
            let host = src.ip().to_string();
            if let Some(tv) = parse_udp_discovery_reply(&buf[..len], &host) {
                self.sync_saved_endpoint_if_known(&tv);
                {
                    let mut g = self.lock_inner();
                    if g.discovery_epoch != epoch {
                        return;
                    }
                    g.udp_devices
                        .insert(tv.device_id.clone(), (tv, Instant::now()));
                }
                self.emit_snapshot();
            }
        }
    }

    /// Starts an on-demand `/24` LAN subnet scan fallback (cancellable via `stop_subnet_scan`).
    pub fn start_subnet_scan(self: &Arc<Self>) {
        let cancel_flag = Arc::new(AtomicBool::new(false));
        {
            let mut g = self.lock_inner();
            if let Some(h) = &g.subnet_task {
                if !h.is_finished() {
                    return;
                }
            }
            g.subnet_devices.clear();
            g.last_subnet_scan_found = None;
            g.subnet_scan_progress = Some(0.0);
            g.subnet_cancel = Some(Arc::clone(&cancel_flag));
        }
        self.emit_snapshot();

        let mgr = Arc::clone(self);
        let client = Arc::clone(&self.client);
        let cancel_for_task = Arc::clone(&cancel_flag);
        let handle = tokio::spawn(async move {
            let mgr_found = Arc::clone(&mgr);
            let mgr_prog = Arc::clone(&mgr);
            let cancel_found = Arc::clone(&cancel_for_task);
            let cancel_prog = Arc::clone(&cancel_for_task);

            let count = scan_local_subnet(
                client,
                DEFAULT_PORT,
                Arc::clone(&cancel_for_task),
                move |tv| {
                    if cancel_found.load(Ordering::Acquire) {
                        return;
                    }
                    mgr_found.sync_saved_endpoint_if_known(&tv);
                    {
                        let mut g = mgr_found.lock_inner();
                        if cancel_found.load(Ordering::Acquire) {
                            return;
                        }
                        g.subnet_devices
                            .insert(tv.device_id.clone(), (tv, Instant::now()));
                    }
                    mgr_found.emit_snapshot();
                },
                move |progress| {
                    if cancel_prog.load(Ordering::Acquire) {
                        return;
                    }
                    {
                        let mut g = mgr_prog.lock_inner();
                        if cancel_prog.load(Ordering::Acquire) || g.subnet_scan_progress.is_none() {
                            return;
                        }
                        g.subnet_scan_progress = Some(progress);
                    }
                    mgr_prog.emit_snapshot();
                },
            )
            .await;

            {
                let mut g = mgr.lock_inner();
                if !cancel_for_task.load(Ordering::Acquire) {
                    g.subnet_scan_progress = None;
                    g.last_subnet_scan_found = Some(count);
                    g.subnet_task = None;
                    g.subnet_cancel = None;
                }
            }
            mgr.emit_snapshot();
        });

        let mut g = self.lock_inner();
        g.subnet_task = Some(handle);
    }

    pub fn stop_subnet_scan(&self) {
        {
            let mut g = self.lock_inner();
            if let Some(flag) = g.subnet_cancel.take() {
                flag.store(true, Ordering::Release);
            }
            if let Some(h) = g.subnet_task.take() {
                h.abort();
            }
            g.subnet_scan_progress = None;
        }
        self.emit_snapshot();
    }

    fn sync_saved_endpoint_if_known(&self, discovered: &DiscoveredTv) {
        if discovered.device_id.trim().is_empty() {
            return;
        }
        if let Ok(Some(saved)) = self.db.find_paired_tv(&discovered.device_id) {
            if saved.host != discovered.host
                || saved.port != discovered.port
                || saved.name != discovered.name
            {
                let _ = self.db.update_paired_tv_endpoint(
                    &discovered.device_id,
                    &discovered.host,
                    discovered.port,
                    Some(&discovered.name),
                );
                let mut g = self.lock_inner();
                self.reload_saved_tvs_locked(&mut g);
                if g.active_tv
                    .as_ref()
                    .is_some_and(|a| a.device_id == discovered.device_id)
                {
                    if let Ok(Some(refreshed)) = self.db.find_paired_tv(&discovered.device_id) {
                        g.active_tv = Some(refreshed);
                    }
                }
            }
        }
    }

    pub async fn select_saved_tv(
        self: &Arc<Self>,
        device_id: &str,
    ) -> Result<SavedTvDevice, String> {
        let mut fresh = self
            .db
            .find_paired_tv(device_id)
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "Saved TV not found".to_string())?;
        let now = Utc::now().timestamp();
        fresh.last_used_at = now;
        let _ = self.db.touch_paired_tv(&fresh.device_id, now);
        let _ = self.db.set_active_tv_id(Some(&fresh.device_id));

        let public = SavedTvDevice::from(&fresh);
        {
            let mut g = self.lock_inner();
            self.reload_saved_tvs_locked(&mut g);
            g.active_tv = Some(fresh);
            g.status = CastPlaybackStatus::default();
            g.reachable = false;
            g.token_sync_state = TvTokenSyncState::Idle;
            g.consecutive_failures = 0;
            g.control_seq = g.control_seq.wrapping_add(1);
            g.stop_suppressed_until = None;
        }
        self.emit_snapshot();
        self.poll_wakeup.notify_one();

        let mgr = Arc::clone(self);
        tokio::spawn(async move {
            mgr.refresh_status().await;
        });
        Ok(public)
    }

    pub fn disconnect_tv(&self) {
        let _ = self.db.set_active_tv_id(None);
        {
            let mut g = self.lock_inner();
            if g.status.is_active() {
                let prev = g.status.clone();
                drop(g);
                self.mirror_tv_progress_to_local(&prev, true);
                let mut g2 = self.lock_inner();
                Self::clear_active_state_locked(&mut g2);
            } else {
                Self::clear_active_state_locked(&mut g);
            }
        }
        self.emit_snapshot();
        self.poll_wakeup.notify_one();
    }

    pub fn forget_tv(&self, device_id: &str) {
        let _ = self.db.delete_paired_tv(device_id);
        let was_active = {
            let mut g = self.lock_inner();
            self.reload_saved_tvs_locked(&mut g);
            g.synced_tokens_by_device.remove(device_id);
            g.auto_otp_attempted_by_device.remove(device_id);
            if g.active_tv
                .as_ref()
                .is_some_and(|a| a.device_id == device_id)
            {
                let _ = self.db.set_active_tv_id(None);
                Self::clear_active_state_locked(&mut g);
                true
            } else {
                false
            }
        };
        if was_active {
            self.poll_wakeup.notify_one();
        }
        self.emit_snapshot();
    }

    fn clear_active_state_locked(g: &mut CastInner) {
        g.active_tv = None;
        g.reachable = false;
        g.status = CastPlaybackStatus::default();
        g.token_sync_state = TvTokenSyncState::Idle;
        g.consecutive_failures = 0;
        g.control_seq = g.control_seq.wrapping_add(1);
        g.stop_suppressed_until = None;
        if let Some(h) = g.auto_sync_task.take() {
            h.abort();
        }
        g.auto_sync_inflight = false;
    }

    fn handle_auth_expired(&self, tv: &SavedTvRecord) {
        self.forget_tv(&tv.device_id);
        self.emit_event(format!(
            "Pairing with {} expired or was revoked — open TV Remote to re-pair",
            tv.name
        ));
    }

    /// Probes a TV at `host:port`. Supports `ip:port`, `http://ip:port`, and IPv6 literals.
    /// If the TV's DHCP IP changed since last pairing, automatically re-checks with the saved
    /// pairToken matched by `deviceId` and persists the new endpoint.
    pub async fn probe_tv(
        &self,
        raw_host: &str,
        default_port: u16,
    ) -> Result<CastProbeResponse, String> {
        let (clean_host, resolved_port) = parse_host_and_port(raw_host, default_port)
            .ok_or_else(|| "Enter a valid TV IP address and port (1–65535)".to_string())?;

        let saved_list = self.db.list_paired_tvs().unwrap_or_default();
        let by_endpoint = saved_list
            .iter()
            .find(|s| s.host == clean_host && s.port == resolved_port);

        let mut info_res = self
            .client
            .fetch_info(
                &clean_host,
                resolved_port,
                by_endpoint.map(|s| s.pair_token.as_str()),
            )
            .await;
        if matches!(info_res, Err(CastClientError::Network(_))) {
            tokio::time::sleep(Duration::from_millis(250)).await;
            info_res = self
                .client
                .fetch_info(
                    &clean_host,
                    resolved_port,
                    by_endpoint.map(|s| s.pair_token.as_str()),
                )
                .await;
        }
        let info = info_res.map_err(|e| e.to_string())?;

        if !info.paired && !info.device_id.trim().is_empty() {
            if let Ok(Some(by_id)) = self.db.find_paired_tv(&info.device_id) {
                if let Ok(verified) = self
                    .client
                    .fetch_info(&clean_host, resolved_port, Some(&by_id.pair_token))
                    .await
                {
                    if verified.paired {
                        let _ = self.db.update_paired_tv_endpoint(
                            &info.device_id,
                            &clean_host,
                            resolved_port,
                            Some(&verified.device_name),
                        );
                        if let Ok(Some(updated)) = self.db.find_paired_tv(&info.device_id) {
                            {
                                let mut g = self.lock_inner();
                                self.reload_saved_tvs_locked(&mut g);
                                if g.active_tv
                                    .as_ref()
                                    .is_some_and(|a| a.device_id == info.device_id)
                                {
                                    g.active_tv = Some(updated.clone());
                                }
                            }
                            self.emit_snapshot();
                            return Ok(CastProbeResponse {
                                info: verified,
                                host: clean_host,
                                port: resolved_port,
                                saved_device: Some(SavedTvDevice::from(&updated)),
                            });
                        }
                    }
                }
            }
        } else if info.paired {
            if let Some(ep) = by_endpoint {
                let _ = self.db.update_paired_tv_endpoint(
                    &ep.device_id,
                    &clean_host,
                    resolved_port,
                    Some(&info.device_name),
                );
                let updated = self
                    .db
                    .find_paired_tv(&ep.device_id)
                    .ok()
                    .flatten()
                    .unwrap_or_else(|| ep.clone());
                {
                    let mut g = self.lock_inner();
                    self.reload_saved_tvs_locked(&mut g);
                }
                self.emit_snapshot();
                return Ok(CastProbeResponse {
                    info,
                    host: clean_host,
                    port: resolved_port,
                    saved_device: Some(SavedTvDevice::from(&updated)),
                });
            }
        }

        let matched_saved = if info.paired && !info.device_id.trim().is_empty() {
            self.db
                .find_paired_tv(&info.device_id)
                .ok()
                .flatten()
                .map(|r| SavedTvDevice::from(&r))
        } else {
            None
        };

        Ok(CastProbeResponse {
            info,
            host: clean_host,
            port: resolved_port,
            saved_device: matched_saved,
        })
    }

    pub fn parse_pairing_link(&self, raw: &str) -> Result<CastPairingPayload, String> {
        parse_pairing_uri(raw).ok_or_else(|| "Not a valid Mirror TV pairing link".to_string())
    }

    pub async fn pair_tv(
        self: &Arc<Self>,
        raw_host: &str,
        default_port: u16,
        pin: &str,
    ) -> Result<SavedTvDevice, String> {
        let (clean_host, resolved_port) = parse_host_and_port(raw_host, default_port)
            .ok_or_else(|| "Enter a valid TV IP address and port (1–65535)".to_string())?;
        let client_name = self.device_name.client_name();
        let mut pair_res = self
            .client
            .pair(&clean_host, resolved_port, pin.trim(), &client_name)
            .await;
        if matches!(pair_res, Err(CastClientError::Network(_))) {
            tokio::time::sleep(Duration::from_millis(250)).await;
            pair_res = self
                .client
                .pair(&clean_host, resolved_port, pin.trim(), &client_name)
                .await;
        }
        let pair = pair_res.map_err(|e| e.to_string())?;

        let device_id = if pair.device_id.trim().is_empty() {
            format!("{clean_host}:{resolved_port}")
        } else {
            pair.device_id
        };
        let device_name = if pair.device_name.trim().is_empty() {
            "Mirror TV".to_string()
        } else {
            pair.device_name
        };

        let saved = SavedTvRecord {
            device_id: device_id.clone(),
            name: device_name,
            host: clean_host,
            port: resolved_port,
            pair_token: pair.token,
            last_used_at: Utc::now().timestamp(),
        };

        self.db
            .upsert_paired_tv(&saved)
            .map_err(|e| e.to_string())?;
        let _ = self.db.set_active_tv_id(Some(&saved.device_id));

        {
            let mut g = self.lock_inner();
            self.reload_saved_tvs_locked(&mut g);
            g.active_tv = Some(saved.clone());
            g.reachable = true;
            g.consecutive_failures = 0;
            g.token_sync_state = TvTokenSyncState::Idle;
            g.control_seq = g.control_seq.wrapping_add(1);
            g.stop_suppressed_until = None;
            g.auto_otp_attempted_by_device.remove(&saved.device_id);
        }
        self.emit_snapshot();
        self.poll_wakeup.notify_one();

        // Automatically push desktop's active OTP token & API config right after pairing
        // in the background so pair_tv returns immediately to the UI without blocking.
        let mgr = Arc::clone(self);
        let saved_bg = saved.clone();
        tokio::spawn(async move {
            if let Ok(Some(tok)) = mgr.db.get_token() {
                let cfg = mgr.current_cast_api_config();
                if mgr
                    .client
                    .sync_token(
                        &saved_bg.host,
                        saved_bg.port,
                        &saved_bg.pair_token,
                        &tok,
                        Some(&cfg),
                    )
                    .await
                    .is_ok()
                {
                    let mut g = mgr.lock_inner();
                    g.synced_tokens_by_device
                        .insert(saved_bg.device_id.clone(), tok);
                }
            }
            mgr.refresh_status().await;
        });

        info!(
            "Paired desktop with TV {} ({}:{})",
            saved.name, saved.host, saved.port
        );
        Ok(SavedTvDevice::from(&saved))
    }

    /// Pairs (or reconnects an already-paired TV whose IP changed) using a QR / deep-link payload.
    /// Tries every candidate host in `payload.hosts` in order for multi-homed TVs (Ethernet + Wi-Fi).
    pub async fn pair_from_payload(
        self: &Arc<Self>,
        payload: &CastPairingPayload,
        pin_override: Option<&str>,
    ) -> Result<SavedTvDevice, String> {
        let pin: String = pin_override
            .unwrap_or(&payload.pin)
            .chars()
            .filter(|c| c.is_ascii_digit())
            .take(4)
            .collect();
        let mut last_error: Option<String> = None;

        for raw_host in &payload.hosts {
            let host = raw_host.trim();
            if host.is_empty() {
                continue;
            }
            let probe = match self.probe_tv(host, payload.port).await {
                Ok(p) => p,
                Err(e) => {
                    last_error = Some(e);
                    continue;
                }
            };

            if probe.info.paired && !probe.info.device_id.trim().is_empty() {
                if let Ok(Some(mut existing)) = self.db.find_paired_tv(&probe.info.device_id) {
                    let now = Utc::now().timestamp();
                    existing.last_used_at = now;
                    let _ = self.db.touch_paired_tv(&existing.device_id, now);
                    let _ = self.db.set_active_tv_id(Some(&existing.device_id));
                    {
                        let mut g = self.lock_inner();
                        self.reload_saved_tvs_locked(&mut g);
                        g.active_tv = Some(existing.clone());
                        g.reachable = true;
                        g.consecutive_failures = 0;
                        g.control_seq = g.control_seq.wrapping_add(1);
                        g.stop_suppressed_until = None;
                        g.auto_otp_attempted_by_device.remove(&existing.device_id);
                    }
                    self.emit_snapshot();
                    self.poll_wakeup.notify_one();

                    let mgr = Arc::clone(self);
                    let existing_bg = existing.clone();
                    tokio::spawn(async move {
                        if let Ok(Some(tok)) = mgr.db.get_token() {
                            let cfg = mgr.current_cast_api_config();
                            if mgr
                                .client
                                .sync_token(
                                    &existing_bg.host,
                                    existing_bg.port,
                                    &existing_bg.pair_token,
                                    &tok,
                                    Some(&cfg),
                                )
                                .await
                                .is_ok()
                            {
                                let mut g = mgr.lock_inner();
                                g.synced_tokens_by_device
                                    .insert(existing_bg.device_id.clone(), tok);
                            }
                        }
                        mgr.refresh_status().await;
                    });
                    return Ok(SavedTvDevice::from(&existing));
                }
            }

            if pin.len() != 4 {
                return Err(format!(
                    "Enter the 4-digit PIN shown on {}",
                    probe.info.device_name
                ));
            }

            // Reachable TV found — attempt pairing (fail fast on wrong/expired PIN).
            return self.pair_tv(host, payload.port, &pin).await;
        }

        let primary = payload.hosts.first().map(String::as_str).unwrap_or("");
        let hint = format!(
            "Could not reach {} at {}:{}. Make sure desktop & TV are on the same LAN.",
            payload.device_name, primary, payload.port
        );
        Err(match last_error.filter(|s| !s.trim().is_empty()) {
            Some(err) => format!("{hint} ({err})"),
            None => hint,
        })
    }

    pub async fn cast_play(self: &Arc<Self>, req: CastPlayRequest) -> Result<(), String> {
        let tv = {
            let g = self.lock_inner();
            g.active_tv.clone()
        }
        .ok_or_else(|| "No TV connected".to_string())?;

        let settings = self.db.get_settings().unwrap_or_default();
        let track_pref = self
            .db
            .get_track_pref(&req.ott, &req.title_id)
            .ok()
            .flatten();

        let audio_lang = if !req.audio_lang.trim().is_empty() {
            req.audio_lang.trim().to_string()
        } else {
            track_pref
                .as_ref()
                .and_then(|p| p.audio_lang.clone())
                .filter(|s| !s.trim().is_empty())
                .unwrap_or(settings.default_audio_lang)
        };

        let subtitle_lang = if !req.subtitle_lang.trim().is_empty() {
            req.subtitle_lang.trim().to_string()
        } else {
            track_pref
                .as_ref()
                .and_then(|p| p.sub_lang.clone())
                .filter(|s| !s.trim().is_empty())
                .unwrap_or(settings.default_sub_lang)
        };

        let user_token = self.db.get_token().ok().flatten();
        let cmd = CastPlayCommand {
            ott: req.ott.clone(),
            title_id: req.title_id.clone(),
            title: req.title.clone(),
            is_series: req.is_series,
            poster: req.poster.clone(),
            backdrop: req.backdrop.clone(),
            content_id: req.content_id.clone(),
            season_id: req.season_id.clone(),
            season_num: req.season_num,
            episode_num: req.episode_num,
            episode_title: req.episode_title.clone(),
            still_url: req.still_url.clone(),
            position_ms: req.position_ms.max(0),
            audio_lang,
            subtitle_lang,
            user_token,
            api_config: Some(self.current_cast_api_config()),
        };

        match self
            .client
            .send_play(&tv.host, tv.port, &tv.pair_token, &cmd)
            .await
        {
            Ok(()) => {
                let ep_label = if req.is_series && req.episode_num > 0 {
                    format!("S{} · E{}", req.season_num.max(1), req.episode_num)
                } else {
                    String::new()
                };
                {
                    let mut g = self.lock_inner();
                    if g.active_tv
                        .as_ref()
                        .is_some_and(|a| a.device_id == tv.device_id)
                    {
                        g.reachable = true;
                        g.consecutive_failures = 0;
                        g.control_seq = g.control_seq.wrapping_add(1);
                        g.stop_suppressed_until = None;
                        g.status = CastPlaybackStatus {
                            state: STATE_BUFFERING.to_string(),
                            ott: req.ott,
                            title_id: req.title_id,
                            content_id: req.content_id,
                            title: req.title,
                            episode_label: ep_label,
                            is_series: req.is_series,
                            season_id: req.season_id,
                            season_num: req.season_num,
                            episode_num: req.episode_num,
                            episode_title: req.episode_title,
                            position_ms: req.position_ms.max(0),
                            poster: if req.poster.trim().is_empty() {
                                req.backdrop.clone()
                            } else {
                                req.poster
                            },
                            backdrop: req.backdrop,
                            ..Default::default()
                        };
                    }
                }
                self.emit_snapshot();

                let mgr = Arc::clone(self);
                tokio::spawn(async move {
                    tokio::time::sleep(Duration::from_millis(900)).await;
                    mgr.refresh_status().await;
                });
                Ok(())
            }
            Err(err) => {
                if err.is_auth() {
                    self.handle_auth_expired(&tv);
                }
                Err(err.to_string())
            }
        }
    }

    pub async fn send_control(self: &Arc<Self>, cmd: CastControlRequest) -> Result<(), String> {
        let (tv, previous, flush_on_stop, my_seq) = {
            let mut g = self.lock_inner();
            let tv = match g.active_tv.clone() {
                Some(t) => t,
                None => return Err("No TV connected".to_string()),
            };
            let prev = g.status.clone();
            let stop_flush = if cmd.action == CastControlAction::Stop && prev.is_active() {
                Some(prev.clone())
            } else {
                None
            };
            g.control_seq = g.control_seq.wrapping_add(1);
            let seq = g.control_seq;
            if cmd.action == CastControlAction::Stop {
                g.stop_suppressed_until = Some(Instant::now() + Duration::from_millis(1200));
            } else {
                g.stop_suppressed_until = None;
            }
            apply_optimistic_control(&mut g.status, &cmd);
            (tv, prev, stop_flush, seq)
        };

        if let Some(st) = flush_on_stop {
            self.mirror_tv_progress_to_local(&st, true);
        }
        self.emit_snapshot();

        match self
            .client
            .send_control(&tv.host, tv.port, &tv.pair_token, &cmd)
            .await
        {
            Ok(()) => {
                let wait_ms = if cmd.action == CastControlAction::Stop {
                    650
                } else {
                    250
                };
                tokio::time::sleep(Duration::from_millis(wait_ms)).await;
                self.refresh_status().await;
                Ok(())
            }
            Err(err) => {
                if err.is_auth() {
                    self.handle_auth_expired(&tv);
                } else {
                    {
                        let mut g = self.lock_inner();
                        if g.control_seq == my_seq
                            && g.active_tv
                                .as_ref()
                                .is_some_and(|a| a.device_id == tv.device_id)
                        {
                            g.status = previous;
                            g.stop_suppressed_until = None;
                        }
                    }
                    self.emit_snapshot();
                }
                Err(err.to_string())
            }
        }
    }

    pub async fn sync_token_to_tv(self: &Arc<Self>) -> Result<(), String> {
        let tv = {
            let g = self.lock_inner();
            g.active_tv.clone()
        }
        .ok_or_else(|| "No TV connected".to_string())?;

        let tok = match self.db.get_token().ok().flatten() {
            Some(t) => t,
            None => {
                {
                    let mut g = self.lock_inner();
                    g.token_sync_state = TvTokenSyncState::NeedsDesktopOtp;
                }
                self.emit_snapshot();
                return Err("Sign in on desktop first".to_string());
            }
        };

        {
            let mut g = self.lock_inner();
            g.token_sync_state = TvTokenSyncState::AutoSyncing;
        }
        self.emit_snapshot();

        let cfg = self.current_cast_api_config();
        match self
            .client
            .sync_token(&tv.host, tv.port, &tv.pair_token, &tok, Some(&cfg))
            .await
        {
            Ok(()) => {
                {
                    let mut g = self.lock_inner();
                    g.synced_tokens_by_device.insert(tv.device_id.clone(), tok);
                    g.auto_otp_attempted_by_device.remove(&tv.device_id);
                    g.token_sync_state = TvTokenSyncState::Idle;
                }
                self.emit_snapshot();
                tokio::time::sleep(Duration::from_millis(450)).await;
                self.refresh_status().await;
                Ok(())
            }
            Err(err) => {
                if err.is_auth() {
                    self.handle_auth_expired(&tv);
                } else {
                    {
                        let mut g = self.lock_inner();
                        g.token_sync_state = if g.status.state == STATE_OTP_REQUIRED {
                            TvTokenSyncState::NeedsDesktopOtp
                        } else {
                            TvTokenSyncState::Idle
                        };
                    }
                    self.emit_snapshot();
                }
                Err(err.to_string())
            }
        }
    }

    /// Called immediately after the user completes OTP verification on Desktop.
    /// Silently pushes the fresh session token to the active TV and refreshes status so TV
    /// playback auto-recovers with zero extra clicks.
    pub fn on_desktop_token_updated(self: &Arc<Self>) {
        let Some(tok) = self.db.get_token().ok().flatten() else {
            return;
        };
        let (tv, was_otp_required) = {
            let mut g = self.lock_inner();
            let Some(tv) = g.active_tv.clone() else {
                return;
            };
            let was_otp = g.status.state == STATE_OTP_REQUIRED
                || g.token_sync_state == TvTokenSyncState::NeedsDesktopOtp;
            g.auto_otp_attempted_by_device.remove(&tv.device_id);
            if let Some(prev) = g.auto_sync_task.take() {
                prev.abort();
            }
            g.auto_sync_inflight = true;
            g.token_sync_state = TvTokenSyncState::AutoSyncing;
            (tv, was_otp)
        };
        self.emit_snapshot();

        let mgr = Arc::clone(self);
        let handle = tokio::spawn(async move {
            let cfg = mgr.current_cast_api_config();
            match mgr
                .client
                .sync_token(&tv.host, tv.port, &tv.pair_token, &tok, Some(&cfg))
                .await
            {
                Ok(()) => {
                    {
                        let mut g = mgr.lock_inner();
                        g.synced_tokens_by_device.insert(tv.device_id.clone(), tok);
                    }
                    if was_otp_required {
                        mgr.emit_event(format!("Unlocked {}", tv.name));
                    }
                    tokio::time::sleep(Duration::from_millis(450)).await;
                    mgr.refresh_status().await;
                }
                Err(err) => {
                    if err.is_auth() {
                        mgr.handle_auth_expired(&tv);
                    } else if was_otp_required {
                        mgr.emit_event(format!(
                            "Desktop signed in, but couldn't reach {} — retry when TV is online",
                            tv.name
                        ));
                    }
                }
            }
            {
                let mut g = mgr.lock_inner();
                g.auto_sync_inflight = false;
                if g.token_sync_state == TvTokenSyncState::AutoSyncing {
                    g.token_sync_state = TvTokenSyncState::Idle;
                }
            }
            mgr.emit_snapshot();
        });

        let mut g = self.lock_inner();
        g.auto_sync_task = Some(handle);
    }

    pub async fn refresh_status(self: &Arc<Self>) {
        if let Some(tv_heal) = self.refresh_status_once().await {
            let mgr = Arc::clone(self);
            tokio::spawn(async move {
                mgr.try_auto_heal_active_tv_ip(&tv_heal).await;
            });
        }
    }

    /// Fetches TV status once and returns `Some(tv)` if a DHCP auto-heal UDP probe should run.
    async fn refresh_status_once(self: &Arc<Self>) -> Option<SavedTvRecord> {
        let (tv, was_reachable, previous, start_seq) = {
            let mut g = self.lock_inner();
            let Some(tv) = g.active_tv.clone() else {
                let changed = g.reachable || g.status.state != STATE_IDLE;
                g.reachable = false;
                g.status = CastPlaybackStatus::default();
                g.consecutive_failures = 0;
                drop(g);
                if changed {
                    self.emit_snapshot();
                }
                return None;
            };
            (tv, g.reachable, g.status.clone(), g.control_seq)
        };

        match self
            .client
            .fetch_status(&tv.host, tv.port, &tv.pair_token)
            .await
        {
            Ok(status) => {
                let should_sync_history;
                {
                    let mut g = self.lock_inner();
                    // Guard against race if user switched TVs, disconnected, or issued a newer control while in flight
                    if !g
                        .active_tv
                        .as_ref()
                        .is_some_and(|a| a.device_id == tv.device_id)
                    {
                        return None;
                    }
                    if g.control_seq != start_seq {
                        return None;
                    }
                    let now = Instant::now();
                    if status.is_active()
                        && g.stop_suppressed_until.is_some_and(|until| now < until)
                    {
                        g.consecutive_failures = 0;
                        g.reachable = true;
                        return None;
                    }
                    if status.state == STATE_IDLE {
                        g.stop_suppressed_until = None;
                    }
                    g.consecutive_failures = 0;
                    g.reachable = true;
                    g.status = status.clone();

                    should_sync_history = !was_reachable
                        || g.last_history_sync_device_id != tv.device_id
                        || g.last_history_sync_at
                            .map(|t| now.duration_since(t) > Duration::from_secs(60))
                            .unwrap_or(true);
                    if should_sync_history {
                        g.last_history_sync_device_id = tv.device_id.clone();
                        g.last_history_sync_at = Some(now);
                    }
                }

                // Flush previous episode progress if TV auto-advanced or stopped.
                if previous.is_active()
                    && !previous.content_id.trim().is_empty()
                    && (status.state == STATE_IDLE || status.content_id != previous.content_id)
                {
                    self.mirror_tv_progress_to_local(&previous, true);
                }
                if status.is_active() {
                    self.mirror_tv_progress_to_local(&status, false);
                }

                if should_sync_history {
                    let mgr = Arc::clone(self);
                    let tv_hist = tv.clone();
                    tokio::spawn(async move {
                        mgr.sync_history_from_tv(&tv_hist).await;
                    });
                }

                self.handle_automatic_token_sync(&tv, &status, !was_reachable);
                self.emit_snapshot();
                None
            }
            Err(err) => {
                if err.is_auth() {
                    // Only revoke if this TV is still active
                    let still_active = {
                        let g = self.lock_inner();
                        g.active_tv
                            .as_ref()
                            .is_some_and(|a| a.device_id == tv.device_id)
                    };
                    if still_active {
                        self.handle_auth_expired(&tv);
                    }
                    return None;
                }

                let (should_auto_heal, flush_stale) = {
                    let mut g = self.lock_inner();
                    if !g
                        .active_tv
                        .as_ref()
                        .is_some_and(|a| a.device_id == tv.device_id)
                    {
                        return None;
                    }
                    g.consecutive_failures = g.consecutive_failures.saturating_add(1);
                    g.reachable = false;

                    let now = Instant::now();
                    let heal = g.consecutive_failures >= 2
                        && g.last_auto_heal_at
                            .map(|t| now.duration_since(t) > Duration::from_secs(30))
                            .unwrap_or(true);
                    if heal {
                        g.last_auto_heal_at = Some(now);
                    }

                    let stale = if g.consecutive_failures >= 3 && previous.is_active() {
                        g.status = CastPlaybackStatus::default();
                        Some(previous.clone())
                    } else {
                        None
                    };
                    (heal, stale)
                };

                if let Some(st) = flush_stale {
                    self.mirror_tv_progress_to_local(&st, true);
                }
                self.emit_snapshot();
                if should_auto_heal {
                    Some(tv)
                } else {
                    None
                }
            }
        }
    }

    fn handle_automatic_token_sync(
        self: &Arc<Self>,
        tv: &SavedTvRecord,
        status: &CastPlaybackStatus,
        just_connected: bool,
    ) {
        let current_token = self.db.get_token().ok().flatten().unwrap_or_default();

        if status.state == STATE_OTP_REQUIRED {
            if current_token.trim().is_empty() {
                let mut g = self.lock_inner();
                g.token_sync_state = TvTokenSyncState::NeedsDesktopOtp;
                return;
            }
            let should_launch = {
                let mut g = self.lock_inner();
                if g.auto_otp_attempted_by_device.get(&tv.device_id) == Some(&current_token) {
                    if !g.auto_sync_inflight {
                        g.token_sync_state = TvTokenSyncState::NeedsDesktopOtp;
                    }
                    false
                } else {
                    g.auto_otp_attempted_by_device
                        .insert(tv.device_id.clone(), current_token.clone());
                    g.token_sync_state = TvTokenSyncState::AutoSyncing;
                    if let Some(prev) = g.auto_sync_task.take() {
                        prev.abort();
                    }
                    g.auto_sync_inflight = true;
                    true
                }
            };
            if should_launch {
                let mgr = Arc::clone(self);
                let tv_c = tv.clone();
                let tok_c = current_token;
                let handle = tokio::spawn(async move {
                    let cfg = mgr.current_cast_api_config();
                    let res = mgr
                        .client
                        .sync_token(&tv_c.host, tv_c.port, &tv_c.pair_token, &tok_c, Some(&cfg))
                        .await;
                    match res {
                        Ok(()) => {
                            {
                                let mut g = mgr.lock_inner();
                                g.synced_tokens_by_device
                                    .insert(tv_c.device_id.clone(), tok_c);
                                g.auto_sync_inflight = false;
                            }
                            tokio::time::sleep(Duration::from_millis(600)).await;
                            mgr.refresh_status().await;
                        }
                        Err(err) => {
                            {
                                let mut g = mgr.lock_inner();
                                g.auto_sync_inflight = false;
                                if !err.is_auth() {
                                    g.token_sync_state = TvTokenSyncState::NeedsDesktopOtp;
                                }
                            }
                            if err.is_auth() {
                                mgr.handle_auth_expired(&tv_c);
                            } else {
                                mgr.emit_snapshot();
                            }
                        }
                    }
                });
                let mut g = self.lock_inner();
                g.auto_sync_task = Some(handle);
            }
            return;
        }

        // TV is healthy (not requesting OTP) — clear OTP banner & proactively sync if desktop token is newer.
        let proactive_sync = {
            let mut g = self.lock_inner();
            if g.token_sync_state != TvTokenSyncState::Idle && !g.auto_sync_inflight {
                g.token_sync_state = TvTokenSyncState::Idle;
            }
            if !current_token.trim().is_empty()
                && !g.auto_sync_inflight
                && (just_connected
                    || g.synced_tokens_by_device.get(&tv.device_id) != Some(&current_token))
            {
                g.auto_sync_inflight = true;
                true
            } else {
                false
            }
        };

        if proactive_sync {
            let mgr = Arc::clone(self);
            let tv_c = tv.clone();
            let tok_c = current_token;
            let handle = tokio::spawn(async move {
                let cfg = mgr.current_cast_api_config();
                let res = mgr
                    .client
                    .sync_token(&tv_c.host, tv_c.port, &tv_c.pair_token, &tok_c, Some(&cfg))
                    .await;
                match res {
                    Ok(()) => {
                        let mut g = mgr.lock_inner();
                        g.synced_tokens_by_device
                            .insert(tv_c.device_id.clone(), tok_c);
                        g.auto_sync_inflight = false;
                    }
                    Err(err) => {
                        {
                            let mut g = mgr.lock_inner();
                            g.auto_sync_inflight = false;
                        }
                        if err.is_auth() {
                            mgr.handle_auth_expired(&tv_c);
                        }
                    }
                }
            });
            let mut g = self.lock_inner();
            g.auto_sync_task = Some(handle);
        }
    }

    async fn try_auto_heal_active_tv_ip(self: &Arc<Self>, tv: &SavedTvRecord) {
        let found = udp_probe_once(1100, DISCOVERY_UDP_PORT).await;
        let Some(matched) = found.into_iter().find(|d| d.device_id == tv.device_id) else {
            return;
        };
        if matched.host != tv.host || matched.port != tv.port || matched.name != tv.name {
            let _ = self.db.update_paired_tv_endpoint(
                &tv.device_id,
                &matched.host,
                matched.port,
                Some(&matched.name),
            );
            let should_refresh = {
                let mut g = self.lock_inner();
                self.reload_saved_tvs_locked(&mut g);
                if g.active_tv
                    .as_ref()
                    .is_some_and(|a| a.device_id == tv.device_id)
                {
                    if let Ok(Some(updated)) = self.db.find_paired_tv(&tv.device_id) {
                        g.active_tv = Some(updated);
                        true
                    } else {
                        false
                    }
                } else {
                    false
                }
            };
            if should_refresh {
                info!(
                    "Auto-healed TV {} endpoint to {}:{}",
                    matched.name, matched.host, matched.port
                );
                self.emit_snapshot();
                let _ = self.refresh_status_once().await;
            }
        }
    }

    async fn sync_history_from_tv(&self, tv: &SavedTvRecord) {
        let Ok(items) = self
            .client
            .fetch_history(&tv.host, tv.port, &tv.pair_token)
            .await
        else {
            return;
        };
        let mut any_changed = false;
        for item in items {
            let ott = item.ott.trim().to_ascii_lowercase();
            if ott.is_empty()
                || item.title_id.trim().is_empty()
                || item.last_content_id.trim().is_empty()
            {
                continue;
            }
            let pos_sec = (item.position_ms.max(0) as f64) / 1000.0;
            let dur_sec = (item.duration_ms.max(0) as f64) / 1000.0;
            if dur_sec <= 0.0 || pos_sec <= 2.0 {
                continue;
            }
            let ep_label = if item.is_series && item.last_episode_num > 0 {
                format!(
                    "S{} E{}",
                    item.last_season_num.max(1),
                    item.last_episode_num
                )
            } else {
                String::new()
            };
            let updated_at_sec = normalize_epoch_seconds(item.updated_at);
            let completed = item.series_finished
                || crate::tracks::is_completed_ms(
                    item.position_ms.max(0),
                    item.duration_ms.max(0),
                );
            let title_text = if item.title.trim().is_empty() {
                "Watched on TV".to_string()
            } else {
                item.title.clone()
            };
            let backdrop_url = if item.backdrop.trim().is_empty() {
                item.poster.clone()
            } else {
                item.backdrop.clone()
            };
            let wp = WatchProgress {
                ott: ott.clone(),
                content_id: item.last_content_id,
                title_id: item.title_id.clone(),
                season_id: item.last_season_id,
                title: title_text.clone(),
                ep_label,
                ep_title: item.last_episode_title,
                poster: item.poster.clone(),
                backdrop: backdrop_url.clone(),
                position_sec: pos_sec,
                duration_sec: dur_sec,
                position_ms: item.position_ms.max(0),
                duration_ms: item.duration_ms.max(0),
                completed,
                updated_at: updated_at_sec,
                next_content_id: item.next_content_id.clone(),
                next_season_id: item.next_season_id.clone(),
                next_season_num: item.next_season_num,
                next_episode_num: item.next_episode_num,
                next_episode_title: item.next_episode_title.clone(),
                next_still_url: item.next_still_url.clone(),
                series_finished: item.series_finished,
            };
            if let Ok(true) = self.db.merge_remote_progress(&wp) {
                any_changed = true;
            }

            // If TV finished an episode and provided the next episode ref, queue Up Next
            // in Desktop's Continue Watching so the show doesn't vanish between episodes.
            if item.is_series
                && completed
                && !item.series_finished
                && !item.next_content_id.trim().is_empty()
            {
                let next_ep_label = if item.next_episode_num > 0 {
                    format!(
                        "S{} E{}",
                        item.next_season_num.max(1),
                        item.next_episode_num
                    )
                } else {
                    "Up Next".to_string()
                };
                let next_wp = WatchProgress {
                    ott,
                    content_id: item.next_content_id,
                    title_id: item.title_id,
                    season_id: item.next_season_id,
                    title: title_text,
                    ep_label: next_ep_label,
                    ep_title: item.next_episode_title,
                    poster: item.poster,
                    backdrop: if item.next_still_url.trim().is_empty() {
                        backdrop_url
                    } else {
                        item.next_still_url
                    },
                    position_sec: 0.0,
                    duration_sec: 0.0,
                    position_ms: 0,
                    duration_ms: 0,
                    completed: false,
                    updated_at: updated_at_sec.saturating_add(1),
                    ..Default::default()
                };
                if let Ok(true) = self.db.merge_remote_progress(&next_wp) {
                    any_changed = true;
                }
            }
        }
        if any_changed {
            self.emit_progress_synced();
        }
    }

    fn mirror_tv_progress_to_local(&self, status: &CastPlaybackStatus, force: bool) {
        if status.title_id.trim().is_empty()
            || status.content_id.trim().is_empty()
            || status.ott.trim().is_empty()
        {
            return;
        }
        if status.duration_ms <= 0 || status.position_ms <= 2000 {
            return;
        }

        let now = Instant::now();
        {
            let mut g = self.lock_inner();
            let same_content = g.last_synced_content_id == status.content_id;
            let recent = g
                .last_synced_at
                .map(|t| now.duration_since(t) < Duration::from_secs(10))
                .unwrap_or(false);
            let small_delta = (status.position_ms - g.last_synced_pos_ms).abs() < 8000;
            if !force && same_content && recent && small_delta {
                return;
            }
            g.last_synced_content_id = status.content_id.clone();
            g.last_synced_pos_ms = status.position_ms;
            g.last_synced_at = Some(now);
        }

        let ep_label = if status.is_series && status.episode_num > 0 {
            format!("S{} E{}", status.season_num.max(1), status.episode_num)
        } else {
            status.episode_label.replace(" · ", " ")
        };
        let pos_sec = (status.position_ms as f64) / 1000.0;
        let dur_sec = (status.duration_ms as f64) / 1000.0;
        let wp = WatchProgress {
            ott: status.ott.trim().to_ascii_lowercase(),
            content_id: status.content_id.clone(),
            title_id: status.title_id.clone(),
            season_id: status.season_id.clone(),
            title: if status.title.trim().is_empty() {
                "Watched on TV".to_string()
            } else {
                status.title.clone()
            },
            ep_label,
            ep_title: status.episode_title.clone(),
            poster: status.poster.clone(),
            backdrop: if status.backdrop.trim().is_empty() {
                status.poster.clone()
            } else {
                status.backdrop.clone()
            },
            position_sec: pos_sec,
            duration_sec: dur_sec,
            position_ms: status.position_ms.max(0),
            duration_ms: status.duration_ms.max(0),
            completed: crate::tracks::is_completed_ms(status.position_ms, status.duration_ms),
            updated_at: Utc::now().timestamp(),
            ..Default::default()
        };
        if let Err(e) = self.db.upsert_progress(&wp) {
            warn!("Failed to mirror TV progress: {e}");
        } else {
            self.emit_progress_synced();
        }
    }
}

fn normalize_epoch_seconds(ts: i64) -> i64 {
    if ts > 10_000_000_000 {
        ts / 1000
    } else {
        ts
    }
}

pub(crate) fn apply_optimistic_control(cur: &mut CastPlaybackStatus, cmd: &CastControlRequest) {
    let max_pos = if cur.duration_ms > 0 {
        cur.duration_ms
    } else {
        i64::MAX
    };
    match cmd.action {
        CastControlAction::Play => cur.state = STATE_PLAYING.to_string(),
        CastControlAction::Pause => cur.state = STATE_PAUSED.to_string(),
        CastControlAction::Toggle => {
            cur.state = if cur.state == STATE_PLAYING {
                STATE_PAUSED.to_string()
            } else {
                STATE_PLAYING.to_string()
            };
        }
        CastControlAction::Seek => {
            cur.position_ms = cmd.position_ms.clamp(0, max_pos);
        }
        CastControlAction::SeekDelta => {
            cur.position_ms = cur
                .position_ms
                .saturating_add(cmd.delta_ms)
                .clamp(0, max_pos);
        }
        CastControlAction::Stop => {
            *cur = CastPlaybackStatus::default();
        }
        CastControlAction::SetQuality => {
            if let Ok(h) = cmd.value.trim().parse::<i32>() {
                cur.max_height = h.max(0);
            }
        }
        CastControlAction::SetSubtitle => {
            let val = cmd.value.trim();
            if val.eq_ignore_ascii_case("off") || val.is_empty() {
                cur.active_subtitle_id.clear();
                for t in &mut cur.subtitle_tracks {
                    t.selected = false;
                }
            } else {
                cur.active_subtitle_id = val.to_string();
                for t in &mut cur.subtitle_tracks {
                    t.selected = t.id == val;
                }
            }
        }
        CastControlAction::SetAudio => {
            let val = cmd.value.trim();
            for t in &mut cur.audio_tracks {
                t.selected = t.id == val;
            }
        }
        CastControlAction::Next => {
            cur.state = STATE_BUFFERING.to_string();
        }
    }
}
