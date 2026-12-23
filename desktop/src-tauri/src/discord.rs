use std::collections::HashSet;
use std::io;
use std::net::{Ipv4Addr, Ipv6Addr};
#[cfg(unix)]
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde_json::{json, Map, Value};
use tauri::{AppHandle, Emitter};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, ReadHalf, WriteHalf};
use tokio::sync::watch;
use tokio::time::{sleep, timeout};
use url::Host;
use uuid::Uuid;

pub const DISCORD_STATUS_EVENT: &str = "discord-status";
// Public application identifier. Discord RPC never needs a bot token or client secret.
const MIRROR_CLIENT_ID: &str = "1585021274332201125";
const ENV_CLIENT_ID: &str = "MIRROR_DISCORD_CLIENT_ID";
const COMPILE_TIME_CLIENT_ID: Option<&str> = option_env!("MIRROR_DISCORD_CLIENT_ID");

const OP_HANDSHAKE: u32 = 0;
const OP_FRAME: u32 = 1;
const OP_CLOSE: u32 = 2;
const OP_PING: u32 = 3;
const OP_PONG: u32 = 4;

const MAX_INBOUND_FRAME_BYTES: usize = 1024 * 1024;
const MAX_OUTBOUND_FRAME_BYTES: usize = 64 * 1024;
const MAX_TEXT_LEN: usize = 128;
const MAX_BUTTON_LABEL_LEN: usize = 32;
const MAX_URL_LEN: usize = 512;
const MAX_ASSET_KEY_LEN: usize = 128;
const MAX_BUTTONS: usize = 2;
const MAX_CLIENT_ID_LEN: usize = 32;

const ALLOWED_ACTIVITY_KEYS: &[&str] = &[
    "name",
    "type",
    "details",
    "state",
    "details_url",
    "state_url",
    "status_display_type",
    "timestamps",
    "assets",
    "buttons",
    "instance",
];
const ALLOWED_TIMESTAMP_KEYS: &[&str] = &["start", "end"];
const ALLOWED_ASSET_KEYS: &[&str] = &[
    "large_image",
    "large_text",
    "large_url",
    "small_image",
    "small_text",
    "small_url",
];
const ALLOWED_BUTTON_KEYS: &[&str] = &["label", "url"];
const ALLOWED_ACTIVITY_TYPES: &[u64] = &[0, 2, 3, 5];
const ALLOWED_STATUS_DISPLAY_TYPES: &[u64] = &[0, 1, 2];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DiscordStatus {
    Disabled,
    Unconfigured,
    Connecting,
    Connected,
    Disconnected,
    Error,
}

impl DiscordStatus {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Disabled => "disabled",
            Self::Unconfigured => "unconfigured",
            Self::Connecting => "connecting",
            Self::Connected => "connected",
            Self::Disconnected => "disconnected",
            Self::Error => "error",
        }
    }
}

type StatusCallback = Arc<dyn Fn(DiscordStatus) + Send + Sync>;

#[derive(Debug, Clone)]
struct DiscordConfig {
    initial_backoff: Duration,
    max_backoff: Duration,
    io_timeout: Duration,
    shutdown_timeout: Duration,
    #[cfg(unix)]
    ipc_paths_override: Option<Vec<PathBuf>>,
    #[cfg(windows)]
    pipe_names_override: Option<Vec<String>>,
}

impl Default for DiscordConfig {
    fn default() -> Self {
        Self {
            initial_backoff: Duration::from_secs(1),
            max_backoff: Duration::from_secs(30),
            io_timeout: Duration::from_secs(5),
            shutdown_timeout: Duration::from_millis(800),
            #[cfg(unix)]
            ipc_paths_override: None,
            #[cfg(windows)]
            pipe_names_override: None,
        }
    }
}

#[derive(Debug, Clone)]
struct DesiredState {
    enabled: bool,
    client_id: Option<String>,
    invalid_client_id: bool,
    activity: Option<Value>,
    reconnect_epoch: u64,
    shutdown: bool,
}

impl Default for DesiredState {
    fn default() -> Self {
        Self {
            enabled: false,
            client_id: None,
            invalid_client_id: false,
            activity: None,
            reconnect_epoch: 0,
            shutdown: false,
        }
    }
}

struct SharedStatus {
    status: DiscordStatus,
    active_client_id: Option<String>,
    connected: bool,
}

impl Default for SharedStatus {
    fn default() -> Self {
        Self {
            status: DiscordStatus::Disabled,
            active_client_id: None,
            connected: false,
        }
    }
}

pub struct DiscordManager {
    desired_tx: watch::Sender<DesiredState>,
    shutdown_done_rx: watch::Receiver<bool>,
    shared: Arc<Mutex<SharedStatus>>,
    on_status: StatusCallback,
    shutdown_timeout: Duration,
}

impl DiscordManager {
    pub fn init(app: AppHandle) -> Self {
        let on_status: StatusCallback = Arc::new(move |status| {
            let _ = app.emit(DISCORD_STATUS_EVENT, status.as_str());
        });
        Self::spawn_with_config(DiscordConfig::default(), on_status)
    }

    fn spawn_with_config(config: DiscordConfig, on_status: StatusCallback) -> Self {
        let (desired_tx, desired_rx) = watch::channel(DesiredState::default());
        let (shutdown_done_tx, shutdown_done_rx) = watch::channel(false);
        let shared = Arc::new(Mutex::new(SharedStatus::default()));
        let shutdown_timeout = config.shutdown_timeout;

        let shared_worker = Arc::clone(&shared);
        let on_status_worker = Arc::clone(&on_status);
        tauri::async_runtime::spawn(async move {
            run_worker(config, desired_rx, shared_worker, on_status_worker).await;
            let _ = shutdown_done_tx.send(true);
        });

        Self {
            desired_tx,
            shutdown_done_rx,
            shared,
            on_status,
            shutdown_timeout,
        }
    }

    pub fn status(&self) -> DiscordStatus {
        self.shared
            .lock()
            .map(|s| s.status)
            .unwrap_or(DiscordStatus::Error)
    }

    pub fn sync(
        &self,
        activity: Option<Value>,
        enabled: bool,
        client_id: Option<String>,
    ) -> Result<String, String> {
        if !enabled {
            self.desired_tx.send_modify(|d| {
                d.enabled = false;
                d.client_id = None;
                d.invalid_client_id = false;
                d.activity = None;
            });
            let status = self.update_shared_status(DiscordStatus::Disabled, None, Some(false));
            return Ok(status.as_str().to_string());
        }

        let cid = match resolve_client_id(
            client_id.as_deref(),
            std::env::var(ENV_CLIENT_ID).ok().as_deref(),
            COMPILE_TIME_CLIENT_ID
                .filter(|v| !v.trim().is_empty())
                .or(Some(MIRROR_CLIENT_ID)),
        ) {
            Ok(Some(cid)) => cid,
            Ok(None) => {
                self.desired_tx.send_modify(|d| {
                    d.enabled = true;
                    d.client_id = None;
                    d.invalid_client_id = false;
                    d.activity = None;
                });
                let status =
                    self.update_shared_status(DiscordStatus::Unconfigured, None, Some(false));
                return Ok(status.as_str().to_string());
            }
            Err(err) => {
                self.desired_tx.send_modify(|d| {
                    d.enabled = true;
                    d.client_id = None;
                    d.invalid_client_id = true;
                    d.activity = None;
                });
                self.update_shared_status(DiscordStatus::Error, None, Some(false));
                return Err(err);
            }
        };

        let mut validated_activity = match activity {
            None | Some(Value::Null) => None,
            Some(val) => match validate_activity(val) {
                Ok(v) => v,
                Err(err) => {
                    // Never leave the previous title visible after rejecting an update.
                    self.desired_tx.send_modify(|d| d.activity = None);
                    self.set_status_only(DiscordStatus::Error);
                    return Err(err);
                }
            },
        };

        if let Some(activity) = &mut validated_activity {
            resolve_mirror_artwork(activity, &cid);
        }
        let mut next_emit = None;
        let current_status = {
            let mut guard = self
                .shared
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            let same_client = guard.active_client_id.as_deref() == Some(cid.as_str());
            let target = if guard.connected && same_client {
                DiscordStatus::Connected
            } else if guard.status == DiscordStatus::Disconnected && same_client {
                DiscordStatus::Disconnected
            } else {
                DiscordStatus::Connecting
            };
            guard.active_client_id = Some(cid.clone());
            if guard.status != target {
                guard.status = target;
                next_emit = Some(target);
            }
            guard.status
        };
        if let Some(st) = next_emit {
            (self.on_status)(st);
        }

        self.desired_tx.send_modify(|d| {
            let wake_reconnect =
                !d.enabled || d.invalid_client_id || d.client_id.as_deref() != Some(cid.as_str());
            d.enabled = true;
            d.client_id = Some(cid);
            d.invalid_client_id = false;
            d.activity = validated_activity;
            if wake_reconnect {
                d.reconnect_epoch = d.reconnect_epoch.wrapping_add(1);
            }
        });

        Ok(current_status.as_str().to_string())
    }

