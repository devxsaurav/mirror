import type {
  AnimeProviderInfo,
  AnimeSkipMode,
  AnimeSkipRanges,
  AppSettings,
  Ott,
  PlaybackSession,
  Season,
  SeasonEdition,
  SkipRange,
  SkipTimeRange,
} from "./types.ts";

export type AnimeAudioEdition = "sub" | "dub";

export interface AnimePreferences {
  audioEdition: AnimeAudioEdition;
  /** `"auto"` for automatic provider fallback, or a specific provider ID (e.g. `"anikoto"`, `"senshi"`). */
  provider: string;
  skipIntroMode: AnimeSkipMode;
  skipOutroMode: AnimeSkipMode;
}

export const DEFAULT_ANIME_PREFERENCES: AnimePreferences = {
  audioEdition: "sub",
  provider: "auto",
  skipIntroMode: "manual",
  skipOutroMode: "manual",
};

const ANIME_PREFS_STORAGE_KEY = "mirror.anime.prefs.v1";

export interface AnimeProviderOption {
  id: string;
  label: string;
  note?: string;
}

const KNOWN_PROVIDER_LABELS: Record<string, string> = {
  auto: "Auto (Best available)",
  miruro: "Miruro",
  animepahe: "AnimePahe",
  allmanga: "AllManga",
  animegg: "AnimeGG",
  anineko: "AniNeko",
  anikoto: "AniKoto",
  anizone: "AniZone",
  anibd: "AniBD",
  senshi: "Senshi",
  kaa: "KickAssAnime",
  animedunya: "AnimeDunya",
  anidbapp: "AniDB.app",
  animenosub: "AnimeNoSub",
  animeonsen: "AnimeOnsen",
  aniwaves: "AniWaves",
  reanime: "ReAnime",
};

export const DEFAULT_ANIME_PROVIDER_OPTIONS: AnimeProviderOption[] = [
  { id: "auto", label: "Auto (Best available)", note: "Automatic fallback across sources" },
  { id: "miruro", label: "Miruro" },
  { id: "animepahe", label: "AnimePahe" },
  { id: "allmanga", label: "AllManga" },
  { id: "animegg", label: "AnimeGG" },
  { id: "anineko", label: "AniNeko" },
  { id: "anikoto", label: "AniKoto" },
  { id: "anizone", label: "AniZone", note: "Sub only" },
  { id: "anibd", label: "AniBD" },
  { id: "senshi", label: "Senshi" },
  { id: "kaa", label: "KickAssAnime" },
  { id: "animedunya", label: "AnimeDunya", note: "Sub only" },
  { id: "anidbapp", label: "AniDB.app" },
  { id: "animenosub", label: "AnimeNoSub" },
  { id: "animeonsen", label: "AnimeOnsen", note: "Sub only" },
  { id: "aniwaves", label: "AniWaves" },
];

export function filterAnimeProvidersForAudio(
  providers: readonly AnimeProviderInfo[],
  audio?: AnimeAudioEdition | null,
): AnimeProviderInfo[] {
  return providers.filter((p) => {
    if (!p.configured) return false;
    if (audio === "sub") return p.supportsSub;
    if (audio === "dub") return p.supportsDub;
    return p.supportsSub || p.supportsDub;
  });
}

export function providersToOptions(
  providers: readonly AnimeProviderInfo[],
  audio?: AnimeAudioEdition | null,
): AnimeProviderOption[] {
  const filtered = filterAnimeProvidersForAudio(providers, audio);
  return [
    { id: "auto", label: "Auto (Best available)", note: "Races all sources" },
    ...filtered.map((p) => ({
      id: p.name,
      label: p.label || formatAnimeProviderName(p.name),
      note:
        p.supportsSub && p.supportsDub
          ? "Sub · Dub"
          : p.supportsSub
            ? "Sub only"
            : p.supportsDub
              ? "Dub only"
              : undefined,
    })),
  ];
}

export function formatAnimeProviderName(providerId: string | null | undefined): string {
  const clean = (providerId ?? "").trim().toLowerCase();
  if (!clean || clean === "auto") return "Auto";
  if (KNOWN_PROVIDER_LABELS[clean]) return KNOWN_PROVIDER_LABELS[clean];
  return clean
    .split(/[-_\s]+/)
    .filter(Boolean)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join(" ");
}

