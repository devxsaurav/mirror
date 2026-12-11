/// Provides a human-readable client name (e.g. desktop hostname or iOS device name)
/// to display on paired devices or diagnostics.
pub trait DeviceNameProvider: Send + Sync + 'static {
    fn client_name(&self) -> String;
}

/// Static fallback `DeviceNameProvider` for tests or callers without OS name lookup.
#[derive(Debug, Clone)]
pub struct StaticDeviceNameProvider(pub String);

impl Default for StaticDeviceNameProvider {
    fn default() -> Self {
        Self("Mirror".to_string())
    }
}

impl DeviceNameProvider for StaticDeviceNameProvider {
    fn client_name(&self) -> String {
        format_client_name(&self.0, "")
    }
}

/// Normalizes a raw host/device name into a display label (max 40 chars).
pub fn format_client_name(raw: &str, suffix: &str) -> String {
    let clean = raw.trim().trim_end_matches(".local").trim();
    if clean.is_empty() {
        return if suffix.trim().is_empty() {
            "Mirror".to_string()
        } else {
            format!("Mirror {}", suffix.trim())
        };
    }
    let label = if clean.to_ascii_lowercase().contains("mirror") || suffix.trim().is_empty() {
        clean.to_string()
    } else {
        format!("{clean} ({})", suffix.trim())
    };
    label.chars().take(40).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_device_name_and_strips_local_suffix() {
        assert_eq!(format_client_name("Alex-iPhone.local", ""), "Alex-iPhone");
        assert_eq!(
            format_client_name("workstation.local", "Desktop"),
            "workstation (Desktop)"
        );
        assert_eq!(format_client_name("", "iOS"), "Mirror iOS");
        assert_eq!(format_client_name("   ", ""), "Mirror");
    }
}
