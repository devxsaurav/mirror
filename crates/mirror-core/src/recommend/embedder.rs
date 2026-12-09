use std::collections::HashMap;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock, RwLock};

use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use serde_json::Value;

use super::scorer::AspectProbes;

pub const MODEL_NAME: &str = "potion-base-8M";
const VOCAB_URL: &str = "https://huggingface.co/minishlab/potion-base-8M/resolve/main/vocab.txt";
const WEIGHTS_URL: &str =
    "https://huggingface.co/minishlab/potion-base-8M/resolve/main/model.safetensors";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SemanticModelStatus {
    pub model_name: String,
    pub ready: bool,
    pub downloaded: bool,
    pub downloading: bool,
    pub size_bytes: u64,
    pub error: Option<String>,
}

/// Pure-Rust Model2Vec static sentence embedder (WordPiece + Safetensors F32 matrix).
/// Zero C++/ONNX dependencies; embeds a movie plot in microseconds on CPU.
pub struct StaticEmbedder {
    vocab: HashMap<String, usize>,
    dim: usize,
    rows: usize,
    weights: Vec<f32>,
    probes: OnceLock<AspectProbes>,
}

impl StaticEmbedder {
    pub fn load_from_dir(dir: &Path) -> Result<Self, String> {
        let vocab_path = dir.join("vocab.txt");
        let weights_path = dir.join("model.safetensors");
        let vocab_text = fs::read_to_string(&vocab_path)
            .map_err(|e| format!("failed reading vocab.txt: {e}"))?;
        let raw_bytes = fs::read(&weights_path)
            .map_err(|e| format!("failed reading model.safetensors: {e}"))?;
        Self::from_parts(&vocab_text, &raw_bytes)
    }

    pub fn from_parts(vocab_text: &str, safetensors_bytes: &[u8]) -> Result<Self, String> {
        let mut vocab = HashMap::with_capacity(30_000);
        for (idx, line) in vocab_text.lines().enumerate() {
            let tok = line.trim_end_matches('\r');
            if !tok.is_empty() {
                vocab.insert(tok.to_string(), idx);
            }
        }
        let (rows, dim, weights) = parse_safetensors_f32(safetensors_bytes)?;
        if rows == 0 || dim == 0 || weights.len() != rows * dim {
            return Err("invalid embedding tensor dimensions".into());
        }
        Ok(Self {
            vocab,
            dim,
            rows,
            weights,
            probes: OnceLock::new(),
        })
    }

    pub fn dim(&self) -> usize {
        self.dim
    }

    pub(crate) fn aspect_probes(&self) -> &AspectProbes {
        self.probes.get_or_init(|| AspectProbes::build_from(self))
    }

    /// WordPiece tokenization matching BERT/BGE lowercased vocabulary (`vocab.txt`).
    pub fn tokenize_ids(&self, text: &str) -> Vec<usize> {
        let mut ids = Vec::with_capacity(64);
        let lower = text.to_lowercase();
        let mut current = String::with_capacity(32);
        let mut piece = String::with_capacity(64);
        let mut chars_buf: Vec<char> = Vec::with_capacity(32);
        let mut sub_ids: Vec<usize> = Vec::with_capacity(8);

        let mut flush_word = |word: &str, out: &mut Vec<usize>| {
            if word.is_empty() || word.len() > 80 {
                return;
            }
            if let Some(&id) = self.vocab.get(word) {
                if id < self.rows {
                    out.push(id);
                    return;
                }
            }
            chars_buf.clear();
            chars_buf.extend(word.chars());
            let mut start = 0usize;
            sub_ids.clear();
            let mut failed = false;

            while start < chars_buf.len() {
                let mut end = chars_buf.len();
                let mut found: Option<usize> = None;
                while start < end {
                    piece.clear();
                    if start > 0 {
                        piece.push_str("##");
                    }
                    for &c in &chars_buf[start..end] {
                        piece.push(c);
                    }
                    if let Some(&id) = self.vocab.get(&piece) {
                        if id < self.rows {
                            found = Some(id);
                            break;
                        }
                    }
                    end -= 1;
                }
                if let Some(id) = found {
                    sub_ids.push(id);
                    start = end;
                } else {
                    failed = true;
                    break;
                }
            }

            if !failed {
                out.extend_from_slice(&sub_ids);
            }
        };

        for ch in lower.chars() {
            if ch.is_alphanumeric() {
                current.push(ch);
            } else if !current.is_empty() {
                flush_word(&current, &mut ids);
                current.clear();
            }
        }
        if !current.is_empty() {
            flush_word(&current, &mut ids);
        }

        ids
    }

