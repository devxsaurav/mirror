import { useEffect, useState } from "react";
import { Check, Download, X } from "lucide-react";
import { formatBytes } from "@mirror/client";
import { usePresence } from "../usePresence";

export interface DownloadQualityChoice {
  id: "best" | "1080p" | "720p" | "480p";
  label: string;
  hint: string;
  /** Approximate combined video + audio bitrate in megabits per second for size estimates. */
  estMbps: number;
}

export const DOWNLOAD_QUALITY_CHOICES: readonly DownloadQualityChoice[] = [
  { id: "best", label: "Best available", hint: "Highest clarity", estMbps: 3.8 },
  { id: "1080p", label: "1080p", hint: "Full HD", estMbps: 3.2 },
  { id: "720p", label: "720p", hint: "Balanced size", estMbps: 1.6 },
  { id: "480p", label: "480p", hint: "Data saver", estMbps: 0.8 },
] as const;

export const DOWNLOAD_AUDIO_OPTIONS: readonly { value: string; label: string }[] = [
  { value: "en", label: "English" },
  { value: "hi", label: "Hindi" },
  { value: "ta", label: "Tamil" },
  { value: "te", label: "Telugu" },
  { value: "ml", label: "Malayalam" },
  { value: "kn", label: "Kannada" },
  { value: "ja", label: "Japanese" },
  { value: "ko", label: "Korean" },
  { value: "es", label: "Spanish" },
  { value: "fr", label: "French" },
  { value: "de", label: "German" },
] as const;

export function estimateDownloadBytes(durationSec: number, estMbps: number): number {
  const safeDuration = Number.isFinite(durationSec) && durationSec > 0 ? durationSec : 2400;
  return Math.round((safeDuration * estMbps * 1_000_000) / 8);
}

