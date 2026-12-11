use tauri::{
    plugin::{Builder, TauriPlugin},
    Manager, Runtime,
};

pub use error::{Error, Result};
pub use models::*;

#[cfg(desktop)]
mod desktop;
#[cfg(mobile)]
mod mobile;

mod commands;
mod error;
mod models;

#[cfg(desktop)]
pub use desktop::MirrorWidgets;
#[cfg(mobile)]
pub use mobile::MirrorWidgets;

/// Extensions to [`tauri::App`], [`tauri::AppHandle`], and [`tauri::Window`] to access the
/// native Mirror WidgetKit bridge APIs.
pub trait MirrorWidgetsExt<R: Runtime> {
    fn mirror_widgets(&self) -> &MirrorWidgets<R>;
}

impl<R: Runtime, T: Manager<R>> MirrorWidgetsExt<R> for T {
    fn mirror_widgets(&self) -> &MirrorWidgets<R> {
        self.state::<MirrorWidgets<R>>().inner()
    }
}

/// Initializes the `mirror-widgets` Tauri plugin.
pub fn init<R: Runtime>() -> TauriPlugin<R> {
    Builder::new("mirror-widgets")
        .invoke_handler(tauri::generate_handler![
            commands::sync_snapshot,
            commands::reload_all
        ])
        .setup(|app, api| {
            #[cfg(mobile)]
            let widgets = mobile::init(app, api)?;
            #[cfg(desktop)]
            let widgets = desktop::init(app, api)?;
            app.manage(widgets);
            Ok(())
        })
        .build()
}

pub(crate) fn validate_sync_request(req: &SyncWidgetsRequest) -> Result<()> {
    if req.snapshot_json.trim().is_empty() {
        return Err(Error::InvalidRequest(
            "widget snapshot JSON must not be empty".into(),
        ));
    }
    for art in &req.artwork {
        if art.file_name.trim().is_empty()
            || art.file_name.contains('/')
            || art.file_name.contains('\\')
            || art.file_name.contains("..")
        {
            return Err(Error::InvalidRequest(format!(
                "invalid widget artwork file name: {}",
                art.file_name
            )));
        }
        if art.source_path.trim().is_empty() {
            return Err(Error::InvalidRequest(format!(
                "missing source path for widget artwork: {}",
                art.file_name
            )));
        }
    }
    Ok(())
}

pub(crate) fn validate_open_external_url_request(req: &OpenExternalUrlRequest) -> Result<()> {
    let trimmed = req.url.trim();
    if trimmed.is_empty() {
        return Err(Error::InvalidRequest(
            "external URL must not be empty".into(),
        ));
    }
    let lower = trimmed.to_ascii_lowercase();
    let allowed = lower.starts_with("https://")
        || lower.starts_with("sidestore://")
        || lower.starts_with("altstore://");
    if !allowed {
        return Err(Error::InvalidRequest(
            "only https://, sidestore://, and altstore:// URLs are allowed".into(),
        ));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sync_widgets_request_round_trips_camel_case_json() {
        let req = SyncWidgetsRequest {
            snapshot_json: r#"{"schemaVersion":1}"#.into(),
            artwork: vec![WidgetArtworkTransfer {
                file_name: "abc123.jpg".into(),
                source_path: "/var/mobile/Library/Caches/images/abc123.bin".into(),
            }],
            active_artwork_files: vec!["abc123.jpg".into(), "def456.jpg".into()],
        };

        let value = serde_json::to_value(&req).unwrap();
        assert_eq!(value["snapshotJson"], r#"{"schemaVersion":1}"#);
        assert_eq!(value["artwork"][0]["fileName"], "abc123.jpg");
        assert_eq!(
            value["artwork"][0]["sourcePath"],
            "/var/mobile/Library/Caches/images/abc123.bin"
        );
        assert_eq!(value["activeArtworkFiles"][0], "abc123.jpg");
        assert_eq!(value["activeArtworkFiles"][1], "def456.jpg");

        let parsed: SyncWidgetsRequest = serde_json::from_value(value).unwrap();
        assert_eq!(parsed, req);
    }

    #[test]
    fn sync_widgets_request_defaults_optional_lists() {
        let raw = r#"{"snapshotJson":"{}"}"#;
        let parsed: SyncWidgetsRequest = serde_json::from_str(raw).unwrap();
        assert_eq!(parsed.snapshot_json, "{}");
        assert!(parsed.artwork.is_empty());
        assert!(parsed.active_artwork_files.is_empty());
    }

    #[test]
    fn desktop_noop_accepts_valid_requests_and_rejects_invalid_inputs() {
        #[cfg(desktop)]
        {
            let widgets = desktop::MirrorWidgets::<()>::new();
            widgets
                .sync_snapshot(SyncWidgetsRequest {
                    snapshot_json: r#"{"schemaVersion":1}"#.into(),
                    artwork: vec![WidgetArtworkTransfer {
                        file_name: "hero.jpg".into(),
                        source_path: "/tmp/hero.bin".into(),
                    }],
                    active_artwork_files: vec!["hero.jpg".into()],
                })
                .expect("desktop sync_snapshot should no-op cleanly");
            widgets
                .reload_all()
                .expect("desktop reload_all should no-op cleanly");

            let empty_err = widgets
                .sync_snapshot(SyncWidgetsRequest {
                    snapshot_json: "   ".into(),
                    artwork: vec![],
                    active_artwork_files: vec![],
                })
                .unwrap_err();
            assert_eq!(
                serde_json::to_string(&empty_err).unwrap(),
                r#""widget snapshot JSON must not be empty""#
            );

            let traversal_err = widgets
                .sync_snapshot(SyncWidgetsRequest {
                    snapshot_json: "{}".into(),
                    artwork: vec![WidgetArtworkTransfer {
                        file_name: "../escape.jpg".into(),
                        source_path: "/tmp/escape.bin".into(),
                    }],
                    active_artwork_files: vec![],
                })
                .unwrap_err();
            assert!(traversal_err
                .to_string()
                .contains("invalid widget artwork file name"));

            widgets
                .open_external_url(OpenExternalUrlRequest {
                    url: "sidestore://install?url=https%3A%2F%2Fgithub.com%2Fa.ipa".into(),
                })
                .expect("desktop open_external_url should accept sidestore://");
            widgets
                .open_external_url(OpenExternalUrlRequest {
                    url: "altstore://source?url=https%3A%2F%2Fraw.githubusercontent.com%2Fa.json"
                        .into(),
                })
                .expect("desktop open_external_url should accept altstore://");
            assert!(widgets
                .open_external_url(OpenExternalUrlRequest {
                    url: "javascript:alert(1)".into(),
                })
                .is_err());
        }
    }
}