    pub async fn shutdown(&self) {
        self.desired_tx.send_modify(|d| {
            d.shutdown = true;
            d.enabled = false;
            d.activity = None;
            d.reconnect_epoch = d.reconnect_epoch.wrapping_add(1);
        });
        let mut rx = self.shutdown_done_rx.clone();
        if *rx.borrow() {
            return;
        }
        let _ = timeout(self.shutdown_timeout, async move {
            while !*rx.borrow() {
                if rx.changed().await.is_err() {
                    break;
                }
            }
        })
        .await;
    }

    fn update_shared_status(
        &self,
        new_status: DiscordStatus,
        active_client_id: Option<Option<String>>,
        connected: Option<bool>,
    ) -> DiscordStatus {
        let mut emit = None;
        let out = {
            let mut guard = self
                .shared
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            if let Some(cid) = active_client_id {
                guard.active_client_id = cid;
            }
            if let Some(conn) = connected {
                guard.connected = conn;
            }
            if guard.status != new_status {
                guard.status = new_status;
                emit = Some(new_status);
            }
            guard.status
        };
        if let Some(st) = emit {
            (self.on_status)(st);
        }
        out
    }

    fn set_status_only(&self, new_status: DiscordStatus) {
        self.update_shared_status(new_status, None, None);
    }
}

fn set_worker_status(
    shared: &Mutex<SharedStatus>,
    on_status: &StatusCallback,
    status: DiscordStatus,
    connected: Option<bool>,
    active_client_id: Option<Option<String>>,
) {
    let mut emit = None;
    {
        let mut guard = shared
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if let Some(conn) = connected {
            guard.connected = conn;
        }
        if let Some(cid) = active_client_id {
            guard.active_client_id = cid;
        }
        if guard.status != status {
            guard.status = status;
            emit = Some(status);
        }
    }
    if let Some(st) = emit {
        on_status(st);
    }
}

// Asset keys are scoped to one Discord application. Custom builds can still use
// the public Mirror artwork without registering a matching key in their portal.
fn resolve_mirror_artwork(activity: &mut Value, client_id: &str) {
    if client_id == MIRROR_CLIENT_ID {
        return;
    }
    const PUBLIC_ICON: &str =
        "https://cdn.discordapp.com/app-assets/1585021274332201125/1585025805233164409.png";
    for path in ["/assets/large_image", "/assets/small_image"] {
        if let Some(image) = activity.pointer_mut(path) {
            if image.as_str() == Some("mirror") {
                *image = Value::String(PUBLIC_ICON.into());
            }
        }
    }
}

pub fn resolve_client_id(
    override_id: Option<&str>,
    runtime_env: Option<&str>,
    build_env: Option<&str>,
) -> Result<Option<String>, String> {
    let candidate = [override_id, runtime_env, build_env]
        .into_iter()
        .flatten()
        .map(str::trim)
        .find(|s| !s.is_empty());

    match candidate {
        None => Ok(None),
        Some(raw) => validate_client_id(raw).map(Some),
    }
}

pub fn validate_client_id(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed.len() > MAX_CLIENT_ID_LEN
        || !trimmed.bytes().all(|b| b.is_ascii_digit())
    {
        return Err("Invalid Discord client ID: must contain only ASCII digits (1-32)".to_string());
    }
    Ok(trimmed.to_string())
}

pub fn validate_activity(value: Value) -> Result<Option<Value>, String> {
    if value.is_null() {
        return Ok(None);
    }
    let Value::Object(input) = value else {
        return Err("Discord activity payload must be a JSON object".to_string());
    };

    ensure_allowed_keys(&input, ALLOWED_ACTIVITY_KEYS, "activity")?;

    let mut out = Map::new();

    if let Some(v) = input.get("name") {
        out.insert(
            "name".into(),
            Value::String(validate_text(v, "name", MAX_TEXT_LEN)?),
        );
    }
    if let Some(v) = input.get("type") {
        let ty = v
            .as_u64()
            .filter(|n| ALLOWED_ACTIVITY_TYPES.contains(n))
            .ok_or_else(|| "Discord activity 'type' must be one of 0, 2, 3, 5".to_string())?;
        out.insert("type".into(), Value::from(ty));
    }
    if let Some(v) = input.get("details") {
        out.insert(
            "details".into(),
            Value::String(validate_text(v, "details", MAX_TEXT_LEN)?),
        );
    }
    if let Some(v) = input.get("state") {
        out.insert(
            "state".into(),
            Value::String(validate_text(v, "state", MAX_TEXT_LEN)?),
        );
    }
    if let Some(v) = input.get("details_url") {
        out.insert(
            "details_url".into(),
            Value::String(validate_https_field(v, "details_url", MAX_URL_LEN)?),
        );
    }
    if let Some(v) = input.get("state_url") {
        out.insert(
            "state_url".into(),
            Value::String(validate_https_field(v, "state_url", MAX_URL_LEN)?),
        );
    }
    if let Some(v) = input.get("status_display_type") {
        let sdt = v
            .as_u64()
            .filter(|n| ALLOWED_STATUS_DISPLAY_TYPES.contains(n))
            .ok_or_else(|| {
                "Discord activity 'status_display_type' must be one of 0, 1, 2".to_string()
            })?;
        out.insert("status_display_type".into(), Value::from(sdt));
    }
    if let Some(v) = input.get("instance") {
        let flag = v
            .as_bool()
            .ok_or_else(|| "Discord activity 'instance' must be a boolean".to_string())?;
        out.insert("instance".into(), Value::Bool(flag));
    }
    if let Some(v) = input.get("timestamps") {
        let ts_obj = v
            .as_object()
            .ok_or_else(|| "Discord activity 'timestamps' must be an object".to_string())?;
        ensure_allowed_keys(ts_obj, ALLOWED_TIMESTAMP_KEYS, "timestamps")?;
        let mut ts_out = Map::new();
        for key in ALLOWED_TIMESTAMP_KEYS {
            if let Some(tv) = ts_obj.get(*key) {
                let n = tv.as_u64().ok_or_else(|| {
                    format!("Discord timestamps.{key} must be a non-negative integer")
                })?;
                ts_out.insert((*key).into(), Value::from(n));
            }
        }
        if !ts_out.is_empty() {
            out.insert("timestamps".into(), Value::Object(ts_out));
        }
    }
    if let Some(v) = input.get("assets") {
        let assets_obj = v
            .as_object()
            .ok_or_else(|| "Discord activity 'assets' must be an object".to_string())?;
        ensure_allowed_keys(assets_obj, ALLOWED_ASSET_KEYS, "assets")?;
        let mut assets_out = Map::new();
        for key in ["large_image", "small_image"] {
            if let Some(iv) = assets_obj.get(key) {
                let sanitized = validate_image_ref(iv, &format!("assets.{key}"))?;
                assets_out.insert(key.into(), Value::String(sanitized));
            }
        }
        for key in ["large_text", "small_text"] {
            if let Some(tv) = assets_obj.get(key) {
                let sanitized = validate_text(tv, &format!("assets.{key}"), MAX_TEXT_LEN)?;
                assets_out.insert(key.into(), Value::String(sanitized));
            }
        }
        for key in ["large_url", "small_url"] {
            if let Some(uv) = assets_obj.get(key) {
                let sanitized = validate_https_field(uv, &format!("assets.{key}"), MAX_URL_LEN)?;
                assets_out.insert(key.into(), Value::String(sanitized));
            }
        }
        if !assets_out.is_empty() {
            out.insert("assets".into(), Value::Object(assets_out));
        }
    }
    if let Some(v) = input.get("buttons") {
        let arr = v
            .as_array()
            .ok_or_else(|| "Discord activity 'buttons' must be an array".to_string())?;
        if arr.len() > MAX_BUTTONS {
            return Err(format!(
                "Discord activity 'buttons' supports at most {MAX_BUTTONS} items"
            ));
        }
        let mut btns_out = Vec::with_capacity(arr.len());
        for (idx, item) in arr.iter().enumerate() {
            let obj = item
                .as_object()
                .ok_or_else(|| format!("Discord buttons[{idx}] must be an object"))?;
            ensure_allowed_keys(obj, ALLOWED_BUTTON_KEYS, &format!("buttons[{idx}]"))?;
            let label = obj
                .get("label")
                .ok_or_else(|| format!("Discord buttons[{idx}].label is required"))?;
            let url = obj
                .get("url")
                .ok_or_else(|| format!("Discord buttons[{idx}].url is required"))?;
            let label_clean = validate_text(
                label,
                &format!("buttons[{idx}].label"),
                MAX_BUTTON_LABEL_LEN,
            )?;
            let url_clean = validate_https_field(url, &format!("buttons[{idx}].url"), MAX_URL_LEN)?;
            let mut btn = Map::new();
            btn.insert("label".into(), Value::String(label_clean));
            btn.insert("url".into(), Value::String(url_clean));
            btns_out.push(Value::Object(btn));
        }
        if !btns_out.is_empty() {
            out.insert("buttons".into(), Value::Array(btns_out));
        }
    }

    Ok(Some(Value::Object(out)))
}

