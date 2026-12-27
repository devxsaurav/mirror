export type Ott = "nf" | "pv" | "hs" | "anime" | "vega";

export type AnimeSkipMode = "manual" | "auto" | "off";

export interface SystemTheme {
  source: string;
  mode: "dark" | "light";
  glassEnabled: boolean;
  canvas: string;
  rail: string;
  surface1: string;
  surface2: string;
  surface3: string;
  surfaceInset: string;
  inkPrimary: string;
  inkSecondary: string;
  inkMuted: string;
  accent: string;
  onAccent: string;
  accentContainer: string;
  onAccentContainer: string;
  tertiary: string;
  outline: string;
  outlineVariant: string;
  error: string;
}

export interface TokenStatus {
  hasToken: boolean;
  issuedAt: number | null;
  ageHours: number | null;
}

export interface SubtitleStyle {
  fontSize: number;
  color: string;
  bgOpacity: number;
  bottomOffset: number;
  /** 0 is the bottom edge, 100 the top. Unset until the viewer moves the subtitles. */
  heightPercent?: number | null;
  shadow?: boolean;
  outline?: boolean;
}

export interface ApiConfig {
  baseUrl: string;
  requestedWith: string;
  userAgent: string;
  streamReferer: string;
}

export const DEFAULT_API_CONFIG: ApiConfig = {
  baseUrl: "https://tv.imgcdn.kim/newtv/",
  requestedWith: "NetmirrorNewTV v1.0",
  userAgent:
    "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0 /OS.GatuNewTV v1.0",
  streamReferer: "https://net52.cc",
};

export function normalizeApiConfig(cfg?: Partial<ApiConfig> | null): ApiConfig {
  let baseUrl = (cfg?.baseUrl ?? "").trim();
  if (!baseUrl) {
    baseUrl = DEFAULT_API_CONFIG.baseUrl;
  } else if (!baseUrl.endsWith("/")) {
    baseUrl += "/";
  }
  const requestedWith = (cfg?.requestedWith ?? "").trim() || DEFAULT_API_CONFIG.requestedWith;
  const userAgent = (cfg?.userAgent ?? "").trim() || DEFAULT_API_CONFIG.userAgent;
  const streamReferer = (cfg?.streamReferer ?? "").trim() || DEFAULT_API_CONFIG.streamReferer;
  return { baseUrl, requestedWith, userAgent, streamReferer };
}

export interface AppSettings {
  playerEngine: "embedded" | "mpv";
  hwAccel: boolean;
  autoNext: boolean;
  skipIntro: boolean;
  defaultAudioLang: string;
  defaultSubLang: string;
  subtitleStyle: SubtitleStyle;
  tmdbApiKey: string;
  downloadDir: string;
  smartRecommendations: boolean;
  personalizeRecommendations: boolean;
  autoUpdate: boolean;
  apiConfig?: ApiConfig;
  animeAudioPref?: "sub" | "dub";
  animeProvider?: string;
  animeSkipIntro?: AnimeSkipMode;
  animeSkipOutro?: AnimeSkipMode;
  /** Simultaneous downloads (1–6). */
  maxConcurrentDownloads?: number;
  /** Languages preselected for downloads; empty means every language. */
  downloadAudioLangs?: string[];
}

export type AspectRating = -1 | 0 | 1 | 2;

export interface AspectDef {
  id: string;
  label: string;
}

export interface RecommendFilterOptions {
  selectedGenres: string[];
  mood?: string | null;
  language?: string | null;
  country?: string | null;
  era?: string | null;
}

export interface SemanticModelStatus {
  modelName: string;
  ready: boolean;
  downloaded: boolean;
  downloading: boolean;
  sizeBytes: number;
  error: string | null;
}

export interface RecommendedTitle {
  ott: Ott;
  id: string;
  imdbId: string;
  title: string;
  year: string;
  poster: string;
  imdbRating: number;
  reasons: string[];
  topAspect: string;
  watched: boolean;
  inWatchlist: boolean;
}

export interface TitleRecommendationsResponse {
  anchorImdbId: string;
  aspects: AspectDef[];
  ratings: Record<string, number>;
  items: RecommendedTitle[];
  personalized: boolean;
  semanticModel: SemanticModelStatus;
}

export interface DiscoverShelf {
  id: string;
  title: string;
  subtitle: string;
  items: RecommendedTitle[];
}

