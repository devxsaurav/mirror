use std::time::Duration;

use reqwest::header::{AUTHORIZATION, CONNECTION, CONTENT_TYPE};
use serde::de::DeserializeOwned;
use serde_json::{json, Value};
use thiserror::Error;
use url::Url;

use super::models::*;

#[derive(Debug, Error)]
pub enum CastClientError {
    #[error("{0}")]
    Unauthorized(String),
    #[error("{message}")]
    Api { code: u16, message: String },
    #[error("{0}")]
    Network(String),
    #[error("{0}")]
    InvalidInput(String),
}

impl CastClientError {
    pub fn is_auth(&self) -> bool {
        matches!(self, Self::Unauthorized(_))
    }
}

/// Lightweight LAN HTTP client for Mirror TV (`TvCastServer`).
/// Explicitly bypasses system HTTP proxies (`no_proxy`) and disables connection reuse
/// because `TvCastServer` responds with `Connection: close`.
pub struct TvCastClient {
    http: reqwest::Client,
}

impl Default for TvCastClient {
    fn default() -> Self {
        Self::new()
    }
}

impl TvCastClient {
    pub fn new() -> Self {
        let http = reqwest::Client::builder()
            .http1_only()
            .connect_timeout(Duration::from_millis(4500))
            .timeout(Duration::from_millis(8000))
            .no_proxy()
            .pool_max_idle_per_host(0)
            .tcp_nodelay(true)
            .build()
            .expect("cast lan http client");
        Self { http }
    }

    pub async fn fetch_info(
        &self,
        host: &str,
        port: u16,
        pair_token: Option<&str>,
    ) -> Result<CastDeviceInfo, CastClientError> {
        let url = build_url(host, port, "/v1/info");
        let mut req = self.http.get(&url).header(CONNECTION, "close");
        if let Some(tok) = pair_token.map(str::trim).filter(|s| !s.is_empty()) {
            req = req.header(AUTHORIZATION, format!("Bearer {tok}"));
        }
        let val: Value = self.execute_json(req).await?;
        let obj = val
            .as_object()
            .ok_or_else(|| CastClientError::Network("Not a Mirror TV response".to_string()))?;
        let has_id = obj
            .get("deviceId")
            .and_then(Value::as_str)
            .is_some_and(|s| !s.trim().is_empty());
        let has_proto = obj.get("protocolVersion").and_then(Value::as_i64).is_some();
        let has_requires = obj
            .get("requiresPairing")
            .and_then(Value::as_bool)
            .is_some();
        if !(has_id || (has_proto && has_requires)) {
            return Err(CastClientError::Network(
                "Endpoint is not a Mirror TV receiver".to_string(),
            ));
        }
        serde_json::from_value::<CastDeviceInfo>(val)
            .map_err(|e| CastClientError::Network(format!("Unexpected TV info response: {e}")))
    }

    pub async fn pair(
        &self,
        host: &str,
        port: u16,
        pin: &str,
        client_name: &str,
    ) -> Result<CastPairResult, CastClientError> {
        let clean_name = client_name.trim();
        let name = if clean_name.is_empty() {
            "Mirror Desktop"
        } else {
            clean_name
        };
        let payload = json!({
            "pin": pin.trim(),
            "clientName": name,
        });
        let url = build_url(host, port, "/v1/pair");
        let req = self
            .http
            .post(&url)
            .header(CONNECTION, "close")
            .header(CONTENT_TYPE, "application/json; charset=utf-8")
            .body(payload.to_string());
        let result: CastPairResult = self.execute_json(req).await?;
        if result.token.trim().is_empty() {
            return Err(CastClientError::Network(
                "TV returned an empty pairing token".to_string(),
            ));
        }
        Ok(result)
    }

    pub async fn send_play(
        &self,
        host: &str,
        port: u16,
        pair_token: &str,
        command: &CastPlayCommand,
    ) -> Result<(), CastClientError> {
        let body = serde_json::to_string(command)
            .map_err(|e| CastClientError::InvalidInput(e.to_string()))?;
        let url = build_url(host, port, "/v1/play");
        let req = self
            .http
            .post(&url)
            .header(CONNECTION, "close")
            .header(AUTHORIZATION, format!("Bearer {pair_token}"))
            .header(CONTENT_TYPE, "application/json; charset=utf-8")
            .body(body);
        let _: Value = self.execute_json(req).await?;
        Ok(())
    }