fn ensure_allowed_keys(
    map: &Map<String, Value>,
    allowed: &[&str],
    scope: &str,
) -> Result<(), String> {
    for key in map.keys() {
        if !allowed.contains(&key.as_str()) {
            return Err(format!("Unsupported Discord {scope} field: '{key}'"));
        }
    }
    Ok(())
}

fn validate_text(value: &Value, field: &str, max_chars: usize) -> Result<String, String> {
    let raw = value
        .as_str()
        .ok_or_else(|| format!("Discord {field} must be a string"))?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(format!("Discord {field} must not be empty"));
    }
    if trimmed.chars().count() > max_chars {
        return Err(format!(
            "Discord {field} exceeds maximum length of {max_chars} characters"
        ));
    }
    if trimmed.chars().any(char::is_control) {
        return Err(format!(
            "Discord {field} must not contain control characters"
        ));
    }
    Ok(trimmed.to_string())
}

fn validate_https_field(value: &Value, field: &str, max_len: usize) -> Result<String, String> {
    let raw = value
        .as_str()
        .ok_or_else(|| format!("Discord {field} must be a string URL"))?;
    validate_public_https_url(raw, field, max_len)
}

fn validate_image_ref(value: &Value, field: &str) -> Result<String, String> {
    let raw = value
        .as_str()
        .ok_or_else(|| format!("Discord {field} must be a string"))?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(format!("Discord {field} must not be empty"));
    }
    if trimmed.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err(format!("Discord {field} contains invalid characters"));
    }
    // Treat anything resembling a URL, scheme, or path as a URL requiring public https://
    let looks_like_url_or_path = trimmed.contains(':')
        || trimmed.contains('/')
        || trimmed.contains('\\')
        || trimmed.contains('?')
        || trimmed.contains('#')
        || trimmed.starts_with('.');
    if looks_like_url_or_path {
        return validate_public_https_url(trimmed, field, MAX_URL_LEN);
    }
    if trimmed.len() > MAX_ASSET_KEY_LEN
        || !trimmed
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.'))
    {
        return Err(format!(
            "Discord {field} must be a valid asset key or public https:// URL"
        ));
    }
    Ok(trimmed.to_string())
}

pub fn validate_public_https_url(raw: &str, field: &str, max_len: usize) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(format!("Discord {field} URL must not be empty"));
    }
    if trimmed.len() > max_len {
        return Err(format!(
            "Discord {field} URL exceeds maximum length of {max_len} bytes"
        ));
    }
    if trimmed.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err(format!(
            "Discord {field} URL must not contain whitespace or control characters"
        ));
    }
    let parsed = crate::validate_external_https_url(trimmed)
        .map_err(|e| format!("Invalid Discord {field} URL: {e}"))?;
    let Some(host) = parsed.host() else {
        return Err(format!("Invalid Discord {field} URL: missing host"));
    };
    if !is_public_host(host) {
        return Err(format!(
            "Discord {field} URL must point to a public https:// host"
        ));
    }
    Ok(parsed.to_string())
}

fn is_public_host(host: Host<&str>) -> bool {
    match host {
        Host::Domain(domain) => {
            let d = domain.trim_end_matches('.').to_ascii_lowercase();
            !d.is_empty()
                && d != "localhost"
                && !d.ends_with(".localhost")
                && !d.ends_with(".local")
                && !d.ends_with(".internal")
        }
        Host::Ipv4(ip) => is_public_ipv4(ip),
        Host::Ipv6(ip) => is_public_ipv6(ip),
    }
}

fn is_public_ipv4(ip: Ipv4Addr) -> bool {
    let octets = ip.octets();
    let is_cgnat = octets[0] == 100 && (octets[1] & 0b1100_0000) == 64;
    !(ip.is_private()
        || ip.is_loopback()
        || ip.is_link_local()
        || ip.is_broadcast()
        || ip.is_documentation()
        || ip.is_unspecified()
        || ip.is_multicast()
        || is_cgnat)
}

fn is_public_ipv6(ip: Ipv6Addr) -> bool {
    if let Some(v4) = ip.to_ipv4_mapped() {
        return is_public_ipv4(v4);
    }
    let segs = ip.segments();
    let is_unique_local = (segs[0] & 0xfe00) == 0xfc00;
    let is_link_local = (segs[0] & 0xffc0) == 0xfe80;
    !(ip.is_loopback()
        || ip.is_unspecified()
        || ip.is_multicast()
        || is_unique_local
        || is_link_local)
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Frame {
    opcode: u32,
    payload: Vec<u8>,
}

struct FrameReader {
    header: [u8; 8],
    header_pos: usize,
    opcode: u32,
    payload: Vec<u8>,
    payload_pos: usize,
}

impl FrameReader {
    fn new() -> Self {
        Self {
            header: [0u8; 8],
            header_pos: 0,
            opcode: 0,
            payload: Vec::new(),
            payload_pos: 0,
        }
    }

    // Cancel-safe: partial read progress stays on `self`.
    async fn next_frame<R: AsyncRead + Unpin>(&mut self, reader: &mut R) -> io::Result<Frame> {
        loop {
            if self.header_pos < 8 {
                let n = reader.read(&mut self.header[self.header_pos..]).await?;
                if n == 0 {
                    return Err(io::Error::new(
                        io::ErrorKind::UnexpectedEof,
                        "Discord IPC closed",
                    ));
                }
                self.header_pos += n;
                if self.header_pos == 8 {
                    self.opcode = u32::from_le_bytes([
                        self.header[0],
                        self.header[1],
                        self.header[2],
                        self.header[3],
                    ]);
                    let len = u32::from_le_bytes([
                        self.header[4],
                        self.header[5],
                        self.header[6],
                        self.header[7],
                    ]) as usize;
                    if len > MAX_INBOUND_FRAME_BYTES {
                        return Err(io::Error::new(
                            io::ErrorKind::InvalidData,
                            format!("Discord IPC frame too large: {len} bytes"),
                        ));
                    }
                    if len == 0 {
                        self.header_pos = 0;
                        return Ok(Frame {
                            opcode: self.opcode,
                            payload: Vec::new(),
                        });
                    }
                    self.payload = vec![0u8; len];
                    self.payload_pos = 0;
                }
            } else {
                let n = reader.read(&mut self.payload[self.payload_pos..]).await?;
                if n == 0 {
                    return Err(io::Error::new(
                        io::ErrorKind::UnexpectedEof,
                        "Discord IPC closed mid-frame",
                    ));
                }
                self.payload_pos += n;
                if self.payload_pos == self.payload.len() {
                    let payload = std::mem::take(&mut self.payload);
                    self.header_pos = 0;
                    self.payload_pos = 0;
                    return Ok(Frame {
                        opcode: self.opcode,
                        payload,
                    });
                }
            }
        }
    }
}

async fn write_frame<W: AsyncWrite + Unpin>(
    writer: &mut W,
    opcode: u32,
    payload: &[u8],
    write_timeout: Duration,
) -> io::Result<()> {
    if payload.len() > MAX_OUTBOUND_FRAME_BYTES {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            format!("Discord IPC payload too large: {} bytes", payload.len()),
        ));
    }
    let len = u32::try_from(payload.len())
        .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "payload length overflow"))?;
    let mut header = [0u8; 8];
    header[..4].copy_from_slice(&opcode.to_le_bytes());
    header[4..].copy_from_slice(&len.to_le_bytes());

    timeout(write_timeout, async {
        writer.write_all(&header).await?;
        if !payload.is_empty() {
            writer.write_all(payload).await?;
        }
        writer.flush().await
    })
    .await
    .map_err(|_| io::Error::new(io::ErrorKind::TimedOut, "Discord IPC write timed out"))?
}