export type DiscoveryMovie = {
  imdbId: string;
  title: string;
  year: string;
  poster: string;
  genres: string[];
  imdbRating: number | null;
  overview: string;
};

export type DiscoveryMode = "trending" | "topRated";

export const DISCOVERY_GENRES: readonly string[] = [
  "Action",
  "Adventure",
  "Animation",
  "Biography",
  "Comedy",
  "Crime",
  "Documentary",
  "Drama",
  "Family",
  "Fantasy",
  "History",
  "Horror",
  "Mystery",
  "Romance",
  "Sci-Fi",
  "Thriller",
  "War",
  "Western",
] as const;

export interface TasteStats {
  ratedTitles: number;
  dismissedTitles: number;
  completedWatches: number;
  learnedAspects: Record<string, number>;
}

export interface CacheStats {
  fileCount: number;
  totalBytes: number;
}

export interface DependencyStatus {
  platform: string;
  ffmpegAvailable: boolean;
  ffmpegPath: string | null;
  mpvAvailable: boolean;
  mpvPath: string | null;
  embeddedCodecsReady: boolean;
  canAutoInstallFfmpeg: boolean;
  canAutoInstallMpv: boolean;
  managedBinDir: string;
}

export interface DepInstallProgress {
  tool: string;
  stage: string;
  progress: number;
}

export interface UpdateInfo {
  currentVersion: string;
  latestVersion: string;
  updateAvailable: boolean;
  releaseName: string;
  releaseNotes: string;
  releaseUrl: string;
  publishedAt: string;
  assetName: string | null;
  assetUrl: string | null;
  assetSize: number | null;
  assetSha256?: string | null;
  canInstallInPlace: boolean;
}

export interface UpdateDownloadProgress {
  stage: "downloading" | "installing" | "ready";
  fileName: string;
  downloadedBytes: number;
  totalBytes: number | null;
  progress: number;
}

export interface InstalledUpdate {
  version: string;
  mode: "installed" | "staged_windows" | "manual";
  filePath: string;
  fileName: string;
  bytesDownloaded: number;
  needsRestart: boolean;
  message: string;
}

export interface BootstrapInfo {
  currentVersion: string;
  proxyBaseUrl: string;
  tokenStatus: TokenStatus;
  settings: AppSettings;
  mpvAvailable: boolean;
  ffmpegAvailable: boolean;
  embeddedCodecsReady: boolean;
  dependencies: DependencyStatus;
  cacheStats: CacheStats;
}

export interface Slide {
  id: string;
  ott: Ott;
  img: string;
  logo: string;
  desc: string;
  rating: string;
  title?: string;
}

export interface Poster {
  id: string;
  ott: Ott;
  poster: string;
  title?: string;
}

export interface Row {
  title: string;
  layout: "h" | "v";
  items: Poster[];
}

export interface Home {
  ott: Ott;
  slider: Slide[];
  rows: Row[];
}

export interface SearchItem {
  id: string;
  ott: Ott;
  title: string;
  poster: string;
}

export interface Lang {
  code: string;
  label: string;
}

export interface SeasonEdition {
  id: string;
  code: string;
  label: string;
}

export interface Season {
  id: string;
  number: number;
  label: string;
  episodes: number;
  editions?: SeasonEdition[];
}

export interface Episode {
  id: string;
  num: number;
  title: string;
  desc: string;
  runtime: string;
  still: string;
}

export interface EpisodePage {
  items: Episode[];
  nextPage: number | null;
}

export interface DetailFact {
  key: string;
  value: string;
}

export interface TitleDetail {
  id: string;
  ott: Ott;
  type: "movie" | "series";
  title: string;
  year: string;
  rating: string;
  runtime: string;
  quality: string;
  desc: string;
  backdrop: string;
  poster: string;
  langs: Lang[];
  imdbRating: string;
  genres: string[];
  moreDetails: DetailFact[];
  seasons: Season[];
  seasonId: string;
  episodes: EpisodePage | null;
  suggest: Poster[];
}

export interface WatchProgress {
  ott: Ott;
  contentId: string;
  titleId: string;
  seasonId: string;
  title: string;
  epLabel: string;
  epTitle: string;
  poster: string;
  backdrop: string;
  positionSec: number;
  durationSec: number;
  positionMs?: number;
  durationMs?: number;
  completed: boolean;
  updatedAt: number;
  nextContentId?: string;
  nextSeasonId?: string;
  nextSeasonNum?: number;
  nextEpisodeNum?: number;
  nextEpisodeTitle?: string;
  nextStillUrl?: string;
  seriesFinished?: boolean;
}