export function mergeAnimeProviderOptions(
  dynamicProviders?: readonly string[] | null,
): AnimeProviderOption[] {
  const seen = new Set<string>();
  const out: AnimeProviderOption[] = [];

  const push = (id: string, note?: string) => {
    const clean = id.trim().toLowerCase();
    if (!clean || seen.has(clean)) return;
    seen.add(clean);
    out.push({
      id: clean,
      label: formatAnimeProviderName(clean),
      note,
    });
  };

  push("auto", "Automatic fallback across sources");

  if (dynamicProviders && dynamicProviders.length > 0) {
    for (const p of dynamicProviders) {
      push(p);
    }
    return out;
  }

  for (const preset of DEFAULT_ANIME_PROVIDER_OPTIONS) {
    push(preset.id, preset.note);
  }
  return out;
}

export function isAnimeOtt(ott: Ott | string | null | undefined): boolean {
  return (ott ?? "").trim().toLowerCase() === "anime";
}

/** VegaPlay titles browse like any other catalog but play in the site's own embedded page. */
export function isVegaOtt(ott: Ott | string | null | undefined): boolean {
  return ott === "vega";
}

/** Catalogs whose artwork is titled 2:3 posters rather than 16:9 cards. */
export function usesPosterArt(ott: Ott | string | null | undefined): boolean {
  return isAnimeOtt(ott) || isVegaOtt(ott);
}

export interface ParsedAnimeSeasonId {
  releaseId: string;
  audio: AnimeAudioEdition;
}

export interface ParsedAnimeEpisodeId {
  releaseId: string;
  audio: AnimeAudioEdition;
  episode: number;
}

const DECIMAL_ID_RE = /^\d+$/;

export function isDecimalAniListId(raw: string | null | undefined): boolean {
  return DECIMAL_ID_RE.test((raw ?? "").trim());
}

/** Parses `<anilistId>:<sub|dub>` season IDs. */
export function parseAnimeSeasonId(seasonId: string | null | undefined): ParsedAnimeSeasonId | null {
  const trimmed = (seasonId ?? "").trim();
  if (!trimmed) return null;
  const parts = trimmed.split(":");
  if (parts.length !== 2) return null;
  const [releaseId, rawAudio] = parts;
  if (!DECIMAL_ID_RE.test(releaseId)) return null;
  const audio = rawAudio.toLowerCase();
  if (audio !== "sub" && audio !== "dub") return null;
  return { releaseId, audio };
}

/** Parses `<anilistId>:<sub|dub>:<episode>` episode IDs. */
export function parseAnimeEpisodeId(
  contentId: string | null | undefined,
): ParsedAnimeEpisodeId | null {
  const trimmed = (contentId ?? "").trim();
  if (!trimmed) return null;
  const parts = trimmed.split(":");
  if (parts.length !== 3) return null;
  const [releaseId, rawAudio, rawEp] = parts;
  if (!DECIMAL_ID_RE.test(releaseId)) return null;
  const audio = rawAudio.toLowerCase();
  if (audio !== "sub" && audio !== "dub") return null;
  const episode = Number.parseInt(rawEp, 10);
  if (!Number.isFinite(episode) || episode < 1 || String(episode) !== rawEp) return null;
  return { releaseId, audio, episode };
}

export function buildAnimeSeasonId(releaseId: string, audio: AnimeAudioEdition): string {
  return `${releaseId.trim()}:${audio}`;
}

export function buildAnimeEpisodeId(
  releaseId: string,
  audio: AnimeAudioEdition,
  episode: number,
): string {
  return `${releaseId.trim()}:${audio}:${Math.max(1, Math.round(episode))}`;
}

export function switchAnimeSeasonAudio(
  seasonId: string,
  audio: AnimeAudioEdition,
): string | null {
  const parsed = parseAnimeSeasonId(seasonId);
  if (parsed) return buildAnimeSeasonId(parsed.releaseId, audio);
  const trimmed = seasonId.trim();
  if (DECIMAL_ID_RE.test(trimmed)) return buildAnimeSeasonId(trimmed, audio);
  return null;
}

export function switchAnimeEpisodeAudio(
  contentId: string,
  audio: AnimeAudioEdition,
): string | null {
  const parsed = parseAnimeEpisodeId(contentId);
  if (!parsed) return null;
  return buildAnimeEpisodeId(parsed.releaseId, audio, parsed.episode);
}

export const ANIME_EPISODES_PER_PAGE = 50;

