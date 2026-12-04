import { useEffect, useState } from "react";
import { Loader2, Pause, Play, Tv, X } from "lucide-react";
import { formatTime, proxyImg } from "../api";
import type { CastPlaybackStatus, SavedTvDevice, TvTokenSyncState } from "../types";

interface CastMiniBarProps {
  tv: SavedTvDevice;
  status: CastPlaybackStatus;
  tokenSyncState: TvTokenSyncState;
  proxyBaseUrl: string;
  onTogglePlayPause: () => void;
  onOpenRemote: () => void;
  onUnlockTv: () => void;
  onDismissError: () => void;
}

export function isCastStatusActive(state: string): boolean {
  return state === "playing" || state === "paused" || state === "buffering";
}

export function isCastStatusError(state: string): boolean {
  return state === "error" || state === "otp_required";
}

/**
 * Compact Now-Playing bar docked at the bottom of the main workspace whenever a paired TV
 * is playing, paused, buffering, syncing session, or needs sign-in/recovery.
 *
 * Intentionally excludes a Stop button to prevent accidental playback kills while clicking
 * Play/Pause — clicking the bar opens the full TV Remote Drawer where Stop is safely isolated.
 */
export function CastMiniBar({
  tv,
  status,
  tokenSyncState,
  proxyBaseUrl,
  onTogglePlayPause,
  onOpenRemote,
  onUnlockTv,
  onDismissError,
}: CastMiniBarProps) {
  const [displayPosMs, setDisplayPosMs] = useState(status.positionMs);

  useEffect(() => {
    setDisplayPosMs(status.positionMs);
    if (status.state !== "playing" || status.durationMs <= 0) return;
    const id = window.setInterval(() => {
      setDisplayPosMs((prev) => Math.min(status.durationMs, prev + 1000));
    }, 1000);
    return () => window.clearInterval(id);
  }, [status.contentId, status.positionMs, status.state, status.durationMs]);

  const active = isCastStatusActive(status.state);
  const isAutoSyncing =
    status.state === "otp_required" && tokenSyncState === "auto_syncing";
  const needsSignIn = status.state === "otp_required" && !isAutoSyncing;
  const isHardError = status.state === "error";
  const progressPct =
    active && status.durationMs > 0
      ? Math.max(0, Math.min(100, (displayPosMs / status.durationMs) * 100))
      : 0;

  const artworkRaw = status.backdrop || status.poster;
  const artworkSrc = artworkRaw ? proxyImg(proxyBaseUrl, artworkRaw) : "";

  const titleText = isAutoSyncing
    ? `Unlocking ${tv.name}…`
    : needsSignIn
      ? `Sign in to watch on ${tv.name}`
      : status.title || tv.name;

  const subtitleText = isAutoSyncing
    ? "Syncing your session automatically"
    : needsSignIn
      ? "Verify once on desktop — TV starts automatically"
      : isHardError
        ? status.errorMessage || `${tv.name} · Playback failed`
        : status.state === "buffering"
          ? `${tv.name} · Buffering…`
          : status.state === "paused"
            ? [tv.name, status.episodeLabel, "Paused"].filter(Boolean).join(" · ")
            : [tv.name, status.episodeLabel].filter(Boolean).join(" · ");

  const isPlaying = status.state === "playing";
  const isBuffering = status.state === "buffering";

  return (
    <div className="shrink-0 bg-[#111115] border-t border-white/[0.08] select-none">
      {/* Hairline progress rail */}
      {progressPct > 0 && (
        <div className="h-[2px] w-full bg-white/[0.06] overflow-hidden">
          <div
            className="h-full bg-[#e5a93b] transition-[width] duration-300 ease-out"
            style={{ width: `${progressPct}%` }}
          />
        </div>
      )}

      <div className="px-5 h-14 flex items-center gap-3.5">
        <button
          type="button"
          onClick={onOpenRemote}
          className="flex-1 min-w-0 flex items-center gap-3 text-left cursor-pointer group"
        >
          {/* Compact artwork thumbnail */}
          <div className="w-12 h-8.5 rounded-md overflow-hidden bg-[#17171d] border border-white/[0.08] shrink-0 flex items-center justify-center">
            {artworkSrc && !isHardError ? (
              <img
                src={artworkSrc}
                alt=""
                className="w-full h-full object-cover"
                decoding="async"
              />
            ) : (
              <Tv
                className={`h-4 w-4 ${
                  isHardError ? "text-rose-400" : "text-[#e5a93b]"
                }`}
              />
            )}
          </div>

          <div className="min-w-0 flex-1">
            <div className="text-[13px] font-medium text-[#f4f4f6] group-hover:text-white truncate">
              {titleText}
            </div>
            <div className="flex items-center gap-1.5 text-[11.5px] min-w-0">
              {active && (
                <span
                  className={`h-1.5 w-1.5 rounded-full shrink-0 ${
                    status.state === "paused" ? "bg-[#636370]" : "bg-[#e5a93b]"
                  }`}
                />
              )}
              <span
                className={`truncate ${
                  isHardError
                    ? "text-rose-400"
                    : isAutoSyncing || needsSignIn
                      ? "text-[#e5a93b]"
                      : "text-[#8a8a98]"
                }`}
              >
                {subtitleText}
              </span>
              {active && status.durationMs > 0 && (
                <span className="font-mono-num text-[11px] text-[#5c5c69] shrink-0 ml-1">
                  {formatTime(displayPosMs / 1000)} / {formatTime(status.durationMs / 1000)}
                </span>
              )}
            </div>
          </div>
        </button>

        {/* Right action area */}
        <div className="flex items-center gap-2 shrink-0">
          {isAutoSyncing ? (
            <Loader2 className="h-4 w-4 text-[#e5a93b] animate-spin mr-1" />
          ) : needsSignIn ? (
            <>
              <button
                type="button"
                onClick={onUnlockTv}
                className="btn-press h-8 px-3 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12px] font-semibold cursor-pointer"
              >
                Sign in
              </button>
              <button
                type="button"
                aria-label="Dismiss sign-in prompt"
                onClick={onDismissError}
                className="btn-press h-8 w-8 rounded-lg hover:bg-white/[0.08] text-[#8a8a98] hover:text-[#f4f4f6] flex items-center justify-center cursor-pointer"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            </>
          ) : isHardError ? (
            <button
              type="button"
              aria-label="Dismiss TV error"
              onClick={onDismissError}
              className="btn-press h-8 w-8 rounded-lg hover:bg-white/[0.08] text-[#8a8a98] hover:text-[#f4f4f6] flex items-center justify-center cursor-pointer"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          ) : active ? (
            <button
              type="button"
              aria-label={isPlaying ? `Pause ${tv.name}` : `Play on ${tv.name}`}
              onClick={onTogglePlayPause}
              className="btn-press h-9 w-9 rounded-full bg-white/[0.09] hover:bg-white/[0.15] border border-white/[0.08] text-[#f4f4f6] flex items-center justify-center cursor-pointer"
            >
              {isBuffering ? (
                <Loader2 className="h-4 w-4 text-[#e5a93b] animate-spin" />
              ) : isPlaying ? (
                <Pause className="h-4 w-4 fill-current" />
              ) : (
                <Play className="h-4 w-4 fill-current translate-x-[1px]" />
              )}
            </button>
          ) : null}
        </div>
      </div>
    </div>
  );
}
