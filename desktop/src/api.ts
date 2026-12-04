import { invoke } from "@tauri-apps/api/core";
import type {
  ActivePlaybackTarget,
  AppSettings,
  BootstrapInfo,
  CacheStats,
  CastControlRequest,
  CastPairingPayload,
  CastPlayRequest,
  CastProbeResponse,
  CastSnapshot,
  DependencyStatus,
  DiscoverShelf,
  DownloadRecord,
  EnrichedMetadata,
  EpisodePage,
  Home,
  InstalledUpdate,
  Ott,
  PlaybackSession,
  RecommendFilterOptions,
  SavedTvDevice,
  SearchItem,
  SemanticModelStatus,
  SkipRange,
  SystemTheme,
  TasteStats,
  TitleBundle,
  TitleRecommendationsResponse,
  TokenStatus,
  TrackPref,
  UpdateInfo,
  WatchProgress,
  WatchlistItem,
} from "./types";

const TEXT_ENCODER = new TextEncoder();
const PROXY_IMG_CACHE = new Map<string, string>();
const PROXY_IMG_CACHE_MAX = 1500;
const PREFETCH_CACHE = new Map<string, number>();
const PREFETCH_TTL_MS = 5 * 60 * 1000;

function encodeBase64Url(input: string): string {
  const bytes = TEXT_ENCODER.encode(input);
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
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
  if (bytes < 1024) return `${bytes} B`;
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
      : target.trackPref?.audioLang ?? "";
  const subtitleLang =
    trackOverride?.subtitleLang !== undefined
      ? trackOverride.subtitleLang
      : target.trackPref?.subLang ?? "";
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

export const api = {
  getBootstrap: () => invoke<BootstrapInfo>("get_bootstrap"),
  getHome: (ott: Ott, forceRefresh = false) =>
    invoke<Home>("get_home", { ott, forceRefresh }),
  searchCatalog: (ott: Ott | "all", query: string) =>
    invoke<SearchItem[]>("search_catalog", { ott, query }),
  getTitle: (ott: Ott, id: string) =>
    invoke<TitleBundle>("get_title", { ott, id }),
  prefetchTitle: (ott: Ott, id: string) => {
    const key = `${ott}:${id}`;
    const now = Date.now();
    const last = PREFETCH_CACHE.get(key);
    if (last !== undefined && now - last < PREFETCH_TTL_MS) {
      return Promise.resolve();
    }
    if (PREFETCH_CACHE.size >= 500) {
      PREFETCH_CACHE.clear();
    }
    PREFETCH_CACHE.set(key, now);
    return invoke<void>("prefetch_title", { ott, id }).catch(() => {});
  },
  getSeason: (ott: Ott, seasonId: string, page: number) =>
    invoke<EpisodePage>("get_season", { ott, seasonId, page }),
  getEnrichedMetadata: (title: string, year: string, kind: string) =>
    invoke<EnrichedMetadata | null>("get_enriched_metadata", { title, year, kind }),
  resolvePlayback: (ott: Ott, contentId: string) =>
    invoke<PlaybackSession>("resolve_playback", { ott, contentId }),
  getOtpImage: () => invoke<string>("get_otp_image"),
  submitOtp: (code: string) => invoke<TokenStatus>("submit_otp", { code }),
  getContinueWatching: () => invoke<WatchProgress[]>("get_continue_watching"),
  saveProgress: (progress: WatchProgress) =>
    invoke<void>("save_progress", { progress }),
  removeContinueWatching: (ott: Ott, titleId: string) =>
    invoke<void>("remove_continue_watching", { ott, titleId }),
  getWatchlist: () => invoke<WatchlistItem[]>("get_watchlist"),
  toggleWatchlist: (item: WatchlistItem) =>
    invoke<boolean>("toggle_watchlist", { item }),
  saveTrackPref: (pref: TrackPref) => invoke<void>("save_track_pref", { pref }),
  saveSkipRange: (range: SkipRange) => invoke<void>("save_skip_range", { range }),
  registerExternalSubtitle: (content: string, isSrt: boolean) =>
    invoke<string>("register_external_subtitle", { content, isSrt }),
  playInMpv: (req: {
    url: string;
    referer: string;
    ott: string;
    titleId: string;
    contentId: string;
    seasonId: string;
    title: string;
    epLabel: string;
    epTitle: string;
    poster: string;
    backdrop: string;
    startSec: number;
    hwAccel: boolean;
    audioLang: string | null;
    subLang: string | null;
  }) => invoke<void>("play_in_mpv", { req }),
  stopMpv: () => invoke<void>("stop_mpv"),
  updateOsMedia: (title: string, subtitle: string, playing: boolean) =>
    invoke<void>("update_os_media", { title, subtitle, playing }).catch(() => {}),
  clearOsMedia: () => invoke<void>("clear_os_media").catch(() => {}),
  listDownloads: () => invoke<DownloadRecord[]>("list_downloads"),
  enqueueDownload: (req: {
    ott: string;
    titleId: string;
    contentId: string;
    title: string;
    epLabel: string;
    poster: string;
    quality: string;
    audioLang: string;
    durationHintSec: number;
  }) => invoke<DownloadRecord>("enqueue_download", { req }),
  enqueueDownloadsBatch: (
    requests: {
      ott: string;
      titleId: string;
      contentId: string;
      title: string;
      epLabel: string;
      poster: string;
      quality: string;
      audioLang: string;
      durationHintSec: number;
    }[],
  ) => invoke<DownloadRecord[]>("enqueue_downloads_batch", { requests }),
  pauseDownload: (id: string) => invoke<void>("pause_download", { id }),
  resumeDownload: (id: string) => invoke<DownloadRecord>("resume_download", { id }),
  cancelDownload: (id: string) => invoke<void>("cancel_download", { id }),
  deleteDownload: (id: string, deleteFile: boolean) =>
    invoke<void>("delete_download", { id, deleteFile }),
  getSettings: () => invoke<AppSettings>("get_settings"),
  saveSettings: (settings: AppSettings) =>
    invoke<void>("save_settings", { settings }),
  getCacheStats: () => invoke<CacheStats>("get_cache_stats"),
  clearCaches: () => invoke<CacheStats>("clear_caches"),
  checkConnectivity: () => invoke<boolean>("check_connectivity"),
  checkDependencies: () => invoke<DependencyStatus>("check_dependencies"),
  installFfmpeg: () => invoke<DependencyStatus>("install_ffmpeg"),
  installMpv: () => invoke<DependencyStatus>("install_mpv"),
  getTitleRecommendations: (req: {
    ott: Ott;
    titleId: string;
    title: string;
    year: string;
    kind: "movie" | "series";
    genres: string[];
    desc: string;
    ratings?: Record<string, number> | null;
    filters?: RecommendFilterOptions;
    personalizeOverride?: boolean | null;
  }) => invoke<TitleRecommendationsResponse>("get_title_recommendations", { req }),
  getSavedTitleRatings: (ott: Ott, titleId: string) =>
    invoke<Record<string, number>>("get_saved_title_ratings", { ott, titleId }),
  resetTitleRatings: (ott: Ott, titleId: string) =>
    invoke<void>("reset_title_ratings", { ott, titleId }),
  dismissRecommendation: (
    imdbId: string,
    title: string,
    ott: Ott,
    titleId: string,
    topAspect: string,
  ) =>
    invoke<void>("dismiss_recommendation", {
      imdbId,
      title,
      ott,
      titleId,
      topAspect,
    }),
  recordRecommendationOpen: (
    imdbId: string,
    ott: Ott,
    titleId: string,
    topAspect: string,
  ) =>
    invoke<void>("record_recommendation_open", {
      imdbId,
      ott,
      titleId,
      topAspect,
    }).catch(() => {}),
  getDiscoverShelves: () => invoke<DiscoverShelf[]>("get_discover_shelves"),
  getTasteStats: () => invoke<TasteStats>("get_taste_stats"),
  clearTasteHistory: () => invoke<TasteStats>("clear_taste_history"),
  getSemanticModelStatus: () =>
    invoke<SemanticModelStatus>("get_semantic_model_status"),
  downloadSemanticModel: () =>
    invoke<SemanticModelStatus>("download_semantic_model"),
  getSystemTheme: () => invoke<SystemTheme | null>("get_system_theme"),
  checkForUpdates: () => invoke<UpdateInfo>("check_for_updates"),
  downloadAppUpdate: (latestVersion: string, downloadUrl: string, fileName: string) =>
    invoke<InstalledUpdate>("download_app_update", { latestVersion, downloadUrl, fileName }),
  restartAppForUpdate: () => invoke<void>("restart_app_for_update"),
  openDownloadedUpdate: (filePath: string, openFolder = false) =>
    invoke<void>("open_downloaded_update", { filePath, openFolder }),

  // Mirror TV LAN Remote / Cast
  castGetState: () => invoke<CastSnapshot>("cast_get_state"),
  castStartDiscovery: () => invoke<void>("cast_start_discovery"),
  castStopDiscovery: () => invoke<void>("cast_stop_discovery"),
  castStartSubnetScan: () => invoke<void>("cast_start_subnet_scan"),
  castStopSubnetScan: () => invoke<void>("cast_stop_subnet_scan"),
  castSetRemoteActive: (active: boolean) =>
    invoke<void>("cast_set_remote_active", { active }),
  castProbeTv: (host: string, port?: number) =>
    invoke<CastProbeResponse>("cast_probe_tv", { host, port: port ?? null }),
  castParsePairingLink: (raw: string) =>
    invoke<CastPairingPayload>("cast_parse_pairing_link", { raw }),
  castPairTv: (host: string, pin: string, port?: number) =>
    invoke<SavedTvDevice>("cast_pair_tv", { host, port: port ?? null, pin }),
  castPairFromPayload: (payload: CastPairingPayload, pinOverride?: string) =>
    invoke<SavedTvDevice>("cast_pair_from_payload", {
      payload,
      pinOverride: pinOverride ?? null,
    }),
  castSelectTv: (deviceId: string) =>
    invoke<SavedTvDevice>("cast_select_tv", { deviceId }),
  castDisconnectTv: () => invoke<void>("cast_disconnect_tv"),
  castForgetTv: (deviceId: string) => invoke<void>("cast_forget_tv", { deviceId }),
  castRefreshStatus: () => invoke<CastSnapshot>("cast_refresh_status"),
  castClearError: () => invoke<void>("cast_clear_error"),
  castPlay: (req: CastPlayRequest) => invoke<void>("cast_play", { req }),
  castControl: (cmd: CastControlRequest) => invoke<void>("cast_control", { cmd }),
  castSyncToken: () => invoke<void>("cast_sync_token"),
};