export function getReleasedEpisodeCount(
  season: Pick<Season, "episodes"> | null | undefined,
  loadedEpisodes: readonly { num: number }[] = [],
): number {
  const fromSeason =
    typeof season?.episodes === "number" && Number.isFinite(season.episodes) && season.episodes > 0
      ? Math.floor(season.episodes)
      : 0;
  let maxLoaded = 0;
  for (const ep of loadedEpisodes) {
    if (typeof ep.num === "number" && Number.isFinite(ep.num) && ep.num > maxLoaded) {
      maxLoaded = Math.floor(ep.num);
    }
  }
  return Math.max(fromSeason, maxLoaded);
}

export function getAnimeEpisodePage(
  episodeNumber: number,
  perPage = ANIME_EPISODES_PER_PAGE,
): number {
  const safeEp = Math.max(1, Math.floor(episodeNumber));
  const safePerPage = Math.max(1, Math.floor(perPage));
  return Math.floor((safeEp - 1) / safePerPage) + 1;
}

export type EpisodeJumpValidation =
  | {
      ok: true;
      episodeNumber: number;
      page: number;
    }
  | {
      ok: false;
      reason: "empty" | "invalid" | "unreleased" | "out_of_range";
      message: string;
    };

/**
 * Validates a user-entered anime episode number against the season's released
 * episode count and computes the exact 1-based backend page (`50` episodes/page).
 */
export function validateAnimeEpisodeJump(
  rawInput: string,
  releasedEpisodes: number,
  perPage = ANIME_EPISODES_PER_PAGE,
): EpisodeJumpValidation {
  const trimmed = (rawInput ?? "").trim();
  if (!trimmed) {
    return {
      ok: false,
      reason: "empty",
      message: "Enter an episode number.",
    };
  }
  if (!/^\d+$/.test(trimmed)) {
    return {
      ok: false,
      reason: "invalid",
      message: "Enter a whole episode number.",
    };
  }
  const episodeNumber = Number.parseInt(trimmed, 10);
  if (!Number.isSafeInteger(episodeNumber) || episodeNumber < 1) {
    return {
      ok: false,
      reason: "invalid",
      message: "Episode number must be 1 or higher.",
    };
  }
  const released = Number.isFinite(releasedEpisodes) ? Math.max(0, Math.floor(releasedEpisodes)) : 0;
  if (released <= 0) {
    return {
      ok: false,
      reason: "unreleased",
      message: "No released episodes are available yet.",
    };
  }
  if (episodeNumber > released) {
    return {
      ok: false,
      reason: "out_of_range",
      message:
        released === 1
          ? "Only episode 1 has been released."
          : `Only episodes 1–${released} have been released.`,
    };
  }
  return {
    ok: true,
    episodeNumber,
    page: getAnimeEpisodePage(episodeNumber, perPage),
  };
}

/**
 * Remaps loaded anime episode IDs to a target audio edition (`sub` or `dub`)
 * without re-fetching metadata (titles, stills, and summaries are identical across editions).
 */
export function remapAnimeEpisodesAudio<T extends { id: string }>(
  episodes: readonly T[],
  audio: AnimeAudioEdition,
): T[] {
  return episodes.map((ep) => {
    const nextId = switchAnimeEpisodeAudio(ep.id, audio);
    return nextId && nextId !== ep.id ? { ...ep, id: nextId } : ep;
  });
}

export function getAnimeAudioFromIds(
  contentId?: string | null,
  seasonId?: string | null,
): AnimeAudioEdition | null {
  const ep = parseAnimeEpisodeId(contentId);
  if (ep) return ep.audio;
  const se = parseAnimeSeasonId(seasonId);
  if (se) return se.audio;
  return null;
}

export function getAnimeAudioLabel(
  audio: AnimeAudioEdition | string | null | undefined,
  compact = false,
): string {
  const clean = (audio ?? "").trim().toLowerCase();
  if (clean === "dub") return compact ? "Dub" : "English dub";
  if (clean === "sub") return compact ? "Sub" : "Subtitled";
  return compact ? clean.toUpperCase() : clean;
}

/**
 * Returns the selectable Sub/Dub editions for a season. Uses backend-supplied
 * `season.editions` when present, or derives standard Subtitled / English dub
 * editions for `ott === "anime"` from the season's AniList release ID.
 */
