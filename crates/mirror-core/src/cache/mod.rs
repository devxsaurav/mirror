use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::RwLock;

use bytes::Bytes;
use reqwest::header::{REFERER, USER_AGENT};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::netmirror::STREAM_REFERER;

const MAX_MEM_ENTRIES: usize = 160;
const MAX_MEM_BYTES: usize = 24 * 1024 * 1024;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CacheStats {
    pub file_count: u64,
    pub total_bytes: u64,
}

struct MemEntry {
    bytes: Bytes,
    ct: String,
    last_used: AtomicU64,
}

#[derive(Default)]
struct MemImageCache {
    entries: HashMap<String, MemEntry>,
    total_bytes: usize,
    tick: AtomicU64,
}

impl MemImageCache {
    fn get(&self, key: &str) -> Option<(Bytes, String)> {
        let entry = self.entries.get(key)?;
        let tick = self.tick.fetch_add(1, Ordering::Relaxed) + 1;
        entry.last_used.store(tick, Ordering::Relaxed);
        Some((entry.bytes.clone(), entry.ct.clone()))
    }

    fn insert(&mut self, key: String, bytes: Bytes, ct: String) {
        let size = bytes.len();
        if size == 0 || size > 2 * 1024 * 1024 {
            return;
        }
        if let Some(old) = self.entries.remove(&key) {
            self.total_bytes = self.total_bytes.saturating_sub(old.bytes.len());
        }
        while (self.entries.len() >= MAX_MEM_ENTRIES || self.total_bytes + size > MAX_MEM_BYTES)
            && !self.entries.is_empty()
        {
            if let Some(oldest_key) = self
                .entries
                .iter()
                .min_by_key(|(_, e)| e.last_used.load(Ordering::Relaxed))
                .map(|(k, _)| k.clone())
            {
                if let Some(removed) = self.entries.remove(&oldest_key) {
                    self.total_bytes = self.total_bytes.saturating_sub(removed.bytes.len());
                }
            } else {
                break;
            }
        }
        let tick = self.tick.fetch_add(1, Ordering::Relaxed) + 1;
        self.total_bytes += size;
        self.entries.insert(
            key,
            MemEntry {
                bytes,
                ct,
                last_used: AtomicU64::new(tick),
            },
        );
    }

    fn clear(&mut self) {
        self.entries.clear();
        self.total_bytes = 0;
    }
}

pub struct ImageCache {
    dir: PathBuf,
    http: reqwest::Client,
    mem: RwLock<MemImageCache>,
    stats_initialized: AtomicBool,
    file_count: AtomicU64,
    total_bytes: AtomicU64,
}

impl ImageCache {
    pub fn new(dir: PathBuf, http: reqwest::Client) -> Self {
        let _ = std::fs::create_dir_all(&dir);
        Self {
            dir,
            http,
            mem: RwLock::new(MemImageCache::default()),
            stats_initialized: AtomicBool::new(false),
            file_count: AtomicU64::new(0),
            total_bytes: AtomicU64::new(0),
        }
    }

    fn hash_key(url: &str) -> String {
        let mut hasher = Sha256::new();
        hasher.update(url.as_bytes());
        hex::encode(hasher.finalize())
    }

    fn key_path(&self, hex_key: &str) -> (PathBuf, PathBuf) {
        (
            self.dir.join(format!("{hex_key}.bin")),
            self.dir.join(format!("{hex_key}.ct")),
        )
    }

    pub async fn get_or_fetch(
        &self,
        url: &str,
        bypass_cache: bool,
    ) -> Result<(Bytes, String), String> {
        self.get_or_fetch_with_referer(url, bypass_cache, STREAM_REFERER)
            .await
    }

