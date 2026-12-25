import { buildAnimeSeasonId, getAnimeAudioFromIds, isAnimeOtt, parseAnimeEpisodeId } from "./anime.ts";
import { isWatchProgressCompleted, resolveWatchProgressMs } from "./resume.ts";
import type { ActivePlaybackTarget, DownloadRecord, WatchProgress } from "./types.ts";

/** Returns true when a paused or failed download needs OTP verification to resume. */
export function downloadNeedsOtp(d: DownloadRecord): boolean {
  if (isAnimeOtt(d.ott)) return false;
  if (d.status !== "paused" && d.status !== "failed") return false;
  const err = (d.error || "").toLowerCase();
  return (
    err.includes("session expired") ||
    err.includes("otp") ||
    err.includes("stream token expired") ||
    err.includes("no valid usertoken") ||
    err.includes("http 403") ||
    err.includes("http 410")
  );
}

export function parseEpisodeSortKey(epLabel: string): [number, number] {
  const m = epLabel.match(/S(\d+)\s*(?:·\s*)?E(\d+)/i);
  if (m) return [parseInt(m[1], 10), parseInt(m[2], 10)];
  const e = epLabel.match(/E(\d+)/i);
  if (e) return [1, parseInt(e[1], 10)];
  return [0, 0];
}

export interface DownloadsSummary {
  otpPausedCount: number;
  activeQueue: DownloadRecord[];
  completedOrEnded: DownloadRecord[];
  playableDownloads: DownloadRecord[];
  totalBytes: number;
}

export function computeDownloadsSummary(downloads: DownloadRecord[]): DownloadsSummary {
  const otpPausedCount = downloads.filter(downloadNeedsOtp).length;
  const activeQueue = downloads.filter(
    (d) => d.status === "queued" || d.status === "downloading" || d.status === "paused",
  );
  const completedOrEnded = downloads.filter(
    (d) => d.status !== "queued" && d.status !== "downloading" && d.status !== "paused",
  );
  const playableDownloads = completedOrEnded.filter(
    (d) => d.status === "completed" && d.fileExists,
  );
  const totalBytes = playableDownloads.reduce((sum, d) => sum + d.bytesWritten, 0);
  return {
    otpPausedCount,
    activeQueue,
    completedOrEnded,
    playableDownloads,
    totalBytes,
  };
}

/**
 * Builds an offline `ActivePlaybackTarget` for a completed download, restoring
 * its saved watch position and chaining to the next downloaded sibling episode if present.
 */
export function buildOfflinePlaybackTarget(
  record: DownloadRecord,
  playableDownloads: DownloadRecord[],
  continueWatching: WatchProgress[],
): ActivePlaybackTarget {
  const prog = continueWatching.find(
    (p) => p.ott === record.ott && p.contentId === record.contentId,
  );

  const isAnime = isAnimeOtt(record.ott);
  const animeEp = isAnime ? parseAnimeEpisodeId(record.contentId) : null;
  const animeAudio = animeEp?.audio ?? (isAnime ? getAnimeAudioFromIds(record.contentId) : null);

  let nextEpisode: ActivePlaybackTarget["nextEpisode"];
  if (record.epLabel) {
    const siblings = playableDownloads
      .filter((other) => {
        if (other.ott !== record.ott || other.titleId !== record.titleId || !other.epLabel) {
          return false;
        }
        if (isAnime && animeAudio) {
          return getAnimeAudioFromIds(other.contentId) === animeAudio;
        }
        return true;
      })
      .sort((a, b) => {
        const [as, ae] = parseEpisodeSortKey(a.epLabel);
        const [bs, be] = parseEpisodeSortKey(b.epLabel);
        return as !== bs ? as - bs : ae - be;
      });
    const idx = siblings.findIndex((s) => s.id === record.id);
    if (idx >= 0 && idx + 1 < siblings.length) {
      const next = siblings[idx + 1];
      const nextAnimeEp = isAnime ? parseAnimeEpisodeId(next.contentId) : null;
      nextEpisode = {
        contentId: next.contentId,
        seasonId: nextAnimeEp ? buildAnimeSeasonId(nextAnimeEp.releaseId, nextAnimeEp.audio) : "",
        epLabel: next.epLabel,
        epTitle: "",
      };
    }
  }

  return {
    ott: record.ott,
    titleId: record.titleId,
    contentId: record.contentId,
    seasonId:
      prog?.seasonId ||
      (animeEp ? buildAnimeSeasonId(animeEp.releaseId, animeEp.audio) : ""),
    title: record.title,
    epLabel: record.epLabel,
    epTitle: prog?.epTitle ?? "",
    poster: record.poster,
    backdrop: prog?.backdrop || record.poster,
    startSec:
      prog && !isWatchProgressCompleted(prog)
        ? resolveWatchProgressMs(prog).positionMs / 1000
        : 0,
    offlineDownloadId: record.id,
    offlineIsHls: record.filePath.toLowerCase().endsWith(".m3u8"),
    offlineAudioTracks: record.audioTracks ?? [],
    offlineSubtitleTracks: record.subtitleTracks ?? [],
    animeSkipRanges: isAnime ? (record.skipRanges ?? null) : undefined,
    nextEpisode,
  };
}