export function getSeasonEditions(
  season: Season | null | undefined,
  ott: Ott,
): SeasonEdition[] {
  if (!season) return [];
  if (season.editions && season.editions.length > 0) {
    return season.editions;
  }
  if (!isAnimeOtt(ott)) return [];
  const parsed = parseAnimeSeasonId(season.id);
  const releaseId = parsed?.releaseId ?? (isDecimalAniListId(season.id) ? season.id.trim() : "");
  if (!releaseId) return [];
  return [
    { id: buildAnimeSeasonId(releaseId, "sub"), code: "sub", label: "Subtitled" },
    { id: buildAnimeSeasonId(releaseId, "dub"), code: "dub", label: "English dub" },
  ];
}

/**
 * Finds the `Season` entry corresponding to a selected season or edition ID
 * (e.g. matching `"21:dub"` to a season whose `id` is `"21:sub"` with a `"21:dub"` edition).
 */
export function findSeasonForSelection(
  seasons: readonly Season[],
  selectedSeasonId: string,
): Season | null {
  if (!selectedSeasonId || seasons.length === 0) return null;
  const exact = seasons.find(
    (s) => s.id === selectedSeasonId || s.editions?.some((e) => e.id === selectedSeasonId),
  );
  if (exact) return exact;
  const parsed = parseAnimeSeasonId(selectedSeasonId);
  if (!parsed) return null;
  return (
    seasons.find((s) => {
      const sParsed = parseAnimeSeasonId(s.id);
      return sParsed?.releaseId === parsed.releaseId || s.id === parsed.releaseId;
    }) ?? null
  );
}

/**
 * Resolves the concrete season/edition ID when switching releases while keeping the user's
 * currently selected Sub/Dub edition intact.
 */
export function resolveSeasonEditionId(
  season: Season,
  preferredAudio: AnimeAudioEdition,
  ott: Ott,
): string {
  const editions = getSeasonEditions(season, ott);
  if (editions.length === 0) return season.id;
  const matched = editions.find((e) => e.code.toLowerCase() === preferredAudio);
  return matched?.id ?? editions[0].id;
}

function normalizeSkipMode(raw: unknown, fallback: AnimeSkipMode): AnimeSkipMode {
  if (raw === "manual" || raw === "auto" || raw === "off") return raw;
  return fallback;
}

function normalizeAudioEdition(raw: unknown, fallback: AnimeAudioEdition): AnimeAudioEdition {
  if (raw === "sub" || raw === "dub") return raw;
  return fallback;
}

declare const localStorage: { getItem(key: string): string | null; setItem(key: string, value: string): void };

export function readLocalAnimePreferences(): Partial<AnimePreferences> {
  try {
    if (typeof localStorage === "undefined") return {};
    const raw = localStorage.getItem(ANIME_PREFS_STORAGE_KEY);
    if (!raw) return {};
    const parsed = JSON.parse(raw) as Record<string, unknown>;
    if (!parsed || typeof parsed !== "object") return {};
    const out: Partial<AnimePreferences> = {};
    if (parsed.audioEdition === "sub" || parsed.audioEdition === "dub") {
      out.audioEdition = parsed.audioEdition;
    }
    if (typeof parsed.provider === "string" && parsed.provider.trim()) {
      out.provider = parsed.provider.trim().toLowerCase();
    }
    if (
      parsed.skipIntroMode === "manual" ||
      parsed.skipIntroMode === "auto" ||
      parsed.skipIntroMode === "off"
    ) {
      out.skipIntroMode = parsed.skipIntroMode;
    }
    if (
      parsed.skipOutroMode === "manual" ||
      parsed.skipOutroMode === "auto" ||
      parsed.skipOutroMode === "off"
    ) {
      out.skipOutroMode = parsed.skipOutroMode;
    }
    return out;
  } catch {
    return {};
  }
}

export function writeLocalAnimePreferences(prefs: AnimePreferences): void {
  try {
    if (typeof localStorage === "undefined") return;
    localStorage.setItem(ANIME_PREFS_STORAGE_KEY, JSON.stringify(prefs));
  } catch {
    // ignore storage failures in private webviews
  }
}

/**
 * Resolves effective anime preferences from `AppSettings` (when persisted by Rust)
 * with graceful fallback to local storage and `settings.skipIntro`.
 */