    pub async fn get_or_fetch_with_referer(
        &self,
        url: &str,
        bypass_cache: bool,
        referer: &str,
    ) -> Result<(Bytes, String), String> {
        let hex_key = Self::hash_key(url);

        // 1. Hot in-memory cache hit (concurrent read lock, zero disk I/O)
        if !bypass_cache {
            if let Ok(guard) = self.mem.read() {
                if let Some(hit) = guard.get(&hex_key) {
                    return Ok(hit);
                }
            }
        }

        // 2. Disk cache hit (single async read; infer Content-Type from magic bytes first)
        let (bin_path, ct_path) = self.key_path(&hex_key);
        if !bypass_cache {
            if let Ok(data) = tokio::fs::read(&bin_path).await {
                if !data.is_empty() {
                    let ct = match sniff_image_content_type(&data) {
                        Some(detected) => detected.to_string(),
                        None => tokio::fs::read_to_string(&ct_path)
                            .await
                            .unwrap_or_else(|_| "image/jpeg".to_string()),
                    };
                    let bytes = Bytes::from(data);
                    if let Ok(mut guard) = self.mem.write() {
                        guard.insert(hex_key, bytes.clone(), ct.clone());
                    }
                    return Ok((bytes, ct));
                }
            }
        }

        // 3. Upstream fetch
        let effective_referer = if referer.trim().is_empty() {
            STREAM_REFERER
        } else {
            referer
        };
        let resp = self
            .http
            .get(url)
            .header(REFERER, effective_referer)
            .header(
                USER_AGENT,
                "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0",
            )
            .send()
            .await
            .map_err(|e| format!("image fetch failed: {e}"))?;

        if !resp.status().is_success() {
            return Err(format!("image HTTP {}", resp.status()));
        }

        let ct = resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("image/jpeg")
            .to_string();

        let bytes = resp
            .bytes()
            .await
            .map_err(|e| format!("image read failed: {e}"))?;

        if !bypass_cache && !bytes.is_empty() {
            if let Ok(mut guard) = self.mem.write() {
                guard.insert(hex_key, bytes.clone(), ct.clone());
            }
            let tmp = bin_path.with_extension("tmp");
            if tokio::fs::write(&tmp, &bytes).await.is_ok()
                && tokio::fs::rename(&tmp, &bin_path).await.is_ok()
            {
                if self.stats_initialized.load(Ordering::Relaxed) {
                    self.file_count.fetch_add(1, Ordering::Relaxed);
                    self.total_bytes
                        .fetch_add(bytes.len() as u64, Ordering::Relaxed);
                }
                // Only write sidecar .ct if magic bytes aren't standard JPEG/PNG/WebP/GIF
                if sniff_image_content_type(&bytes).is_none() {
                    let _ = tokio::fs::write(&ct_path, ct.as_bytes()).await;
                }
            }
        }

        Ok((bytes, ct))
    }

    pub fn stats(&self) -> CacheStats {
        if self.stats_initialized.load(Ordering::Acquire) {
            return CacheStats {
                file_count: self.file_count.load(Ordering::Relaxed),
                total_bytes: self.total_bytes.load(Ordering::Relaxed),
            };
        }
        let mut count = 0u64;
        let mut total = 0u64;
        if let Ok(entries) = std::fs::read_dir(&self.dir) {
            for entry in entries.flatten() {
                if let Ok(meta) = entry.metadata() {
                    if meta.is_file() {
                        if entry.path().extension().and_then(|e| e.to_str()) == Some("bin") {
                            count += 1;
                        }
                        total += meta.len();
                    }
                }
            }
        }
        self.file_count.store(count, Ordering::Relaxed);
        self.total_bytes.store(total, Ordering::Relaxed);
        self.stats_initialized.store(true, Ordering::Release);
        CacheStats {
            file_count: count,
            total_bytes: total,
        }
    }

    pub fn clear(&self) -> Result<(), String> {
        if let Ok(mut guard) = self.mem.write() {
            guard.clear();
        }
        if let Ok(entries) = std::fs::read_dir(&self.dir) {
            for entry in entries.flatten() {
                let _ = std::fs::remove_file(entry.path());
            }
        }
        self.file_count.store(0, Ordering::Relaxed);
        self.total_bytes.store(0, Ordering::Relaxed);
        self.stats_initialized.store(true, Ordering::Release);
        Ok(())
    }
}

fn sniff_image_content_type(bytes: &[u8]) -> Option<&'static str> {
    if bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF {
        Some("image/jpeg")
    } else if bytes.len() >= 8 && &bytes[0..8] == b"\x89PNG\r\n\x1a\n" {
        Some("image/png")
    } else if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        Some("image/webp")
    } else if bytes.len() >= 6 && (&bytes[0..6] == b"GIF87a" || &bytes[0..6] == b"GIF89a") {
        Some("image/gif")
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_sniff_image_content_type() {
        assert_eq!(
            sniff_image_content_type(&[0xFF, 0xD8, 0xFF, 0xE0]),
            Some("image/jpeg")
        );
        assert_eq!(
            sniff_image_content_type(b"\x89PNG\r\n\x1a\nxxxx"),
            Some("image/png")
        );
        assert_eq!(
            sniff_image_content_type(b"RIFF\x00\x00\x00\x00WEBP"),
            Some("image/webp")
        );
        assert_eq!(sniff_image_content_type(b"GIF89a"), Some("image/gif"));
        assert_eq!(sniff_image_content_type(b"unknown"), None);
    }
}
