import {
  DEFAULT_ANIME_PROVIDER_OPTIONS,
  formatUpNextEpLabel,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  hasUpNextEpisode,
  isAnimeOtt,
  proxyImg,
  resolveAnimePreferences,
  switchAnimeEpisodeAudio,
  switchAnimeSeasonAudio,
  usesPosterArt,
  type ActivePlaybackTarget,
  type AnimeAudioEdition,
  type AnimeProviderInfo,
  type AppSettings,
  type OpenNativePlayerRequest,
  type PlayNativeRequest,
  type Row,
  type WatchProgress,
} from "@mirror/client";

export type MobileTab = "home" | "explore" | "search" | "downloads" | "settings";

/** Canonical primary tab order shared by the iPhone tab bar, iPad sidebar, and deep links. */
export const PRIMARY_MOBILE_TABS: readonly MobileTab[] = [
  "home",
  "explore",
  "search",
  "downloads",
  "settings",
] as const;

/** Regular-width threshold matching iPad sidebar ergonomics (768pt). */
export const REGULAR_WIDTH_MIN_PX = 768;

/** Minimum height for regular sidebar shell so landscape iPhones stay in compact layout. */
export const REGULAR_HEIGHT_MIN_PX = 500;

/** Minimum width for side-by-side split detail pane (iPad Landscape, 1024pt+). */
export const SPLIT_DETAIL_WIDTH_MIN_PX = 1024;

/** Sidebar width used by AppShell in regular (iPad) layout. */
const REGULAR_SIDEBAR_WIDTH_PX = 224;

/** Minimum visible height needed to comfortably center the OTP modal without keyboard overlap. */
const OTP_CENTER_MIN_HEIGHT_PX = 560;

/** Minimum viewport shrink (px) treated as an open iOS software keyboard. */
const KEYBOARD_OPEN_THRESHOLD_PX = 100;

/**
 * Returns true when the viewport should render the iPad sidebar shell.
 * Requires both width >= 768pt and height >= 500pt (when height is provided) so
 * Face ID iPhones in landscape (812–932×375–430pt) stay in compact layout.
 */
export function isRegularWidth(widthPx: number, heightPx?: number): boolean {
  if (!Number.isFinite(widthPx) || widthPx < REGULAR_WIDTH_MIN_PX) return false;
  if (heightPx !== undefined) {
    return Number.isFinite(heightPx) && heightPx >= REGULAR_HEIGHT_MIN_PX;
  }
  return true;
}

/**
 * Returns true when the viewport has enough room for side-by-side split detail
 * alongside the iPad sidebar (1024pt+ wide and >= 500pt tall).
 * iPad Portrait (768–1023pt) pushes TitleDetailView full-screen instead.
 */
export function isSplitDetailWidth(widthPx: number, heightPx?: number): boolean {
  return isRegularWidth(widthPx, heightPx) && widthPx >= SPLIT_DETAIL_WIDTH_MIN_PX;
}

/**
 * Responsive grid column count for 16:9 landscape poster grids (e.g. Search) across iPhone,
 * iPad (accounting for the 224pt sidebar), and iPad split-pane layouts.
 */
export function getPosterGridColumns(
  widthPx: number,
  splitPaneOpen = false,
  heightPx?: number,
): number {
  const safeWidth = Number.isFinite(widthPx) && widthPx > 0 ? widthPx : 390;
  const regular = isRegularWidth(safeWidth, heightPx);
  const split = splitPaneOpen && isSplitDetailWidth(safeWidth, heightPx);
  const mainWidth = regular
    ? Math.max(320, safeWidth - REGULAR_SIDEBAR_WIDTH_PX)
    : safeWidth;
  const effective = split ? Math.max(340, mainWidth * 0.48) : mainWidth;

  if (effective >= 1120) return 5;
  if (effective >= 820) return 4;
  if (effective >= 580) return 3;
  return 2;
}

export interface VisualViewportSnapshot {
  height: number;
  offsetTop: number;
}

export interface OtpViewportLayout {
  /** Top offset in px matching visualViewport.offsetTop (handles WKWebView scroll shifts). */
  topPx: number;
  /** Visible viewport height in px (shrinks above the iOS software keyboard). */
  heightPx: number;
  /** Estimated software keyboard occlusion in px. */
  keyboardHeightPx: number;
  /** True when the keyboard is open or the visible height is compact/short. */
  isCompact: boolean;
  /** Modal vertical alignment inside the visible overlay (`start` when keyboard open / short). */
  align: "start" | "center";
}

/**
 * Computes the visible overlay bounds and alignment for the iOS OTP modal so it stays strictly
 * within `window.visualViewport` above the iOS software keyboard and never anchors at the bottom.
 */