trait IpcStream: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> IpcStream for T {}

#[cfg(unix)]
fn candidate_ipc_paths() -> Vec<PathBuf> {
    let mut bases = Vec::new();
    for var in ["XDG_RUNTIME_DIR", "TMPDIR", "TMP", "TEMP"] {
        if let Some(val) = std::env::var_os(var) {
            let p = PathBuf::from(val);
            if !p.as_os_str().is_empty() && !bases.contains(&p) {
                bases.push(p);
            }
        }
    }
    let tmp = PathBuf::from("/tmp");
    if !bases.contains(&tmp) {
        bases.push(tmp);
    }

    let subdirs = [
        "",
        "app/com.discordapp.Discord",
        "app/com.discordapp.DiscordCanary",
        "app/com.discordapp.DiscordPTB",
        "app/dev.vencord.Vesktop",
        "snap.discord",
        "snap.discord-canary",
        "snap.discord-ptb",
        ".flatpak/dev.vencord.Vesktop/xdg-run",
    ];

    let mut out = Vec::new();
    for base in bases {
        for sub in subdirs {
            let dir = if sub.is_empty() {
                base.clone()
            } else {
                base.join(sub)
            };
            for i in 0..10 {
                out.push(dir.join(format!("discord-ipc-{i}")));
            }
        }
    }
    out
}

#[cfg(unix)]
async fn connect_ipc(config: &DiscordConfig) -> io::Result<Box<dyn IpcStream>> {
    let paths = config
        .ipc_paths_override
        .clone()
        .unwrap_or_else(candidate_ipc_paths);
    let mut last_err = None;
    for path in paths {
        if !path.exists() {
            continue;
        }
        match timeout(config.io_timeout, tokio::net::UnixStream::connect(&path)).await {
            Ok(Ok(stream)) => return Ok(Box::new(stream)),
            Ok(Err(e)) => last_err = Some(e),
            Err(_) => {
                last_err = Some(io::Error::new(
                    io::ErrorKind::TimedOut,
                    "Discord IPC connect timed out",
                ))
            }
        }
    }
    Err(last_err
        .unwrap_or_else(|| io::Error::new(io::ErrorKind::NotFound, "Discord IPC socket not found")))
}

#[cfg(windows)]
async fn connect_ipc(config: &DiscordConfig) -> io::Result<Box<dyn IpcStream>> {
    let names = config.pipe_names_override.clone().unwrap_or_else(|| {
        (0..10)
            .map(|i| format!(r"\\.\pipe\discord-ipc-{i}"))
            .collect()
    });
    let mut last_err = None;
    for name in names {
        match tokio::net::windows::named_pipe::ClientOptions::new().open(&name) {
            Ok(client) => return Ok(Box::new(client)),
            Err(e) if e.raw_os_error() == Some(231) => {
                // ERROR_PIPE_BUSY: wait briefly and retry this pipe once
                sleep(Duration::from_millis(50)).await;
                match tokio::net::windows::named_pipe::ClientOptions::new().open(&name) {
                    Ok(client) => return Ok(Box::new(client)),
                    Err(e2) => last_err = Some(e2),
                }
            }
            Err(e) => last_err = Some(e),
        }
    }
    Err(last_err
        .unwrap_or_else(|| io::Error::new(io::ErrorKind::NotFound, "Discord IPC pipe not found")))
}

enum SessionExit {
    Shutdown,
    Disabled,
    Unconfigured,
    InvalidClientId,
    ReconnectImmediate,
    Disconnected { fatal_error: bool },
}

enum HandshakeError {
    Transient(String),
    Fatal(String),
    Interrupted,
}