    pub async fn send_control(
        &self,
        host: &str,
        port: u16,
        pair_token: &str,
        command: &CastControlRequest,
    ) -> Result<(), CastClientError> {
        let mut obj = serde_json::Map::new();
        obj.insert("action".into(), json!(command.action.as_code()));
        if command.action == CastControlAction::Seek || command.position_ms > 0 {
            obj.insert("positionMs".into(), json!(command.position_ms.max(0)));
        }
        if command.delta_ms != 0 {
            obj.insert("deltaMs".into(), json!(command.delta_ms));
        }
        if !command.value.trim().is_empty() {
            obj.insert("value".into(), json!(command.value.trim()));
        }
        let body = Value::Object(obj).to_string();
        let url = build_url(host, port, "/v1/control");
        let req = self
            .http
            .post(&url)
            .header(CONNECTION, "close")
            .header(AUTHORIZATION, format!("Bearer {pair_token}"))
            .header(CONTENT_TYPE, "application/json; charset=utf-8")
            .body(body);
        let _: Value = self.execute_json(req).await?;
        Ok(())
    }

    pub async fn fetch_status(
        &self,
        host: &str,
        port: u16,
        pair_token: &str,
    ) -> Result<CastPlaybackStatus, CastClientError> {
        let url = build_url(host, port, "/v1/status");
        let req = self
            .http
            .get(&url)
            .header(CONNECTION, "close")
            .header(AUTHORIZATION, format!("Bearer {pair_token}"));
        let mut st: CastPlaybackStatus = self.execute_json(req).await?;
        if st.position_ms < 0 {
            st.position_ms = 0;
        }
        if st.duration_ms < 0 {
            st.duration_ms = 0;
        }
        st.audio_tracks.retain(|t| !t.id.trim().is_empty());
        st.subtitle_tracks.retain(|t| !t.id.trim().is_empty());
        Ok(st)
    }

    pub async fn fetch_history(
        &self,
        host: &str,
        port: u16,
        pair_token: &str,
    ) -> Result<Vec<CastHistoryItem>, CastClientError> {
        let url = build_url(host, port, "/v1/history");
        let req = self
            .http
            .get(&url)
            .header(CONNECTION, "close")
            .header(AUTHORIZATION, format!("Bearer {pair_token}"));
        let val: Value = self.execute_json(req).await?;
        let Some(arr) = val.get("items").and_then(Value::as_array) else {
            return Ok(Vec::new());
        };
        let mut out = Vec::new();
        for item in arr {
            if let Ok(parsed) = serde_json::from_value::<CastHistoryItem>(item.clone()) {
                if !parsed.title_id.trim().is_empty()
                    && !parsed.last_content_id.trim().is_empty()
                    && parsed.updated_at > 0
                {
                    out.push(parsed);
                }
            }
        }
        Ok(out)
    }

    pub async fn sync_token(
        &self,
        host: &str,
        port: u16,
        pair_token: &str,
        user_token: &str,
        api_config: Option<&CastApiConfig>,
    ) -> Result<(), CastClientError> {
        let mut obj = serde_json::Map::new();
        obj.insert("userToken".into(), json!(user_token.trim()));
        if let Some(cfg) = api_config {
            obj.insert(
                "apiConfig".into(),
                serde_json::to_value(cfg).unwrap_or(Value::Null),
            );
        }
        let body = Value::Object(obj).to_string();
        let url = build_url(host, port, "/v1/token");
        let req = self
            .http
            .post(&url)
            .header(CONNECTION, "close")
            .header(AUTHORIZATION, format!("Bearer {pair_token}"))
            .header(CONTENT_TYPE, "application/json; charset=utf-8")
            .body(body);
        let _: Value = self.execute_json(req).await?;
        Ok(())
    }

