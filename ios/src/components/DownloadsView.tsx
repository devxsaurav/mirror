import { useEffect, useMemo, useState } from "react";
import {
  Download,
  HardDrive,
  KeyRound,
  Pause,
  Play,
  RotateCw,
  Trash2,
  X,
  XCircle,
} from "lucide-react";
import {
  buildOfflinePlaybackTarget,
  computeDownloadsSummary,
  describeMissingAudio,
  describeSaved,
  downloadNeedsOtp,
  formatAnimeProviderName,
  formatBytes,
  formatTime,
  groupDownloadsByTitle,
  isWatchProgressCompleted,
  parseEpisodeSortKey,
  resolveWatchProgressMs,
  type ActivePlaybackTarget,
  type DownloadRecord,
  type WatchProgress,
} from "@mirror/client";
import { MediaImage } from "@mirror/ui";
import { useProfiles } from "../profiles/context";
import {
  formatDownloadAccessibleName,
  formatDownloadMetaLabel,
  getDownloadRowPresentation,
} from "../downloadState";

interface DownloadsViewProps {
  downloads: DownloadRecord[];
  continueWatching: WatchProgress[];
  proxyBaseUrl: string;
  onPlayOffline: (target: ActivePlaybackTarget) => void;
  onPause: (id: string) => void;
  onResume: (id: string) => void;
  onCancel: (id: string) => void;
  onDelete: (id: string) => void;
  onPrioritize: (id: string) => void;
  onRedownload: (id: string) => void;
  onOpenOtp: () => void;
  onBrowse?: () => void;
}

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function DownloadsView({
  downloads,
  continueWatching,
  proxyBaseUrl,
  onPlayOffline,
  onPause,
  onResume,
  onCancel,
  onDelete,
  onPrioritize,
  onRedownload,
  onOpenOtp,
  onBrowse,
}: DownloadsViewProps) {
  const { otpPausedCount, activeQueue, completedOrEnded, playableDownloads, totalBytes } =
    computeDownloadsSummary(downloads);
  const failedOrIncomplete = completedOrEnded.filter(
    (d) => !(d.status === "completed" && d.fileExists),
  );
  const running = activeQueue.filter((d) => d.status !== "paused");
  const resumable = activeQueue.filter((d) => d.status === "paused" && !downloadNeedsOtp(d));
  const savedGroups = groupDownloadsByTitle(playableDownloads, parseEpisodeSortKey);
  const sharedByProfiles = (useProfiles()?.profiles.length ?? 0) > 1;
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const [confirmCancelId, setConfirmCancelId] = useState<string | null>(null);

  const progressByKey = useMemo(() => {
    const map = new Map<string, WatchProgress>();
    for (const p of continueWatching) {
      map.set(`${p.ott}:${p.contentId}`, p);
    }
    return map;
  }, [continueWatching]);

  useEffect(() => {
    if (!confirmDeleteId) return;
    if (!downloads.some((d) => d.id === confirmDeleteId)) {
      setConfirmDeleteId(null);
      return;
    }
    const timer = setTimeout(() => setConfirmDeleteId(null), 6000);
    return () => clearTimeout(timer);
  }, [confirmDeleteId, downloads]);

  useEffect(() => {
    if (!confirmCancelId) return;
    if (!activeQueue.some((d) => d.id === confirmCancelId)) {
      setConfirmCancelId(null);
      return;
    }
    const timer = setTimeout(() => setConfirmCancelId(null), 4000);
    return () => clearTimeout(timer);
  }, [confirmCancelId, activeQueue]);

  const renderDeleteButton = (d: DownloadRecord) => {
    const accessibleName = formatDownloadAccessibleName(d);
    const removeLabel = d.fileExists ? "Delete" : "Remove";
    return (
      <button
        type="button"
        onClick={() => {
          setConfirmCancelId(null);
          setConfirmDeleteId(d.id);
        }}
        aria-label={`${removeLabel} ${accessibleName}`}
        className={`btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.04] sm:bg-transparent text-rose-300/85 flex items-center justify-center shrink-0 cursor-pointer ${FOCUS_RING}`}
      >
        <Trash2 className="h-4 w-4" aria-hidden="true" />
      </button>
    );
  };

  const renderConfirmDeleteControls = (d: DownloadRecord) => {
    const accessibleName = formatDownloadAccessibleName(d);
    const removeLabel = d.fileExists ? "Delete" : "Remove";
    return (
      <div className="flex flex-wrap items-center gap-1.5 w-full sm:w-auto justify-end shrink-0">
        {sharedByProfiles && (
          <p className="w-full text-[12px] leading-snug text-rose-200 sm:text-right">
            {removeLabel} this download for all profiles on this device?
          </p>
        )}
        <button
          type="button"
          onClick={() => {
            setConfirmDeleteId(null);
            onDelete(d.id);
          }}
          aria-label={`Confirm ${removeLabel.toLowerCase()} ${accessibleName}`}
          className={`btn-press flex-1 sm:flex-initial min-h-[44px] px-3.5 rounded-xl bg-rose-500/20 border border-rose-400/40 text-rose-200 text-[12.5px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
        >
          <Trash2 className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <span>{removeLabel}</span>
        </button>
        <button
          type="button"
          onClick={() => setConfirmDeleteId(null)}
          aria-label="Cancel delete"
          className={`btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.06] text-[#c8c8d2] flex items-center justify-center shrink-0 cursor-pointer ${FOCUS_RING}`}
        >
          <X className="h-4 w-4" aria-hidden="true" />
        </button>
      </div>
    );
  };

  return (
    <div className="h-full flex flex-col overflow-hidden">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] pb-3">
        <div className="pt-2 flex items-baseline justify-between gap-3">
          <h1 className="font-display text-[20px] font-semibold text-[#f4f4f6]">Downloads</h1>
          <span className="tabular-nums text-[12.5px] text-[#838391] shrink-0">
            {playableDownloads.length} ready
            {totalBytes > 0 ? ` · ${formatBytes(totalBytes)}` : ""}
          </span>
        </div>
      </header>

      <div className="flex-1 overflow-y-auto scroll-touch pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] py-4 space-y-6 pb-10">
        {otpPausedCount > 0 && (
          <div
            role="status"
            className="rounded-xl bg-[#e5a93b]/12 border border-[#e5a93b]/30 p-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-3"
          >
            <div className="min-w-0">
              <div className="text-[13.5px] font-semibold text-[#f4f4f6]">
                Verification needed
              </div>
              <div className="text-[12px] text-[#c8c8d2] leading-snug tabular-nums">
                Verify playback to resume {otpPausedCount}{" "}
                {otpPausedCount === 1 ? "download" : "downloads"}.
              </div>
            </div>
            <button
              type="button"
              onClick={onOpenOtp}
              className={`btn-press w-full sm:w-auto min-h-[44px] px-3.5 rounded-xl bg-[#e5a93b] text-[#08080a] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 shrink-0 cursor-pointer ${FOCUS_RING}`}
            >
              <KeyRound className="h-4 w-4 shrink-0" aria-hidden="true" />
              <span>Verify</span>
            </button>
          </div>
        )}

        {activeQueue.length > 0 && (
          <section className="space-y-2.5" aria-label="Active queue">
            <div className="flex items-center justify-between gap-3">
              <h2 className="text-[13px] font-medium text-[#9b9ba8]">Active queue</h2>
              {activeQueue.length > 1 && (
                <button
                  type="button"
                  onClick={() =>
                    running.length > 0
                      ? running.forEach((d) => onPause(d.id))
                      : resumable.forEach((d) => onResume(d.id))
                  }
                  className={`btn-press min-h-[44px] px-3 -my-2 rounded-xl text-[13px] font-medium text-[#f4f4f6] cursor-pointer ${FOCUS_RING}`}
                >
                  {running.length > 0 ? "Pause all" : "Resume all"}
                </button>
              )}
            </div>
            <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.075] overflow-hidden">
              {activeQueue.map((d) => {
                const meta = formatDownloadMetaLabel(d);
                const accessibleName = formatDownloadAccessibleName(d);
                const pres = getDownloadRowPresentation(d);
                const pct = Math.min(100, Math.max(0, d.progress));
                const confirmingCancel = confirmCancelId === d.id;

                const actionButtons = confirmingCancel ? (
                  <div className="flex items-center gap-1.5 shrink-0">
                    <button
                      type="button"
                      onClick={() => {
                        setConfirmCancelId(null);
                        onCancel(d.id);
                      }}
                      aria-label={`Confirm cancel ${accessibleName}`}
                      className={`btn-press min-h-[44px] px-3 rounded-xl bg-rose-500/20 border border-rose-400/40 text-rose-200 text-[12.5px] font-semibold inline-flex items-center justify-center gap-1 cursor-pointer ${FOCUS_RING}`}
                    >
                      <XCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                      <span>Cancel</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => setConfirmCancelId(null)}
                      aria-label="Keep download"
                      className={`btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.06] text-[#c8c8d2] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
                    >
                      <X className="h-4 w-4" aria-hidden="true" />
                    </button>
                  </div>
                ) : (
                  <>
                    {pres.needsOtp ? (
                      <button
                        type="button"
                        onClick={onOpenOtp}
                        aria-label={`Verify playback to resume ${accessibleName}`}
                        className={`btn-press min-h-[44px] px-3 rounded-xl bg-[#e5a93b] text-[#08080a] text-[12.5px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                      >
                        <KeyRound className="h-4 w-4 shrink-0" aria-hidden="true" />
                        <span className="hidden sm:inline">Verify</span>
                      </button>
                    ) : d.status === "paused" ? (
                      <button
                        type="button"
                        onClick={() => onResume(d.id)}
                        aria-label={`Resume ${accessibleName}`}
                        className={`btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.08] text-[#f4f4f6] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
                      >
                        <Play className="h-4 w-4 fill-current translate-x-[0.5px]" aria-hidden="true" />
                      </button>
                    ) : (
                      <button
                        type="button"
                        onClick={() => onPause(d.id)}
                        aria-label={`Pause ${accessibleName}`}
                        className={`btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.06] text-[#f4f4f6] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
                      >
                        <Pause className="h-4 w-4" aria-hidden="true" />
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={() => {
                        if (pres.shouldConfirmCancel) {
                          setConfirmDeleteId(null);
                          setConfirmCancelId(d.id);
                        } else {
                          onCancel(d.id);
                        }
                      }}
                      aria-label={`Cancel ${accessibleName}`}
                      className={`btn-press min-h-[44px] min-w-[44px] rounded-xl text-[#9b9ba8] flex items-center justify-center cursor-pointer ${FOCUS_RING}`}
                    >
                      <XCircle className="h-4.5 w-4.5" aria-hidden="true" />
                    </button>
                  </>
                );

                return (
                  <div key={d.id} className="p-3 sm:p-3.5 space-y-2.5">
                    <div className="flex items-center gap-3">
                      <div className="relative w-24 sm:w-28 aspect-video rounded-lg overflow-hidden shrink-0 bg-[#17171d] border border-white/[0.08]">
                        <MediaImage
                          proxyBaseUrl={proxyBaseUrl}
                          src={d.poster}
                          alt=""
                          fallbackLabel={d.title}
                        />
                      </div>

                      <div className="flex-1 min-w-0">
                        <div className="text-[14px] font-medium text-[#f4f4f6] line-clamp-2 sm:truncate">
                          {d.title}
                        </div>
                        <div
                          className={`text-[12px] tabular-nums break-words ${
                            pres.tone === "warning" ? "text-amber-300" : "text-[#9b9ba8]"
                          }`}
                        >
                          {meta ? `${meta} · ` : ""}
                          {pres.statusLabel}
                          {d.status === "paused" && d.bytesWritten > 0
                            ? ` · ${formatBytes(d.bytesWritten)}`
                            : ""}
                        </div>
                        {d.status === "queued" && activeQueue.length > 1 && (
                          <button
                            type="button"
                            onClick={() => onPrioritize(d.id)}
                            aria-label={`Download ${accessibleName} next`}
                            className={`btn-press min-h-[44px] -mb-2 text-[12.5px] font-medium text-[#f4f4f6] cursor-pointer ${FOCUS_RING}`}
                          >
                            Download next
                          </button>
                        )}
                        {pres.detailMessage && (
                          <div className="text-[11.5px] text-amber-300 leading-snug line-clamp-2 break-words mt-0.5">
                            {pres.detailMessage}
                          </div>
                        )}
                      </div>

                      <div className="hidden sm:flex items-center gap-1.5 shrink-0">
                        {actionButtons}
                      </div>
                    </div>

                    <div className="flex items-center gap-2.5">
                      <div
                        role="progressbar"
                        aria-label={`${accessibleName} download progress`}
                        aria-valuemin={0}
                        aria-valuemax={100}
                        aria-valuenow={Math.round(pct)}
                        className="flex-1 h-1.5 rounded-full bg-white/[0.08] overflow-hidden"
                      >
                        <div
                          className={`h-full w-full progress-bar-fill ${
                            pres.tone === "active" ? "bg-[#e5a93b]" : "bg-[#858593]"
                          }`}
                          style={{ transform: `scaleX(${pct / 100})` }}
                        />
                      </div>
                      <div className="flex sm:hidden items-center gap-1 shrink-0">
                        {actionButtons}
                      </div>
                    </div>
                  </div>
                );
              })}
            </div>
          </section>
        )}

        {failedOrIncomplete.length > 0 && (
          <section className="space-y-2.5" aria-label="Needs attention">
            <h2 className="text-[13px] font-medium text-[#9b9ba8]">Needs attention</h2>
            <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.075] overflow-hidden">
              {failedOrIncomplete.map((d) => {
                const meta = formatDownloadMetaLabel(d);
                const accessibleName = formatDownloadAccessibleName(d);
                const pres = getDownloadRowPresentation(d);
                const isConfirming = confirmDeleteId === d.id;

                return (
                  <div
                    key={d.id}
                    className="p-3 sm:p-3.5 flex flex-col sm:flex-row sm:items-center gap-2.5 sm:gap-3"
                  >
                    <div className="flex items-center gap-3 flex-1 min-w-0">
                      <div className="relative w-24 sm:w-28 aspect-video rounded-lg overflow-hidden shrink-0 bg-[#17171d] border border-white/[0.08]">
                        <MediaImage
                          proxyBaseUrl={proxyBaseUrl}
                          src={d.poster}
                          alt=""
                          fallbackLabel={d.title}
                        />
                      </div>

                      <div className="flex-1 min-w-0">
                        <div className="text-[14px] font-medium text-[#f4f4f6] line-clamp-2 sm:truncate">
                          {d.title}
                        </div>
                        <div
                          className={`text-[12px] tabular-nums break-words ${
                            pres.tone === "error"
                              ? "text-rose-300"
                              : pres.tone === "warning"
                                ? "text-amber-300"
                                : "text-[#9b9ba8]"
                          }`}
                        >
                          {meta ? `${meta} · ` : ""}
                          {pres.statusLabel}
                        </div>
                        {pres.detailMessage && (
                          <div
                            className={`text-[11.5px] leading-snug line-clamp-3 break-words mt-0.5 ${
                              pres.tone === "error" ? "text-[#c8c8d2]" : "text-amber-300"
                            }`}
                          >
                            {pres.detailMessage}
                          </div>
                        )}
                      </div>
                    </div>

                    {isConfirming ? (
                      renderConfirmDeleteControls(d)
                    ) : (
                      <div className="flex items-center gap-2 sm:gap-1.5 shrink-0">
                        {pres.needsOtp ? (
                          <button
                            type="button"
                            onClick={onOpenOtp}
                            aria-label={`Verify playback to resume ${accessibleName}`}
                            className={`btn-press flex-1 sm:flex-initial min-h-[44px] px-3.5 rounded-xl bg-[#e5a93b] text-[#08080a] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                          >
                            <KeyRound className="h-4 w-4 shrink-0" aria-hidden="true" />
                            <span>{pres.primaryActionLabel}</span>
                          </button>
                        ) : (
                          <button
                            type="button"
                            onClick={() => onResume(d.id)}
                            aria-label={`${pres.primaryActionLabel} ${accessibleName}`}
                            className={`btn-press flex-1 sm:flex-initial min-h-[44px] min-w-[44px] px-3 rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                          >
                            <RotateCw className="h-4 w-4 shrink-0" aria-hidden="true" />
                            <span>{pres.primaryActionLabel}</span>
                          </button>
                        )}
                        {renderDeleteButton(d)}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          </section>
        )}

        {playableDownloads.length > 0 ? (
          <section className="space-y-2.5" aria-label="Saved on device">
            <h2 className="text-[13px] font-medium text-[#9b9ba8]">Saved on device</h2>
            {savedGroups.map((group) => (
              <div key={group.key} className="space-y-2">
                {group.items.length > 1 && (
                  <h3 className="flex items-baseline gap-2 px-1 pt-1 text-[14px] font-medium text-[#f4f4f6]">
                    <span className="truncate">{group.title}</span>
                    <span className="shrink-0 text-[12px] font-normal tabular-nums text-[#838391]">
                      {group.items.length} episodes · {formatBytes(group.bytes)}
                    </span>
                  </h3>
                )}
            <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.075] overflow-hidden">
              {group.items.map((d) => {
                const meta = [
                  formatDownloadMetaLabel(d),
                  describeSaved(d, formatAnimeProviderName),
                ]
                  .filter(Boolean)
                  .join(" · ");
                const missingAudio = describeMissingAudio(d);
                const accessibleName = formatDownloadAccessibleName(d);
                const isConfirming = confirmDeleteId === d.id;
                const prog = progressByKey.get(`${d.ott}:${d.contentId}`);
                const progCompleted = prog ? isWatchProgressCompleted(prog) : false;
                const { positionMs, durationMs } = prog
                  ? resolveWatchProgressMs(prog)
                  : { positionMs: 0, durationMs: 0 };
                const watchPct =
                  !progCompleted && durationMs > 0
                    ? Math.min(100, (positionMs / durationMs) * 100)
                    : 0;
                const resumeSec = !progCompleted ? positionMs / 1000 : 0;
                const playLabel =
                  resumeSec > 5 ? `Resume ${formatTime(resumeSec)}` : "Play";

                return (
                  <div
                    key={d.id}
                    className="p-3 sm:p-3.5 flex flex-col sm:flex-row sm:items-center gap-2.5 sm:gap-3"
                  >
                    <div className="flex items-center gap-3 flex-1 min-w-0">
                      <div className="relative w-24 sm:w-28 aspect-video rounded-lg overflow-hidden shrink-0 bg-[#17171d] border border-white/[0.08]">
                        <MediaImage
                          proxyBaseUrl={proxyBaseUrl}
                          src={d.poster}
                          alt=""
                          fallbackLabel={d.title}
                        />
                        {watchPct > 0 && (
                          <div
                            aria-hidden="true"
                            className="absolute bottom-0 inset-x-0 h-[3px] bg-white/20 overflow-hidden"
                          >
                            <div
                              className="h-full w-full bg-[#e5a93b] progress-bar-fill"
                              style={{ transform: `scaleX(${watchPct / 100})` }}
                            />
                          </div>
                        )}
                      </div>

                      <div className="flex-1 min-w-0">
                        <div className="text-[14px] font-medium text-[#f4f4f6] line-clamp-2 sm:truncate">
                          {d.title}
                        </div>
                        <div className="text-[12px] tabular-nums text-[#9b9ba8] inline-flex flex-wrap items-center gap-1.5">
                          <HardDrive className="h-3 w-3 text-emerald-300 shrink-0" aria-hidden="true" />
                          <span>
                            {meta ? `${meta} · ` : ""}
                            {formatBytes(d.bytesWritten)}
                          </span>
                        </div>
                        {missingAudio && (
                          <button
                            type="button"
                            onClick={() => onRedownload(d.id)}
                            className={`btn-press min-h-[44px] text-left text-[12px] text-amber-300 cursor-pointer ${FOCUS_RING}`}
                          >
                            {missingAudio}. Tap to try again.
                          </button>
                        )}
                      </div>
                    </div>

                    {isConfirming ? (
                      renderConfirmDeleteControls(d)
                    ) : (
                      <div className="flex items-center gap-2 sm:gap-1.5 shrink-0">
                        <button
                          type="button"
                          onClick={() =>
                            onPlayOffline(
                              buildOfflinePlaybackTarget(d, playableDownloads, continueWatching),
                            )
                          }
                          aria-label={
                            resumeSec > 5
                              ? `Resume ${accessibleName} offline at ${formatTime(resumeSec)}`
                              : `Play ${accessibleName} offline`
                          }
                          className={`btn-press flex-1 sm:flex-initial min-h-[44px] px-3.5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 tabular-nums cursor-pointer ${FOCUS_RING}`}
                        >
                          <Play className="h-3.5 w-3.5 fill-current shrink-0" aria-hidden="true" />
                          <span>{playLabel}</span>
                        </button>
                        {renderDeleteButton(d)}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
              </div>
            ))}
          </section>
        ) : activeQueue.length === 0 && failedOrIncomplete.length === 0 ? (
          <div className="py-16 flex flex-col items-center text-center gap-3 text-[#838391]">
            <div className="h-12 w-12 rounded-2xl bg-[#111115] border border-white/[0.08] flex items-center justify-center">
              <Download className="h-5 w-5 text-[#9b9ba8]" aria-hidden="true" />
            </div>
            <p className="text-[14px] font-medium text-[#f4f4f6]">No offline downloads yet</p>
            <p className="text-[12.5px] text-[#9b9ba8] max-w-[30ch] leading-relaxed">
              Save any movie or episode from its detail page to watch offline anytime.
            </p>
            {onBrowse && (
              <button
                type="button"
                onClick={onBrowse}
                className={`btn-press mt-1 min-h-[44px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold cursor-pointer ${FOCUS_RING}`}
              >
                Browse Home
              </button>
            )}
          </div>
        ) : null}
      </div>
    </div>
  );
}