export interface WatchlistItem {
  ott: Ott;
  titleId: string;
  kind: string;
  title: string;
  year: string;
  poster: string;
  backdrop: string;
  addedAt: number;
}

export interface TrackPref {
  ott: Ott;
  titleId: string;
  audioLang: string | null;
  subLang: string | null;
  subOffsetMs: number;
}

export interface ExternalSubtitleTrack {
  url: string;
  directUrl?: string;
  label: string;
  language: string;
  lang?: string;
  mimeType: string;
  default: boolean;
}

export type PlaybackSubtitle = ExternalSubtitleTrack;

export interface SkipSegment {
  startMs: number;
  endMs: number;
  source: string;
}

export interface SkipTimeRange {
  start?: number;
  end?: number;
  startMs?: number;
  endMs?: number;
  startSec?: number;
  endSec?: number;
  source?: string;
}

export interface AnimeSkipRanges {
  intro?: (SkipSegment & SkipTimeRange) | SkipTimeRange | null;
  outro?: (SkipSegment & SkipTimeRange) | SkipTimeRange | null;
}

export interface AnimeProviderInfo {
  name: string;
  label: string;
  supportsSub: boolean;
  supportsDub: boolean;
  configured: boolean;
}

export interface ResolveAnimePlaybackRequest {
  contentId: string;
  provider?: string | null;
  excludeProviders?: string[];
}

export interface AnimeSkipTimesRequest {
  contentId: string;
  durationMs: number;
  sessionId?: string | null;
}

export interface MalMappedAnime {
  malId: number;
  anilistId: number;
  title: string;
  year: string;
  poster: string;
  backdrop: string;
  episodes: number | null;
  format: string;
}

export interface MalBatchMapResponse {
  matched: MalMappedAnime[];
  rateLimited: boolean;
  retryAfterSec: number | null;
  rateLimitRemaining: number | null;
}

export interface SkipRange {
  ott: Ott;
  titleId: string;
  introStart: number;
  introEnd: number;
  outroStart?: number;
  outroEnd?: number;
  source?: string;
}

export interface TitleBundle {
  detail: TitleDetail;
  progress: Record<string, WatchProgress>;
  inWatchlist: boolean;
  trackPref: TrackPref | null;
  skipRange: SkipRange | null;
}

export interface PlaybackSession {
  sessionId: string;
  proxyMasterUrl: string;
  directUrl: string;
  referer: string;
  title: string;
  ep: string;
  epTitle: string;
  mimeType?: string;
  provider?: string;
  availableProviders?: string[];
  failedProviders?: string[];
  subtitles?: ExternalSubtitleTrack[];
  skipRanges?: AnimeSkipRanges | null;
  headers?: Record<string, string>;
  /** Starting quality when the source offers separate files. */
  height?: number;
  /** The same video at every available quality, highest first. */
  variants?: { height: number; url: string }[];
}

export interface DownloadedAudioTrack {
  id: string;
  lang: string;
  name: string;
  isDefault: boolean;
  filePath: string;
  streamIndex: number;
}

export interface DownloadedSubtitleTrack {
  id: string;
  lang: string;
  name: string;
  isDefault: boolean;
  forced: boolean;
  filePath: string;
}

export interface DownloadRecord {
  id: string;
  ott: Ott;
  titleId: string;
  contentId: string;
  title: string;
  epLabel: string;
  poster: string;
  quality: string;
  audioLang: string;
  status: "queued" | "downloading" | "paused" | "completed" | "failed" | "cancelled";
  progress: number;
  bytesWritten: number;
  filePath: string;
  fileExists: boolean;
  error: string;
  createdAt: number;
  updatedAt: number;
  audioTracks?: DownloadedAudioTrack[];
  subtitleTracks?: DownloadedSubtitleTrack[];
  /** Languages the user kept; empty means all. */
  audioLangs?: string[];
  /** Languages that could not be fetched. */
  missingAudio?: string[];
  /** Source that served an anime download. */
  source?: string;
  /** Saved video height; 0 when unknown. */
  height?: number;
  skipRanges?: AnimeSkipRanges | null;
  /** Live estimate of the final size. */
  bytesTotal?: number;
  /** Live transfer speed in bytes per second. */
  speedBps?: number;
}

export interface DownloadProbeQuality {
  height: number;
  bytes: number;
}

