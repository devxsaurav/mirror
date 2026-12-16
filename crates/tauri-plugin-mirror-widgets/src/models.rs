use serde::{Deserialize, Serialize};

/// A cached artwork file from the main app to be downscaled and copied into the
/// shared App Group `MirrorWidgets/artwork/<fileName>` directory for WidgetKit.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WidgetArtworkTransfer {
    pub file_name: String,
    pub source_path: String,
}

fn default_reload_timelines() -> bool {
    true
}

/// Payload passed across the Tauri mobile plugin bridge to atomically persist the
/// latest widget snapshot JSON, mirror landscape artwork into the App Group
/// container, prune unreferenced artwork files, and optionally trigger WidgetKit timeline reloads.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncWidgetsRequest {
    pub snapshot_json: String,
    #[serde(default)]
    pub artwork: Vec<WidgetArtworkTransfer>,
    #[serde(default)]
    pub active_artwork_files: Vec<String>,
    #[serde(default = "default_reload_timelines")]
    pub reload_timelines: bool,
}

impl Default for SyncWidgetsRequest {
    fn default() -> Self {
        Self {
            snapshot_json: String::new(),
            artwork: Vec::new(),
            active_artwork_files: Vec::new(),
            reload_timelines: true,
        }
    }
}

/// Native iOS application lifecycle transitions forwarded by `MirrorWidgetsPlugin` so the
/// Rust coordinator can flush snapshots while a `UIBackgroundTask` is already active.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum WidgetLifecycleEvent {
    WillResignActive,
    DidEnterBackground,
    DidBecomeActive,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WidgetLifecyclePayload {
    pub event: WidgetLifecycleEvent,
}

/// Payload passed across the Tauri mobile plugin bridge to open an external URL
/// (`https://`, `sidestore://`, or `altstore://`) natively via `UIApplication.shared.open`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OpenExternalUrlRequest {
    pub url: String,
}