    /// Mean-pooled L2-normalized embedding vector.
    pub fn embed(&self, text: &str) -> Option<Vec<f32>> {
        let ids = self.tokenize_ids(text);
        if ids.is_empty() {
            return None;
        }
        let mut acc = vec![0.0_f32; self.dim];
        let mut count = 0usize;
        for id in ids {
            // Skip BERT special tokens [PAD], [UNK], [CLS], [SEP], [MASK] (0..=4)
            if id <= 4 || id >= self.rows {
                continue;
            }
            let base = id * self.dim;
            let slice = &self.weights[base..base + self.dim];
            for (dst, &src) in acc.iter_mut().zip(slice.iter()) {
                *dst += src;
            }
            count += 1;
        }
        if count == 0 {
            return None;
        }
        let norm_sq: f32 = acc.iter().map(|v| v * v).sum();
        if norm_sq <= 1e-12 {
            return None;
        }
        let inv_norm = norm_sq.sqrt().recip();
        for v in &mut acc {
            *v *= inv_norm;
        }
        Some(acc)
    }
}

pub fn cosine_sim(a: &[f32], b: &[f32]) -> f32 {
    if a.len() != b.len() || a.is_empty() {
        return 0.0;
    }
    let dot: f32 = a.iter().zip(b.iter()).map(|(x, y)| x * y).sum();
    dot.clamp(-1.0, 1.0)
}

fn parse_safetensors_f32(bytes: &[u8]) -> Result<(usize, usize, Vec<f32>), String> {
    if bytes.len() < 16 {
        return Err("safetensors file too small".into());
    }
    let header_len = u64::from_le_bytes(
        bytes[0..8]
            .try_into()
            .map_err(|_| "invalid safetensors header length")?,
    ) as usize;
    let data_start = 8usize
        .checked_add(header_len)
        .ok_or_else(|| "safetensors header overflow".to_string())?;
    if data_start > bytes.len() {
        return Err("safetensors header exceeds file length".into());
    }
    let header: Value = serde_json::from_slice(&bytes[8..data_start])
        .map_err(|e| format!("invalid safetensors JSON header: {e}"))?;
    let emb = header
        .get("embeddings")
        .ok_or_else(|| "safetensors missing 'embeddings' tensor".to_string())?;
    let dtype = emb.get("dtype").and_then(|v| v.as_str()).unwrap_or("");
    if dtype != "F32" {
        return Err(format!("unsupported safetensors dtype: {dtype}"));
    }
    let shape = emb
        .get("shape")
        .and_then(|v| v.as_array())
        .ok_or_else(|| "missing embeddings shape".to_string())?;
    if shape.len() != 2 {
        return Err("expected 2D embeddings tensor".into());
    }
    let rows = shape[0].as_u64().unwrap_or(0) as usize;
    let dim = shape[1].as_u64().unwrap_or(0) as usize;
    let offsets = emb
        .get("data_offsets")
        .and_then(|v| v.as_array())
        .ok_or_else(|| "missing data_offsets".to_string())?;
    let off_start = offsets.first().and_then(|v| v.as_u64()).unwrap_or(0) as usize;
    let off_end = offsets.get(1).and_then(|v| v.as_u64()).unwrap_or(0) as usize;
    let slice_start = data_start + off_start;
    let slice_end = data_start + off_end;
    if slice_end > bytes.len() || slice_end < slice_start {
        return Err("safetensors tensor offsets out of bounds".into());
    }
    let raw = &bytes[slice_start..slice_end];
    if raw.len() != rows * dim * 4 {
        return Err("safetensors byte size mismatch".into());
    }
    let mut weights = Vec::with_capacity(rows * dim);
    for chunk in raw.as_chunks::<4>().0 {
        weights.push(f32::from_le_bytes(*chunk));
    }
    Ok((rows, dim, weights))
}