export interface DownloadProbeAudio {
  lang: string;
  name: string;
  isDefault: boolean;
  bytes: number;
}

/** What a title really offers for download. */
export interface DownloadProbe {
  source: string;
  qualities: DownloadProbeQuality[];
  /** Separately selectable languages; empty when audio is part of the video. */
  audio: DownloadProbeAudio[];
  subtitleCount: number;
  durationSec: number;
}

export interface CastMember {
  name: string;
  character: string;
  profile: string | null;
}

export interface EnrichedMetadata {
  tmdbId: number;
  rating: number;
  voteCount: number;
  tagline: string;
  genres: string[];
  cast: CastMember[];
  trailerKey: string | null;
}

export interface ActivePlaybackTarget {
  ott: Ott;
  titleId: string;
  contentId: string;
  seasonId: string;
  title: string;
  epLabel: string;
  epTitle: string;
  poster: string;
  backdrop: string;
  startSec: number;
  offlineDownloadId?: string;
  offlineIsHls?: boolean;
  offlineAudioTracks?: DownloadedAudioTrack[];
  offlineSubtitleTracks?: DownloadedSubtitleTrack[];
  nextEpisode?: {
    contentId: string;
    seasonId: string;
    epLabel: string;
    epTitle: string;
  };
  trackPref?: TrackPref | null;
  skipRange?: SkipRange | null;
  animeProvider?: string | null;
  animeExcludeProviders?: string[];
  animeSkipRanges?: AnimeSkipRanges | null;
  /** Preserves exact `startSec` on in-playback switches instead of clamping forward to older DB resume progress. */
  preservePosition?: boolean;
}

export interface DiscoveredTv {
  deviceId: string;
  name: string;
  host: string;
  port: number;
  protocolVersion: number;
  isManual: boolean;
}

export interface SavedTvDevice {
  deviceId: string;
  name: string;
  host: string;
  port: number;
  lastUsedAt: number;
}

export interface CastDeviceInfo {
  deviceId: string;
  deviceName: string;
  appVersion: string;
  protocolVersion: number;
  requiresPairing: boolean;
  paired: boolean;
}

export interface CastTrackItem {
  id: string;
  label: string;
  lang: string;
  selected: boolean;
}

export type CastPlaybackState =
  | "idle"
  | "buffering"
  | "playing"
  | "paused"
  | "error"
  | "otp_required";

export interface CastPlaybackStatus {
  state: CastPlaybackState | string;
  ott: string;
  titleId: string;
  contentId: string;
  title: string;
  episodeLabel: string;
  isSeries: boolean;
  seasonId: string;
  seasonNum: number;
  episodeNum: number;
  episodeTitle: string;
  positionMs: number;
  durationMs: number;
  hasNext: boolean;
  poster: string;
  backdrop: string;
  errorMessage: string;
  maxHeight: number;
  audioTracks: CastTrackItem[];
  subtitleTracks: CastTrackItem[];
  activeSubtitleId: string;
}

export type TvTokenSyncState = "idle" | "auto_syncing" | "needs_desktop_otp";

export interface CastSnapshot {
  savedTvs: SavedTvDevice[];
  activeTv: SavedTvDevice | null;
  discoveredTvs: DiscoveredTv[];
  status: CastPlaybackStatus;
  reachable: boolean;
  isScanning: boolean;
  subnetScanProgress: number | null;
  lastSubnetScanFound: number | null;
  tokenSyncState: TvTokenSyncState;
}

export interface CastPairingPayload {
  hosts: string[];
  port: number;
  pin: string;
  deviceId: string;
  deviceName: string;
}

export interface CastProbeResponse {
  info: CastDeviceInfo;
  host: string;
  port: number;
  savedDevice: SavedTvDevice | null;
}

export interface CastPlayRequest {
  ott: Ott;
  titleId: string;
  title: string;
  isSeries: boolean;
  poster: string;
  backdrop: string;
  contentId: string;
  seasonId: string;
  seasonNum: number;
  episodeNum: number;
  episodeTitle: string;
  stillUrl: string;
  positionMs: number;
  audioLang?: string;
  subtitleLang?: string;
}

export type CastControlAction =
  | "play"
  | "pause"
  | "toggle"
  | "seek"
  | "seek_delta"
  | "next"
  | "stop"
  | "set_audio"
  | "set_subtitle"
  | "set_quality";

export interface CastControlRequest {
  action: CastControlAction;
  positionMs?: number;
  deltaMs?: number;
  value?: string;
}
