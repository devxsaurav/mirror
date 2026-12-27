import type {
  AnimeAudioEdition,
} from "./anime.ts";
import type {
  AnimeProviderInfo,
  AnimeSkipMode,
  AnimeSkipRanges,
  AnimeSkipTimesRequest,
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
  DiscoveryMode,
  DiscoveryMovie,
  DownloadProbe,
  DownloadRecord,
  EnrichedMetadata,
  EpisodePage,
  ExternalSubtitleTrack,
  Home,
  InstalledUpdate,
  MalBatchMapResponse,
  Ott,
  PlaybackSession,
  RecommendFilterOptions,
  ResolveAnimePlaybackRequest,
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
} from "./types.ts";
import type { PlatformCapabilities } from "./capabilities.ts";
import type {
  ResolvedPlaybackTarget,
  ResolveResumeRequest,
  ResolveSeriesCtaRequest,
  SeriesPrimaryCta,
} from "./resume.ts";

export type MirrorEventUnlisten = () => void;

/**
 * Platform transport injected by each host shell (Desktop Tauri, iOS Tauri, tests, etc.).
 */
export interface MirrorTransport {
  invoke<T>(command: string, args?: Record<string, unknown>): Promise<T>;
  listen<T>(event: string, handler: (payload: T) => void): Promise<MirrorEventUnlisten>;
}

/** Canonical backend event names emitted by Mirror shells. */
export const MIRROR_EVENTS = {
  DOWNLOAD_UPDATED: "download-updated",
  TV_CAST_STATE: "tv-cast-state",
  TV_CAST_EVENT: "tv-cast-event",
  TV_CAST_PROGRESS_SYNCED: "tv-cast-progress-synced",
  PROGRESS_UPDATED: "progress-updated",
  UPDATE_DOWNLOAD_PROGRESS: "update-download-progress",
  DEP_INSTALL_PROGRESS: "dep-install-progress",
  SYSTEM_THEME_CHANGED: "system-theme-changed",
  OS_MEDIA_CONTROL: "os-media-control",
  MPV_STATUS: "mpv-status",
  PROXY_NO_TOKEN: "proxy-no-token",
  NATIVE_PLAYER_PROGRESS: "mirror-player-progress",
  NATIVE_PLAYER_ENDED: "mirror-player-ended",
  NATIVE_PLAYER_ERROR: "mirror-player-error",
  NATIVE_PLAYER_CLOSED: "mirror-player-closed",
  NATIVE_PLAYER_AUDIO_SWITCH: "mirror-player-audio-switch",
} as const;

export interface NativePlayerContext {
  ott: Ott;
  titleId: string;
  contentId: string;
  seasonId: string;
  title: string;
  epLabel: string;
  epTitle: string;
  poster: string;
  backdrop: string;
}

export interface OpenNativePlayerRequest {
  url: string;
  startMs: number;
  title: string;
  subtitle?: string;
  artworkUrl?: string | null;
  preferredAudioLang?: string | null;
  preferredSubLang?: string | null;
  context?: NativePlayerContext | null;
  skipIntroStartMs?: number | null;
  skipIntroEndMs?: number | null;
  skipOutroStartMs?: number | null;
  skipOutroEndMs?: number | null;
  skipIntroMode?: AnimeSkipMode | null;
  skipOutroMode?: AnimeSkipMode | null;
  subtitles?: ExternalSubtitleTrack[] | null;
  animeAudioEdition?: AnimeAudioEdition | null;
  reuseActivePlayer?: boolean;
}

export interface PlayNativeRequest {
  ott: Ott;
  titleId: string;
  contentId: string;
  seasonId?: string;
  title: string;
  epLabel?: string;
  epTitle?: string;
  poster?: string;
  backdrop?: string;
  startMs?: number;
  offlineDownloadId?: string | null;
  preferredAudioLang?: string | null;
  preferredSubLang?: string | null;
  provider?: string | null;
  excludeProviders?: string[] | null;
  skipIntroMode?: AnimeSkipMode | null;
  skipOutroMode?: AnimeSkipMode | null;
  preservePosition?: boolean;
  reuseActivePlayer?: boolean;
}

export interface NativeAudioSwitchFeedbackRequest {
  audioEdition?: AnimeAudioEdition | null;
  errorMessage?: string | null;
}

export interface ResolvePlaybackOptions {
  provider?: string | null;
  excludeProviders?: string[];
}

export interface NativePlayerProgressEvent {
  positionMs: number;
  durationMs: number;
  playing: boolean;
  reason: string;
}

export interface NativePlayerEndedEvent {
  positionMs: number;
  durationMs: number;
}

export interface NativePlayerErrorEvent {
  message: string;
  code?: string | null;
  statusCode?: number | null;
}

export interface NativePlayerClosedEvent {
  positionMs: number;
  durationMs: number;
}

export interface NativePlayerAudioSwitchEvent {
  audioEdition: AnimeAudioEdition | string;
  positionMs: number;
  durationMs: number;
}