export function resolveAnimePreferences(settings?: AppSettings | null): AnimePreferences {
  const local = readLocalAnimePreferences();
  const fallbackSkipIntro: AnimeSkipMode =
    settings && settings.skipIntro === false ? "off" : DEFAULT_ANIME_PREFERENCES.skipIntroMode;

  return {
    audioEdition: normalizeAudioEdition(
      settings?.animeAudioPref ?? local.audioEdition,
      DEFAULT_ANIME_PREFERENCES.audioEdition,
    ),
    provider:
      (settings?.animeProvider ?? local.provider ?? DEFAULT_ANIME_PREFERENCES.provider)
        .trim()
        .toLowerCase() || "auto",
    skipIntroMode: normalizeSkipMode(
      settings?.animeSkipIntro ?? local.skipIntroMode,
      fallbackSkipIntro,
    ),
    skipOutroMode: normalizeSkipMode(
      settings?.animeSkipOutro ?? local.skipOutroMode,
      DEFAULT_ANIME_PREFERENCES.skipOutroMode,
    ),
  };
}

export function patchAnimePreferencesInSettings(
  settings: AppSettings,
  patch: Partial<AnimePreferences>,
): AppSettings {
  const merged: AnimePreferences = {
    ...resolveAnimePreferences(settings),
    ...patch,
  };
  writeLocalAnimePreferences(merged);
  return {
    ...settings,
    animeAudioPref: merged.audioEdition,
    animeProvider: merged.provider,
    animeSkipIntro: merged.skipIntroMode,
    animeSkipOutro: merged.skipOutroMode,
  };
}

// ---------------------------------------------------------------------------
// Skip Intro / Outro normalization & stateful SegmentSkipper
// ---------------------------------------------------------------------------

export interface NormalizedSkipSegment {
  startSec: number;
  endSec: number;
  source?: string;
}

export interface NormalizedSkipSegments {
  intro: NormalizedSkipSegment | null;
  outro: NormalizedSkipSegment | null;
}

export type SkipSegmentKind = "intro" | "outro";

function normalizePairToSeconds(
  startRaw: number | undefined | null,
  endRaw: number | undefined | null,
  source?: string,
  durationSec?: number,
  assumeMs?: boolean,
): NormalizedSkipSegment | null {
  if (
    typeof startRaw !== "number" ||
    typeof endRaw !== "number" ||
    !Number.isFinite(startRaw) ||
    !Number.isFinite(endRaw) ||
    startRaw < 0 ||
    endRaw <= startRaw
  ) {
    return null;
  }

  let startSec = startRaw;
  let endSec = endRaw;
  const looksLikeMs =
    assumeMs === true ||
    endRaw > 7200 ||
    (durationSec !== undefined && durationSec > 0 && endRaw > durationSec * 1.5 && endRaw / 1000 <= durationSec + 30);

  if (looksLikeMs) {
    startSec = startRaw / 1000;
    endSec = endRaw / 1000;
  }

  if (endSec <= startSec) return null;
  return { startSec, endSec, source };
}

function normalizeTimeRange(
  range: SkipTimeRange | null | undefined,
  durationSec?: number,
): NormalizedSkipSegment | null {
  if (!range) return null;
  if (typeof range.startMs === "number" && typeof range.endMs === "number") {
    return normalizePairToSeconds(range.startMs, range.endMs, range.source, durationSec, true);
  }
  if (typeof range.startSec === "number" && typeof range.endSec === "number") {
    return normalizePairToSeconds(range.startSec, range.endSec, range.source, durationSec, false);
  }
  return normalizePairToSeconds(range.start, range.end, range.source, durationSec);
}

/**
 * Merges episode-level skip ranges (from AniSkip / provider metadata on `PlaybackSession`)
 * with user-marked per-title `SkipRange`. A valid manually saved intro takes priority
 * over AniSkip/session intro ranges so user markers always apply; outro still prefers
 * episode-level AniSkip/session ranges when available.
 */
export function resolveSkipSegments(
  sessionSkipRanges?: AnimeSkipRanges | null,
  savedSkipRange?: SkipRange | null,
  durationSec?: number,
): NormalizedSkipSegments {
  const sessionIntro = normalizeTimeRange(sessionSkipRanges?.intro, durationSec);
  const sessionOutro = normalizeTimeRange(sessionSkipRanges?.outro, durationSec);

  const savedSource = savedSkipRange?.source?.trim() || "manual";
  const savedIntro = savedSkipRange
    ? normalizePairToSeconds(
        savedSkipRange.introStart,
        savedSkipRange.introEnd,
        savedSource,
        durationSec,
        false,
      )
    : null;
  const savedOutro = savedSkipRange
    ? normalizePairToSeconds(
        savedSkipRange.outroStart,
        savedSkipRange.outroEnd,
        savedSource,
        durationSec,
        false,
      )
    : null;

  const isManualSavedIntro =
    savedIntro !== null && savedSource.toLowerCase() === "manual";

  return {
    intro: isManualSavedIntro ? savedIntro : (sessionIntro ?? savedIntro),
    outro: sessionOutro ?? savedOutro,
  };
}