export function computeOtpViewportLayout(
  layoutHeightPx: number,
  visualViewport?: VisualViewportSnapshot | null,
): OtpViewportLayout {
  const safeLayoutHeight =
    Number.isFinite(layoutHeightPx) && layoutHeightPx > 0 ? Math.round(layoutHeightPx) : 667;

  const hasValidVisualViewport =
    visualViewport != null &&
    Number.isFinite(visualViewport.height) &&
    visualViewport.height > 0;

  const topPx =
    hasValidVisualViewport && Number.isFinite(visualViewport.offsetTop)
      ? Math.max(0, Math.round(visualViewport.offsetTop))
      : 0;
  const heightPx = hasValidVisualViewport
    ? Math.round(visualViewport.height)
    : safeLayoutHeight;
  const keyboardHeightPx = hasValidVisualViewport
    ? Math.max(0, safeLayoutHeight - heightPx)
    : 0;
  const isCompact =
    keyboardHeightPx >= KEYBOARD_OPEN_THRESHOLD_PX || heightPx < OTP_CENTER_MIN_HEIGHT_PX;

  return {
    topPx,
    heightPx,
    keyboardHeightPx,
    isCompact,
    align: isCompact ? "start" : "center",
  };
}

const PORTRAIT_POSTER_PATH_RE =
  /(?:^|\/)(?:poster|hs|pv)\/v\/|\/media\/anime\/cover\/|\/anime\/poster_images\//i;

function decodeProxyUrlParam(rawParam: string): string {
  const trimmed = rawParam.trim();
  if (!trimmed || trimmed.includes("/") || typeof atob !== "function") return trimmed;
  try {
    const normalized = trimmed.replace(/-/g, "+").replace(/_/g, "/");
    const padded = normalized.padEnd(normalized.length + ((4 - (normalized.length % 4)) % 4), "=");
    const decoded = atob(padded);
    if (decoded.startsWith("http://") || decoded.startsWith("https://") || decoded.startsWith("/")) {
      return decoded;
    }
  } catch {
    // Not valid base64url — keep original parameter.
  }
  return trimmed;
}

/**
 * Returns true only when a CDN poster URL explicitly uses a portrait/vertical path
 * (e.g. Netflix `/poster/v/`, Hotstar `/hs/v/166/`, Prime `/pv/v/`).
 * Landscape artwork (`/poster/341/`, `/pv/341/`, `/poster/h/`, `/pv/c/`, `/hs/h/`,
 * TMDB backdrops, and empty/unknown URLs) defaults to false (16:9 landscape) so
 * landscape posters are never cropped into portrait boxes.
 */
export function isPortraitPosterUrl(url: string): boolean {
  const raw = url.trim();
  if (!raw) return false;

  let candidate = raw;
  try {
    const parsed = new URL(raw);
    const proxied = parsed.searchParams.get("u");
    candidate = proxied ? decodeProxyUrlParam(proxied) : parsed.pathname;
  } catch {
    // Relative or template URL — test raw string directly.
  }

  return PORTRAIT_POSTER_PATH_RE.test(candidate);
}

/**
 * Determines whether a Home `MediaRow` should render portrait 2:3 cards. Requires both
 * `row.layout === "v"` and at least one genuine portrait poster URL so landscape CDN URLs
 * are never cropped into a portrait box.
 */
export function isVerticalMediaRow(row: Pick<Row, "layout" | "items">): boolean {
  if (row.layout !== "v") return false;
  return row.items.some((item) => usesPosterArt(item.ott) || isPortraitPosterUrl(item.poster));
}

/**
 * Returns the local proxy HLS master playlist URL for an offline HLS-segments download.
 * Uses the `.m3u8` suffix so iOS AVPlayer reliably recognizes the HLS content type.
 */
export function getOfflineHlsPlaybackUrl(proxyBaseUrl: string, downloadId: string): string {
  const base = proxyBaseUrl.replace(/\/+$/, "");
  return `${base}/offline/${encodeURIComponent(downloadId)}/master.m3u8`;
}

export function formatRemainingLabel(positionMs: number, durationMs: number): string {
  if (!Number.isFinite(durationMs) || durationMs <= 0) {
    const mins = Math.floor(Math.max(0, positionMs) / 60000);
    return mins > 0 ? `${mins} min watched` : "In progress";
  }
  const remainingMs = Math.max(0, durationMs - Math.max(0, positionMs));
  const remainingMin = Math.ceil(remainingMs / 60000);
  if (remainingMin <= 0) return "Almost done";
  return `${remainingMin} min left`;
}

export function formatPlaybackSubtitle(target: ActivePlaybackTarget): string {
  const parts = [target.epLabel, target.epTitle].map((s) => s.trim()).filter(Boolean);
  if (isAnimeOtt(target.ott)) {
    const audio = getAnimeAudioFromIds(target.contentId, target.seasonId);
    if (audio) {
      parts.push(getAnimeAudioLabel(audio, true));
    }
  }
  return parts.join(" — ");
}

function normalizeProviderId(raw: string | null | undefined): string {
  return (raw ?? "").trim().toLowerCase();
}

