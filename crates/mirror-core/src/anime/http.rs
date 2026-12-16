use std::collections::HashMap;
use std::time::Duration;

use reqwest::header::{HeaderMap, HeaderName, HeaderValue, ACCEPT, CONTENT_TYPE, SET_COOKIE, USER_AGENT};
use reqwest::{Client, Method};
use serde::de::DeserializeOwned;
use serde::Serialize;

use super::types::AnimeError;

pub const USER_AGENT_STR: &str =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36";

pub const MAX_RESPONSE_BYTES: usize = 8 * 1024 * 1024;
const GET_ATTEMPT_TIMEOUT: Duration = Duration::from_secs(8);

pub fn build_http_client() -> Client {
    Client::builder()
        .timeout(Duration::from_secs(15))
        .connect_timeout(Duration::from_secs(8))
        .pool_max_idle_per_host(8)
        .build()
        .expect("failed to build anime reqwest client")
}

/// Performs an HTTP request with a strict 8 MiB response size bound.
/// For `GET` requests, each attempt has an 8s timeout and performs one bounded retry
/// on network errors or 5xx responses (never retrying permanent 4xx errors).
pub async fn request_bytes(
    client: &Client,
    method: Method,
    target: &str,
    json_body: Option<&serde_json::Value>,
    headers: Option<&HashMap<String, String>>,
) -> Result<Vec<u8>, AnimeError> {
    let first = request_once(client, method.clone(), target, json_body, headers, None).await;
    if first.is_ok() || method != Method::GET {
        return first;
    }
    if let Err(AnimeError::UpstreamStatus(code)) = &first {
        if *code < 500 {
            return first;
        }
    }
    request_once(client, method, target, json_body, headers, None).await
}

pub async fn request_bytes_timeout(
    client: &Client,
    method: Method,
    target: &str,
    json_body: Option<&serde_json::Value>,
    headers: Option<&HashMap<String, String>>,
    timeout: Duration,
) -> Result<Vec<u8>, AnimeError> {
    request_once(client, method, target, json_body, headers, Some(timeout)).await
}

async fn request_once(
    client: &Client,
    method: Method,
    target: &str,
    json_body: Option<&serde_json::Value>,
    headers: Option<&HashMap<String, String>>,
    timeout_override: Option<Duration>,
) -> Result<Vec<u8>, AnimeError> {
    let mut req = client.request(method.clone(), target);
    if let Some(dur) = timeout_override {
        req = req.timeout(dur);
    } else if method == Method::GET {
        req = req.timeout(GET_ATTEMPT_TIMEOUT);
    }

    let mut hdrs = HeaderMap::new();
    hdrs.insert(USER_AGENT, HeaderValue::from_static(USER_AGENT_STR));
    if json_body.is_some() {
        hdrs.insert(CONTENT_TYPE, HeaderValue::from_static("application/json"));
    }
    if let Some(extra) = headers {
        for (k, v) in extra {
            if let (Ok(name), Ok(val)) = (
                HeaderName::from_bytes(k.trim().as_bytes()),
                HeaderValue::from_str(v),
            ) {
                hdrs.insert(name, val);
            }
        }
    }
    req = req.headers(hdrs);

    if let Some(body) = json_body {
        let bytes = serde_json::to_vec(body)
            .map_err(|e| AnimeError::Upstream(format!("json encode: {e}")))?;
        req = req.body(bytes);
    }

    let mut resp = req
        .send()
        .await
        .map_err(|e| AnimeError::Upstream(e.to_string()))?;

    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(AnimeError::UpstreamStatus(status));
    }

    read_bounded_body(&mut resp).await
}

pub async fn read_bounded_body(resp: &mut reqwest::Response) -> Result<Vec<u8>, AnimeError> {
    let mut buf = Vec::new();
    while let Some(chunk) = resp
        .chunk()
        .await
        .map_err(|e| AnimeError::Upstream(e.to_string()))?
    {
        if buf.len().saturating_add(chunk.len()) > MAX_RESPONSE_BYTES {
            return Err(AnimeError::Upstream("upstream response too large".into()));
        }
        buf.extend_from_slice(&chunk);
    }
    Ok(buf)
}