/**
 * Lightweight local segment skipper (mirrors `projector-remote`'s `SegmentSkipper.kt`):
 * - Checks whether current playback position falls inside an intro or outro window.
 * - Supports `"manual"`, `"auto"`, and `"off"` modes independently for intro and outro.
 * - Ensures `"auto"` only fires once per segment per episode, and never fights a user
 *   who manually seeks back into an opening or ending song.
 */
export class SegmentSkipper {
  private episodeKey = "";
  private handled = new Set<SkipSegmentKind>();
  private intro: NormalizedSkipSegment | null = null;
  private outro: NormalizedSkipSegment | null = null;
  private introMode: AnimeSkipMode = "manual";
  private outroMode: AnimeSkipMode = "manual";

  load(
    episodeKey: string,
    segments: NormalizedSkipSegments,
    modes: { intro: AnimeSkipMode; outro: AnimeSkipMode },
  ): void {
    if (this.episodeKey !== episodeKey) {
      this.handled.clear();
      this.episodeKey = episodeKey;
    }
    this.update(segments, modes);
  }

  update(
    segments: NormalizedSkipSegments,
    modes: { intro: AnimeSkipMode; outro: AnimeSkipMode },
  ): void {
    this.intro = segments.intro;
    this.outro = segments.outro;
    this.introMode = modes.intro;
    this.outroMode = modes.outro;
  }

  private contains(
    seg: NormalizedSkipSegment | null,
    posSec: number,
    durSec: number,
  ): boolean {
    if (!seg || !Number.isFinite(posSec) || !Number.isFinite(durSec) || durSec <= 0) {
      return false;
    }
    // Allow tiny slack (1s) so ranges that end right at the end of the file still trigger.
    const clampedEnd = Math.min(seg.endSec, durSec);
    return clampedEnd > seg.startSec && posSec >= seg.startSec && posSec < clampedEnd - 0.5;
  }

  active(posSec: number, durSec: number): SkipSegmentKind | null {
    if (this.introMode !== "off" && this.contains(this.intro, posSec, durSec)) {
      return "intro";
    }
    if (this.outroMode !== "off" && this.contains(this.outro, posSec, durSec)) {
      return "outro";
    }
    return null;
  }

  shouldAutoSkip(kind: SkipSegmentKind): boolean {
    if (this.handled.has(kind)) return false;
    return (kind === "intro" ? this.introMode : this.outroMode) === "auto";
  }

  skip(kind: SkipSegmentKind, posSec: number, durSec: number): number | null {
    if (this.active(posSec, durSec) !== kind) return null;
    const seg = kind === "intro" ? this.intro : this.outro;
    if (!seg) return null;
    this.handled.add(kind);
    return durSec > 0 ? Math.min(seg.endSec, Math.max(0, durSec - 0.5)) : seg.endSec;
  }

  manualSeek(posSec: number, durSec: number): void {
    const inside = this.active(posSec, durSec);
    if (inside) {
      this.handled.add(inside);
    }
  }

  getSegments(): NormalizedSkipSegments {
    return { intro: this.intro, outro: this.outro };
  }
}

// ---------------------------------------------------------------------------
// Direct MP4 vs HLS stream detection for anime playback
// ---------------------------------------------------------------------------

/**
 * Returns true when a resolved `PlaybackSession` points to a direct progressive
 * video (MP4/WebM/MKV) rather than an HLS `.m3u8` playlist.
 */