pub struct Model2VecManager {
    model_dir: PathBuf,
    loaded: RwLock<Option<Arc<StaticEmbedder>>>,
    downloading: AtomicBool,
    last_error: RwLock<Option<String>>,
}

impl Model2VecManager {
    pub fn new(data_dir: &Path) -> Self {
        Self {
            model_dir: data_dir.join("models").join(MODEL_NAME),
            loaded: RwLock::new(None),
            downloading: AtomicBool::new(false),
            last_error: RwLock::new(None),
        }
    }

    pub fn is_downloaded(&self) -> bool {
        self.model_dir.join("vocab.txt").is_file()
            && self.model_dir.join("model.safetensors").is_file()
    }

    pub fn disk_size_bytes(&self) -> u64 {
        let a = fs::metadata(self.model_dir.join("vocab.txt"))
            .map(|m| m.len())
            .unwrap_or(0);
        let b = fs::metadata(self.model_dir.join("model.safetensors"))
            .map(|m| m.len())
            .unwrap_or(0);
        a + b
    }

    pub fn status(&self) -> SemanticModelStatus {
        let loaded = self
            .loaded
            .read()
            .ok()
            .map(|g| g.is_some())
            .unwrap_or(false);
        let downloaded = self.is_downloaded();
        let error = self.last_error.read().ok().and_then(|g| g.clone());
        SemanticModelStatus {
            model_name: MODEL_NAME.to_string(),
            ready: loaded || downloaded,
            downloaded,
            downloading: self.downloading.load(Ordering::Relaxed),
            size_bytes: self.disk_size_bytes(),
            error,
        }
    }

    /// Non-blocking: loads from disk if already downloaded; never waits on network.
    pub fn get_if_ready(&self) -> Option<Arc<StaticEmbedder>> {
        if let Ok(guard) = self.loaded.read() {
            if let Some(m) = guard.as_ref() {
                return Some(Arc::clone(m));
            }
        }
        if !self.is_downloaded() {
            return None;
        }
        match StaticEmbedder::load_from_dir(&self.model_dir) {
            Ok(model) => {
                let arc = Arc::new(model);
                if let Ok(mut guard) = self.loaded.write() {
                    *guard = Some(Arc::clone(&arc));
                }
                Some(arc)
            }
            Err(e) => {
                tracing::warn!("failed loading local potion-base-8M model: {e}");
                if let Ok(mut err) = self.last_error.write() {
                    *err = Some(e);
                }
                None
            }
        }
    }

    /// Non-blocking async loader: reads the ~29MB safetensors matrix on a blocking pool thread.
    pub async fn get_if_ready_async(self: &Arc<Self>) -> Option<Arc<StaticEmbedder>> {
        if let Ok(guard) = self.loaded.read() {
            if let Some(m) = guard.as_ref() {
                return Some(Arc::clone(m));
            }
        }
        if !self.is_downloaded() {
            return None;
        }
        let mgr = Arc::clone(self);
        tokio::task::spawn_blocking(move || mgr.get_if_ready())
            .await
            .ok()
            .flatten()
    }

    /// Triggers an idempotent background download of potion-base-8M (~29 MB total).
    pub fn ensure_background_download(self: &Arc<Self>, http: reqwest::Client) {
        if self.is_downloaded() {
            if self
                .loaded
                .read()
                .ok()
                .map(|g| g.is_some())
                .unwrap_or(false)
            {
                return;
            }
            let mgr = Arc::clone(self);
            tokio::task::spawn_blocking(move || {
                let _ = mgr.get_if_ready();
            });
            return;
        }
        if self
            .downloading
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            return;
        }
        let mgr = Arc::clone(self);
        tokio::spawn(async move {
            let res = mgr.download_files(&http).await;
            match res {
                Ok(()) => {
                    if let Ok(mut err) = mgr.last_error.write() {
                        *err = None;
                    }
                    let _ = mgr.get_if_ready();
                    tracing::info!("local semantic model {MODEL_NAME} ready");
                }
                Err(e) => {
                    tracing::warn!("semantic model download failed (using Tier 1 fallback): {e}");
                    if let Ok(mut err) = mgr.last_error.write() {
                        *err = Some(e);
                    }
                }
            }
            mgr.downloading.store(false, Ordering::SeqCst);
        });
    }

    /// Explicit awaitable download (used from Settings button).
    pub async fn download_now(
        self: &Arc<Self>,
        http: &reqwest::Client,
    ) -> Result<SemanticModelStatus, String> {
        if self.is_downloaded() {
            let _ = self.get_if_ready();
            return Ok(self.status());
        }
        if self
            .downloading
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            return Ok(self.status());
        }
        let res = self.download_files(http).await;
        self.downloading.store(false, Ordering::SeqCst);
        match res {
            Ok(()) => {
                if let Ok(mut err) = self.last_error.write() {
                    *err = None;
                }
                let _ = self.get_if_ready();
                Ok(self.status())
            }
            Err(e) => {
                if let Ok(mut err) = self.last_error.write() {
                    *err = Some(e.clone());
                }
                Err(e)
            }
        }
    }

    async fn download_files(&self, http: &reqwest::Client) -> Result<(), String> {
        fs::create_dir_all(&self.model_dir).map_err(|e| format!("cannot create model dir: {e}"))?;
        download_atomic(http, VOCAB_URL, &self.model_dir.join("vocab.txt")).await?;
        download_atomic(http, WEIGHTS_URL, &self.model_dir.join("model.safetensors")).await?;
        Ok(())
    }
}