async fn run_worker(
    config: DiscordConfig,
    mut desired_rx: watch::Receiver<DesiredState>,
    shared: Arc<Mutex<SharedStatus>>,
    on_status: StatusCallback,
) {
    let mut backoff = config.initial_backoff;

    loop {
        let desired = desired_rx.borrow().clone();
        if desired.shutdown {
            return;
        }
        if !desired.enabled {
            set_worker_status(
                &shared,
                &on_status,
                DiscordStatus::Disabled,
                Some(false),
                Some(None),
            );
            backoff = config.initial_backoff;
            if desired_rx.changed().await.is_err() {
                return;
            }
            continue;
        }
        let Some(client_id) = desired.client_id.clone() else {
            let idle_status = if desired.invalid_client_id {
                DiscordStatus::Error
            } else {
                DiscordStatus::Unconfigured
            };
            set_worker_status(&shared, &on_status, idle_status, Some(false), Some(None));
            backoff = config.initial_backoff;
            if desired_rx.changed().await.is_err() {
                return;
            }
            continue;
        };

        set_worker_status(
            &shared,
            &on_status,
            DiscordStatus::Connecting,
            Some(false),
            Some(Some(client_id.clone())),
        );

        let stream = match connect_ipc(&config).await {
            Ok(s) => s,
            Err(e) => {
                tracing::debug!("Discord IPC connect failed: {e}");
                let latest = desired_rx.borrow().clone();
                if latest.shutdown {
                    return;
                }
                if !latest.enabled {
                    set_worker_status(
                        &shared,
                        &on_status,
                        DiscordStatus::Disabled,
                        Some(false),
                        Some(None),
                    );
                    continue;
                }
                if latest.client_id.is_none() {
                    let idle_status = if latest.invalid_client_id {
                        DiscordStatus::Error
                    } else {
                        DiscordStatus::Unconfigured
                    };
                    set_worker_status(&shared, &on_status, idle_status, Some(false), Some(None));
                    continue;
                }
                if latest.reconnect_epoch != desired.reconnect_epoch {
                    backoff = config.initial_backoff;
                    continue;
                }
                set_worker_status(
                    &shared,
                    &on_status,
                    DiscordStatus::Disconnected,
                    Some(false),
                    Some(Some(client_id)),
                );
                if wait_backoff(&mut desired_rx, desired.reconnect_epoch, backoff).await {
                    backoff = config.initial_backoff;
                } else {
                    backoff = (backoff * 2).min(config.max_backoff);
                }
                continue;
            }
        };

        let (mut read_half, mut write_half) = tokio::io::split(stream);
        let mut reader = FrameReader::new();

        match perform_handshake(
            &mut reader,
            &mut read_half,
            &mut write_half,
            &mut desired_rx,
            &client_id,
            config.io_timeout,
        )
        .await
        {
            Ok(()) => {
                backoff = config.initial_backoff;
            }
            Err(HandshakeError::Interrupted) => {
                backoff = config.initial_backoff;
                continue;
            }
            Err(HandshakeError::Fatal(msg)) => {
                tracing::warn!("Discord IPC fatal handshake error: {msg}");
                set_worker_status(
                    &shared,
                    &on_status,
                    DiscordStatus::Error,
                    Some(false),
                    Some(Some(client_id)),
                );
                if wait_backoff(&mut desired_rx, desired.reconnect_epoch, backoff).await {
                    backoff = config.initial_backoff;
                } else {
                    backoff = (backoff * 2).min(config.max_backoff);
                }
                continue;
            }
            Err(HandshakeError::Transient(msg)) => {
                tracing::debug!("Discord IPC handshake failed: {msg}");
                set_worker_status(
                    &shared,
                    &on_status,
                    DiscordStatus::Disconnected,
                    Some(false),
                    Some(Some(client_id)),
                );
                if wait_backoff(&mut desired_rx, desired.reconnect_epoch, backoff).await {
                    backoff = config.initial_backoff;
                } else {
                    backoff = (backoff * 2).min(config.max_backoff);
                }
                continue;
            }
        }

        set_worker_status(
            &shared,
            &on_status,
            DiscordStatus::Connected,
            Some(true),
            Some(Some(client_id.clone())),
        );

        let exit = run_connected_session(
            &mut reader,
            &mut read_half,
            &mut write_half,
            &mut desired_rx,
            &client_id,
            config.io_timeout,
            &shared,
            &on_status,
        )
        .await;

        match exit {
            SessionExit::Shutdown => {
                return;
            }
            SessionExit::Disabled => {
                set_worker_status(
                    &shared,
                    &on_status,
                    DiscordStatus::Disabled,
                    Some(false),
                    Some(None),
                );
                backoff = config.initial_backoff;
            }
            SessionExit::Unconfigured => {
                set_worker_status(
                    &shared,
                    &on_status,
                    DiscordStatus::Unconfigured,
                    Some(false),
                    Some(None),
                );
                backoff = config.initial_backoff;
            }
            SessionExit::InvalidClientId => {
                set_worker_status(
                    &shared,
                    &on_status,
                    DiscordStatus::Error,
                    Some(false),
                    Some(None),
                );
                backoff = config.initial_backoff;
            }
            SessionExit::ReconnectImmediate => {
                backoff = config.initial_backoff;
            }
            SessionExit::Disconnected { fatal_error } => {
                let latest = desired_rx.borrow().clone();
                if latest.shutdown {
                    return;
                }
                if !latest.enabled {
                    set_worker_status(
                        &shared,
                        &on_status,
                        DiscordStatus::Disabled,
                        Some(false),
                        Some(None),
                    );
                    continue;
                }
                if latest.client_id.is_none() {
                    let idle_status = if latest.invalid_client_id {
                        DiscordStatus::Error
                    } else {
                        DiscordStatus::Unconfigured
                    };
                    set_worker_status(&shared, &on_status, idle_status, Some(false), Some(None));
                    continue;
                }
                let st = if fatal_error {
                    DiscordStatus::Error
                } else {
                    DiscordStatus::Disconnected
                };
                set_worker_status(&shared, &on_status, st, Some(false), Some(Some(client_id)));
                if wait_backoff(&mut desired_rx, latest.reconnect_epoch, backoff).await {
                    backoff = config.initial_backoff;
                } else {
                    backoff = (backoff * 2).min(config.max_backoff);
                }
            }
        }
    }
}

/// Returns `true` if woken early due to shutdown, disable, unconfigure, or reconnect_epoch change.
async fn wait_backoff(
    desired_rx: &mut watch::Receiver<DesiredState>,
    epoch: u64,
    delay: Duration,
) -> bool {
    let sleep_fut = sleep(delay);
    tokio::pin!(sleep_fut);
    loop {
        tokio::select! {
            _ = &mut sleep_fut => return false,
            res = desired_rx.changed() => {
                if res.is_err() {
                    return true;
                }
                let d = desired_rx.borrow();
                if d.shutdown || !d.enabled || d.client_id.is_none() || d.reconnect_epoch != epoch {
                    return true;
                }
            }
        }
    }
}