export function isDirectVideoSession(session: PlaybackSession | null | undefined): boolean {
  if (!session) return false;
  const mime = (session.mimeType ?? "").trim().toLowerCase();
  if (mime.includes("mpegurl") || mime.includes("hls")) return false;
  if (mime.startsWith("video/mp4") || mime.startsWith("video/webm") || mime.startsWith("video/x-matroska")) {
    return true;
  }
  const url = (session.proxyMasterUrl || session.directUrl || "").toLowerCase();
  if (/\.m3u8(?:[?#]|$)/.test(url) || url.includes("/master.m3u8")) return false;
  if (url.includes("/media/") || /\.(mp4|m4v|webm)(?:[?#]|$)/.test(url)) return true;
  return false;
}

// ---------------------------------------------------------------------------
// Actionable Anime Error Formatting
// ---------------------------------------------------------------------------

export interface FormattedAnimeError {
  headline: string;
  detail: string;
  canSwitchAudio: boolean;
  canSwitchProvider: boolean;
  isNetwork: boolean;
}

export function formatAnimePlaybackError(
  rawError: unknown,
  ctx?: {
    audio?: AnimeAudioEdition | null;
    provider?: string | null;
    epLabel?: string | null;
  },
): FormattedAnimeError {
  const raw = String(rawError ?? "").trim();
  const lower = raw.toLowerCase();
  const audio = ctx?.audio ?? null;
  const otherAudioLabel = audio === "dub" ? "Subtitled" : "English dub";
  const providerLabel = ctx?.provider && ctx.provider !== "auto"
    ? formatAnimeProviderName(ctx.provider)
    : null;

  const isNetwork =
    lower.includes("network") ||
    lower.includes("dns") ||
    lower.includes("timed out") ||
    lower.includes("timeout") ||
    lower.includes("connection refused") ||
    lower.includes("connect");

  if (
    lower.includes("not released") ||
    lower.includes("not aired") ||
    lower.includes("unreleased") ||
    lower.includes("upcoming")
  ) {
    return {
      headline: "Episode hasn't aired yet",
      detail: "Check back after release once anime sources publish the stream.",
      canSwitchAudio: false,
      canSwitchProvider: false,
      isNetwork: false,
    };
  }

  if (lower.includes("unknown anime provider")) {
    return {
      headline: "Selected anime source is unavailable",
      detail: "Switch to Auto or pick another available source.",
      canSwitchAudio: false,
      canSwitchProvider: true,
      isNetwork: false,
    };
  }

  if (
    lower.includes("no available dub source") ||
    (lower.includes("dub") &&
      (lower.includes("only") || lower.includes("unavailable") || lower.includes("not found") || lower.includes("missing")))
  ) {
    return {
      headline: "English dub isn't available for this episode",
      detail: providerLabel
        ? `${providerLabel} doesn't have a dub stream here. Switch to ${otherAudioLabel} or try another source.`
        : `Switch to ${otherAudioLabel} or try another anime source.`,
      canSwitchAudio: true,
      canSwitchProvider: true,
      isNetwork: false,
    };
  }

  if (
    lower.includes("no available sub source") ||
    lower.includes("no provider") ||
    lower.includes("all providers failed") ||
    lower.includes("no working stream") ||
    lower.includes("no direct stream") ||
    lower.includes("stream unavailable")
  ) {
    return {
      headline: "No playable stream found",
      detail: audio
        ? `Sources couldn't resolve ${ctx?.epLabel ? `${ctx.epLabel} ` : ""}(${getAnimeAudioLabel(audio, true)}). Try ${otherAudioLabel}, pick a different source, or retry shortly.`
        : "No anime source returned a playable stream for this episode. Try another source or retry.",
      canSwitchAudio: Boolean(audio),
      canSwitchProvider: true,
      isNetwork: false,
    };
  }

  if (lower.includes("providers timed out")) {
    return {
      headline: "Anime sources timed out",
      detail: "All sources took too long to respond. Retry or pick a specific source.",
      canSwitchAudio: Boolean(audio),
      canSwitchProvider: true,
      isNetwork: true,
    };
  }

  if (isNetwork) {
    return {
      headline: "Couldn't reach anime source",
      detail: providerLabel
        ? `${providerLabel} timed out or didn't respond. Retry or switch to Auto source.`
        : "The anime source timed out. Check your connection, retry, or switch sources.",
      canSwitchAudio: false,
      canSwitchProvider: true,
      isNetwork: true,
    };
  }

  return {
    headline: providerLabel ? `${providerLabel} couldn't play this episode` : "Anime stream failed to load",
    detail: raw || "Try another source, switch Sub/Dub, or retry.",
    canSwitchAudio: Boolean(audio),
    canSwitchProvider: true,
    isNetwork: false,
  };
}