export interface ProxyNoTokenEvent {
  sessionId: string;
  reason: string;
}

export interface PlayInMpvRequest {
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
  headers?: Record<string, string>;
  subtitles?: ExternalSubtitleTrack[];
}

export interface EnqueueDownloadRequest {
  ott: string;
  titleId: string;
  contentId: string;
  title: string;
  epLabel: string;
  poster: string;
  quality: string;
  audioLang: string;
  durationHintSec: number;
  provider?: string;
  excludeProviders?: string[];
  /** Languages to keep; empty or omitted keeps every language. */
  audioLangs?: string[];
}

export interface TitleRecommendRequest {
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
}

const PREFETCH_TTL_MS = 5 * 60 * 1000;

export function createMirrorApi(transport: MirrorTransport) {
  const invoke = <T>(cmd: string, args?: Record<string, unknown>) =>
    transport.invoke<T>(cmd, args);
  const prefetchCache = new Map<string, number>();

  return {
    transport,
    listen: <T>(event: string, handler: (payload: T) => void) =>
      transport.listen<T>(event, handler),
    resetPrefetchCache: () => {
      prefetchCache.clear();
    },

    getBootstrap: () => invoke<BootstrapInfo>("get_bootstrap"),
    platformCapabilities: () => invoke<PlatformCapabilities>("platform_capabilities"),
    openNativePlayer: (payload: OpenNativePlayerRequest) =>
      invoke<void>("plugin:mirror-player|open", { payload }),
    closeNativePlayer: () => invoke<void>("plugin:mirror-player|close"),
    playNative: (req: PlayNativeRequest) => invoke<void>("play_native", { req }),
    setNativeAudioSwitchFeedback: (req: NativeAudioSwitchFeedbackRequest) =>
      invoke<void>("set_native_audio_switch_feedback", { req }),
    getHome: (ott: Ott, forceRefresh = false) =>
      invoke<Home>("get_home", { ott, forceRefresh }),
    searchCatalog: (ott: Ott | "all", query: string) =>
      invoke<SearchItem[]>("search_catalog", { ott, query }),
    getTitle: (ott: Ott, id: string) => invoke<TitleBundle>("get_title", { ott, id }),
    prefetchTitle: (ott: Ott, id: string) => {
      const key = `${ott}:${id}`;
      const now = Date.now();
      const last = prefetchCache.get(key);
      if (last !== undefined && now - last < PREFETCH_TTL_MS) {
        return Promise.resolve();
      }
      if (prefetchCache.size >= 500) {
        prefetchCache.clear();
      }
      prefetchCache.set(key, now);
      return invoke<void>("prefetch_title", { ott, id }).catch(() => {});
    },
    getSeason: (ott: Ott, seasonId: string, page: number) =>
      invoke<EpisodePage>("get_season", { ott, seasonId, page }),
    getEnrichedMetadata: (title: string, year: string, kind: string) =>
      invoke<EnrichedMetadata | null>("get_enriched_metadata", { title, year, kind }),
    getDiscoveryMovies: (mode: DiscoveryMode, genre: string | null, forceRefresh = false): Promise<DiscoveryMovie[]> =>
      invoke<DiscoveryMovie[]>("get_discovery_movies", { mode, genre, ...(forceRefresh ? { forceRefresh } : {}) }),
    getMovieImdbRating: (title: string, year: string): Promise<number | null> =>
      invoke<number | null>("get_movie_imdb_rating", { title, year }),
    getTitleCast: (title: string, year: string, kind: string) =>
      invoke<Array<{ name: string; photo: string | null; character: string | null }>>(
        "get_title_cast", { title, year, kind },
      ),
    getTitleImdbRating: (
      title: string,
      year: string,
      kind: "movie" | "series",
    ): Promise<number | null> =>
      invoke<number | null>("get_title_imdb_rating", { title, year, kind }),
    resolvePlayback: (ott: Ott, contentId: string) =>
      invoke<PlaybackSession>("resolve_playback", { ott, contentId }),
    listAnimeProviders: () => invoke<AnimeProviderInfo[]>("list_anime_providers"),
    resolveAnimePlayback: (req: ResolveAnimePlaybackRequest) =>
      invoke<PlaybackSession>("resolve_anime_playback", { req }),
    getAnimeSkipTimes: (req: AnimeSkipTimesRequest) =>
      invoke<AnimeSkipRanges>("get_anime_skip_times", { req }),
    mapMalIds: (malIds: number[]) =>
      invoke<MalBatchMapResponse>("map_mal_ids", { malIds }),
    getOtpImage: () => invoke<string>("get_otp_image"),
    submitOtp: (code: string) => invoke<TokenStatus>("submit_otp", { code }),
    getContinueWatching: () => invoke<WatchProgress[]>("get_continue_watching"),
    saveProgress: (progress: WatchProgress) => invoke<void>("save_progress", { progress }),
    resolveResumeTarget: (req: ResolveResumeRequest) =>
      invoke<ResolvedPlaybackTarget>("resolve_resume_target", { req }),
    resolveSeriesPrimaryCta: (req: ResolveSeriesCtaRequest) =>
      invoke<SeriesPrimaryCta | null>("resolve_series_primary_cta", { req }),
    removeContinueWatching: (ott: Ott, titleId: string) =>
      invoke<void>("remove_continue_watching", { ott, titleId }),
    getWatchlist: () => invoke<WatchlistItem[]>("get_watchlist"),
    addWatchlist: (item: WatchlistItem) => invoke<boolean>("add_watchlist", { item }),
    toggleWatchlist: (item: WatchlistItem) => invoke<boolean>("toggle_watchlist", { item }),
    saveTrackPref: (pref: TrackPref) => invoke<void>("save_track_pref", { pref }),
    saveSkipRange: (range: SkipRange) => invoke<void>("save_skip_range", { range }),
    registerExternalSubtitle: (content: string, isSrt: boolean) =>
      invoke<string>("register_external_subtitle", { content, isSrt }),
    playInMpv: (req: PlayInMpvRequest) => invoke<void>("play_in_mpv", { req }),
    stopMpv: () => invoke<void>("stop_mpv"),
    updateOsMedia: (title: string, subtitle: string, playing: boolean) =>
      invoke<void>("update_os_media", { title, subtitle, playing }).catch(() => {}),
    clearOsMedia: () => invoke<void>("clear_os_media").catch(() => {}),
    listDownloads: () => invoke<DownloadRecord[]>("list_downloads"),
    enqueueDownload: (req: EnqueueDownloadRequest) =>
      invoke<DownloadRecord>("enqueue_download", { req }),
    enqueueDownloadsBatch: (requests: EnqueueDownloadRequest[]) =>
      invoke<DownloadRecord[]>("enqueue_downloads_batch", { requests }),
    probeDownload: (ott: string, contentId: string, provider?: string) =>
      invoke<DownloadProbe>("probe_download", { ott, contentId, provider }),
    prioritizeDownload: (id: string) => invoke<boolean>("prioritize_download", { id }),
    redownload: (id: string) => invoke<DownloadRecord>("redownload", { id }),
    pauseDownload: (id: string) => invoke<void>("pause_download", { id }),
    resumeDownload: (id: string) => invoke<DownloadRecord>("resume_download", { id }),
    cancelDownload: (id: string) => invoke<void>("cancel_download", { id }),
    deleteDownload: (id: string, deleteFile: boolean) =>
      invoke<void>("delete_download", { id, deleteFile }),
    getSettings: () => invoke<AppSettings>("get_settings"),
    saveSettings: (settings: AppSettings) => invoke<void>("save_settings", { settings }),
    getCacheStats: () => invoke<CacheStats>("get_cache_stats"),
    clearCaches: () => invoke<CacheStats>("clear_caches"),
    checkConnectivity: () => invoke<boolean>("check_connectivity"),
    checkDependencies: () => invoke<DependencyStatus>("check_dependencies"),
    installFfmpeg: () => invoke<DependencyStatus>("install_ffmpeg"),
    installMpv: () => invoke<DependencyStatus>("install_mpv"),
    getTitleRecommendations: (req: TitleRecommendRequest) =>
      invoke<TitleRecommendationsResponse>("get_title_recommendations", { req }),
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
    downloadSemanticModel: () => invoke<SemanticModelStatus>("download_semantic_model"),
    getSystemTheme: () => invoke<SystemTheme | null>("get_system_theme"),
    checkForUpdates: () => invoke<UpdateInfo>("check_for_updates"),
    downloadAppUpdate: (
      latestVersion: string,
      downloadUrl: string,
      fileName: string,
      expectedSha256?: string | null,
    ) =>
      invoke<InstalledUpdate>("download_app_update", {
        latestVersion,
        downloadUrl,
        fileName,
        expectedSha256: expectedSha256 ?? null,
      }),
    restartAppForUpdate: () => invoke<void>("restart_app_for_update"),
    openDownloadedUpdate: (filePath: string, openFolder = false) =>
      invoke<void>("open_downloaded_update", { filePath, openFolder }),
    /** Opens VegaPlay's embedded player for a movie or episode id. */
    openVegaPlay: (contentId: string, title: string) =>
      invoke<void>("vegaplay_open", { contentId, title }),
    openExternalUrl: (url: string) => invoke<void>("open_external_url", { url }),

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
}

export type MirrorApi = ReturnType<typeof createMirrorApi>;

let defaultApi: MirrorApi | null = null;

/** Configures the shared Mirror API instance used by default in Zustand stores. */
export function setMirrorTransport(transport: MirrorTransport): MirrorApi {
  defaultApi = createMirrorApi(transport);
  return defaultApi;
}

export function setMirrorApi(api: MirrorApi): void {
  defaultApi = api;
}

export function getMirrorApi(): MirrorApi {
  if (!defaultApi) {
    throw new Error(
      "Mirror transport not configured. Call setMirrorTransport(...) before using Mirror stores.",
    );
  }
  return defaultApi;
}
