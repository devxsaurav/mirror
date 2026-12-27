//! Isolated, credential-free avatar previews. Only the thumbnail is persisted.
use base64::{engine::general_purpose::STANDARD, Engine};
use image::{ImageFormat, ImageReader};
use reqwest::{Client, Url};
use std::{io::Cursor, net::IpAddr, time::Duration};

const LIMIT: usize = 4 * 1024 * 1024;
const INVALID: &str = "Choose a static JPEG, PNG or WebP up to 4 MB and 4096 × 4096.";
const NETWORK: &str = "Could not load image. Check the link or choose a preset.";

fn public(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v) => !matches!(
            v.octets(),
            [0 | 10 | 127 | 224..=255, ..]
                | [100, 64..=127, ..]
                | [169, 254, ..]
                | [172, 16..=31, ..]
                | [192, 0 | 168, ..]
                | [192, 88, 99, _]
                | [198, 18 | 19, ..]
                | [198, 51, 100, _]
                | [203, 0, 113, _]
        ),
        IpAddr::V6(v) => {
            matches!(v.segments()[0], 0x2000..=0x3fff)
                && !matches!(
                    v.segments(),
                    [0x2001, 0..=0x1ff | 0xdb8, ..] | [0x2002 | 0x3fff, ..]
                )
        }
    }
}

async fn fetch(mut url: Url) -> Result<Vec<u8>, &'static str> {
    for _ in 0..4 {
        if url.scheme() != "https" || !url.username().is_empty() || url.password().is_some() {
            return Err("Use a public HTTPS link without credentials.");
        }
        let host = url.domain().ok_or(NETWORK)?;
        let addresses: Vec<_> =
            tokio::net::lookup_host((host, url.port_or_known_default().ok_or(NETWORK)?))
                .await
                .map_err(|_| NETWORK)?
                .collect();
        if addresses.is_empty() || addresses.iter().any(|a| !public(a.ip())) {
            return Err(NETWORK);
        }
        // Pin checked DNS answers for this hop, including after redirects.
        let client = Client::builder()
            .no_proxy()
            .redirect(reqwest::redirect::Policy::none())
            .resolve_to_addrs(host, &addresses)
            .build()
            .map_err(|_| NETWORK)?;
        let mut response = client.get(url.clone()).send().await.map_err(|_| NETWORK)?;
        if response.status().is_redirection() {
            let next = response
                .headers()
                .get("location")
                .and_then(|v| v.to_str().ok())
                .ok_or(NETWORK)?;
            url = url.join(next).map_err(|_| NETWORK)?;
            continue;
        }
        if !response.status().is_success() {
            return Err(NETWORK);
        }
        let mut bytes = Vec::new();
        while let Some(chunk) = response.chunk().await.map_err(|_| NETWORK)? {
            if bytes.len() + chunk.len() > LIMIT {
                return Err(INVALID);
            }
            bytes.extend_from_slice(&chunk);
        }
        return Ok(bytes);
    }
    Err(NETWORK)
}

fn thumbnail(bytes: &[u8]) -> Result<String, &'static str> {
    let format = image::guess_format(bytes).map_err(|_| INVALID)?;
    match format {
        ImageFormat::Png if !bytes.windows(4).any(|s| s == b"acTL") => (),
        ImageFormat::WebP if !bytes.windows(4).any(|s| s == b"ANIM") => (),
        ImageFormat::Jpeg => (),
        _ => return Err(INVALID),
    }
    let mut reader = ImageReader::with_format(Cursor::new(bytes), format);
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(4096);
    limits.max_image_height = Some(4096);
    limits.max_alloc = Some(96 * 1024 * 1024);
    reader.limits(limits);
    // Crop before scaling so a 4096 × 1 input cannot allocate a huge intermediate.
    let decoded = reader.decode().map_err(|_| INVALID)?;
    let side = decoded.width().min(decoded.height());
    let img = decoded
        .crop_imm(
            (decoded.width() - side) / 2,
            (decoded.height() - side) / 2,
            side,
            side,
        )
        .resize_exact(192, 192, image::imageops::FilterType::Triangle)
        .to_rgb8();
    let mut out = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, 86)
        .encode_image(&img)
        .map_err(|_| INVALID)?;
    Ok(format!("data:image/jpeg;base64,{}", STANDARD.encode(out)))
}

pub async fn preview(url: String) -> Result<String, String> {
    let parsed = Url::parse(url.trim()).map_err(|_| NETWORK)?;
    let bytes = tokio::time::timeout(Duration::from_secs(10), fetch(parsed))
        .await
        .map_err(|_| NETWORK)??;
    Ok(tokio::task::spawn_blocking(move || thumbnail(&bytes))
        .await
        .map_err(|_| INVALID)??)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn unsafe_links_fail_before_fetch() {
        for link in [
            "file:///tmp/avatar",
            "http://example.org",
            "https://user:pass@example.org",
            "https://127.0.0.1",
            "https://[::1]",
        ] {
            assert!(preview(link.into()).await.is_err());
        }
    }

    #[test]
    fn restricted_addresses() {
        for ip in [
            "127.0.0.1",
            "169.254.169.254",
            "10.1.2.3",
            "100.64.0.1",
            "::1",
            "::ffff:127.0.0.1",
            "fd00::1",
            "fe80::1",
            "2002:7f00:1::",
        ] {
            assert!(!public(ip.parse().unwrap()));
        }
        assert!(public("8.8.8.8".parse().unwrap()));
    }
    #[test]
    fn crop_and_limits() {
        for width in [1, 320, 4097] {
            let mut png = Cursor::new(Vec::new());
            image::RgbImage::new(width, 120)
                .write_to(&mut png, ImageFormat::Png)
                .unwrap();
            let result = thumbnail(png.get_ref());
            if width > 4096 {
                assert!(result.is_err());
                continue;
            }
            let jpeg = STANDARD
                .decode(result.unwrap().split_once(',').unwrap().1)
                .unwrap();
            assert_eq!(
                image::load_from_memory(&jpeg)
                    .unwrap()
                    .to_rgb8()
                    .dimensions(),
                (192, 192)
            );
        }
    }
}
