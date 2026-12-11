use serde::{Deserialize, Serialize};

/// Describes the runtime feature set supported by the current host shell so shared
/// UI/client logic can hide unsupported features cleanly instead of hardcoding platform checks.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PlatformCapabilities {
    pub platform: String,
    pub cast: bool,
    pub mpv: bool,
    pub native_player: bool,
    pub downloads: bool,
    /// `"mp4-remux"` (desktop with ffmpeg) or `"hls-segments"` (iOS local HLS folder).
    pub download_mode: String,
    pub auto_update: bool,
    pub ffmpeg_install: bool,
    pub pip: bool,
    pub airplay: bool,
    pub background_audio: bool,
}

impl PlatformCapabilities {
    pub fn desktop() -> Self {
        Self {
            platform: "desktop".to_string(),
            cast: true,
            mpv: true,
            native_player: false,
            downloads: true,
            download_mode: "mp4-remux".to_string(),
            auto_update: true,
            ffmpeg_install: true,
            pip: true,
            airplay: false,
            background_audio: false,
        }
    }

    pub fn ios() -> Self {
        Self {
            platform: "ios".to_string(),
            cast: false,
            mpv: false,
            native_player: true,
            downloads: true,
            download_mode: "hls-segments".to_string(),
            auto_update: false,
            ffmpeg_install: false,
            pip: true,
            airplay: true,
            background_audio: true,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ios_capabilities_disable_cast_mpv_updater_and_ffmpeg() {
        let caps = PlatformCapabilities::ios();
        assert_eq!(caps.platform, "ios");
        assert!(!caps.cast);
        assert!(!caps.mpv);
        assert!(caps.native_player);
        assert!(caps.downloads);
        assert_eq!(caps.download_mode, "hls-segments");
        assert!(!caps.auto_update);
        assert!(!caps.ffmpeg_install);
        assert!(caps.pip);
        assert!(caps.airplay);
        assert!(caps.background_audio);
    }

    #[test]
    fn desktop_capabilities_enable_cast_mpv_updater_and_ffmpeg() {
        let caps = PlatformCapabilities::desktop();
        assert_eq!(caps.platform, "desktop");
        assert!(caps.cast);
        assert!(caps.mpv);
        assert!(!caps.native_player);
        assert!(caps.downloads);
        assert_eq!(caps.download_mode, "mp4-remux");
        assert!(caps.auto_update);
        assert!(caps.ffmpeg_install);
    }
}
