import {
  formatUpNextEpLabel,
  hasUpNextEpisode,
  proxyImg,
  type ActivePlaybackTarget,
  type AppSettings,
  type OpenNativePlayerRequest,
  type PlayNativeRequest,
  type WatchProgress,
} from "@mirror/client";

export type MobileTab = "home" | "search" | "downloads" | "settings";

/** Regular-width threshold matching iPad split/sidebar ergonomics (768pt). */
export const REGULAR_WIDTH_MIN_PX = 768;

/** Returns true when the viewport should render the iPad sidebar + split-pane shell. */
export function isRegularWidth(widthPx: number): boolean {
  return Number.isFinite(widthPx) && widthPx >= REGULAR_WIDTH_MIN_PX;
}

/** Responsive grid column count for Search & Watchlist poster grids across iPhone and iPad. */
export function getPosterGridColumns(widthPx: number, splitPaneOpen = false): number {
  const effective = splitPaneOpen && isRegularWidth(widthPx) ? widthPx * 0.52 : widthPx;
  if (effective >= 1100) return 5;
  if (effective >= 820) return 4;
  if (effective >= 520) return 3;
  return 2;
}

/**
 * Returns the local proxy HLS master playlist URL for an offline HLS-segments download.
 * Uses the `.m3u8` suffix so iOS AVPlayer reliably recognizes the HLS content type.
 */
export function getOfflineHlsPlaybackUrl(proxyBaseUrl: string, downloadId: string): string {
  const base = proxyBaseUrl.replace(/\/+$/, "");
  return `${base}/offline/${encodeURIComponent(downloadId)}/master.m3u8`;
}

export function formatPlaybackSubtitle(target: ActivePlaybackTarget): string {
  const parts = [target.epLabel, target.epTitle].map((s) => s.trim()).filter(Boolean);
  return parts.join(" — ");
}

/**
 * Builds the `PlayNativeRequest` sent to the iOS Rust `play_native` command so Rust resolves
 * resume state, online/offline proxy HLS URLs, track preferences, and launches AVPlayer.
 */
export function buildPlayNativeRequest(
  target: ActivePlaybackTarget,
  settings: AppSettings,
  offlineDownloadId?: string,
): PlayNativeRequest {
  return {
    ott: target.ott,
    titleId: target.titleId,
    contentId: target.contentId,
    seasonId: target.seasonId,
    title: target.title,
    epLabel: target.epLabel,
    epTitle: target.epTitle,
    poster: target.poster,
    backdrop: target.backdrop,
    startMs: Math.max(0, Math.round((target.startSec || 0) * 1000)),
    offlineDownloadId: offlineDownloadId ?? target.offlineDownloadId ?? null,
    preferredAudioLang: target.trackPref?.audioLang ?? settings.defaultAudioLang ?? "en",
    preferredSubLang: target.trackPref?.subLang ?? settings.defaultSubLang ?? "en",
  };
}

/**
 * Builds the `OpenNativePlayerRequest` sent to `tauri-plugin-mirror-player` so AVPlayer
 * starts at the exact resume position with the user's preferred audio/subtitle languages
 * and Rust can persist progress + resolve Up Next in the background.
 */
export function buildNativePlayerRequest(
  target: ActivePlaybackTarget,
  streamUrl: string,
  proxyBaseUrl: string,
  settings: AppSettings,
): OpenNativePlayerRequest {
  const preferredAudioLang = target.trackPref?.audioLang ?? settings.defaultAudioLang ?? "en";
  const preferredSubLang = target.trackPref?.subLang ?? settings.defaultSubLang ?? "en";
  const artworkRaw = target.poster || target.backdrop;
  const artworkUrl = artworkRaw ? proxyImg(proxyBaseUrl, artworkRaw) : null;

  return {
    url: streamUrl,
    startMs: Math.max(0, Math.round((target.startSec || 0) * 1000)),
    title: target.title,
    subtitle: formatPlaybackSubtitle(target),
    artworkUrl,
    preferredAudioLang,
    preferredSubLang,
    context: {
      ott: target.ott,
      titleId: target.titleId,
      contentId: target.contentId,
      seasonId: target.seasonId,
      title: target.title,
      epLabel: target.epLabel,
      epTitle: target.epTitle,
      poster: target.poster,
      backdrop: target.backdrop,
    },
  };
}

/**
 * Resolves the next episode to queue after native playback finishes, checking either
 * the explicit `target.nextEpisode` (e.g. from Detail episode queue or offline sibling list)
 * or the freshly resolved Up Next columns persisted in `continueWatching`.
 */
export function resolveNextEpisodeAfterEnd(
  finishedTarget: ActivePlaybackTarget,
  continueWatching: WatchProgress[],
  offlineByContentKey?: Map<string, string>,
): ActivePlaybackTarget | null {
  if (finishedTarget.nextEpisode) {
    const next = finishedTarget.nextEpisode;
    const offlineDownloadId = offlineByContentKey?.get(`${finishedTarget.ott}:${next.contentId}`);
    return {
      ott: finishedTarget.ott,
      titleId: finishedTarget.titleId,
      contentId: next.contentId,
      seasonId: next.seasonId || finishedTarget.seasonId,
      title: finishedTarget.title,
      epLabel: next.epLabel,
      epTitle: next.epTitle,
      poster: finishedTarget.poster,
      backdrop: finishedTarget.backdrop,
      startSec: 0,
      offlineDownloadId,
      trackPref: finishedTarget.trackPref,
      skipRange: finishedTarget.skipRange,
    };
  }

  const matched = continueWatching.find(
    (item) =>
      item.ott === finishedTarget.ott &&
      item.titleId === finishedTarget.titleId &&
      hasUpNextEpisode(item),
  );
  if (!matched || !matched.nextContentId) return null;

  const nextId = matched.nextContentId.trim();
  if (!nextId || nextId === finishedTarget.contentId) return null;

  return {
    ott: matched.ott,
    titleId: matched.titleId,
    contentId: nextId,
    seasonId: matched.nextSeasonId || matched.seasonId,
    title: matched.title,
    epLabel: formatUpNextEpLabel(matched),
    epTitle: matched.nextEpisodeTitle || "",
    poster: matched.poster,
    backdrop: matched.nextStillUrl || matched.backdrop || matched.poster,
    startSec: 0,
    offlineDownloadId: offlineByContentKey?.get(`${matched.ott}:${nextId}`),
    trackPref: finishedTarget.trackPref,
    skipRange: finishedTarget.skipRange,
  };
}
