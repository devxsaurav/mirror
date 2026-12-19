import {
  downloadNeedsOtp,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  isAnimeOtt,
  type DownloadRecord,
} from "@mirror/client";

function statusPriority(d: DownloadRecord): number {
  if (d.status === "completed" && d.fileExists) return 5;
  if (d.status === "downloading") return 4;
  if (d.status === "queued") return 3;
  if (d.status === "paused") return 2;
  if (d.status === "completed" && !d.fileExists) return 1;
  return 0;
}

function compareRecency(a: DownloadRecord, b: DownloadRecord): number {
  const updatedDiff = (b.updatedAt || 0) - (a.updatedAt || 0);
  if (updatedDiff !== 0) return updatedDiff;
  const createdDiff = (b.createdAt || 0) - (a.createdAt || 0);
  if (createdDiff !== 0) return createdDiff;
  return statusPriority(b) - statusPriority(a);
}

/**
 * Selects the newest/most-actionable download record per `contentId` for a title.
 * Prevents stale older `failed`/`cancelled` rows from overwriting newer active or completed rows
 * when SQLite returns records in `ORDER BY created_at DESC` order.
 */
export function selectLatestDownloadsByContentId(
  downloads: DownloadRecord[],
  ott: string,
  titleId: string,
): Map<string, DownloadRecord> {
  const map = new Map<string, DownloadRecord>();
  for (const d of downloads) {
    if (d.ott !== ott || d.titleId !== titleId) continue;
    const prev = map.get(d.contentId);
    if (!prev || compareRecency(d, prev) < 0) {
      map.set(d.contentId, d);
    }
  }
  return map;
}

/**
 * Maps `${ott}:${contentId}` to the newest completed download whose files exist on device.
 */
export function buildOfflineByContentKey(downloads: DownloadRecord[]): Map<string, string> {
  const best = new Map<string, DownloadRecord>();
  for (const d of downloads) {
    if (d.status !== "completed" || !d.fileExists) continue;
    const key = `${d.ott}:${d.contentId}`;
    const prev = best.get(key);
    if (!prev || compareRecency(d, prev) < 0) {
      best.set(key, d);
    }
  }
  const result = new Map<string, string>();
  for (const [key, rec] of best) {
    result.set(key, rec.id);
  }
  return result;
}

/** Formats episode label and anime edition tag (`"S1 E1 · Dub"`). */
export function formatDownloadMetaLabel(d: DownloadRecord): string {
  const edition = isAnimeOtt(d.ott) ? getAnimeAudioFromIds(d.contentId) : null;
  const editionTag = edition ? getAnimeAudioLabel(edition, true) : "";
  return [d.epLabel, editionTag].filter(Boolean).join(" · ");
}

/** Formats full human/screen-reader name for a download item (`"One Piece S1 E1 · Dub"`). */
export function formatDownloadAccessibleName(d: DownloadRecord): string {
  const meta = formatDownloadMetaLabel(d);
  return meta ? `${d.title} ${meta}` : d.title;
}

export type DownloadRecoveryAction =
  | "play"
  | "verify"
  | "resume"
  | "pause"
  | "retry"
  | "redownload";

export interface DownloadRowPresentation {
  statusLabel: string;
  detailMessage: string;
  tone: "active" | "paused" | "warning" | "error" | "ready";
  needsOtp: boolean;
  isMissingFile: boolean;
  isSaving: boolean;
  primaryAction: DownloadRecoveryAction;
  primaryActionLabel: string;
  shouldConfirmCancel: boolean;
}

export function getDownloadRowPresentation(d: DownloadRecord): DownloadRowPresentation {
  const needsOtp = downloadNeedsOtp(d);
  const pct = Math.round(Math.min(100, Math.max(0, d.progress)));
  const isSaving = d.status === "downloading" && d.progress >= 96;
  const isMissingFile = d.status === "completed" && !d.fileExists;
  const errText = (d.error || "").trim();

  if (d.status === "completed" && d.fileExists) {
    return {
      statusLabel: "Saved offline",
      detailMessage: "",
      tone: "ready",
      needsOtp: false,
      isMissingFile: false,
      isSaving: false,
      primaryAction: "play",
      primaryActionLabel: "Play",
      shouldConfirmCancel: false,
    };
  }

  if (isMissingFile) {
    return {
      statusLabel: "File missing on device",
      detailMessage: "Offline files were removed or could not be found. Redownload to watch offline.",
      tone: "error",
      needsOtp: false,
      isMissingFile: true,
      isSaving: false,
      primaryAction: "redownload",
      primaryActionLabel: "Redownload",
      shouldConfirmCancel: false,
    };
  }

  if (needsOtp) {
    return {
      statusLabel: "Session expired",
      detailMessage: errText || "Verify your playback code to resume.",
      tone: "warning",
      needsOtp: true,
      isMissingFile: false,
      isSaving: false,
      primaryAction: "verify",
      primaryActionLabel: "Verify",
      shouldConfirmCancel: pct > 0 || d.bytesWritten > 0,
    };
  }

  if (d.status === "paused") {
    return {
      statusLabel: pct > 0 ? `Paused · ${pct}%` : "Paused",
      detailMessage: errText,
      tone: "paused",
      needsOtp: false,
      isMissingFile: false,
      isSaving: false,
      primaryAction: "resume",
      primaryActionLabel: "Resume",
      shouldConfirmCancel: pct > 0 || d.bytesWritten > 0,
    };
  }

  if (d.status === "queued") {
    return {
      statusLabel: pct > 0 ? `Queued · ${pct}%` : "Queued…",
      detailMessage: errText,
      tone: "active",
      needsOtp: false,
      isMissingFile: false,
      isSaving: false,
      primaryAction: "pause",
      primaryActionLabel: "Pause",
      shouldConfirmCancel: pct > 0 || d.bytesWritten > 0,
    };
  }

  if (d.status === "downloading") {
    return {
      statusLabel: isSaving ? "Saving offline…" : `Downloading · ${pct}%`,
      detailMessage: errText,
      tone: "active",
      needsOtp: false,
      isMissingFile: false,
      isSaving,
      primaryAction: "pause",
      primaryActionLabel: "Pause",
      shouldConfirmCancel: pct > 0 || d.bytesWritten > 0,
    };
  }

  if (d.status === "cancelled") {
    return {
      statusLabel: "Cancelled",
      detailMessage: errText || "Download was cancelled before finishing.",
      tone: "paused",
      needsOtp: false,
      isMissingFile: false,
      isSaving: false,
      primaryAction: "retry",
      primaryActionLabel: "Download again",
      shouldConfirmCancel: false,
    };
  }

  return {
    statusLabel: "Failed",
    detailMessage: errText || "Download failed before finishing. Try again.",
    tone: "error",
    needsOtp: false,
    isMissingFile: false,
    isSaving: false,
    primaryAction: "retry",
    primaryActionLabel: "Retry",
    shouldConfirmCancel: false,
  };
}