pub async fn get_json<T: DeserializeOwned>(client: &Client, target: &str) -> Result<T, AnimeError> {
    let bytes = request_bytes(client, Method::GET, target, None, None).await?;
    serde_json::from_slice(&bytes).map_err(|e| AnimeError::Upstream(format!("json decode: {e}")))
}

pub async fn get_json_with_headers<T: DeserializeOwned>(
    client: &Client,
    target: &str,
    headers: &HashMap<String, String>,
) -> Result<T, AnimeError> {
    let bytes = request_bytes(client, Method::GET, target, None, Some(headers)).await?;
    serde_json::from_slice(&bytes).map_err(|e| AnimeError::Upstream(format!("json decode: {e}")))
}

pub async fn post_json<B: Serialize, T: DeserializeOwned>(
    client: &Client,
    target: &str,
    body: &B,
    headers: Option<&HashMap<String, String>>,
) -> Result<T, AnimeError> {
    let val = serde_json::to_value(body)
        .map_err(|e| AnimeError::Upstream(format!("json encode: {e}")))?;
    let mut merged = headers.cloned().unwrap_or_default();
    merged
        .entry("Accept".to_string())
        .or_insert_with(|| "application/json".to_string());
    let bytes = request_bytes(client, Method::POST, target, Some(&val), Some(&merged)).await?;
    serde_json::from_slice(&bytes).map_err(|e| AnimeError::Upstream(format!("json decode: {e}")))
}

pub async fn post_form(
    client: &Client,
    target: &str,
    form_body: &str,
    referer: &str,
) -> Result<Vec<u8>, AnimeError> {
    let origin = referer.trim_end_matches('/');
    let mut hdrs = HeaderMap::new();
    hdrs.insert(USER_AGENT, HeaderValue::from_static(USER_AGENT_STR));
    hdrs.insert(
        ACCEPT,
        HeaderValue::from_static("application/json, text/plain, */*"),
    );
    hdrs.insert(
        CONTENT_TYPE,
        HeaderValue::from_static("application/x-www-form-urlencoded; charset=UTF-8"),
    );
    hdrs.insert(
        HeaderName::from_static("x-requested-with"),
        HeaderValue::from_static("XMLHttpRequest"),
    );
    if let Ok(v) = HeaderValue::from_str(origin) {
        hdrs.insert(HeaderName::from_static("origin"), v);
    }
    if let Ok(v) = HeaderValue::from_str(referer) {
        hdrs.insert(HeaderName::from_static("referer"), v);
    }

    let mut resp = client
        .post(target)
        .timeout(GET_ATTEMPT_TIMEOUT)
        .headers(hdrs)
        .body(form_body.to_string())
        .send()
        .await
        .map_err(|e| AnimeError::Upstream(e.to_string()))?;

    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(AnimeError::UpstreamStatus(status));
    }
    read_bounded_body(&mut resp).await
}

/// Fetches a page and returns `(body_bytes, cookie_map)` parsed from `Set-Cookie` headers.
pub async fn get_with_cookies(
    client: &Client,
    target: &str,
) -> Result<(Vec<u8>, HashMap<String, String>), AnimeError> {
    let mut resp = client
        .get(target)
        .timeout(GET_ATTEMPT_TIMEOUT)
        .header(USER_AGENT, USER_AGENT_STR)
        .send()
        .await
        .map_err(|e| AnimeError::Upstream(e.to_string()))?;

    let status = resp.status().as_u16();
    if !(200..300).contains(&status) {
        return Err(AnimeError::UpstreamStatus(status));
    }

    let mut cookies = HashMap::new();
    for val in resp.headers().get_all(SET_COOKIE) {
        if let Ok(raw) = val.to_str() {
            if let Some(pair) = raw.split(';').next() {
                if let Some((k, v)) = pair.split_once('=') {
                    cookies.insert(k.trim().to_string(), v.trim().to_string());
                }
            }
        }
    }

    let body = read_bounded_body(&mut resp).await?;
    Ok((body, cookies))
}
