import { useEffect, useState } from "react";
import {
  Download,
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
  downloadNeedsOtp,
  formatBytes,
  type ActivePlaybackTarget,
  type DownloadRecord,
  type WatchProgress,
} from "@mirror/client";
import { MediaImage, OttBadge } from "@mirror/ui";

interface DownloadsViewProps {
  downloads: DownloadRecord[];
  continueWatching: WatchProgress[];
  proxyBaseUrl: string;
  onPlayOffline: (target: ActivePlaybackTarget) => void;
  onPause: (id: string) => void;
  onResume: (id: string) => void;
  onCancel: (id: string) => void;
  onDelete: (id: string) => void;
  onOpenOtp: () => void;
}

export function DownloadsView({
  downloads,
  continueWatching,
  proxyBaseUrl,
  onPlayOffline,
  onPause,
  onResume,
  onCancel,
  onDelete,
  onOpenOtp,
}: DownloadsViewProps) {
  const { otpPausedCount, activeQueue, completedOrEnded, playableDownloads, totalBytes } =
    computeDownloadsSummary(downloads);
  const failedOrIncomplete = completedOrEnded.filter(
    (d) => !(d.status === "completed" && d.fileExists),
  );
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);

  useEffect(() => {
    if (!confirmDeleteId) return;
    if (!downloads.some((d) => d.id === confirmDeleteId)) {
      setConfirmDeleteId(null);
      return;
    }
    const timer = setTimeout(() => setConfirmDeleteId(null), 4000);
    return () => clearTimeout(timer);
  }, [confirmDeleteId, downloads]);

  const renderDeleteControl = (d: DownloadRecord) => {
    if (confirmDeleteId === d.id) {
      return (
        <div className="flex items-center gap-1.5 shrink-0">
          <button
            type="button"
            onClick={() => {
              setConfirmDeleteId(null);
              onDelete(d.id);
            }}
            aria-label={`Confirm delete ${d.title}`}
            className="btn-press min-h-[44px] px-3 rounded-xl bg-rose-500/20 border border-rose-400/40 text-rose-200 text-[12.5px] font-semibold inline-flex items-center justify-center gap-1 cursor-pointer"
          >
            <Trash2 className="h-3.5 w-3.5" />
            <span>Delete</span>
          </button>
          <button
            type="button"
            onClick={() => setConfirmDeleteId(null)}
            aria-label="Cancel delete"
            className="btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.06] text-[#9b9ba8] flex items-center justify-center cursor-pointer"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
      );
    }
    return (
      <button
        type="button"
        onClick={() => setConfirmDeleteId(d.id)}
        aria-label={`Delete ${d.title}`}
        className="btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.04] sm:bg-transparent text-rose-300/80 flex items-center justify-center cursor-pointer"
      >
        <Trash2 className="h-4 w-4" />
      </button>
    );
  };

  return (
    <div className="h-full flex flex-col overflow-hidden">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] px-4 pb-3">
        <div className="pt-2 flex items-baseline justify-between gap-3">
          <h1 className="font-display text-[20px] font-semibold text-[#f4f4f6]">Downloads</h1>
          <span className="font-mono-num text-[12.5px] text-[#838391]">
            {playableDownloads.length} ready
            {totalBytes > 0 ? ` · ${formatBytes(totalBytes)}` : ""}
          </span>
        </div>
      </header>

      <div className="flex-1 overflow-y-auto scroll-touch px-4 py-4 space-y-6 pb-10">
        {otpPausedCount > 0 && (
          <div className="rounded-xl bg-[#e5a93b]/12 border border-[#e5a93b]/30 p-3.5 flex items-center justify-between gap-3">
            <div className="min-w-0">
              <div className="text-[13.5px] font-semibold text-[#f4f4f6]">
                Session expired (<span className="tabular-nums">{otpPausedCount}</span> paused)
              </div>
              <div className="text-[12px] text-[#c8c8d2]">
                Verify playback code to resume downloads.
              </div>
            </div>
            <button
              type="button"
              onClick={onOpenOtp}
              className="btn-press min-h-[44px] px-3.5 rounded-xl bg-[#e5a93b] text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 shrink-0 cursor-pointer"
            >
              <KeyRound className="h-4 w-4" />
              <span>Verify</span>
            </button>
          </div>
        )}

        {activeQueue.length > 0 && (
          <section className="space-y-2.5">
            <h2 className="text-[13px] font-medium text-[#9b9ba8]">Active queue</h2>
            <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.075] overflow-hidden">
              {activeQueue.map((d) => {
                const needsOtp = downloadNeedsOtp(d);
                const actionButtons = (
                  <>
                    {needsOtp ? (
                      <button
                        type="button"
                        onClick={onOpenOtp}
                        aria-label="Verify session"
                        className="btn-press min-h-[44px] min-w-[44px] rounded-lg bg-[#e5a93b]/20 text-[#e5a93b] flex items-center justify-center cursor-pointer"
                      >
                        <KeyRound className="h-4 w-4" />
                      </button>
                    ) : d.status === "paused" ? (
                      <button
                        type="button"
                        onClick={() => onResume(d.id)}
                        aria-label="Resume download"
                        className="btn-press min-h-[44px] min-w-[44px] rounded-lg bg-white/[0.06] text-[#f4f4f6] flex items-center justify-center cursor-pointer"
                      >
                        <RotateCw className="h-4 w-4" />
                      </button>
                    ) : (
                      <button
                        type="button"
                        onClick={() => onPause(d.id)}
                        aria-label="Pause download"
                        className="btn-press min-h-[44px] min-w-[44px] rounded-lg bg-white/[0.06] text-[#f4f4f6] flex items-center justify-center cursor-pointer"
                      >
                        <Pause className="h-4 w-4" />
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={() => onCancel(d.id)}
                      aria-label="Cancel download"
                      className="btn-press min-h-[44px] min-w-[44px] rounded-lg text-[#838391] flex items-center justify-center cursor-pointer"
                    >
                      <XCircle className="h-4.5 w-4.5" />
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
                          alt={d.title}
                          fallbackLabel={d.title}
                        />
                        <div className="absolute top-1 left-1">
                          <OttBadge ott={d.ott} compact />
                        </div>
                      </div>

                      <div className="flex-1 min-w-0">
                        <div className="text-[14px] font-medium text-[#f4f4f6] line-clamp-2 sm:truncate">
                          {d.title}
                        </div>
                        <div className="text-[12px] font-mono-num text-[#9b9ba8] truncate">
                          {d.epLabel ? `${d.epLabel} · ` : ""}
                          {d.status} · {Math.round(d.progress)}%
                          {d.bytesWritten > 0 ? ` · ${formatBytes(d.bytesWritten)}` : ""}
                        </div>
                        {d.error && (
                          <div className="text-[11.5px] text-amber-300 truncate mt-0.5">
                            {d.error}
                          </div>
                        )}
                      </div>

                      <div className="hidden sm:flex items-center gap-1 shrink-0">
                        {actionButtons}
                      </div>
                    </div>

                    <div className="flex items-center gap-2.5">
                      <div className="flex-1 h-1.5 rounded-full bg-white/[0.08] overflow-hidden">
                        <div
                          className="h-full bg-[#e5a93b] transition-[width] duration-200"
                          style={{ width: `${Math.min(100, Math.max(0, d.progress))}%` }}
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
          <section className="space-y-2.5">
            <h2 className="text-[13px] font-medium text-[#9b9ba8]">Needs attention</h2>
            <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.075] overflow-hidden">
              {failedOrIncomplete.map((d) => {
                const needsOtp = downloadNeedsOtp(d);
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
                          alt={d.title}
                          fallbackLabel={d.title}
                        />
                        <div className="absolute top-1 left-1">
                          <OttBadge ott={d.ott} compact />
                        </div>
                      </div>

                      <div className="flex-1 min-w-0">
                        <div className="text-[14px] font-medium text-[#f4f4f6] line-clamp-2 sm:truncate">
                          {d.title}
                        </div>
                        <div className="text-[12px] font-mono-num text-[#9b9ba8] truncate">
                          {d.epLabel ? `${d.epLabel} · ` : ""}
                          {d.status}
                        </div>
                        {d.error && (
                          <div className="text-[11.5px] text-amber-300 line-clamp-2 sm:truncate mt-0.5">
                            {d.error}
                          </div>
                        )}
                      </div>
                    </div>

                    <div className="flex items-center gap-2 sm:gap-1.5 shrink-0">
                      {needsOtp ? (
                        <button
                          type="button"
                          onClick={onOpenOtp}
                          aria-label={`Verify session to resume ${d.title}`}
                          className="btn-press flex-1 sm:flex-initial min-h-[44px] px-3.5 rounded-xl bg-[#e5a93b] text-[#08080a] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
                        >
                          <KeyRound className="h-4 w-4" />
                          <span>Verify</span>
                        </button>
                      ) : (
                        <button
                          type="button"
                          onClick={() => onResume(d.id)}
                          aria-label={`Retry downloading ${d.title}`}
                          className="btn-press flex-1 sm:flex-initial min-h-[44px] min-w-[44px] px-3 rounded-xl bg-white/[0.06] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer"
                        >
                          <RotateCw className="h-4 w-4" />
                          <span>Retry</span>
                        </button>
                      )}
                      {renderDeleteControl(d)}
                    </div>
                  </div>
                );
              })}
            </div>
          </section>
        )}

        {playableDownloads.length > 0 ? (
          <section className="space-y-2.5">
            <h2 className="text-[13px] font-medium text-[#9b9ba8]">Saved on device</h2>
            <div className="divide-y divide-white/[0.06] rounded-xl bg-[#111115] border border-white/[0.075] overflow-hidden">
              {playableDownloads.map((d) => (
                <div
                  key={d.id}
                  className="p-3 sm:p-3.5 flex flex-col sm:flex-row sm:items-center gap-2.5 sm:gap-3"
                >
                  <div className="flex items-center gap-3 flex-1 min-w-0">
                    <div className="relative w-24 sm:w-28 aspect-video rounded-lg overflow-hidden shrink-0 bg-[#17171d] border border-white/[0.08]">
                      <MediaImage
                        proxyBaseUrl={proxyBaseUrl}
                        src={d.poster}
                        alt={d.title}
                        fallbackLabel={d.title}
                      />
                      <div className="absolute top-1 left-1">
                        <OttBadge ott={d.ott} compact />
                      </div>
                    </div>

                    <div className="flex-1 min-w-0">
                      <div className="text-[14px] font-medium text-[#f4f4f6] line-clamp-2 sm:truncate">
                        {d.title}
                      </div>
                      <div className="text-[12px] font-mono-num text-[#9b9ba8] truncate">
                        {d.epLabel ? `${d.epLabel} · ` : ""}
                        {formatBytes(d.bytesWritten)}
                      </div>
                    </div>
                  </div>

                  <div className="flex items-center gap-2 sm:gap-1.5 shrink-0">
                    <button
                      type="button"
                      onClick={() =>
                        onPlayOffline(
                          buildOfflinePlaybackTarget(d, playableDownloads, continueWatching),
                        )
                      }
                      aria-label={`Play ${d.title} offline`}
                      className="btn-press flex-1 sm:flex-initial min-h-[44px] px-3.5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
                    >
                      <Play className="h-3.5 w-3.5 fill-current" />
                      <span>Play</span>
                    </button>
                    {renderDeleteControl(d)}
                  </div>
                </div>
              ))}
            </div>
          </section>
        ) : activeQueue.length === 0 && failedOrIncomplete.length === 0 ? (
          <div className="py-16 flex flex-col items-center text-center gap-3 text-[#838391]">
            <div className="h-12 w-12 rounded-2xl bg-[#111115] border border-white/[0.08] flex items-center justify-center">
              <Download className="h-5 w-5 text-[#9b9ba8]" />
            </div>
            <p className="text-[14px] text-[#c8c8d2]">No offline downloads yet</p>
            <p className="text-[12.5px] max-w-[30ch]">
              Download any movie or episode from its detail page to watch offline anytime.
            </p>
          </div>
        ) : null}
      </div>
    </div>
  );
}