async fn download_atomic(http: &reqwest::Client, url: &str, dest: &Path) -> Result<(), String> {
    if dest.is_file() {
        return Ok(());
    }
    let resp = http
        .get(url)
        .header(reqwest::header::USER_AGENT, "MirrorDesktop/0.1")
        .send()
        .await
        .map_err(|e| format!("download error ({url}): {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {} downloading {url}", resp.status()));
    }
    let part = dest.with_extension("part");
    let mut file =
        fs::File::create(&part).map_err(|e| format!("cannot create {}: {e}", part.display()))?;
    let mut stream = resp.bytes_stream();
    while let Some(chunk) = stream.next().await {
        let bytes = chunk.map_err(|e| format!("stream read failed: {e}"))?;
        file.write_all(&bytes)
            .map_err(|e| format!("write failed: {e}"))?;
    }
    file.flush().map_err(|e| format!("flush failed: {e}"))?;
    drop(file);
    fs::rename(&part, dest).map_err(|e| format!("rename failed: {e}"))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_synthetic_safetensors(rows: usize, dim: usize, values: &[f32]) -> Vec<f32> {
        assert_eq!(values.len(), rows * dim);
        values.to_vec()
    }

    fn build_safetensors_bytes(rows: usize, dim: usize, values: &[f32]) -> Vec<u8> {
        let byte_len = rows * dim * 4;
        let header = format!(
            r#"{{"embeddings":{{"dtype":"F32","shape":[{rows},{dim}],"data_offsets":[0,{byte_len}]}}}}"#
        );
        let hbytes = header.as_bytes();
        let mut out = Vec::with_capacity(8 + hbytes.len() + byte_len);
        out.extend_from_slice(&(hbytes.len() as u64).to_le_bytes());
        out.extend_from_slice(hbytes);
        for &v in values {
            out.extend_from_slice(&v.to_le_bytes());
        }
        out
    }

    #[test]
    fn test_safetensors_and_wordpiece_embedding() {
        let vocab = "[PAD]\n[UNK]\n[CLS]\n[SEP]\n[MASK]\nhorror\nsuspense\n##ful\ncomedy\n";
        let weights = make_synthetic_safetensors(
            9,
            2,
            &[
                0.0, 0.0, // [PAD]
                0.0, 0.0, // [UNK]
                0.0, 0.0, // [CLS]
                0.0, 0.0, // [SEP]
                0.0, 0.0, // [MASK]
                1.0, 0.0, // horror
                0.9, 0.1, // suspense
                0.8, 0.2, // ##ful
                0.0, 1.0, // comedy
            ],
        );
        let raw = build_safetensors_bytes(9, 2, &weights);
        let emb = StaticEmbedder::from_parts(vocab, &raw).expect("load synthetic embedder");

        let v1 = emb.embed("Horror suspenseful!").expect("embed v1");
        let v2 = emb.embed("suspense horror").expect("embed v2");
        let v3 = emb.embed("comedy").expect("embed v3");

        assert!(cosine_sim(&v1, &v2) > 0.98);
        assert!(cosine_sim(&v1, &v3) < 0.35);
    }
}
