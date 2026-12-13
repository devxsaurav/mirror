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
import { isWatchProgressCompleted } from "@mirror/client";
import { formatBytes, formatTime } from "../api";
import type {
  ActivePlaybackTarget,
  DepInstallProgress,
  DownloadRecord,
  WatchProgress,
} from "../types";
import { MediaImage } from "./MediaImage";
import { OttBadge } from "./OttBadge";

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
  onOpenOtp: () => void;
}

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

function downloadNeedsOtp(d: DownloadRecord): boolean {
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

function parseEpisodeSortKey(epLabel: string): [number, number] {
  const m = epLabel.match(/S(\d+)\s*E(\d+)/i);
  if (m) return [parseInt(m[1], 10), parseInt(m[2], 10)];
  const e = epLabel.match(/E(\d+)/i);
  if (e) return [1, parseInt(e[1], 10)];
  return [0, 0];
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
  onOpenOtp,
}: DownloadsViewProps) {
  const [copiedBrew, setCopiedBrew] = useState(false);
  const [launchingTerminal, setLaunchingTerminal] = useState(false);
  const copiedBrewTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const terminalTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const isMac = isMacProp ?? (platform === "macos" || (!platform && IS_MAC));
  const otpPausedCount = downloads.filter(downloadNeedsOtp).length;

  useEffect(() => {
    return () => {
      if (copiedBrewTimerRef.current) clearTimeout(copiedBrewTimerRef.current);
      if (terminalTimerRef.current) clearTimeout(terminalTimerRef.current);
    };
  }, []);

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

  const progressByKey = new Map<string, WatchProgress>();
  for (const p of continueWatching) {
    progressByKey.set(`${p.ott}:${p.contentId}`, p);
  }

  const buildOfflineTarget = (d: DownloadRecord): ActivePlaybackTarget => {
    const prog = progressByKey.get(`${d.ott}:${d.contentId}`);
    // Auto-chain to the next downloaded episode of the same show when bingeing offline
    let nextEpisode: ActivePlaybackTarget["nextEpisode"];
    if (d.epLabel) {
      const siblings = playableDownloads
        .filter((other) => other.ott === d.ott && other.titleId === d.titleId && other.epLabel)
        .sort((a, b) => {
          const [as, ae] = parseEpisodeSortKey(a.epLabel);
          const [bs, be] = parseEpisodeSortKey(b.epLabel);
          return as !== bs ? as - bs : ae - be;
        });
      const idx = siblings.findIndex((s) => s.id === d.id);
      if (idx >= 0 && idx + 1 < siblings.length) {
        const next = siblings[idx + 1];
        nextEpisode = {
          contentId: next.contentId,
          seasonId: "",
          epLabel: next.epLabel,
          epTitle: "",
        };
      }
    }

    return {
      ott: d.ott,
      titleId: d.titleId,
      contentId: d.contentId,
      seasonId: prog?.seasonId ?? "",
      title: d.title,
      epLabel: d.epLabel,
      epTitle: prog?.epTitle ?? "",
      poster: d.poster,
      backdrop: prog?.backdrop || d.poster,
      startSec: prog && !isWatchProgressCompleted(prog) ? prog.positionSec : 0,
      offlineDownloadId: d.id,
      offlineIsHls: d.filePath.toLowerCase().endsWith(".m3u8"),
      offlineAudioTracks: d.audioTracks ?? [],
      offlineSubtitleTracks: d.subtitleTracks ?? [],
      nextEpisode,
    };
  };

  return (
    <div className="h-full overflow-y-auto">
      <div
        data-tauri-drag-region={isMac && !isWindowFullscreen ? true : undefined}
        className="sticky top-0 z-20 bg-[#08080a]/92 backdrop-blur-md border-b border-white/[0.065] px-6 sm:px-8 pt-6 pb-4 flex flex-wrap items-center justify-between gap-4"
      >
        <div className="flex items-baseline gap-2.5">
          <h1 className="font-display text-[22px] font-semibold text-[#f4f4f6]">
            Downloads
          </h1>
          <span className="font-mono-num tabular-nums text-[12.5px] text-[#858593]">
            {playableDownloads.length} ready
            {totalBytes > 0 ? ` · ${formatBytes(totalBytes)}` : ""}
          </span>
        </div>
        {!ffmpegAvailable && !isOffline && (
          isMac ? (
            <div className="flex flex-wrap items-center gap-2 px-3 py-1.5 rounded-lg bg-amber-500/10 border border-amber-500/25">
              <Terminal className="h-3.5 w-3.5 text-amber-300 shrink-0" />
              <code className="font-mono-num text-[12px] text-amber-100 select-all">
                brew install ffmpeg
              </code>
              {canAutoInstallFfmpeg && (
                <button
                  type="button"
                  disabled={launchingTerminal}
                  onClick={handleRunInTerminal}
                  className="btn-press h-6.5 px-2 rounded bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[11px] font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-60"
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
                className="btn-press h-6.5 px-2 rounded bg-white/[0.1] hover:bg-white/[0.18] text-[#f4f4f6] text-[11px] font-medium inline-flex items-center gap-1 cursor-pointer"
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
                      ? "bg-white/[0.1] hover:bg-white/[0.18] text-[#f4f4f6] font-medium"
                      : "bg-[#f4f4f6] hover:bg-white text-[#08080a] font-semibold"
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
              className="btn-press h-8.5 px-3.5 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
            >
              {depProgress?.tool === "ffmpeg" ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Download className="h-3.5 w-3.5" />
              )}
              <span>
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
        <div className="p-4 rounded-xl bg-[#111115] border border-amber-500/25 flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-3 min-w-0">
            <div className="h-9 w-9 rounded-lg bg-amber-500/12 border border-amber-500/25 flex items-center justify-center shrink-0">
              <WifiOff className="h-4 w-4 text-amber-300" />
            </div>
            <div className="min-w-0">
              <p className="text-[13.5px] font-medium text-[#f4f4f6]">
                You're offline
              </p>
              <p className="text-[12px] text-[#8a8a98]">
                {playableDownloads.length > 0
                  ? `${playableDownloads.length} saved ${playableDownloads.length === 1 ? "video is" : "videos are"} ready to play in the embedded player.`
                  : "Reconnect to browse the catalog and download titles for offline viewing."}
              </p>
            </div>
          </div>
          <button
            type="button"
            disabled={checkingOnline}
            onClick={onRetryOnline}
            className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[12.5px] font-medium text-[#f4f4f6] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${checkingOnline ? "animate-spin" : ""}`} />
            <span>{checkingOnline ? "Checking…" : "Retry connection"}</span>
          </button>
        </div>
      )}

      {otpPausedCount > 0 && !isOffline && (
        <div className="p-4 rounded-xl bg-amber-500/[0.08] border border-amber-500/25 flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-3 min-w-0">
            <div className="h-9 w-9 rounded-lg bg-amber-500/15 border border-amber-500/25 flex items-center justify-center shrink-0">
              <KeyRound className="h-4 w-4 text-amber-300" />
            </div>
            <div className="min-w-0">
              <p className="text-[13.5px] font-medium text-[#f4f4f6]">
                Playback session expired
              </p>
              <p className="text-[12px] text-[#9b9ba8]">
                {otpPausedCount === 1
                  ? "Verify once to resume your paused download automatically."
                  : `Verify once to resume all ${otpPausedCount} paused downloads automatically.`}
              </p>
            </div>
          </div>
          <button
            type="button"
            onClick={onOpenOtp}
            className="btn-press h-8.5 px-3.5 rounded-lg bg-[#e5a93c] hover:bg-[#eab54f] text-[#08080a] text-[12.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
          >
            <KeyRound className="h-3.5 w-3.5" />
            <span>Verify &amp; Resume</span>
          </button>
        </div>
      )}

      {downloads.length === 0 ? (
        <div className="py-24 flex flex-col items-center gap-3 text-center">
          <div className="h-11 w-11 rounded-xl bg-[#111115] border border-white/[0.07] flex items-center justify-center">
            <Download className="h-4.5 w-4.5 text-[#858593]" />
          </div>
          <p className="text-[13.5px] text-[#8a8a98]">
            {isOffline
              ? "No offline downloads saved on this device yet."
              : "No offline downloads yet. Use Download on any movie or episode."}
          </p>
        </div>
      ) : (
        <div className="space-y-8">
          {activeQueue.length > 0 && (
            <section className="space-y-2.5">
              <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                Active queue
              </h2>
              <DownloadList
                items={activeQueue}
                progressByKey={progressByKey}
                proxyBaseUrl={proxyBaseUrl}
                buildOfflineTarget={buildOfflineTarget}
                onPlayOffline={onPlayOffline}
                onPause={onPause}
                onResume={onResume}
                onCancel={onCancel}
                onDelete={onDelete}
                onOpenOtp={onOpenOtp}
              />
            </section>
          )}

          {completedOrEnded.length > 0 && (
            <section className="space-y-2.5">
              <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                Offline library
              </h2>
              <DownloadList
                items={completedOrEnded}
                progressByKey={progressByKey}
                proxyBaseUrl={proxyBaseUrl}
                buildOfflineTarget={buildOfflineTarget}
                onPlayOffline={onPlayOffline}
                onPause={onPause}
                onResume={onResume}
                onCancel={onCancel}
                onDelete={onDelete}
                onOpenOtp={onOpenOtp}
              />
            </section>
          )}
        </div>
      )}
      </div>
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
  onCancel,
  onDelete,
  onOpenOtp,
}: {
  items: DownloadRecord[];
  progressByKey: Map<string, WatchProgress>;
  proxyBaseUrl: string;
  buildOfflineTarget: (d: DownloadRecord) => ActivePlaybackTarget;
  onPlayOffline: (target: ActivePlaybackTarget) => void;
  onPause: (id: string) => void;
  onResume: (id: string) => void;
  onCancel: (id: string) => void;
  onDelete: (id: string) => void;
  onOpenOtp: () => void;
}) {
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);

  return (
    <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.07] overflow-hidden">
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
        const pct =
          prog && !progCompleted && prog.durationSec > 0
            ? Math.min(100, (prog.positionSec / prog.durationSec) * 100)
            : 0;
        const resumeLabel =
          prog && !progCompleted && prog.positionSec > 10
            ? `Resume ${formatTime(prog.positionSec)}`
            : "Play";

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
              <div className="absolute top-1.5 left-1.5">
                <OttBadge ott={d.ott} compact />
              </div>
              {pct > 0 && (
                <div className="absolute bottom-0 inset-x-0 h-[2.5px] bg-white/20">
                  <div
                    className="h-full bg-[#e5a93b]"
                    style={{ width: `${pct}%` }}
                  />
                </div>
              )}
            </button>

            <div className="flex-1 min-w-0 space-y-1.5">
              <div className="flex items-center gap-2 min-w-0">
                <span className="text-[14px] font-medium text-[#f4f4f6] truncate">
                  {d.title}
                </span>
                {d.epLabel && (
                  <span className="font-mono-num tabular-nums text-[11.5px] text-[#9b9ba8] shrink-0">
                    {d.epLabel}
                  </span>
                )}
              </div>

              {active ? (
                <div className="space-y-1.5">
                  <div className="h-1 rounded-full bg-white/[0.08] overflow-hidden max-w-md">
                    <div
                      className={`h-full transition-[width] duration-300 ${
                        isPaused ? "bg-[#858593]" : "bg-[#e5a93c]"
                      }`}
                      style={{ width: `${Math.max(2, d.progress)}%` }}
                    />
                  </div>
                  <p className={`font-mono-num tabular-nums text-[11px] ${needsOtp ? "text-amber-300" : "text-[#8a8a98]"}`}>
                    {needsOtp
                      ? `Session expired · Verify to resume${d.progress > 0 ? ` (${d.progress.toFixed(0)}%)` : ""}`
                      : isPaused
                        ? `Paused · ${d.progress.toFixed(0)}%${d.bytesWritten > 0 ? ` · ${formatBytes(d.bytesWritten)}` : ""}`
                        : d.status === "queued"
                          ? "Queued…"
                          : d.progress >= 96
                            ? `Remuxing MP4… · ${formatBytes(d.bytesWritten)}`
                            : `${d.progress.toFixed(0)}% · ${formatBytes(d.bytesWritten)}`}
                  </p>
                </div>
              ) : missingFile ? (
                <p className="text-[11.5px] font-mono-num text-rose-300/90 truncate">
                  File missing on disk · {d.filePath}
                </p>
              ) : (
                <p className="text-[11.5px] font-mono-num tabular-nums text-[#858593] truncate inline-flex items-center gap-1.5">
                  {d.status === "completed" ? (
                    <>
                      <HardDrive className="h-3 w-3 text-[#858593] shrink-0" />
                      <span>Offline MP4 · {formatBytes(d.bytesWritten)}</span>
                    </>
                  ) : needsOtp ? (
                    <span className="text-amber-300">Session expired · Verify to resume</span>
                  ) : (
                    <span>{d.error || d.status}</span>
                  )}
                </p>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-2 shrink-0 sm:ml-auto">
              {playable && (
                <button
                  type="button"
                  onClick={() => onPlayOffline(buildOfflineTarget(d))}
                  className="btn-press h-8.5 px-3.5 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer font-mono-num tabular-nums"
                >
                  <Play className="h-3.5 w-3.5 fill-current" />
                  <span>{resumeLabel}</span>
                </button>
              )}

              {active ? (
                <>
                  {needsOtp ? (
                    <button
                      type="button"
                      onClick={onOpenOtp}
                      className="btn-press h-8.5 px-3 rounded-lg bg-[#e5a93c] hover:bg-[#eab54f] text-[#08080a] text-[12.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                    >
                      <KeyRound className="h-3.5 w-3.5" />
                      <span>Verify</span>
                    </button>
                  ) : (
                    <button
                      type="button"
                      onClick={() => (isPaused ? onResume(d.id) : onPause(d.id))}
                      className="btn-press h-8.5 px-3 rounded-lg bg-white/[0.08] hover:bg-white/[0.15] text-[#f4f4f6] text-[12.5px] font-medium inline-flex items-center gap-1.5 cursor-pointer"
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
                    onClick={() => onCancel(d.id)}
                    className="btn-press h-8.5 px-3 rounded-lg bg-white/[0.06] hover:bg-rose-500/20 text-[#e4e4ec] hover:text-rose-200 text-[12.5px] inline-flex items-center gap-1.5 cursor-pointer"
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
                        className="btn-press h-8.5 px-3 rounded-lg bg-[#e5a93c] hover:bg-[#eab54f] text-[#08080a] text-[12.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                      >
                        <KeyRound className="h-3.5 w-3.5" />
                        <span>Verify</span>
                      </button>
                    ) : (
                      <button
                        type="button"
                        onClick={() => onResume(d.id)}
                        className="btn-press h-8.5 px-3 rounded-lg bg-white/[0.07] hover:bg-white/[0.14] text-[#e4e4ec] text-[12.5px] font-medium inline-flex items-center gap-1.5 cursor-pointer"
                      >
                        <RotateCw className="h-3.5 w-3.5" />
                        <span>Retry</span>
                      </button>
                    ))}
                  {confirmDeleteId === d.id ? (
                    <div className="flex items-center gap-1.5">
                      <button
                        type="button"
                        onClick={() => setConfirmDeleteId(null)}
                        className="btn-press h-8 px-2.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[12px] text-[#d4d4dc] cursor-pointer"
                      >
                        Cancel
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          setConfirmDeleteId(null);
                          onDelete(d.id);
                        }}
                        className="btn-press h-8 px-2.5 rounded-lg bg-rose-500/25 hover:bg-rose-500/35 border border-rose-400/40 text-[12px] font-semibold text-rose-100 cursor-pointer"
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
                      className="btn-press h-8.5 w-8.5 rounded-lg bg-white/[0.04] hover:bg-rose-500/20 text-[#8a8a98] hover:text-rose-300 flex items-center justify-center cursor-pointer"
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