async fn perform_handshake(
    reader: &mut FrameReader,
    read_half: &mut ReadHalf<Box<dyn IpcStream>>,
    write_half: &mut WriteHalf<Box<dyn IpcStream>>,
    desired_rx: &mut watch::Receiver<DesiredState>,
    client_id: &str,
    io_timeout: Duration,
) -> Result<(), HandshakeError> {
    let payload = serde_json::to_vec(&json!({
        "v": 1,
        "client_id": client_id,
    }))
    .map_err(|e| HandshakeError::Fatal(e.to_string()))?;

    write_frame(write_half, OP_HANDSHAKE, &payload, io_timeout)
        .await
        .map_err(|e| HandshakeError::Transient(e.to_string()))?;

    let deadline = sleep(io_timeout);
    tokio::pin!(deadline);

    loop {
        tokio::select! {
            _ = &mut deadline => {
                return Err(HandshakeError::Transient("READY timeout".to_string()));
            }
            changed = desired_rx.changed() => {
                if changed.is_err() {
                    return Err(HandshakeError::Interrupted);
                }
                let d = desired_rx.borrow();
                if d.shutdown || !d.enabled || d.client_id.as_deref() != Some(client_id) {
                    return Err(HandshakeError::Interrupted);
                }
            }
            frame_res = reader.next_frame(read_half) => {
                let frame = frame_res.map_err(|e| HandshakeError::Transient(e.to_string()))?;
                match frame.opcode {
                    OP_PING => {
                        write_frame(write_half, OP_PONG, &frame.payload, io_timeout)
                            .await
                            .map_err(|e| HandshakeError::Transient(e.to_string()))?;
                    }
                    OP_CLOSE => {
                        let msg = String::from_utf8_lossy(&frame.payload).to_string();
                        return Err(HandshakeError::Fatal(format!("Discord closed handshake: {msg}")));
                    }
                    OP_FRAME => {
                        let val: Value = serde_json::from_slice(&frame.payload)
                            .map_err(|e| HandshakeError::Transient(e.to_string()))?;
                        match val.get("evt").and_then(Value::as_str) {
                            Some("READY") => return Ok(()),
                            Some("ERROR") => {
                                let msg = val
                                    .pointer("/data/message")
                                    .and_then(Value::as_str)
                                    .unwrap_or("handshake error");
                                return Err(HandshakeError::Fatal(msg.to_string()));
                            }
                            _ => {}
                        }
                    }
                    _ => {}
                }
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
async fn run_connected_session(
    reader: &mut FrameReader,
    read_half: &mut ReadHalf<Box<dyn IpcStream>>,
    write_half: &mut WriteHalf<Box<dyn IpcStream>>,
    desired_rx: &mut watch::Receiver<DesiredState>,
    active_client_id: &str,
    io_timeout: Duration,
    shared: &Arc<Mutex<SharedStatus>>,
    on_status: &StatusCallback,
) -> SessionExit {
    // None = nothing sent on this connection yet; Some(None) = idle/cleared; Some(Some(v)) = sent activity v.
    let mut last_sent: Option<Option<Value>> = None;
    let mut pending_nonces: HashSet<String> = HashSet::new();

    // Apply initial desired state right after READY (handles reconnect re-send automatically).
    let initial = desired_rx.borrow().clone();
    if let Some(exit) = apply_desired(
        &initial,
        active_client_id,
        &mut last_sent,
        &mut pending_nonces,
        write_half,
        io_timeout,
        true,
    )
    .await
    {
        return exit;
    }

    loop {
        tokio::select! {
            changed = desired_rx.changed() => {
                if changed.is_err() {
                    if matches!(last_sent, Some(Some(_))) {
                        let _ = send_set_activity(write_half, None, io_timeout).await;
                    }
                    let _ = send_close(write_half, io_timeout).await;
                    return SessionExit::Shutdown;
                }
                let desired = desired_rx.borrow().clone();
                if let Some(exit) = apply_desired(
                    &desired,
                    active_client_id,
                    &mut last_sent,
                    &mut pending_nonces,
                    write_half,
                    io_timeout,
                    false,
                ).await {
                    return exit;
                }
            }
            frame_res = reader.next_frame(read_half) => {
                let frame = match frame_res {
                    Ok(f) => f,
                    Err(e) => {
                        tracing::debug!("Discord IPC read closed: {e}");
                        return SessionExit::Disconnected { fatal_error: false };
                    }
                };
                match frame.opcode {
                    OP_PING => {
                        if let Err(e) = write_frame(write_half, OP_PONG, &frame.payload, io_timeout).await {
                            tracing::debug!("Discord IPC PONG failed: {e}");
                            return SessionExit::Disconnected { fatal_error: false };
                        }
                    }
                    OP_CLOSE => {
                        tracing::debug!("Discord IPC received CLOSE frame");
                        return SessionExit::Disconnected { fatal_error: false };
                    }
                    OP_FRAME => {
                        if let Ok(val) = serde_json::from_slice::<Value>(&frame.payload) {
                            let nonce = val.get("nonce").and_then(Value::as_str);
                            let matched_nonce = nonce.is_some_and(|n| pending_nonces.remove(n));
                            if val.get("evt").and_then(Value::as_str) == Some("ERROR") {
                                let msg = val
                                    .pointer("/data/message")
                                    .and_then(Value::as_str)
                                    .unwrap_or("unknown Discord RPC error");
                                tracing::warn!("Discord RPC error: {msg}");
                                set_worker_status(
                                    shared,
                                    on_status,
                                    DiscordStatus::Error,
                                    Some(true),
                                    Some(Some(active_client_id.to_string())),
                                );
                            } else if matched_nonce
                                && val.get("cmd").and_then(Value::as_str) == Some("SET_ACTIVITY")
                            {
                                set_worker_status(
                                    shared,
                                    on_status,
                                    DiscordStatus::Connected,
                                    Some(true),
                                    Some(Some(active_client_id.to_string())),
                                );
                            }
                        }
                    }
                    _ => {}
                }
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
async fn apply_desired(
    desired: &DesiredState,
    active_client_id: &str,
    last_sent: &mut Option<Option<Value>>,
    pending_nonces: &mut HashSet<String>,
    write_half: &mut WriteHalf<Box<dyn IpcStream>>,
    io_timeout: Duration,
    is_initial: bool,
) -> Option<SessionExit> {
    let has_active_presence = matches!(last_sent, Some(Some(_)));

    if desired.shutdown {
        if has_active_presence {
            let _ = send_set_activity(write_half, None, io_timeout).await;
        }
        let _ = send_close(write_half, io_timeout).await;
        return Some(SessionExit::Shutdown);
    }
    if !desired.enabled {
        if has_active_presence {
            let _ = send_set_activity(write_half, None, io_timeout).await;
        }
        let _ = send_close(write_half, io_timeout).await;
        return Some(SessionExit::Disabled);
    }
    let Some(ref desired_cid) = desired.client_id else {
        if has_active_presence {
            let _ = send_set_activity(write_half, None, io_timeout).await;
        }
        let _ = send_close(write_half, io_timeout).await;
        return Some(if desired.invalid_client_id {
            SessionExit::InvalidClientId
        } else {
            SessionExit::Unconfigured
        });
    };
    if desired_cid != active_client_id {
        if has_active_presence {
            let _ = send_set_activity(write_half, None, io_timeout).await;
        }
        let _ = send_close(write_half, io_timeout).await;
        return Some(SessionExit::ReconnectImmediate);
    }

    // Initial connect with no activity: skip sending a redundant clear.
    if is_initial && desired.activity.is_none() {
        *last_sent = Some(None);
        return None;
    }

    // Latest-value dedup: skip identical activity already sent on this live connection.
    if last_sent.as_ref() == Some(&desired.activity) {
        return None;
    }

    match send_set_activity(write_half, desired.activity.as_ref(), io_timeout).await {
        Ok(nonce) => {
            if pending_nonces.len() >= 16 {
                pending_nonces.clear();
            }
            pending_nonces.insert(nonce);
            *last_sent = Some(desired.activity.clone());
            None
        }
        Err(e) => {
            tracing::debug!("Discord IPC SET_ACTIVITY failed: {e}");
            Some(SessionExit::Disconnected { fatal_error: false })
        }
    }
}

async fn send_set_activity(
    write_half: &mut WriteHalf<Box<dyn IpcStream>>,
    activity: Option<&Value>,
    io_timeout: Duration,
) -> io::Result<String> {
    let nonce = Uuid::new_v4().to_string();
    let payload = serde_json::to_vec(&json!({
        "cmd": "SET_ACTIVITY",
        "args": {
            "pid": std::process::id(),
            "activity": activity,
        },
        "nonce": nonce,
    }))
    .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;

    write_frame(write_half, OP_FRAME, &payload, io_timeout).await?;
    Ok(nonce)
}

async fn send_close(
    write_half: &mut WriteHalf<Box<dyn IpcStream>>,
    io_timeout: Duration,
) -> io::Result<()> {
    write_frame(write_half, OP_CLOSE, b"{}", io_timeout).await
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_activity(details: &str) -> Value {
        json!({
            "type": 3,
            "name": "Mirror",
            "details": details,
            "state": "S1 E1 · Playing",
            "status_display_type": 2,
            "timestamps": {
                "start": 1700000000u64,
                "end": 1700003600u64,
            },
            "assets": {
                "large_image": "https://image.tmdb.org/t/p/w500/poster.jpg",
                "large_text": "Severance",
                "small_image": "mirror_logo",
                "small_text": "Playing",
            },
            "buttons": [
                {
                    "label": "Get Mirror",
                    "url": "https://github.com/devxsaurav/mirror",
                }
            ],
        })
    }

    #[test]
    fn test_resolve_client_id_precedence_and_validation() {
        assert_eq!(resolve_client_id(None, None, None).unwrap(), None);
        assert_eq!(
            resolve_client_id(Some("  "), Some("123456"), Some("999999")).unwrap(),
            Some("123456".to_string())
        );
        assert_eq!(
            resolve_client_id(Some("777777"), Some("123456"), Some("999999")).unwrap(),
            Some("777777".to_string())
        );
        assert_eq!(
            resolve_client_id(None, Some(""), Some("999999")).unwrap(),
            Some("999999".to_string())
        );
        assert!(resolve_client_id(Some("not-digits"), None, None).is_err());
        assert!(resolve_client_id(None, Some("123abc"), None).is_err());
    }

    #[test]
    fn mirror_artwork_uses_registered_key_only_for_official_app() {
        for slot in ["large_image", "small_image"] {
            let mut value = sample_activity("Mirror");
            value["assets"][slot] = json!("mirror");
            let original = value.clone();
            resolve_mirror_artwork(&mut value, MIRROR_CLIENT_ID);
            assert_eq!(value, original);
            resolve_mirror_artwork(&mut value, "123456789012345678");
            assert!(value["assets"][slot]
                .as_str()
                .unwrap()
                .starts_with("https://cdn.discordapp.com/app-assets/"));
            assert!(validate_activity(value).is_ok());
        }
    }

    #[test]
    fn test_validate_activity_accepts_valid_payload() {
        let out = validate_activity(sample_activity("Severance"))
            .expect("valid activity should pass")
            .expect("should remain Some");
        assert_eq!(out["type"], 3);
        assert_eq!(out["details"], "Severance");
        assert_eq!(out["assets"]["small_image"], "mirror_logo");
        assert_eq!(
            out["assets"]["large_image"],
            "https://image.tmdb.org/t/p/w500/poster.jpg"
        );
        assert_eq!(validate_activity(Value::Null).unwrap(), None);
    }

    #[test]
    fn test_validate_activity_rejects_bad_keys_and_non_https_urls() {
        // Unknown top-level key
        let mut bad = sample_activity("Severance");
        bad["unexpected"] = json!(true);
        assert!(validate_activity(bad).is_err());

        // Unknown nested key
        let mut bad_assets = sample_activity("Severance");
        bad_assets["assets"]["foo"] = json!("bar");
        assert!(validate_activity(bad_assets).is_err());

        // HTTP art URL rejected
        let mut http_art = sample_activity("Severance");
        http_art["assets"]["large_image"] = json!("http://image.tmdb.org/t/p/w500/poster.jpg");
        assert!(validate_activity(http_art).is_err());

        // Localhost / private IP art URL rejected
        for url in [
            "https://127.0.0.1:41234/img?u=abc",
            "https://localhost/poster.jpg",
            "https://192.168.1.5/poster.jpg",
            "https://[::1]/poster.jpg",
            "https://user:pass@image.tmdb.org/poster.jpg",
            "file:///tmp/poster.jpg",
            "data:image/png;base64,AAAA",
            "javascript:alert(1)",
            "//image.tmdb.org/poster.jpg",
            "mp:external/abc/https/image.tmdb.org/poster.jpg",
        ] {
            let mut v = sample_activity("Severance");
            v["assets"]["large_image"] = json!(url);
            assert!(
                validate_activity(v).is_err(),
                "expected art URL to be rejected: {url}"
            );
        }

        // HTTP / javascript / localhost button URL rejected
        for url in [
            "http://example.com",
            "javascript:alert(1)",
            "https://127.0.0.1/watch",
            "https://user:pass@example.com/watch",
        ] {
            let mut v = sample_activity("Severance");
            v["buttons"][0]["url"] = json!(url);
            assert!(
                validate_activity(v).is_err(),
                "expected button URL to be rejected: {url}"
            );
        }

        // Too many buttons
        let mut too_many = sample_activity("Severance");
        too_many["buttons"] = json!([
            {"label": "One", "url": "https://example.com/1"},
            {"label": "Two", "url": "https://example.com/2"},
            {"label": "Three", "url": "https://example.com/3"},
        ]);
        assert!(validate_activity(too_many).is_err());

        // Bad button key
        let mut bad_btn = sample_activity("Severance");
        bad_btn["buttons"][0]["extra"] = json!("nope");
        assert!(validate_activity(bad_btn).is_err());

        // Invalid activity type
        let mut bad_type = sample_activity("Severance");
        bad_type["type"] = json!(99);
        assert!(validate_activity(bad_type).is_err());
    }

    #[cfg(unix)]
    async fn wait_for<F>(mut cond: F, label: &str)
    where
        F: FnMut() -> bool,
    {
        let deadline = tokio::time::Instant::now() + Duration::from_secs(3);
        while tokio::time::Instant::now() < deadline {
            if cond() {
                return;
            }
            sleep(Duration::from_millis(15)).await;
        }
        panic!("timed out waiting for: {label}");
    }

    #[cfg(unix)]
    async fn read_server_frame(
        reader: &mut FrameReader,
        stream: &mut ReadHalf<tokio::net::UnixStream>,
    ) -> Option<(u32, Value)> {
        match timeout(Duration::from_secs(2), reader.next_frame(stream)).await {
            Ok(Ok(frame)) => {
                let val = serde_json::from_slice(&frame.payload).unwrap_or(Value::Null);
                Some((frame.opcode, val))
            }
            _ => None,
        }
    }

    #[cfg(unix)]
    async fn send_server_frame(
        stream: &mut WriteHalf<tokio::net::UnixStream>,
        opcode: u32,
        payload: &Value,
    ) {
        let bytes = serde_json::to_vec(payload).unwrap();
        let _ = write_frame(stream, opcode, &bytes, Duration::from_secs(2)).await;
    }

    #[cfg(unix)]
    fn test_temp_socket(name: &str) -> PathBuf {
        let id = Uuid::new_v4().simple().to_string();
        // macOS `std::env::temp_dir()` is `/var/folders/.../T/` (~49 bytes), which combined
        // with a UUID directory + socket name can exceed macOS's 104-byte `sun_path` limit.
        let base = if cfg!(target_os = "macos") {
            PathBuf::from("/tmp")
        } else {
            std::env::temp_dir()
        };
        let dir = base.join(format!("nm-dc-{}", &id[..12]));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join(name);
        debug_assert!(
            path.as_os_str().len() < 104,
            "Unix socket path {} exceeds macOS SUN_LEN (104 bytes)",
            path.display()
        );
        path
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn test_mock_ipc_handshake_set_dedup_clear_and_quit() {
        let socket_path = test_temp_socket("discord-ipc-0");
        let listener = tokio::net::UnixListener::bind(&socket_path).unwrap();

        let received = Arc::new(Mutex::new(Vec::<(u32, Value)>::new()));
        let received_srv = Arc::clone(&received);

        let server = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            let (mut r, mut w) = tokio::io::split(stream);
            let mut fr = FrameReader::new();

            // Expect handshake
            let (op, val) = read_server_frame(&mut fr, &mut r).await.unwrap();
            received_srv.lock().unwrap().push((op, val));
            assert_eq!(op, OP_HANDSHAKE);

            send_server_frame(
                &mut w,
                OP_FRAME,
                &json!({"cmd": "DISPATCH", "evt": "READY", "data": {"v": 1}, "nonce": null}),
            )
            .await;

            // Respond to pings and record all frames until close/EOF
            while let Some((op, val)) = read_server_frame(&mut fr, &mut r).await {
                if op == OP_PING {
                    send_server_frame(&mut w, OP_PONG, &val).await;
                    continue;
                }
                let nonce = val.get("nonce").cloned().unwrap_or(Value::Null);
                let is_set_activity =
                    val.get("cmd").and_then(Value::as_str) == Some("SET_ACTIVITY");
                received_srv.lock().unwrap().push((op, val));
                if op == OP_CLOSE {
                    break;
                }
                if is_set_activity {
                    send_server_frame(
                        &mut w,
                        OP_FRAME,
                        &json!({"cmd": "SET_ACTIVITY", "evt": null, "data": {}, "nonce": nonce}),
                    )
                    .await;
                }
            }
        });

        let statuses = Arc::new(Mutex::new(Vec::<DiscordStatus>::new()));
        let statuses_cb = Arc::clone(&statuses);
        let cfg = DiscordConfig {
            initial_backoff: Duration::from_millis(40),
            max_backoff: Duration::from_millis(120),
            io_timeout: Duration::from_secs(2),
            shutdown_timeout: Duration::from_secs(1),
            ipc_paths_override: Some(vec![socket_path.clone()]),
        };
        let mgr = DiscordManager::spawn_with_config(
            cfg,
            Arc::new(move |st| statuses_cb.lock().unwrap().push(st)),
        );

        let st = mgr
            .sync(
                Some(sample_activity("Ep 1")),
                true,
                Some("123456789012345678".into()),
            )
            .unwrap();
        assert_eq!(st, "connecting");

        wait_for(
            || mgr.status() == DiscordStatus::Connected,
            "connected status",
        )
        .await;
        wait_for(
            || {
                received
                    .lock()
                    .unwrap()
                    .iter()
                    .any(|(_, v)| v.pointer("/args/activity/details") == Some(&json!("Ep 1")))
            },
            "SET_ACTIVITY Ep 1",
        )
        .await;

        // Duplicate identical update should NOT send another SET_ACTIVITY
        let st_dup = mgr
            .sync(
                Some(sample_activity("Ep 1")),
                true,
                Some("123456789012345678".into()),
            )
            .unwrap();
        assert_eq!(st_dup, "connected");
        sleep(Duration::from_millis(80)).await;
        let set_count_after_dup = received
            .lock()
            .unwrap()
            .iter()
            .filter(|(_, v)| v.get("cmd") == Some(&json!("SET_ACTIVITY")))
            .count();
        assert_eq!(set_count_after_dup, 1, "duplicate activity must be deduped");

        // Explicit clear (activity = None)
        mgr.sync(None, true, Some("123456789012345678".into()))
            .unwrap();
        wait_for(
            || {
                received.lock().unwrap().iter().any(|(_, v)| {
                    v.get("cmd") == Some(&json!("SET_ACTIVITY"))
                        && v.pointer("/args/activity") == Some(&Value::Null)
                })
            },
            "SET_ACTIVITY clear",
        )
        .await;

        // Send another activity then quit -> shutdown must clear and close
        mgr.sync(
            Some(sample_activity("Ep 2")),
            true,
            Some("123456789012345678".into()),
        )
        .unwrap();
        wait_for(
            || {
                received
                    .lock()
                    .unwrap()
                    .iter()
                    .any(|(_, v)| v.pointer("/args/activity/details") == Some(&json!("Ep 2")))
            },
            "SET_ACTIVITY Ep 2",
        )
        .await;

        mgr.shutdown().await;
        let _ = timeout(Duration::from_secs(2), server).await;

        let frames = received.lock().unwrap();
        assert_eq!(frames[0].0, OP_HANDSHAKE);
        assert_eq!(frames[0].1["client_id"], "123456789012345678");
        let last_set = frames
            .iter()
            .rev()
            .find(|(_, v)| v.get("cmd") == Some(&json!("SET_ACTIVITY")))
            .expect("expected SET_ACTIVITY");
        assert_eq!(
            last_set.1.pointer("/args/activity"),
            Some(&Value::Null),
            "shutdown must clear active presence"
        );
        assert_eq!(frames.last().unwrap().0, OP_CLOSE);

        let recorded_statuses = statuses.lock().unwrap();
        assert!(recorded_statuses.contains(&DiscordStatus::Connecting));
        assert!(recorded_statuses.contains(&DiscordStatus::Connected));

        let _ = std::fs::remove_dir_all(socket_path.parent().unwrap());
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn test_mock_ipc_handles_discord_restart_and_resends_activity() {
        let socket_path = test_temp_socket("discord-ipc-0");
        let socket_srv = socket_path.clone();

        let connections = Arc::new(Mutex::new(0usize));
        let connections_srv = Arc::clone(&connections);
        let second_conn_details = Arc::new(Mutex::new(Vec::<String>::new()));
        let second_srv = Arc::clone(&second_conn_details);

        let server = tokio::spawn(async move {
            // Session 1: accept, READY, receive first SET_ACTIVITY, then abruptly drop (simulate restart)
            let l1 = tokio::net::UnixListener::bind(&socket_srv).unwrap();
            let (s1, _) = l1.accept().await.unwrap();
            *connections_srv.lock().unwrap() += 1;
            let (mut r1, mut w1) = tokio::io::split(s1);
            let mut fr1 = FrameReader::new();
            let _ = read_server_frame(&mut fr1, &mut r1).await;
            send_server_frame(
                &mut w1,
                OP_FRAME,
                &json!({"cmd": "DISPATCH", "evt": "READY", "data": {"v": 1}, "nonce": null}),
            )
            .await;
            let (_, first_set) = read_server_frame(&mut fr1, &mut r1).await.unwrap();
            assert_eq!(
                first_set.pointer("/args/activity/details"),
                Some(&json!("Restart Movie"))
            );
            drop((r1, w1, l1));
            let _ = std::fs::remove_file(&socket_srv);

            // Simulate brief Discord restart gap
            sleep(Duration::from_millis(80)).await;

            // Session 2: re-bind same socket path, expect fresh handshake + automatic re-send
            let l2 = tokio::net::UnixListener::bind(&socket_srv).unwrap();
            let (s2, _) = l2.accept().await.unwrap();
            *connections_srv.lock().unwrap() += 1;
            let (mut r2, mut w2) = tokio::io::split(s2);
            let mut fr2 = FrameReader::new();
            let (op, _) = read_server_frame(&mut fr2, &mut r2).await.unwrap();
            assert_eq!(op, OP_HANDSHAKE);
            send_server_frame(
                &mut w2,
                OP_FRAME,
                &json!({"cmd": "DISPATCH", "evt": "READY", "data": {"v": 1}, "nonce": null}),
            )
            .await;
            while let Some((op, val)) = read_server_frame(&mut fr2, &mut r2).await {
                if op == OP_CLOSE {
                    break;
                }
                if let Some(d) = val
                    .pointer("/args/activity/details")
                    .and_then(Value::as_str)
                {
                    second_srv.lock().unwrap().push(d.to_string());
                }
            }
        });

        let cfg = DiscordConfig {
            initial_backoff: Duration::from_millis(40),
            max_backoff: Duration::from_millis(120),
            io_timeout: Duration::from_secs(2),
            shutdown_timeout: Duration::from_secs(1),
            ipc_paths_override: Some(vec![socket_path.clone()]),
        };
        let mgr = DiscordManager::spawn_with_config(cfg, Arc::new(|_| {}));
        mgr.sync(
            Some(sample_activity("Restart Movie")),
            true,
            Some("123456789012345678".into()),
        )
        .unwrap();

        wait_for(
            || {
                *connections.lock().unwrap() == 2
                    && second_conn_details
                        .lock()
                        .unwrap()
                        .contains(&"Restart Movie".to_string())
            },
            "reconnect and re-send after Discord restart",
        )
        .await;

        mgr.shutdown().await;
        let _ = timeout(Duration::from_secs(2), server).await;
        let _ = std::fs::remove_dir_all(socket_path.parent().unwrap());
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn test_disable_clears_and_returns_disabled_without_blocking() {
        let socket_path = test_temp_socket("discord-ipc-0");
        let listener = tokio::net::UnixListener::bind(&socket_path).unwrap();
        let saw_clear = Arc::new(Mutex::new(false));
        let saw_clear_srv = Arc::clone(&saw_clear);

        let server = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            let (mut r, mut w) = tokio::io::split(stream);
            let mut fr = FrameReader::new();
            let _ = read_server_frame(&mut fr, &mut r).await;
            send_server_frame(
                &mut w,
                OP_FRAME,
                &json!({"cmd": "DISPATCH", "evt": "READY", "data": {"v": 1}, "nonce": null}),
            )
            .await;
            while let Some((op, val)) = read_server_frame(&mut fr, &mut r).await {
                if op == OP_CLOSE {
                    break;
                }
                if val.get("cmd") == Some(&json!("SET_ACTIVITY"))
                    && val.pointer("/args/activity") == Some(&Value::Null)
                {
                    *saw_clear_srv.lock().unwrap() = true;
                }
            }
        });

        let cfg = DiscordConfig {
            initial_backoff: Duration::from_millis(40),
            max_backoff: Duration::from_millis(120),
            io_timeout: Duration::from_secs(2),
            shutdown_timeout: Duration::from_secs(1),
            ipc_paths_override: Some(vec![socket_path.clone()]),
        };
        let mgr = DiscordManager::spawn_with_config(cfg, Arc::new(|_| {}));

        mgr.sync(Some(sample_activity("Show")), true, Some("123456".into()))
            .unwrap();
        wait_for(|| mgr.status() == DiscordStatus::Connected, "connected").await;

        let st = mgr.sync(None, false, None).unwrap();
        assert_eq!(st, "disabled");
        wait_for(|| *saw_clear.lock().unwrap(), "clear on disable").await;
        assert_eq!(mgr.status(), DiscordStatus::Disabled);

        mgr.shutdown().await;
        let _ = timeout(Duration::from_secs(2), server).await;
        let _ = std::fs::remove_dir_all(socket_path.parent().unwrap());
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn test_bundled_id_and_invalid_override() {
        let cfg = DiscordConfig {
            ipc_paths_override: Some(vec![]),
            ..Default::default()
        };
        let mgr = DiscordManager::spawn_with_config(cfg, Arc::new(|_| {}));
        // Only assert if env var isn't set in this shell
        if std::env::var(ENV_CLIENT_ID)
            .ok()
            .filter(|s| !s.trim().is_empty())
            .is_none()
            && COMPILE_TIME_CLIENT_ID
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .is_none()
        {
            let st = mgr.sync(None, true, None).unwrap();
            assert_eq!(st, "connecting");
            assert_eq!(
                mgr.desired_tx.borrow().client_id.as_deref(),
                Some(MIRROR_CLIENT_ID)
            );
        }
        // Invalid client_id must stay in Error status and not get overwritten to Unconfigured.
        assert!(mgr.sync(None, true, Some("bad-id".into())).is_err());
        sleep(Duration::from_millis(30)).await;
        assert_eq!(mgr.status(), DiscordStatus::Error);
        mgr.shutdown().await;
    }
}
