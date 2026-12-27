/**
 * Warms the local proxy cache with the first HLS segment of the next episode.
 * Only plain GETs against the local proxy: the proxy caches complete responses.
 */

const MAX_PLAYLIST_BYTES = 1024 * 1024;
const MAX_SEGMENT_BYTES = 8 * 1024 * 1024;
const MIN_BUFFER_AHEAD_SEC = 20;
/** Matches hls.js `abrEwmaDefaultEstimate` and its bandwidth safety factor. */
const STARTUP_BITRATE = 1_500_000 * 0.95;

type BufferState = Pick<HTMLVideoElement, "currentTime" | "duration" | "readyState"> & {
  buffered: Pick<TimeRanges, "length" | "start" | "end">;
};

export function isBufferHealthy(video: BufferState): boolean {
  const { currentTime, duration, readyState, buffered } = video;
  if (readyState < 3 || !Number.isFinite(duration) || duration <= 0) return false;
  for (let i = 0; i < buffered.length; i++) {
    if (buffered.start(i) <= currentTime + 0.5 && buffered.end(i) >= currentTime) {
      const end = buffered.end(i);
      return end >= duration - 1 || end - currentTime >= MIN_BUFFER_AHEAD_SEC;
    }
  }
  return false;
}

export function isDataSaverOn(nav: unknown): boolean {
  const connection = (nav as { connection?: { saveData?: boolean; effectiveType?: string } })
    ?.connection;
  return Boolean(connection?.saveData) || /2g/.test(connection?.effectiveType ?? "");
}

/**
 * Picks the variant the next player will start on. `height` is the saved manual
 * quality (0 = auto). Returns null when that manual quality is not offered.
 */
export function selectPreloadVariant(playlist: string, height: number): string | null {
  const variants: { uri: string; height: number; bandwidth: number }[] = [];
  const lines = playlist.split("\n").map((l) => l.trim());
  lines.forEach((line, i) => {
    if (!line.startsWith("#EXT-X-STREAM-INF:")) return;
    const uri = lines.slice(i + 1).find((l) => l && !l.startsWith("#"));
    if (!uri) return;
    variants.push({
      uri,
      height: Number(/RESOLUTION=\d+x(\d+)/.exec(line)?.[1] ?? 0),
      bandwidth: Number(/[:,]BANDWIDTH=(\d+)/.exec(line)?.[1] ?? 0),
    });
  });
  if (height > 0) return variants.find((v) => v.height === height)?.uri ?? null;
  variants.sort((a, b) => a.bandwidth - b.bandwidth);
  const fitting = variants.filter((v) => v.bandwidth <= STARTUP_BITRATE);
  return (fitting[fitting.length - 1] ?? variants[0])?.uri ?? null;
}

export interface PreloadFirstSegmentParams {
  masterUrl: string;
  proxyBaseUrl: string;
  height: number;
  signal: AbortSignal;
  fetchImpl?: (url: string, init?: RequestInit) => Promise<Response>;
}

/** Resolves true once the first segment (and init segment, if any) was fully read. */
export async function preloadFirstSegment({
  masterUrl,
  proxyBaseUrl,
  height,
  signal,
  fetchImpl = (url, init) => fetch(url, init),
}: PreloadFirstSegmentParams): Promise<boolean> {
  const localUrl = (raw: string, base: string): string | null => {
    try {
      const url = new URL(raw, base);
      const proxy = new URL(proxyBaseUrl);
      const loopback = url.hostname === "127.0.0.1" || url.hostname === "localhost";
      return loopback && url.origin === proxy.origin ? url.href : null;
    } catch {
      return null;
    }
  };

  /** Reads the whole body, giving up (and cancelling) past `limit`. */
  const get = async (url: string, limit: number, keep: boolean): Promise<string | null> => {
    if (signal.aborted) return null;
    const res = await fetchImpl(url, { signal });
    if (res.status !== 200 || !res.body) return null;
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let size = 0;
    let text = "";
    for (;;) {
      const { done, value } = await reader.read();
      if (signal.aborted) break;
      if (done) return text + decoder.decode();
      size += value.byteLength;
      if (size > limit) break;
      if (keep) text += decoder.decode(value, { stream: true });
    }
    await reader.cancel().catch(() => {});
    return null;
  };

  try {
    let url = localUrl(masterUrl, proxyBaseUrl);
    if (!url) return false;
    let playlist = await get(url, MAX_PLAYLIST_BYTES, true);
    if (!playlist?.startsWith("#EXTM3U")) return false;

    if (playlist.includes("#EXT-X-STREAM-INF:")) {
      const variant = selectPreloadVariant(playlist, height);
      url = variant ? localUrl(variant, url) : null;
      if (!url) return false;
      playlist = await get(url, MAX_PLAYLIST_BYTES, true);
      if (!playlist?.startsWith("#EXTM3U")) return false;
    }

    // Live playlists move on; byte ranges would need Range requests.
    if (!playlist.includes("#EXT-X-ENDLIST") || playlist.includes("BYTERANGE")) return false;

    const lines = playlist.split("\n").map((l) => l.trim());
    const info = lines.findIndex((l) => l.startsWith("#EXTINF:"));
    if (info < 0) return false;
    const segment = lines.slice(info + 1).find((l) => l && !l.startsWith("#"));
    const map = lines
      .slice(0, info)
      .find((l) => l.startsWith("#EXT-X-MAP:"));
    const mapUri = map ? /URI="([^"]+)"/.exec(map)?.[1] : undefined;
    if (!segment || (map && !mapUri)) return false;

    const targets = (mapUri ? [mapUri, segment] : [segment]).map((t) => localUrl(t, url as string));
    for (const target of targets) {
      if (!target) return false;
    }
    for (const target of targets) {
      if ((await get(target as string, MAX_SEGMENT_BYTES, false)) === null) return false;
    }
    return true;
  } catch {
    return false;
  }
}
