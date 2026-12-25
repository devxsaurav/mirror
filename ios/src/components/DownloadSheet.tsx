import { useEffect } from "react";
import { Download, X } from "lucide-react";
import {
  formatBytes,
  getAnimeAudioFromIds,
  isAnimeOtt,
  writeShowLanguages,
  type DownloadChoice,
} from "@mirror/client";
import { DownloadOptions, useDownloadOptions, type DownloadOptionsTarget } from "@mirror/ui";
import { usePresence } from "../usePresence";

const QUALITY_KEY = "mirror.ios.downloadQuality";

function readSavedQuality(): string | null {
  try {
    return localStorage.getItem(QUALITY_KEY);
  } catch {
    return null;
  }
}

function saveQuality(quality: string): void {
  try {
    localStorage.setItem(QUALITY_KEY, quality);
  } catch {
    // Storage may be unavailable; the choice still applies to this download.
  }
}

interface DownloadSheetProps {
  /** What to download, or null when closed. */
  target: DownloadOptionsTarget | null;
  title: string;
  subtitle?: string;
  /** Languages preselected in Settings; empty means every language. */
  defaultLanguages?: string[];
  onConfirm: (choice: DownloadChoice) => void;
  onClose: () => void;
}

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function DownloadSheet({
  target,
  title,
  subtitle,
  defaultLanguages,
  onConfirm,
  onClose,
}: DownloadSheetProps) {
  const open = target !== null;
  const { shouldRender, exiting } = usePresence(open, 130);
  const options = useDownloadOptions(target, readSavedQuality(), defaultLanguages);

  useEffect(() => {
    if (!open) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onClose();
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [open, onClose]);

  if (!shouldRender) return null;

  const count = target?.episodeCount ?? 1;
  const edition =
    target && isAnimeOtt(target.ott) ? getAnimeAudioFromIds(target.contentId) : null;
  const size = options.totalBytes > 0 ? ` · ${formatBytes(options.totalBytes)}` : "";

  const confirm = () => {
    if (!target) return;
    saveQuality(options.choice.quality);
    if (options.probe) {
      writeShowLanguages(target.ott, target.titleId, options.choice.audioLangs);
    }
    onConfirm(options.choice);
    onClose();
  };

  return (
    <div
      className={`fixed inset-0 z-50 bg-black/75 backdrop-blur-sm flex items-end sm:items-center justify-center pl-[calc(env(safe-area-inset-left,0px)+12px)] pr-[calc(env(safe-area-inset-right,0px)+12px)] pt-[calc(env(safe-area-inset-top,0px)+16px)] pb-[calc(env(safe-area-inset-bottom,0px)+12px)] ${
        exiting ? "animate-backdrop-out pointer-events-none" : "animate-backdrop"
      }`}
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby="ios-download-sheet-title"
        className={`surface-popover w-full max-w-[440px] max-h-full overflow-y-auto scroll-touch rounded-2xl p-5 space-y-4 ${
          exiting ? "animate-ios-sheet-out" : "animate-ios-sheet-in"
        }`}
      >
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0 space-y-0.5">
            <h2
              id="ios-download-sheet-title"
              className="font-display text-[17px] font-semibold text-[#f4f4f6] line-clamp-2"
            >
              Download {title}
            </h2>
            {subtitle && <p className="text-[13px] text-[#9b9ba8] truncate">{subtitle}</p>}
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close download options"
            className={`btn-press min-h-[44px] min-w-[44px] -mr-2 -mt-2 rounded-xl text-[#9b9ba8] flex items-center justify-center shrink-0 cursor-pointer ${FOCUS_RING}`}
          >
            <X className="h-4.5 w-4.5" aria-hidden="true" />
          </button>
        </div>

        <DownloadOptions
          options={options}
          episodeCount={count}
          otherEdition={edition ? (edition === "sub" ? "dub" : "sub") : null}
          touch
        />

        <div className="flex items-center gap-2 pt-0.5">
          <button
            type="button"
            onClick={onClose}
            className={`btn-press min-h-[46px] px-4 rounded-xl bg-white/[0.06] text-[#d4d4dc] text-[14px] font-medium cursor-pointer ${FOCUS_RING}`}
          >
            Cancel
          </button>
          <button
            type="button"
            onClick={confirm}
            className={`btn-press flex-1 min-h-[46px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[14px] font-semibold inline-flex items-center justify-center gap-2 cursor-pointer ${FOCUS_RING}`}
          >
            <Download className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span className="tabular-nums">
              {count > 1 ? `Download ${count} episodes` : "Download"}
              {size}
            </span>
          </button>
        </div>
      </div>
    </div>
  );
}
