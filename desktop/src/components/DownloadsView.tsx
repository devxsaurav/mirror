import { viewerError as mapFriendlyError } from "../viewerError";
import { useEffect, useRef, useState } from "react";
import {
  Check,
  Copy,
  Download,
  HardDrive,
  KeyRound,
  Loader2,
  Pause,
  Play,
  RefreshCw,
  RotateCw,
  Terminal,
  Trash2,
  WifiOff,
  XCircle,
} from "lucide-react";
import {
  buildOfflinePlaybackTarget,
  computeDownloadsSummary,
  describeMissingAudio,
  describeSaved,
  describeTransfer,
  downloadNeedsOtp,
  formatAnimeProviderName,
  groupDownloadsByTitle,
  isWatchProgressCompleted,
  parseEpisodeSortKey,
} from "@mirror/client";
import { formatBytes, formatTime } from "../api";
import type {
  ActivePlaybackTarget,
  DepInstallProgress,
  DownloadRecord,
  WatchProgress,
} from "../types";
import {
  ConfirmActionModal,
  shouldConfirmDownloadCancel,
} from "./DownloadPickerModal";
import { MediaImage } from "./MediaImage";
import { useViewer } from "../profiles/context";

interface DownloadsViewProps {
  downloads: DownloadRecord[];
  continueWatching: WatchProgress[];
  proxyBaseUrl: string;
  ffmpegAvailable: boolean;
  canAutoInstallFfmpeg: boolean;
  platform?: string;
  isMac?: boolean;
  isWindowFullscreen?: boolean;
  depProgress: DepInstallProgress | null;
  onInstallFfmpeg: () => Promise<void> | void;
  onRecheckDeps?: () => void;
  onToast?: (msg: string) => void;
  isOffline: boolean;
  checkingOnline: boolean;
  onRetryOnline: () => void;
  onPlayOffline: (target: ActivePlaybackTarget) => void;
  onPause: (id: string) => void;
  onResume: (id: string) => void;
  onCancel: (id: string) => void;
  onDelete: (id: string) => void;
  onPrioritize: (id: string) => void;
  onRedownload: (id: string) => void;
  onOpenOtp: () => void;
}

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

export interface PartitionedDownloads {
  otpPausedCount: number;
  activeQueue: DownloadRecord[];
  needsAttention: DownloadRecord[];
  offlineLibrary: DownloadRecord[];
  totalBytes: number;
}

export function partitionDownloads(downloads: DownloadRecord[]): PartitionedDownloads {
  const summary = computeDownloadsSummary(downloads);
  const needsAttention = summary.completedOrEnded.filter(
    (d) => !(d.status === "completed" && d.fileExists),
  );
  return {
    otpPausedCount: summary.otpPausedCount,
    activeQueue: summary.activeQueue,
    needsAttention,
    offlineLibrary: summary.playableDownloads,
    totalBytes: summary.totalBytes,
  };
}

export function formatDownloadStatusCopy(d: DownloadRecord): string {
  const needsOtp = downloadNeedsOtp(d);
  const pct = Math.round(Math.min(100, Math.max(0, d.progress)));
  if (needsOtp) {
    const showPct =
      (d.status === "paused" || d.status === "downloading" || d.status === "queued") &&
      pct > 0 &&
      pct < 100;
    return showPct ? `Verification needed · ${pct}%` : "Verification needed";
  }
  if (d.status === "paused") {
    return `Paused · ${pct}%${d.bytesWritten > 0 ? ` · ${formatBytes(d.bytesWritten)}` : ""}`;
  }
  if (d.status === "queued") {
    return "Queued…";
  }
  if (d.status === "downloading") {
    return describeTransfer(d);
  }
  if (d.status === "completed" && !d.fileExists) {
    return "File missing on this device";
  }
  if (d.status === "cancelled") {
    return "Cancelled before finishing";
  }
  if (d.status === "failed") {
    return mapFriendlyError(d.error, "Download stopped before finishing. Try again.");
  }
  return d.status;
}

