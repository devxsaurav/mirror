use mirror_core::cast::{format_client_name, DeviceNameProvider};

#[derive(Debug, Default, Clone, Copy)]
pub struct DesktopDeviceNameProvider;

#[cfg(target_os = "macos")]
fn macos_computer_name() -> Option<String> {
    let scutil = if std::path::Path::new("/usr/sbin/scutil").is_file() {
        "/usr/sbin/scutil"
    } else {
        "scutil"
    };
    std::process::Command::new(scutil)
        .args(["--get", "ComputerName"])
        .output()
        .ok()
        .filter(|o| o.status.success())
        .and_then(|o| String::from_utf8(o.stdout).ok())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

#[cfg(not(target_os = "macos"))]
fn macos_computer_name() -> Option<String> {
    None
}

impl DeviceNameProvider for DesktopDeviceNameProvider {
    fn client_name(&self) -> String {
        #[cfg(desktop)]
        {
            let raw = std::env::var("COMPUTERNAME")
                .ok()
                .filter(|s| !s.trim().is_empty())
                .or_else(|| {
                    std::env::var("HOSTNAME")
                        .ok()
                        .filter(|s| !s.trim().is_empty())
                })
                .or_else(|| {
                    std::fs::read_to_string("/etc/hostname")
                        .ok()
                        .map(|s| s.trim().to_string())
                        .filter(|s| !s.is_empty())
                })
                .or_else(macos_computer_name)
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

            format_client_name(&raw, "Desktop")
        }

        #[cfg(not(desktop))]
        {
            format_client_name("Mirror Mobile", "")
        }
    }
}