    async fn execute_json<T: DeserializeOwned>(
        &self,
        req: reqwest::RequestBuilder,
    ) -> Result<T, CastClientError> {
        let resp = req
            .send()
            .await
            .map_err(|e| CastClientError::Network(friendly_network_error(&e)))?;
        let status = resp.status();
        let code = status.as_u16();
        let raw = resp.text().await.unwrap_or_default();
        let parsed_res = serde_json::from_str::<Value>(&raw);

        if code == 401 {
            let msg = parsed_res
                .as_ref()
                .ok()
                .and_then(|v| v.get("error"))
                .and_then(Value::as_str)
                .unwrap_or("TV requires pairing")
                .to_string();
            return Err(CastClientError::Unauthorized(msg));
        }
        if !status.is_success() {
            let parsed_val = parsed_res.unwrap_or_else(|_| json!({}));
            let base_msg = parsed_val
                .get("error")
                .and_then(Value::as_str)
                .map(str::to_string)
                .unwrap_or_else(|| format!("TV returned HTTP {code}"));
            let message = if code == 403 {
                if let Some(rem) = parsed_val.get("attemptsRemaining").and_then(Value::as_i64) {
                    if rem > 0 {
                        format!("{base_msg} ({rem} left)")
                    } else {
                        base_msg
                    }
                } else {
                    base_msg
                }
            } else {
                base_msg
            };
            return Err(CastClientError::Api { code, message });
        }

        let parsed_val = parsed_res.map_err(|_| {
            CastClientError::Network("Unexpected non-JSON response from endpoint".to_string())
        })?;
        if !parsed_val.is_object() {
            return Err(CastClientError::Network(
                "Unexpected non-object JSON response from endpoint".to_string(),
            ));
        }

        serde_json::from_value::<T>(parsed_val)
            .map_err(|e| CastClientError::Network(format!("Unexpected TV response: {e}")))
    }
}

fn friendly_network_error(err: &reqwest::Error) -> String {
    if err.is_timeout() {
        "Couldn't reach your TV in time. Make sure Mirror TV is open and both devices are on the same Wi-Fi.".to_string()
    } else if err.is_connect() {
        "Couldn't connect to your TV. Make sure Mirror TV is open on your TV screen and try again."
            .to_string()
    } else {
        err.to_string()
    }
}

/// Parses user-supplied host strings such as `192.168.1.42`, `192.168.1.42:8787`,
/// `http://192.168.1.42:8787/`, `[fe80::1]:8787`, or `fe80::1%wlan0`.
pub fn parse_host_and_port(raw_host: &str, default_port: u16) -> Option<(String, u16)> {
    if default_port == 0 {
        return None;
    }
    let mut h = raw_host.trim();
    if let Some(rest) = h.strip_prefix("http://") {
        h = rest;
    } else if let Some(rest) = h.strip_prefix("https://") {
        h = rest;
    }
    if let Some((before_slash, _)) = h.split_once('/') {
        h = before_slash;
    }
    h = h.trim();
    if h.is_empty() {
        return None;
    }

    // Bracketed IPv6 with optional :port -> [2001:db8::1]:8787
    if let Some(rest) = h.strip_prefix('[') {
        let end_bracket = rest.find(']')?;
        if end_bracket == 0 {
            return None;
        }
        let ipv6 = rest[..end_bracket].split('%').next()?.trim();
        if ipv6.is_empty() {
            return None;
        }
        let tail = &rest[end_bracket + 1..];
        let port = if let Some(p_str) = tail.strip_prefix(':') {
            let p = p_str.parse::<u16>().ok()?;
            if p == 0 {
                return None;
            }
            p
        } else if tail.is_empty() {
            default_port
        } else {
            return None;
        };
        return Some((ipv6.to_string(), port));
    }

    let colon_count = h.chars().filter(|&c| c == ':').count();
    if colon_count == 1 {
        let (host_part, port_part) = h.split_once(':')?;
        let host_part = host_part.trim();
        let port = port_part.trim().parse::<u16>().ok()?;
        if host_part.is_empty() || port == 0 {
            return None;
        }
        return Some((host_part.to_string(), port));
    }

    if colon_count > 1 {
        let ipv6 = h.split('%').next()?.trim();
        if ipv6.is_empty() {
            return None;
        }
        return Some((ipv6.to_string(), default_port));
    }

    Some((h.to_string(), default_port))
}

