import { findSeasonForSelection } from "./anime.ts";
import { isCompletedMs } from "./tracks.ts";
import type { ActivePlaybackTarget, Episode, Ott, Season, WatchProgress } from "./types.ts";

export interface NextEpisodeRef {
  contentId: string;
  seasonId: string;
  seasonNum: number;
  episodeNum: number;
  episodeTitle: string;
  stillUrl: string;
}

export interface SeriesPrimaryCta {
  label: string;
  contentId: string;
  seasonId: string;
  seasonNum: number;
  episodeNum: number;
  episodeTitle: string;
  stillUrl: string;
  startPositionMs: number;
}

export interface PlaybackLaunchTarget {
  contentId: string;
  seasonId: string;
  seasonNum: number;
  episodeNum: number;
  episodeTitle: string;
  stillUrl: string;
  startPositionMs: number;
  isSeries: boolean;
}

export interface SavedPlaybackState {
  contentId: string;
  seasonId: string;
  seasonNum: number;
  episodeNum: number;
  episodeTitle: string;
  stillUrl: string;
  positionMs: number;
  savedAtMs: number;
}

export interface ResolvedPlaybackTarget {
  contentId: string;
  seasonId: string;
  seasonNum: number;
  episodeNum: number;
  episodeTitle: string;
  stillUrl: string;
  startPositionMs: number;
}

export interface ResolveResumeRequest {
  ott: Ott;
  titleId: string;
  isRestoringInstance?: boolean;
  isOffline?: boolean;
  intentTarget: PlaybackLaunchTarget;
  savedState?: SavedPlaybackState | null;
  fallbackStillUrl?: string;
}

export interface ResolveSeriesCtaRequest {
  ott: Ott;
  titleId: string;
  selectedSeason: Season | null;
  episodes: Episode[];
  defaultStillUrl: string;
}

/** Parses `(seasonNum, episodeNum)` from labels like `"S2 E1"`, `"S2 · E6"`, `"S01E03"`. */
export function parseEpisodeLabelNumbers(epLabel: string): {
  seasonNum: number;
  episodeNum: number;
} {
  const trimmed = (epLabel || "").trim();
  if (!trimmed) return { seasonNum: 0, episodeNum: 0 };
  const sMatch = trimmed.match(/S(\d+)/i);
  const eMatch = trimmed.match(/E(\d+)/i);
  return {
    seasonNum: sMatch ? parseInt(sMatch[1], 10) : 0,
    episodeNum: eMatch ? parseInt(eMatch[1], 10) : 0,
  };
}

/** Resolves effective millisecond position & duration from a `WatchProgress` record. */
export function resolveWatchProgressMs(
  item: Pick<WatchProgress, "positionSec" | "durationSec" | "positionMs" | "durationMs">,
): { positionMs: number; durationMs: number } {
  const positionMs =
    typeof item.positionMs === "number" && item.positionMs > 0
      ? Math.round(item.positionMs)
      : Number.isFinite(item.positionSec) && item.positionSec > 0
        ? Math.round(item.positionSec * 1000)
        : 0;
  const durationMs =
    typeof item.durationMs === "number" && item.durationMs > 0
      ? Math.round(item.durationMs)
      : Number.isFinite(item.durationSec) && item.durationSec > 0
        ? Math.round(item.durationSec * 1000)
        : 0;
  return { positionMs, durationMs };
}

/** Returns true when a progress record is completed per explicit flag or `isCompletedMs`. */
export function isWatchProgressCompleted(
  item: Pick<
    WatchProgress,
    "completed" | "positionSec" | "durationSec" | "positionMs" | "durationMs"
  >,
): boolean {
  const { positionMs, durationMs } = resolveWatchProgressMs(item);
  return Boolean(item.completed) || isCompletedMs(positionMs, durationMs);
}

/** Returns true when a Continue Watching item represents a completed episode with a resolved Up Next target. */
export function hasUpNextEpisode(item: WatchProgress): boolean {
  return (
    isWatchProgressCompleted(item) &&
    !item.seriesFinished &&
    Boolean(item.nextContentId?.trim())
  );
}

/** Formats the Up Next episode badge label, e.g. `"S2 E1"`. */
export function formatUpNextEpLabel(item: WatchProgress): string {
  const sNum = Math.max(1, item.nextSeasonNum || 1);
  const eNum = Math.max(1, item.nextEpisodeNum || 1);
  return `S${sNum} E${eNum}`;
}

/** Builds the playback target for clicking or casting a Continue Watching card (handles Up Next). */
export function buildContinueWatchingTarget(item: WatchProgress): ActivePlaybackTarget {
  if (hasUpNextEpisode(item)) {
    return {
      ott: item.ott,
      titleId: item.titleId,
      contentId: item.nextContentId!.trim(),
      seasonId: item.nextSeasonId || item.seasonId,
      title: item.title,
      epLabel: formatUpNextEpLabel(item),
      epTitle: item.nextEpisodeTitle || "",
      poster: item.poster,
      backdrop: item.nextStillUrl || item.backdrop || item.poster,
      startSec: 0,
    };
  }
  const { positionMs } = resolveWatchProgressMs(item);
  const completed = isWatchProgressCompleted(item);
  return {
    ott: item.ott,
    titleId: item.titleId,
    contentId: item.contentId,
    seasonId: item.seasonId,
    title: item.title,
    epLabel: item.epLabel,
    epTitle: item.epTitle,
    poster: item.poster,
    backdrop: item.backdrop || item.poster,
    startSec: completed ? 0 : positionMs / 1000,
  };
}

/**
 * Picks the initial season to display on a series detail screen:
 * 1. If the most recently watched episode is completed and has a resolved `nextSeasonId`, jump to it.
 * 2. Otherwise stay on the most recently watched season.
 * 3. Otherwise default to Season 1 (or the lowest-numbered season).
 */
export function pickInitialSeasonId(
  seasons: Season[],
  progress: Record<string, WatchProgress>,
  fallbackSeasonId: string,
): string {
  if (seasons.length === 0) return fallbackSeasonId;

  let latest: WatchProgress | null = null;
  for (const p of Object.values(progress)) {
    if (!latest || p.updatedAt > latest.updatedAt) {
      latest = p;
    }
  }
  if (latest) {
    if (
      isWatchProgressCompleted(latest) &&
      latest.nextSeasonId &&
      findSeasonForSelection(seasons, latest.nextSeasonId)
    ) {
      return latest.nextSeasonId;
    }
    if (latest.seasonId && findSeasonForSelection(seasons, latest.seasonId)) {
      return latest.seasonId;
    }
    const m = latest.epLabel.match(/^S(\d+)/i);
    if (m) {
      const sNum = parseInt(m[1], 10);
      const matched = seasons.find((s) => s.number === sNum);
      if (matched) return matched.id;
    }
  }

  const seasonOne = seasons.find((s) => s.number === 1);
  if (seasonOne) return seasonOne.id;
  const lowest = [...seasons].sort((a, b) => a.number - b.number)[0];
  return lowest?.id || fallbackSeasonId;
}