export function DownloadsView({
  downloads,
  continueWatching,
  proxyBaseUrl,
  ffmpegAvailable,
  canAutoInstallFfmpeg,
  platform,
  isMac: isMacProp,
  isWindowFullscreen = false,
  depProgress,
  onInstallFfmpeg,
  onRecheckDeps,
  onToast,
  isOffline,
  checkingOnline,
  onRetryOnline,
  onPlayOffline,
  onPause,
  onResume,
  onCancel,
  onDelete,
  onPrioritize,
  onRedownload,
  onOpenOtp,
}: DownloadsViewProps) {
  const [copiedBrew, setCopiedBrew] = useState(false);
  const [launchingTerminal, setLaunchingTerminal] = useState(false);
  const [cancelTarget, setCancelTarget] = useState<DownloadRecord | null>(null);
  const copiedBrewTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const terminalTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const isMac = isMacProp ?? (platform === "macos" || (!platform && IS_MAC));

  const {
    otpPausedCount,
    activeQueue,
    needsAttention,
    offlineLibrary,
    totalBytes,
  } = partitionDownloads(downloads);
  const running = activeQueue.filter((d) => d.status !== "paused");
  const resumable = activeQueue.filter((d) => d.status === "paused" && !downloadNeedsOtp(d));
  const libraryGroups = groupDownloadsByTitle(offlineLibrary, parseEpisodeSortKey);

  useEffect(() => {
    return () => {
      if (copiedBrewTimerRef.current) clearTimeout(copiedBrewTimerRef.current);
      if (terminalTimerRef.current) clearTimeout(terminalTimerRef.current);
    };
  }, []);

  useEffect(() => {
    if (!cancelTarget) return;
    if (!activeQueue.some((d) => d.id === cancelTarget.id)) {
      setCancelTarget(null);
    }
  }, [cancelTarget, activeQueue]);

  const handleCopyBrew = async () => {
    try {
      await navigator.clipboard.writeText("brew install ffmpeg");
      setCopiedBrew(true);
      onToast?.("Copied: brew install ffmpeg");
      if (copiedBrewTimerRef.current) clearTimeout(copiedBrewTimerRef.current);
      copiedBrewTimerRef.current = setTimeout(() => {
        copiedBrewTimerRef.current = null;
        setCopiedBrew(false);
      }, 1800);
    } catch {
      onToast?.("Run `brew install ffmpeg` in Terminal");
    }
  };

  const handleRunInTerminal = async () => {
    if (launchingTerminal) return;
    setLaunchingTerminal(true);
    try {
      await onInstallFfmpeg();
    } finally {
      if (terminalTimerRef.current) clearTimeout(terminalTimerRef.current);
      terminalTimerRef.current = setTimeout(() => {
        terminalTimerRef.current = null;
        setLaunchingTerminal(false);
      }, 900);
    }
  };

  const handleRequestCancel = (record: DownloadRecord) => {
    if (shouldConfirmDownloadCancel(record.progress)) {
      setCancelTarget(record);
    } else {
      onCancel(record.id);
    }
  };

  const progressByKey = new Map<string, WatchProgress>();
  for (const p of continueWatching) {
    progressByKey.set(`${p.ott}:${p.contentId}`, p);
  }

  const buildOfflineTarget = (d: DownloadRecord): ActivePlaybackTarget =>
    buildOfflinePlaybackTarget(d, offlineLibrary, continueWatching);

  return (
    <div className="h-full overflow-y-auto">
      <div
        data-tauri-drag-region={isMac && !isWindowFullscreen ? true : undefined}
        className="sticky top-0 z-20 bg-[var(--canvas)] border-b border-[var(--hairline)] px-6 sm:px-8 pt-6 pb-4 flex flex-wrap items-center justify-between gap-4"
      >
        <div className="flex items-baseline gap-2.5">
          <h1 className="font-display text-[22px] font-semibold text-[var(--ink-primary)]">
            Downloads
          </h1>
          <span className="tabular-nums text-[13px] text-[var(--ink-muted)]">
            {offlineLibrary.length} ready
            {totalBytes > 0 ? ` · ${formatBytes(totalBytes)}` : ""}
          </span>
        </div>
        {!ffmpegAvailable && !isOffline && (
          isMac ? (
            <div className="flex flex-wrap items-center gap-2 px-3 py-1.5 rounded-lg bg-amber-500/10 border border-amber-500/25">
              <Terminal className="h-3.5 w-3.5 text-amber-300 shrink-0" />
              <code className="font-mono text-[12px] text-amber-100 select-all">
                brew install ffmpeg
              </code>
              {canAutoInstallFfmpeg && (
                <button
                  type="button"
                  disabled={launchingTerminal}
                  onClick={handleRunInTerminal}
                  className="btn-press h-6.5 px-2 rounded bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[11px] font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-60"
                >
                  {launchingTerminal ? (
                    <Loader2 className="h-3 w-3 animate-spin" />
                  ) : (
                    <Terminal className="h-3 w-3" />
                  )}
                  <span>{launchingTerminal ? "Opening…" : "Run in Terminal"}</span>
                </button>
              )}
              <button
                type="button"
                onClick={handleCopyBrew}
                className="btn-press h-6.5 px-2 rounded bg-white/[0.1] hover:bg-white/[0.18] text-[var(--ink-primary)] text-[11px] font-medium inline-flex items-center gap-1 cursor-pointer"
              >
                {copiedBrew ? (
                  <Check className="h-3 w-3 text-emerald-300" />
                ) : (
                  <Copy className="h-3 w-3" />
                )}
                <span>{copiedBrew ? "Copied" : "Copy"}</span>
              </button>
              {onRecheckDeps && (
                <button
                  type="button"
                  onClick={onRecheckDeps}
                  className={`btn-press h-6.5 px-2 rounded text-[11px] inline-flex items-center gap-1 cursor-pointer ${
                    canAutoInstallFfmpeg
                      ? "bg-white/[0.1] hover:bg-white/[0.18] text-[var(--ink-primary)] font-medium"
                      : "bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] font-semibold"
                  }`}
                >
                  <RefreshCw className="h-3 w-3" />
                  <span>Recheck</span>
                </button>
              )}
            </div>
          ) : canAutoInstallFfmpeg ? (
            <button
              type="button"
              disabled={depProgress !== null}
              onClick={onInstallFfmpeg}
              className="btn-press h-8.5 px-3.5 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
            >
              {depProgress?.tool === "ffmpeg" ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Download className="h-3.5 w-3.5" />
              )}
              <span className="tabular-nums">
                {depProgress?.tool === "ffmpeg"
                  ? `${depProgress.stage} (${Math.round(depProgress.progress)}%)`
                  : "Install ffmpeg"}
              </span>
            </button>
          ) : (
            <span className="text-[12px] px-2.5 py-1 rounded-md bg-amber-500/15 border border-amber-500/25 text-amber-200">
              Install ffmpeg on PATH to enable offline downloads
            </span>
          )
        )}
      </div>

      <div className="px-6 sm:px-8 pt-6 pb-10 space-y-6">
        {isOffline && (
          <div className="p-4 rounded-xl bg-[var(--surface-1)] border border-amber-500/25 flex flex-wrap items-center justify-between gap-4">
            <div className="flex items-center gap-3 min-w-0">
              <div className="h-9 w-9 rounded-lg bg-amber-500/12 border border-amber-500/25 flex items-center justify-center shrink-0">
                <WifiOff className="h-4 w-4 text-amber-300" />
              </div>
              <div className="min-w-0">
                <p className="text-[14px] font-medium text-[var(--ink-primary)]">
                  You&apos;re offline
                </p>
                <p className="text-[12px] text-[var(--ink-secondary)]">
                  {offlineLibrary.length > 0
                    ? `${offlineLibrary.length} saved ${offlineLibrary.length === 1 ? "video is" : "videos are"} ready to watch.`
                    : "Your downloads will appear here when saved."}
                </p>
              </div>
            </div>
            <button
              type="button"
              disabled={checkingOnline}
              onClick={onRetryOnline}
              className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[13px] font-medium text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${checkingOnline ? "animate-spin" : ""}`} />
              <span>{checkingOnline ? "Checking…" : "Retry connection"}</span>
            </button>
          </div>
        )}

        {otpPausedCount > 0 && !isOffline && (
          <div className="p-4 rounded-xl bg-[var(--accent)]/[0.08] border border-[var(--accent)]/25 flex flex-wrap items-center justify-between gap-4">
            <div className="flex items-center gap-3 min-w-0">
              <div className="h-9 w-9 rounded-lg bg-[var(--accent)]/15 border border-[var(--accent)]/25 flex items-center justify-center shrink-0">
                <KeyRound className="h-4 w-4 text-[var(--accent)]" />
              </div>
              <div className="min-w-0">
                <p className="text-[14px] font-medium text-[var(--ink-primary)]">
                  Verification needed
                </p>
                <p className="text-[12px] text-[var(--ink-secondary)]">
                  {otpPausedCount === 1
                    ? "Verify playback to resume your paused download."
                    : `Verify playback to resume ${otpPausedCount} paused downloads.`}
                </p>
              </div>
            </div>
            <button
              type="button"
              onClick={onOpenOtp}
              className="btn-press h-8.5 px-3.5 rounded-lg bg-[var(--accent)] hover:bg-[var(--accent)]/90 text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
            >
              <KeyRound className="h-3.5 w-3.5" />
              <span>Verify playback</span>
            </button>
          </div>
        )}

        {downloads.length === 0 ? (
          <div className="py-24 flex flex-col items-center gap-3 text-center">
            <div className="h-11 w-11 rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] flex items-center justify-center">
              <Download className="h-4.5 w-4.5 text-[var(--ink-muted)]" />
            </div>
            <p className="text-[14px] text-[var(--ink-secondary)]">
              {isOffline
                ? "No downloads saved on this device."
                : "No downloads yet. Use Download on any movie or episode."}
            </p>
          </div>
        ) : (
          <div className="space-y-8">
            {activeQueue.length > 0 && (
              <section className="space-y-2.5" aria-label="Active queue">
                <div className="flex items-center justify-between gap-3">
                  <h2 className="text-[13px] font-medium text-[var(--ink-secondary)]">
                    Active queue
                  </h2>
                  {activeQueue.length > 1 && (
                    <button
                      type="button"
                      onClick={() =>
                        running.length > 0
                          ? running.forEach((d) => onPause(d.id))
                          : resumable.forEach((d) => onResume(d.id))
                      }
                      className="btn-press h-7 px-2.5 rounded-md hover:bg-white/[0.08] text-[12.5px] font-medium text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer"
                    >
                      {running.length > 0 ? (
                        <Pause className="h-3 w-3 fill-current" aria-hidden="true" />
                      ) : (
                        <Play className="h-3 w-3 fill-current" aria-hidden="true" />
                      )}
                      <span>{running.length > 0 ? "Pause all" : "Resume all"}</span>
                    </button>
                  )}
                </div>
                <DownloadList
                  items={activeQueue}
                  progressByKey={progressByKey}
                  proxyBaseUrl={proxyBaseUrl}
                  buildOfflineTarget={buildOfflineTarget}
                  onPlayOffline={onPlayOffline}
                  onPause={onPause}
                  onResume={onResume}
                  onRequestCancel={handleRequestCancel}
                  onDelete={onDelete}
                  onPrioritize={onPrioritize}
                  onRedownload={onRedownload}
                  onOpenOtp={onOpenOtp}
                />
              </section>
            )}

            {needsAttention.length > 0 && (
              <section className="space-y-2.5" aria-label="Needs attention">
                <h2 className="text-[13px] font-medium text-[var(--accent)]">
                  Needs attention
                </h2>
                <DownloadList
                  items={needsAttention}
                  progressByKey={progressByKey}
                  proxyBaseUrl={proxyBaseUrl}
                  buildOfflineTarget={buildOfflineTarget}
                  onPlayOffline={onPlayOffline}
                  onPause={onPause}
                  onResume={onResume}
                  onRequestCancel={handleRequestCancel}
                  onDelete={onDelete}
                  onPrioritize={onPrioritize}
                  onRedownload={onRedownload}
                  onOpenOtp={onOpenOtp}
                />
              </section>
            )}

            {offlineLibrary.length > 0 && (
              <section className="space-y-2.5" aria-label="Offline library">
                <h2 className="text-[13px] font-medium text-[var(--ink-secondary)]">
                  Offline library
                </h2>
                <div className="space-y-5">
                  {libraryGroups.map((group) => (
                    <div key={group.key} className="space-y-2">
                      {group.items.length > 1 && (
                        <h3 className="flex items-baseline gap-2 text-[14px] font-medium text-[var(--ink-primary)]">
                          <span className="truncate">{group.title}</span>
                          <span className="shrink-0 text-[12px] font-normal tabular-nums text-[var(--ink-muted)]">
                            {group.items.length} episodes · {formatBytes(group.bytes)}
                          </span>
                        </h3>
                      )}
                      <DownloadList
                        items={group.items}
                        progressByKey={progressByKey}
                        proxyBaseUrl={proxyBaseUrl}
                        buildOfflineTarget={buildOfflineTarget}
                        onPlayOffline={onPlayOffline}
                        onPause={onPause}
                        onResume={onResume}
                        onRequestCancel={handleRequestCancel}
                        onDelete={onDelete}
                        onPrioritize={onPrioritize}
                        onRedownload={onRedownload}
                        onOpenOtp={onOpenOtp}
                      />
                    </div>
                  ))}
                </div>
              </section>
            )}
          </div>
        )}
      </div>

      <ConfirmActionModal
        open={cancelTarget !== null}
        title={
          cancelTarget
            ? `Cancel ${cancelTarget.title}${cancelTarget.epLabel ? ` ${cancelTarget.epLabel}` : ""}?`
            : "Cancel download?"
        }
        description={
          cancelTarget
            ? `This download is ${Math.round(cancelTarget.progress)}% complete. Cancelling discards progress saved so far.`
            : "Cancelling discards progress saved so far."
        }
        confirmLabel="Cancel download"
        cancelLabel="Keep"
        onConfirm={() => {
          if (cancelTarget) {
            onCancel(cancelTarget.id);
          }
          setCancelTarget(null);
        }}
        onClose={() => setCancelTarget(null)}
      />
    </div>
  );
}

function DownloadList({
  items,
  progressByKey,
  proxyBaseUrl,
  buildOfflineTarget,
  onPlayOffline,
  onPause,
  onResume,
  onRequestCancel,
  onDelete,
  onPrioritize,
  onRedownload,
  onOpenOtp,
}: {
  items: DownloadRecord[];
  progressByKey: Map<string, WatchProgress>;
  proxyBaseUrl: string;
  buildOfflineTarget: (d: DownloadRecord) => ActivePlaybackTarget;
  onPlayOffline: (target: ActivePlaybackTarget) => void;
  onPause: (id: string) => void;
  onResume: (id: string) => void;
  onRequestCancel: (record: DownloadRecord) => void;
  onDelete: (id: string) => void;
  onPrioritize: (id: string) => void;
  onRedownload: (id: string) => void;
  onOpenOtp: () => void;
}) {
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const shared = useViewer().profiles.length > 1;

  return (
    <div className="divide-y divide-white/[0.06] rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] overflow-hidden">
      {items.map((d) => {
        const needsOtp = downloadNeedsOtp(d);
        const active =
          d.status === "queued" || d.status === "downloading" || d.status === "paused";
        const isPaused = d.status === "paused";
        const retryable = d.status === "failed" || d.status === "cancelled";
        const playable = d.status === "completed" && d.fileExists;
        const missingFile = d.status === "completed" && !d.fileExists;
        const prog = progressByKey.get(`${d.ott}:${d.contentId}`);
        const progCompleted = prog ? isWatchProgressCompleted(prog) : false;
        const watchPct =
          prog && !progCompleted && prog.durationSec > 0
            ? Math.min(100, (prog.positionSec / prog.durationSec) * 100)
            : 0;
        const resumeLabel =
          prog && !progCompleted && prog.positionSec > 10
            ? `Resume ${formatTime(prog.positionSec)}`
            : "Play";
        const progressScale = Math.max(0.02, Math.min(1, d.progress / 100));
        const savedMeta = describeSaved(d, formatAnimeProviderName);
        const missingAudio = describeMissingAudio(d);

        return (
          <div
            key={d.id}
            className="p-3.5 flex flex-wrap sm:flex-nowrap items-center gap-3 sm:gap-4 hover:bg-white/[0.02] transition-colors"
          >
            <button
              type="button"
              disabled={!playable}
              onClick={() => playable && onPlayOffline(buildOfflineTarget(d))}
              aria-label={
                playable
                  ? `Play ${d.title}${d.epLabel ? ` ${d.epLabel}` : ""}`
                  : d.title
              }
              className={`w-28 sm:w-34 aspect-video rounded-lg overflow-hidden shrink-0 relative border border-white/[0.08] ${
                playable ? "cursor-pointer group" : "cursor-default opacity-75"
              }`}
            >
              <MediaImage
                proxyBaseUrl={proxyBaseUrl}
                src={d.poster}
                alt={d.title}
                fallbackLabel={d.title}
              />
              {watchPct > 0 && (
                <div className="absolute bottom-0 inset-x-0 h-[2.5px] bg-white/20 overflow-hidden">
                  <div
                    className="h-full w-full bg-[var(--accent)] origin-left"
                    style={{ transform: `scaleX(${watchPct / 100})` }}
                  />
                </div>
              )}
            </button>

            <div className="flex-1 min-w-0 space-y-1.5">
              <div className="flex items-center gap-2 min-w-0">
                <span className="text-[14px] font-medium text-[var(--ink-primary)] truncate">
                  {d.title}
                </span>
                {d.epLabel && (
                  <span className="tabular-nums text-[12px] text-[var(--ink-secondary)] shrink-0">
                    {d.epLabel}
                  </span>
                )}
              </div>

              {active ? (
                <div className="space-y-1.5">
                  <div
                    role="progressbar"
                    aria-label={`${d.title} download progress`}
                    aria-valuemin={0}
                    aria-valuemax={100}
                    aria-valuenow={Math.round(d.progress)}
                    className="h-1 rounded-full bg-white/[0.08] overflow-hidden max-w-md"
                  >
                    <div
                      className={`h-full w-full origin-left transition-transform duration-200 ease-out ${
                        isPaused ? "bg-[var(--ink-muted)]" : "bg-[var(--accent)]"
                      }`}
                      style={{ transform: `scaleX(${progressScale})` }}
                    />
                  </div>
                  <p
                    className={`tabular-nums text-[12px] ${
                      needsOtp ? "text-[var(--accent)]" : "text-[var(--ink-secondary)]"
                    }`}
                  >
                    {formatDownloadStatusCopy(d)}
                  </p>
                </div>
              ) : missingFile ? (
                <p className="text-[12px] text-rose-300/90 truncate">
                  {formatDownloadStatusCopy(d)}
                </p>
              ) : (
                <p className="text-[12px] tabular-nums text-[var(--ink-muted)] truncate inline-flex items-center gap-1.5">
                  {d.status === "completed" ? (
                    <>
                      <HardDrive className="h-3 w-3 text-[var(--ink-muted)] shrink-0" />
                      <span>
                        {savedMeta ? `${savedMeta} · ` : ""}
                        {formatBytes(d.bytesWritten)}
                      </span>
                    </>
                  ) : needsOtp ? (
                    <span className="text-[var(--accent)]">
                      {formatDownloadStatusCopy(d)}
                    </span>
                  ) : (
                    <span className={d.status === "failed" ? "text-rose-200/90" : "text-[var(--ink-secondary)]"}>
                      {formatDownloadStatusCopy(d)}
                    </span>
                  )}
                </p>
              )}
              {playable && missingAudio && (
                <p className="text-[12px] text-amber-200/90">
                  {missingAudio}{" "}
                  <button
                    type="button"
                    onClick={() => onRedownload(d.id)}
                    className="btn-press rounded font-medium text-[var(--ink-primary)] underline underline-offset-2 cursor-pointer"
                  >
                    Try again
                  </button>
                </p>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-2 shrink-0 sm:ml-auto">
              {playable && (
                <button
                  type="button"
                  onClick={() => onPlayOffline(buildOfflineTarget(d))}
                  className="btn-press h-8.5 px-3.5 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer tabular-nums"
                >
                  <Play className="h-3.5 w-3.5 fill-current" />
                  <span>{resumeLabel}</span>
                </button>
              )}

              {active ? (
                <>
                  {d.status === "queued" && items.length > 1 && (
                    <button
                      type="button"
                      onClick={() => onPrioritize(d.id)}
                      className="btn-press h-8.5 px-3 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] text-[var(--ink-primary)] text-[13px] cursor-pointer"
                    >
                      Download next
                    </button>
                  )}
                  {needsOtp ? (
                    <button
                      type="button"
                      onClick={onOpenOtp}
                      className="btn-press h-8.5 px-3 rounded-lg bg-[var(--accent)] hover:bg-[var(--accent)]/90 text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                    >
                      <KeyRound className="h-3.5 w-3.5" />
                      <span>Verify</span>
                    </button>
                  ) : (
                    <button
                      type="button"
                      onClick={() => (isPaused ? onResume(d.id) : onPause(d.id))}
                      className="btn-press h-8.5 px-3 rounded-lg bg-white/[0.08] hover:bg-white/[0.15] text-[var(--ink-primary)] text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer"
                    >
                      {isPaused ? (
                        <>
                          <Play className="h-3.5 w-3.5 fill-current" />
                          <span>Resume</span>
                        </>
                      ) : (
                        <>
                          <Pause className="h-3.5 w-3.5 fill-current" />
                          <span>Pause</span>
                        </>
                      )}
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => onRequestCancel(d)}
                    className="btn-press h-8.5 px-3 rounded-lg bg-white/[0.06] hover:bg-rose-500/20 text-[var(--ink-primary)] hover:text-rose-200 text-[13px] inline-flex items-center gap-1.5 cursor-pointer"
                  >
                    <XCircle className="h-4 w-4" />
                    <span>Cancel</span>
                  </button>
                </>
              ) : (
                <>
                  {retryable &&
                    (needsOtp ? (
                      <button
                        type="button"
                        onClick={onOpenOtp}
                        className="btn-press h-8.5 px-3 rounded-lg bg-[var(--accent)] hover:bg-[var(--accent)]/90 text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                      >
                        <KeyRound className="h-3.5 w-3.5" />
                        <span>Verify</span>
                      </button>
                    ) : (
                      <button
                        type="button"
                        onClick={() => onResume(d.id)}
                        className="btn-press h-8.5 px-3 rounded-lg bg-white/[0.07] hover:bg-white/[0.14] text-[var(--ink-primary)] text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer"
                      >
                        <RotateCw className="h-3.5 w-3.5" />
                        <span>Retry</span>
                      </button>
                    ))}
                  {confirmDeleteId === d.id ? (
                    <div className="flex flex-wrap items-center justify-end gap-1.5">
                      {shared && (
                        <p role="alert" className="max-w-56 text-[12px] text-[var(--ink-secondary)]">
                          Delete this download for all profiles on this device?
                        </p>
                      )}
                      <button
                        type="button"
                        onClick={() => setConfirmDeleteId(null)}
                        className="btn-press h-8 px-2.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[12px] text-[var(--ink-primary)] cursor-pointer"
                      >
                        Keep
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          setConfirmDeleteId(null);
                          onDelete(d.id);
                        }}
                        className="btn-press h-8 px-2.5 rounded-lg bg-rose-500/20 hover:bg-rose-500/30 border border-rose-400/40 text-[12px] font-semibold text-rose-100 cursor-pointer"
                      >
                        Delete file
                      </button>
                    </div>
                  ) : (
                    <button
                      type="button"
                      onClick={() => {
                        if (d.fileExists) {
                          setConfirmDeleteId(d.id);
                        } else {
                          onDelete(d.id);
                        }
                      }}
                      title={
                        d.fileExists
                          ? "Delete download and offline MP4 file"
                          : "Remove entry"
                      }
                      aria-label={`Delete ${d.title}${d.epLabel ? ` ${d.epLabel}` : ""}`}
                      className="btn-press h-8.5 w-8.5 rounded-lg bg-white/[0.04] hover:bg-rose-500/20 text-[var(--ink-secondary)] hover:text-rose-300 flex items-center justify-center cursor-pointer"
                    >
                      <Trash2 className="h-4 w-4" />
                    </button>
                  )}
                </>
              )}
            </div>
          </div>
        );
      })}
    </div>
  );
}
