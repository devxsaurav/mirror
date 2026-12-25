//! What the daily usage ping needs to know about this device.

use security_framework::passwords::{get_generic_password, set_generic_password};

const SERVICE: &str = "mirror.device";
const ACCOUNT: &str = "id";

/// iOS gives apps no lasting device ID, so Mirror makes one and keeps it in the Keychain, which
/// outlives reinstalls signed with the same Apple ID.
pub fn machine_id() -> Option<String> {
    if let Some(id) = get_generic_password(SERVICE, ACCOUNT)
        .ok()
        .and_then(|b| String::from_utf8(b).ok())
    {
        return Some(id);
    }
    let id = uuid::Uuid::new_v4().to_string();
    // Without a stored copy every launch would look like a new device, so send nothing instead.
    set_generic_password(SERVICE, ACCOUNT, id.as_bytes()).ok()?;
    Some(id)
}

pub fn os_version() -> String {
    let mut buf = [0u8; 32];
    let mut len = buf.len();
    // SAFETY: the name is NUL-terminated and `len` is the size of `buf`.
    let ok = unsafe {
        libc::sysctlbyname(
            c"kern.osproductversion".as_ptr(),
            buf.as_mut_ptr().cast(),
            &mut len,
            std::ptr::null_mut(),
            0,
        )
    };
    if ok != 0 {
        return "iOS".into();
    }
    let version = buf[..len.min(buf.len())].split(|b| *b == 0).next().unwrap_or_default();
    format!("iOS {}", String::from_utf8_lossy(version))
}
