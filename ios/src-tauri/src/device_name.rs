use mirror_core::device::{format_client_name, DeviceNameProvider};

#[derive(Debug, Default, Clone, Copy)]
pub struct IosDeviceNameProvider;

impl DeviceNameProvider for IosDeviceNameProvider {
    fn client_name(&self) -> String {
        let raw = std::env::var("SIMULATOR_DEVICE_NAME")
            .ok()
            .filter(|s| !s.trim().is_empty())
            .or_else(|| {
                std::env::var("HOSTNAME")
                    .ok()
                    .filter(|s| !s.trim().is_empty())
            })
            .unwrap_or_else(|| "iPhone".to_string());
        format_client_name(&raw, "")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn device_name_is_non_empty() {
        let provider = IosDeviceNameProvider;
        let name = provider.client_name();
        assert!(!name.trim().is_empty());
        assert!(name.chars().count() <= 40);
    }
}