interface DownloadSheetProps {
  open: boolean;
  title: string;
  subtitle?: string;
  durationSec: number;
  isAnime: boolean;
  defaultQuality?: DownloadQualityChoice["id"];
  defaultAudioLang: string;
  languages?: readonly { code: string; label: string }[];
  animeAudioEdition?: "sub" | "dub";
  onConfirm: (choice: { quality: string; audioLang: string }) => void;
  onClose: () => void;
}

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function DownloadSheet({
  open,
  title,
  subtitle,
  durationSec,
  isAnime,
  defaultQuality = "best",
  defaultAudioLang,
  languages,
  animeAudioEdition,
  onConfirm,
  onClose,
}: DownloadSheetProps) {
  const { shouldRender, exiting } = usePresence(open, 130);
  const [selectedQuality, setSelectedQuality] = useState<DownloadQualityChoice["id"]>(defaultQuality);
  const audioOptions = languages?.length
    ? languages.map(({ code, label }) => ({ value: code, label }))
    : DOWNLOAD_AUDIO_OPTIONS;
  const preferred = audioOptions.find((option) => option.value.toLowerCase() === defaultAudioLang.toLowerCase())?.value ?? audioOptions[0].value;
  const [selectedAudio, setSelectedAudio] = useState<string>(defaultAudioLang || "en");

  useEffect(() => {
    if (!open) return;
    setSelectedQuality(defaultQuality);
    setSelectedAudio(isAnime ? (animeAudioEdition ?? "sub") : preferred);
  }, [open, defaultQuality, preferred, isAnime, animeAudioEdition]);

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

  const activeChoice =
    DOWNLOAD_QUALITY_CHOICES.find((c) => c.id === selectedQuality) ?? DOWNLOAD_QUALITY_CHOICES[0];
  const estimatedBytes = estimateDownloadBytes(durationSec, activeChoice.estMbps);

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
            {subtitle && (
              <p className="text-[13px] text-[#9b9ba8] truncate">{subtitle}</p>
            )}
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

        <div className="space-y-2">
          <div className="text-[12.5px] font-medium text-[#9b9ba8]">Quality</div>
          <div className="space-y-1.5" role="radiogroup" aria-label="Download quality">
            {DOWNLOAD_QUALITY_CHOICES.map((opt) => {
              const active = selectedQuality === opt.id;
              const est = formatBytes(estimateDownloadBytes(durationSec, opt.estMbps));
              return (
                <button
                  key={opt.id}
                  type="button"
                  role="radio"
                  aria-checked={active}
                  onClick={() => setSelectedQuality(opt.id)}
                  className={`btn-press w-full min-h-[48px] px-3.5 py-2 rounded-xl border flex items-center justify-between gap-3 text-left cursor-pointer ${FOCUS_RING} ${
                    active
                      ? "bg-[#202028] border-white/[0.22] text-[#f4f4f6]"
                      : "bg-[#111115] border-white/[0.08] text-[#d4d4dc]"
                  }`}
                >
                  <div className="min-w-0">
                    <div className="text-[14px] font-medium leading-tight">{opt.label}</div>
                    <div className="text-[12px] text-[#838391]">{opt.hint}</div>
                  </div>
                  <div className="flex items-center gap-2 shrink-0">
                    <span className="text-[12.5px] text-[#9b9ba8] tabular-nums">~{est}</span>
                    <span
                      aria-hidden="true"
                      className={`h-5 w-5 rounded-full flex items-center justify-center ${
                        active ? "bg-[#f4f4f6] text-[#08080a]" : "border border-white/[0.18]"
                      }`}
                    >
                      {active && <Check className="h-3 w-3" strokeWidth={3} />}
                    </span>
                  </div>
                </button>
              );
            })}
          </div>
        </div>

        <div className="space-y-2">
          <div className="text-[12.5px] font-medium text-[#9b9ba8]">Audio language</div>
          {isAnime ? (
            <div className="grid grid-cols-2 gap-2" role="radiogroup" aria-label="Anime audio edition">
              {(
                [
                  { id: "sub", label: "Sub" },
                  { id: "dub", label: "Dub" },
                ] as const
              ).map((opt) => {
                const active = selectedAudio === opt.id;
                return (
                  <button
                    key={opt.id}
                    type="button"
                    role="radio"
                    aria-checked={active}
                    onClick={() => setSelectedAudio(opt.id)}
                    className={`btn-press min-h-[44px] px-3 rounded-xl border text-[13.5px] font-medium flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING} ${
                      active
                        ? "bg-[#202028] border-white/[0.22] text-[#f4f4f6]"
                        : "bg-[#111115] border-white/[0.08] text-[#9b9ba8]"
                    }`}
                  >
                    {active && <Check className="h-3.5 w-3.5" aria-hidden="true" />}
                    <span>{opt.label}</span>
                  </button>
                );
              })}
            </div>
          ) : (
            <div className="flex flex-wrap gap-1.5" role="radiogroup" aria-label="Audio language">
              {audioOptions.map((lang) => {
                const active = selectedAudio === lang.value;
                return (
                  <button
                    key={lang.value}
                    type="button"
                    role="radio"
                    aria-checked={active}
                    onClick={() => setSelectedAudio(lang.value)}
                    className={`btn-press min-h-[40px] px-3 rounded-xl border text-[13px] font-medium cursor-pointer ${FOCUS_RING} ${
                      active
                        ? "bg-[#202028] border-white/[0.22] text-[#f4f4f6]"
                        : "bg-[#111115] border-white/[0.08] text-[#9b9ba8]"
                    }`}
                  >
                    {lang.label}
                  </button>
                );
              })}
            </div>
          )}
        </div>

        <p className="text-[12px] text-[#838391] leading-snug tabular-nums">
          Estimated size ~{formatBytes(estimatedBytes)}. Saved on this device for offline viewing.
        </p>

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
            onClick={() => {
              onConfirm({ quality: selectedQuality, audioLang: selectedAudio });
              onClose();
            }}
            className={`btn-press flex-1 min-h-[46px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[14px] font-semibold inline-flex items-center justify-center gap-2 cursor-pointer ${FOCUS_RING}`}
          >
            <Download className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>Start download</span>
          </button>
        </div>
      </div>
    </div>
  );
}