pub fn format_host_for_url(raw_host: &str) -> String {
    let h = parse_host_and_port(raw_host, DEFAULT_PORT)
        .map(|(host, _)| host)
        .unwrap_or_else(|| {
            let s = raw_host
                .trim()
                .trim_start_matches("http://")
                .trim_start_matches("https://")
                .split('/')
                .next()
                .unwrap_or("")
                .trim()
                .trim_start_matches('[')
                .trim_end_matches(']');
            s.split('%').next().unwrap_or("").to_string()
        });
    if h.contains(':') {
        format!("[{h}]")
    } else {
        h
    }
}

pub fn build_url(host: &str, port: u16, path: &str) -> String {
    format!("http://{}:{port}{path}", format_host_for_url(host))
}

/// Parses QR pairing URLs (`http://<tv-ip>:<port>/pair?pin=...&n=...&alt=...`),
/// deep links (`mirror://pair?h=...&p=...&pin=...&id=...&n=...&alt=...`),
/// and Android Intent URLs (`intent://pair?h=...#Intent;scheme=mirror;...;end`).
pub fn parse_pairing_uri(raw: &str) -> Option<CastPairingPayload> {
    let text = raw.trim();
    if text.is_empty() {
        return None;
    }
    let normalized = if text.to_ascii_lowercase().starts_with("intent://") {
        let without_fragment = text.split('#').next().unwrap_or(text);
        format!("mirror://{}", &without_fragment["intent://".len()..])
    } else {
        text.to_string()
    };
    let parsed = Url::parse(&normalized).ok()?;
    let scheme = parsed.scheme().to_ascii_lowercase();
    let mut query_map = std::collections::HashMap::<String, String>::new();
    for (k, v) in parsed.query_pairs() {
        let key = k.trim().to_string();
        if !key.is_empty() {
            query_map.insert(key, v.into_owned());
        }
    }

    let mut raw_hosts: Vec<String> = Vec::new();
    let port: u16;
    match scheme.as_str() {
        "mirror" => {
            if !parsed.host_str()?.eq_ignore_ascii_case("pair") {
                return None;
            }
            let h = query_map.get("h")?.trim().to_string();
            if h.is_empty() {
                return None;
            }
            raw_hosts.push(h);
            port = match query_map.get("p") {
                Some(p_str) => {
                    let p = p_str.trim().parse::<u16>().ok()?;
                    if p == 0 {
                        return None;
                    }
                    p
                }
                None => DEFAULT_PORT,
            };
        }
        "http" | "https" => {
            let path = parsed.path().trim_end_matches('/');
            if !path.eq_ignore_ascii_case("/pair") {
                return None;
            }
            let h = parsed
                .host_str()?
                .trim()
                .trim_start_matches('[')
                .trim_end_matches(']')
                .to_string();
            if h.is_empty() {
                return None;
            }
            raw_hosts.push(h);
            port = parsed.port().unwrap_or(DEFAULT_PORT);
            if port == 0 {
                return None;
            }
        }
        _ => return None,
    }

    if let Some(alts) = query_map.get("alt") {
        for alt in alts.split(',').map(str::trim).filter(|s| !s.is_empty()) {
            raw_hosts.push(alt.to_string());
        }
    }

    let mut hosts = Vec::new();
    for h in raw_hosts {
        if !hosts.contains(&h) {
            hosts.push(h);
        }
    }
    if hosts.is_empty() {
        return None;
    }

    let pin: String = query_map
        .get("pin")
        .map(|s| s.chars().filter(|c| c.is_ascii_digit()).take(4).collect())
        .unwrap_or_default();
    let device_id = query_map
        .get("id")
        .map(|s| s.trim().to_string())
        .unwrap_or_default();
    let device_name = query_map
        .get("n")
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Mirror TV".to_string());

    Some(CastPairingPayload {
        hosts,
        port,
        pin,
        device_id,
        device_name,
    })
}
