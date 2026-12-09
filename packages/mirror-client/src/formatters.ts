import type { ActivePlaybackTarget, CastPlayRequest } from "./types.ts";

const PROXY_IMG_CACHE = new Map<string, string>();
const PROXY_IMG_CACHE_MAX = 1500;
const BASE64URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

function utf8ToBytes(input: string): Uint8Array {
  const out: number[] = [];
  for (let i = 0; i < input.length; i++) {
    let cp = input.charCodeAt(i);
    if (cp >= 0xd800 && cp <= 0xdbff && i + 1 < input.length) {
      const low = input.charCodeAt(i + 1);
      if (low >= 0xdc00 && low <= 0xdfff) {
        cp = 0x10000 + ((cp - 0xd800) << 10) + (low - 0xdc00);
        i++;
      }
    }
    if (cp < 0x80) {
      out.push(cp);
    } else if (cp < 0x800) {
      out.push(0xc0 | (cp >> 6), 0x80 | (cp & 0x3f));
    } else if (cp < 0x10000) {
      out.push(0xe0 | (cp >> 12), 0x80 | ((cp >> 6) & 0x3f), 0x80 | (cp & 0x3f));
    } else {
      out.push(
        0xf0 | (cp >> 18),
        0x80 | ((cp >> 12) & 0x3f),
        0x80 | ((cp >> 6) & 0x3f),
        0x80 | (cp & 0x3f),
      );
    }
  }
  return new Uint8Array(out);
}

/**
 * Pure platform-neutral UTF-8 to URL-safe Base64 (no padding) encoder.
 * Works identically across browser, WKWebView, Node, and Vitest without `window.btoa` or `TextEncoder`.
 */
export function encodeBase64Url(input: string): string {
  const bytes = utf8ToBytes(input);
  let out = "";
  let i = 0;
  for (; i + 2 < bytes.length; i += 3) {
    const n = (bytes[i] << 16) | (bytes[i + 1] << 8) | bytes[i + 2];
    out +=
      BASE64URL_ALPHABET[(n >>> 18) & 63] +
      BASE64URL_ALPHABET[(n >>> 12) & 63] +
      BASE64URL_ALPHABET[(n >>> 6) & 63] +
      BASE64URL_ALPHABET[n & 63];
  }
  const rem = bytes.length - i;
  if (rem === 1) {
    const n = bytes[i] << 16;
    out += BASE64URL_ALPHABET[(n >>> 18) & 63] + BASE64URL_ALPHABET[(n >>> 12) & 63];
  } else if (rem === 2) {
    const n = (bytes[i] << 16) | (bytes[i + 1] << 8);
    out +=
      BASE64URL_ALPHABET[(n >>> 18) & 63] +
      BASE64URL_ALPHABET[(n >>> 12) & 63] +
      BASE64URL_ALPHABET[(n >>> 6) & 63];
  }
  return out;
}

export function clearProxyImgCache(): void {
  PROXY_IMG_CACHE.clear();
}

export function proxyImg(proxyBaseUrl: string, rawUrl: string): string {
  if (!rawUrl) return "";
  if (rawUrl.startsWith("http://127.0.0.1")) return rawUrl;
  if (!proxyBaseUrl) return rawUrl;
  const cacheKey = `${proxyBaseUrl}\0${rawUrl}`;
  const hit = PROXY_IMG_CACHE.get(cacheKey);
  if (hit !== undefined) return hit;
  const url = `${proxyBaseUrl}/img?u=${encodeBase64Url(rawUrl)}`;
  if (PROXY_IMG_CACHE.size >= PROXY_IMG_CACHE_MAX) {
    PROXY_IMG_CACHE.clear();
  }
  PROXY_IMG_CACHE.set(cacheKey, url);
  return url;
}

export function formatTime(sec: number): string {
  if (!Number.isFinite(sec) || sec < 0) return "0:00";
  const total = Math.floor(sec);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const pad = (n: number) => String(n).padStart(2, "0");
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${m}:${pad(s)}`;
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return "0 B";
  if (bytes < 1024) return `${Math.round(bytes)} B`;
  const units = ["KB", "MB", "GB", "TB"];
  let v = bytes / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v.toFixed(v >= 10 ? 1 : 2)} ${units[i]}`;
}

export function parseRuntimeSeconds(runtime: string): number {
  if (!runtime) return 3600;
  let total = 0;
  const h = runtime.match(/(\d+)\s*h/i);
  const m = runtime.match(/(\d+)\s*m/i);
  if (h) total += parseInt(h[1], 10) * 3600;
  if (m) total += parseInt(m[1], 10) * 60;
  return total > 0 ? total : 3600;
}

export function buildCastPlayRequest(
  target: ActivePlaybackTarget,
  positionSecOverride?: number,
  trackOverride?: { audioLang?: string; subtitleLang?: string },
): CastPlayRequest {
  const m = target.epLabel.match(/S(\d+)\s*(?:·\s*)?E(\d+)/i);
  const seasonNum = m ? parseInt(m[1], 10) : 0;
  const episodeNum = m ? parseInt(m[2], 10) : 0;
  const isSeries = Boolean(target.seasonId || m || target.contentId !== target.titleId);
  const posSec = Math.max(0, positionSecOverride ?? target.startSec ?? 0);
  const audioLang =
    trackOverride?.audioLang !== undefined
      ? trackOverride.audioLang
      : (target.trackPref?.audioLang ?? "");
  const subtitleLang =
    trackOverride?.subtitleLang !== undefined
      ? trackOverride.subtitleLang
      : (target.trackPref?.subLang ?? "");
  return {
    ott: target.ott,
    titleId: target.titleId,
    title: target.title,
    isSeries,
    poster: target.poster,
    backdrop: target.backdrop,
    contentId: target.contentId,
    seasonId: target.seasonId,
    seasonNum,
    episodeNum,
    episodeTitle: target.epTitle,
    stillUrl: target.backdrop || target.poster,
    positionMs: Math.round(posSec * 1000),
    audioLang,
    subtitleLang,
  };
}
