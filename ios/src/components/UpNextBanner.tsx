import { useEffect, useRef, useState } from "react";
import { Play, X } from "lucide-react";
import {
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  isAnimeOtt,
  type ActivePlaybackTarget,
} from "@mirror/client";
import { MediaImage } from "@mirror/ui";

interface UpNextBannerProps {
  nextTarget: ActivePlaybackTarget;
  proxyBaseUrl: string;
  autoNext: boolean;
  isRegular?: boolean;
  exiting?: boolean;
  onPlayNow: (target: ActivePlaybackTarget) => void;
  onDismiss: () => void;
}

const COUNTDOWN_SECONDS = 8;

export function UpNextBanner({
  nextTarget,
  proxyBaseUrl,
  autoNext,
  isRegular = false,
  exiting = false,
  onPlayNow,
  onDismiss,
}: UpNextBannerProps) {
  const [secondsLeft, setSecondsLeft] = useState(COUNTDOWN_SECONDS);
  const triggeredRef = useRef(false);

  useEffect(() => {
    triggeredRef.current = false;
    setSecondsLeft(COUNTDOWN_SECONDS);
    if (!autoNext) return;
    const interval = setInterval(() => {
      setSecondsLeft((prev) => (prev <= 1 ? 0 : prev - 1));
    }, 1000);
    return () => clearInterval(interval);
  }, [nextTarget, autoNext]);

  useEffect(() => {
    if (!autoNext || secondsLeft > 0 || triggeredRef.current) return;
    triggeredRef.current = true;
    onPlayNow(nextTarget);
  }, [autoNext, secondsLeft, nextTarget, onPlayNow]);

  const animeAudio = isAnimeOtt(nextTarget.ott)
    ? getAnimeAudioFromIds(nextTarget.contentId, nextTarget.seasonId)
    : null;
  const labelText = `${nextTarget.epLabel ? `${nextTarget.epLabel} · ` : ""}${
    nextTarget.epTitle || nextTarget.title
  }`;

  return (
    <div
      className={`fixed inset-x-0 z-40 pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] flex justify-center pointer-events-none ${
        isRegular
          ? "bottom-[calc(16px+env(safe-area-inset-bottom,0px))]"
          : "bottom-[calc(64px+env(safe-area-inset-bottom,0px)+12px)]"
      }`}
    >
      <div
        role="region"
        aria-label="Up next"
        className={`pointer-events-auto surface-popover w-full max-w-[460px] rounded-2xl p-3 sm:p-3.5 flex items-center gap-2.5 sm:gap-3.5 ${
          exiting ? "animate-modal-out" : "animate-modal"
        }`}
      >
        <span className="sr-only" role="status" aria-live="polite">
          Up next: {labelText}
        </span>

        <div className="hidden min-[380px]:block w-16 sm:w-20 aspect-video rounded-lg overflow-hidden shrink-0 border border-white/[0.08]">
          <MediaImage
            proxyBaseUrl={proxyBaseUrl}
            src={nextTarget.backdrop || nextTarget.poster}
            alt=""
            fallbackLabel={nextTarget.epLabel || "Next"}
          />
        </div>

        <div className="flex-1 min-w-0">
          <div className="text-[12px] font-medium text-[#e5a93b] tabular-nums">
            {autoNext ? `Up next in ${secondsLeft}s` : "Up next"}
            {animeAudio ? ` · ${getAnimeAudioLabel(animeAudio, true)}` : ""}
          </div>
          <div className="text-[14px] font-semibold text-[#f4f4f6] truncate">
            {labelText}
          </div>
        </div>

        <div className="flex items-center gap-1.5 shrink-0">
          <button
            type="button"
            aria-label={`Play ${labelText} now`}
            onClick={() => onPlayNow(nextTarget)}
            className="btn-press min-h-[44px] px-3.5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60"
          >
            <Play className="h-3.5 w-3.5 fill-current" aria-hidden="true" />
            <span>Play</span>
          </button>
          <button
            type="button"
            onClick={onDismiss}
            aria-label="Dismiss Up Next"
            className="btn-press min-h-[44px] min-w-[44px] rounded-xl bg-white/[0.06] text-[#9b9ba8] flex items-center justify-center cursor-pointer focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60"
          >
            <X className="h-4 w-4" aria-hidden="true" />
          </button>
        </div>
      </div>
    </div>
  );
}