function isAnimeProviderCompatibleWithAudio(
  providerId: string,
  audio: AnimeAudioEdition | null,
  providers?: readonly AnimeProviderInfo[],
): boolean {
  if (!audio) return true;
  const clean = normalizeProviderId(providerId);
  if (!clean || clean === "auto") return true;

  if (providers && providers.length > 0) {
    const meta = providers.find((p) => normalizeProviderId(p.name) === clean);
    if (meta) {
      return audio === "dub" ? meta.supportsDub : meta.supportsSub;
    }
  }

  const preset = DEFAULT_ANIME_PROVIDER_OPTIONS.find((o) => normalizeProviderId(o.id) === clean);
  const note = preset?.note?.trim().toLowerCase();
  if (audio === "dub" && note === "sub only") return false;
  if (audio === "sub" && note === "dub only") return false;
  return true;
}

/**
 * Builds the updated `ActivePlaybackTarget` for an in-playback anime Sub/Dub switch on iOS,
 * preserving the exact playback position and remapping the episode, season, and Up Next queue.
 */
export function buildAnimeAudioSwitchTarget(
  activeTarget: ActivePlaybackTarget,
  nextAudio: AnimeAudioEdition,
  positionMs: number,
  providers?: readonly AnimeProviderInfo[],
): ActivePlaybackTarget | null {
  if (!isAnimeOtt(activeTarget.ott)) return null;
  const nextContentId = switchAnimeEpisodeAudio(activeTarget.contentId, nextAudio);
  if (!nextContentId) return null;
  const nextSeasonId =
    switchAnimeSeasonAudio(activeTarget.seasonId, nextAudio) ?? activeTarget.seasonId;
  const rawProvider = normalizeProviderId(activeTarget.animeProvider);
  let effectiveProvider: string | undefined;
  if (rawProvider === "auto") {
    effectiveProvider = "auto";
  } else if (rawProvider) {
    effectiveProvider = isAnimeProviderCompatibleWithAudio(rawProvider, nextAudio, providers)
      ? rawProvider
      : "auto";
  } else {
    effectiveProvider = undefined;
  }
  const nextEp = activeTarget.nextEpisode
    ? {
        ...activeTarget.nextEpisode,
        contentId:
          switchAnimeEpisodeAudio(activeTarget.nextEpisode.contentId, nextAudio) ??
          activeTarget.nextEpisode.contentId,
        seasonId:
          switchAnimeSeasonAudio(activeTarget.nextEpisode.seasonId, nextAudio) ??
          activeTarget.nextEpisode.seasonId,
      }
    : undefined;

  return {
    ...activeTarget,
    // Downloads are keyed by edition. Never reuse the previous edition's media.
    offlineDownloadId: undefined,
    contentId: nextContentId,
    seasonId: nextSeasonId,
    startSec: Math.max(0, positionMs / 1000),
    preservePosition: true,
    nextEpisode: nextEp,
    animeProvider: effectiveProvider,
    animeExcludeProviders: undefined,
  };
}

/**
 * Builds the `PlayNativeRequest` sent to the iOS Rust `play_native` command so Rust resolves
 * resume state, online/offline proxy HLS URLs, track preferences, and launches AVPlayer.
 */
export function buildPlayNativeRequest(
  target: ActivePlaybackTarget,
  settings: AppSettings,
  offlineDownloadId?: string,
  options?: {
    preservePosition?: boolean;
    reuseActivePlayer?: boolean;
    providers?: readonly AnimeProviderInfo[];
  },
): PlayNativeRequest {
  const req: PlayNativeRequest = {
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

  if (options?.preservePosition || target.preservePosition) {
    req.preservePosition = true;
  }
  if (options?.reuseActivePlayer) {
    req.reuseActivePlayer = true;
  }

  if (isAnimeOtt(target.ott)) {
    const animePrefs = resolveAnimePreferences(settings);
    const targetAudio = getAnimeAudioFromIds(target.contentId, target.seasonId);
    const excludedProviders = Array.from(
      new Set((target.animeExcludeProviders ?? []).map(normalizeProviderId).filter(Boolean)),
    );
    const rawTargetProvider = normalizeProviderId(target.animeProvider);
    const explicitAuto = rawTargetProvider === "auto";
    const hasExclusions = excludedProviders.length > 0;

    let provider: string | null = null;
    if (explicitAuto) {
      provider = null;
    } else if (rawTargetProvider) {
      if (
        !excludedProviders.includes(rawTargetProvider) &&
        isAnimeProviderCompatibleWithAudio(rawTargetProvider, targetAudio, options?.providers)
      ) {
        provider = rawTargetProvider;
      }
    } else if (!hasExclusions) {
      const settingsProvider = normalizeProviderId(animePrefs.provider);
      if (
        settingsProvider &&
        settingsProvider !== "auto" &&
        isAnimeProviderCompatibleWithAudio(settingsProvider, targetAudio, options?.providers)
      ) {
        provider = settingsProvider;
      }
    }

    if (provider) {
      req.provider = provider;
    }
    if (hasExclusions) {
      req.excludeProviders = excludedProviders;
    }
    req.skipIntroMode = animePrefs.skipIntroMode;
    req.skipOutroMode = animePrefs.skipOutroMode;
  }

  return req;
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
      animeProvider: finishedTarget.animeProvider,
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
    animeProvider: finishedTarget.animeProvider,
  };
}
