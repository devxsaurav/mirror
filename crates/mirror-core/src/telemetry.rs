//! Daily usage ping: platform, OS version, app version and a hashed device ID, nothing else.
//! Never titles, searches or anything the viewer does in the app.

use std::sync::Arc;
use std::time::Duration;

use serde::Serialize;
use sha2::{Digest, Sha256};

use crate::db::AppDb;

const ENDPOINT: &str = "https://mirror-telemetry.devxsaurav.workers.dev/v1/ping";
const LAST_PING_KEY: &str = "telemetry_last_ping";
/// Leaves startup traffic alone.
const START_DELAY: Duration = Duration::from_secs(15);
/// Lets an app that stays open for days count on each of them.
const CHECK_EVERY: Duration = Duration::from_secs(6 * 3600);

#[derive(Debug, Clone, Serialize)]
pub struct Ping {
    pub device: String,
    pub platform: &'static str,
    pub os: String,
    pub version: &'static str,
}

impl Ping {
    /// `machine_id` is hashed here, so the raw ID never leaves the device.
    pub fn new(machine_id: &str, platform: &'static str, os: &str, version: &'static str) -> Self {
        Self {
            device: hex::encode(Sha256::digest(format!("mirror:{}", machine_id.trim()))),
            platform,
            os: clean_os(os),
            version,
        }
    }
}

/// Keeps the plain characters the server accepts, at most 40 of them.
fn clean_os(raw: &str) -> String {
    let kept: String = raw
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || " .()+-_".contains(*c))
        .take(40)
        .collect();
    match kept.trim() {
        "" => "unknown".into(),
        os => os.into(),
    }
}

/// Pings once per UTC day for as long as the app runs. Failures are retried at the next check.
pub async fn run(http: reqwest::Client, db: Arc<AppDb>, ping: Ping) {
    tokio::time::sleep(START_DELAY).await;
    loop {
        send_if_due(&http, &db, &ping, ENDPOINT).await;
        tokio::time::sleep(CHECK_EVERY).await;
    }
}

async fn send_if_due(http: &reqwest::Client, db: &AppDb, ping: &Ping, endpoint: &str) {
    let today = chrono::Utc::now().format("%Y-%m-%d").to_string();
    // A new version pings again the same day so the version split stays current.
    let stamp = format!("{today} {}", ping.version);
    if db.get_kv(LAST_PING_KEY).ok().flatten().as_deref() == Some(stamp.as_str()) {
        return;
    }
    match http.post(endpoint).json(ping).send().await {
        Ok(resp) if resp.status().is_success() => {
            let _ = db.set_kv(LAST_PING_KEY, &stamp);
        }
        Ok(resp) => tracing::debug!("telemetry ping refused: {}", resp.status()),
        Err(e) => tracing::debug!("telemetry ping failed: {}", e.without_url()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU32, Ordering};

    #[test]
    fn hashes_the_machine_id_and_cleans_the_os_name() {
        let a = Ping::new("abc\n", "linux", "Ubuntu 24.04 <LTS>", "0.5.4");
        assert_eq!(a.device, Ping::new("abc", "linux", "", "9.9.9").device);
        assert_eq!(a.device.len(), 64);
        assert!(!a.device.contains("abc"));
        assert_eq!(a.os, "Ubuntu 24.04 LTS");
        assert_eq!(Ping::new("abc", "linux", "é", "0.5.4").os, "unknown");
    }

    #[tokio::test]
    async fn pings_once_a_day_and_retries_after_a_failure() {
        let hits = Arc::new(AtomicU32::new(0));
        let seen = hits.clone();
        let app = axum::Router::new().route(
            "/",
            axum::routing::post(move || {
                let n = seen.fetch_add(1, Ordering::SeqCst);
                async move { axum::http::StatusCode::from_u16(if n == 0 { 503 } else { 204 }).unwrap() }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, app).await });
        let db = AppDb::open_in_memory().unwrap();
        let http = reqwest::Client::new();
        let ping = Ping::new("abc", "linux", "Arch", "0.5.4");
        for _ in 0..4 {
            send_if_due(&http, &db, &ping, &url).await;
        }
        assert_eq!(hits.load(Ordering::SeqCst), 2);
        let updated = Ping { version: "0.5.5", ..ping };
        send_if_due(&http, &db, &updated, &url).await;
        assert_eq!(hits.load(Ordering::SeqCst), 3);
    }
}
