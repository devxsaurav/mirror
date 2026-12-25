//! What the daily usage ping needs to know about this computer.

#[cfg(target_os = "linux")]
pub const PLATFORM: &str = "linux";
#[cfg(target_os = "macos")]
pub const PLATFORM: &str = "macos";
#[cfg(target_os = "windows")]
pub const PLATFORM: &str = "windows";

/// The ID the OS gives this machine. It outlives app reinstalls and updates.
#[cfg(target_os = "linux")]
pub fn machine_id() -> Option<String> {
    ["/etc/machine-id", "/var/lib/dbus/machine-id"]
        .iter()
        .find_map(|p| std::fs::read_to_string(p).ok())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

#[cfg(target_os = "linux")]
pub fn os_version() -> String {
    os_release_name(&std::fs::read_to_string("/etc/os-release").unwrap_or_default())
}

#[cfg(any(target_os = "linux", test))]
fn os_release_name(text: &str) -> String {
    let field = |key: &str| {
        text.lines()
            .find_map(|l| l.strip_prefix(key)?.strip_prefix('='))
            .map(|v| v.trim_matches('"'))
            .unwrap_or_default()
    };
    format!("{} {}", field("NAME"), field("VERSION_ID")).trim().to_string()
}

#[cfg(target_os = "macos")]
fn output(program: &str, args: &[&str]) -> Option<String> {
    let out = std::process::Command::new(program).args(args).output().ok()?;
    Some(String::from_utf8_lossy(&out.stdout).trim().to_string())
}

#[cfg(target_os = "macos")]
pub fn machine_id() -> Option<String> {
    let text = output("/usr/sbin/ioreg", &["-rd1", "-c", "IOPlatformExpertDevice"])?;
    let line = text.lines().find(|l| l.contains("IOPlatformUUID"))?;
    line.rsplit('"').nth(1).map(str::to_string).filter(|s| !s.is_empty())
}

#[cfg(target_os = "macos")]
pub fn os_version() -> String {
    format!("macOS {}", output("/usr/bin/sw_vers", &["-productVersion"]).unwrap_or_default())
}

#[cfg(target_os = "windows")]
fn registry(path: &str, name: &str) -> Option<String> {
    use winreg::enums::{HKEY_LOCAL_MACHINE, KEY_READ, KEY_WOW64_64KEY};
    winreg::RegKey::predef(HKEY_LOCAL_MACHINE)
        .open_subkey_with_flags(path, KEY_READ | KEY_WOW64_64KEY)
        .ok()?
        .get_value::<String, _>(name)
        .ok()
        .filter(|s| !s.is_empty())
}

#[cfg(target_os = "windows")]
pub fn machine_id() -> Option<String> {
    registry(r"SOFTWARE\Microsoft\Cryptography", "MachineGuid")
}

#[cfg(target_os = "windows")]
pub fn os_version() -> String {
    // ProductName still says "Windows 10" on Windows 11, so go by the build number.
    let build = registry(r"SOFTWARE\Microsoft\Windows NT\CurrentVersion", "CurrentBuildNumber")
        .unwrap_or_default();
    let name = if build.parse::<u32>().unwrap_or(0) >= 22_000 { "11" } else { "10" };
    format!("Windows {name} ({build})")
}

#[cfg(test)]
mod tests {
    #[test]
    fn reads_the_distribution_name() {
        assert_eq!(
            super::os_release_name("PRETTY_NAME=\"x\"\nNAME=\"Ubuntu\"\nVERSION_ID=\"24.04\"\n"),
            "Ubuntu 24.04"
        );
        assert_eq!(super::os_release_name("NAME=\"Arch Linux\"\n"), "Arch Linux");
    }
}
