import { useExitPresence as useOverlayPresence } from "@mirror/ui";
import { useEffect, useId, useRef, useState } from "react";
import { Check, Download, X } from "lucide-react";
import { formatBytes } from "../api";
import type { Lang, Ott } from "../types";

export interface DownloadItemReq {
  ott: Ott;
  titleId: string;
  contentId: string;
  title: string;
  epLabel: string;
  poster: string;
  durationHintSec: number;
  quality?: string;
  audioLang?: string;
}

export interface DownloadQualityTier {
  value: "1080p" | "720p" | "480p";
  label: string;
  detail: string;
  /** Approximate combined video + audio bitrate in bytes per second. */
  bytesPerSec: number;
}

export const DOWNLOAD_QUALITY_TIERS: readonly DownloadQualityTier[] = [
  {
    value: "1080p",
    label: "1080p",
    detail: "Full HD",
    bytesPerSec: 312_500, // ~2.5 Mbps (~1.1 GB/hr)
  },
  {
    value: "720p",
    label: "720p",
    detail: "Balanced size",
    bytesPerSec: 156_250, // ~1.25 Mbps (~560 MB/hr)
  },
  {
    value: "480p",
    label: "480p",
    detail: "Smaller file",
    bytesPerSec: 81_250, // ~650 kbps (~290 MB/hr)
  },
] as const;

export const CANCEL_CONFIRM_THRESHOLD_PCT = 10;

const DEFAULT_FALLBACK_DURATION_SEC = 3600;
const LAST_QUALITY_STORAGE_KEY = "mirror.desktop.downloadQuality";

export function shouldConfirmDownloadCancel(progress: number): boolean {
  return Number.isFinite(progress) && progress > CANCEL_CONFIRM_THRESHOLD_PCT;
}

export function shouldConfirmBatchCancel(
  items: readonly { progress: number }[],
): boolean {
  return items.some((d) => shouldConfirmDownloadCancel(d.progress));
}

export function estimateDownloadBytes(
  durationSec: number,
  qualityValue: string,
): number {
  const tier =
    DOWNLOAD_QUALITY_TIERS.find((t) => t.value === qualityValue) ??
    DOWNLOAD_QUALITY_TIERS[0];
  const safeDuration =
    Number.isFinite(durationSec) && durationSec > 0
      ? durationSec
      : DEFAULT_FALLBACK_DURATION_SEC;
  return Math.round(safeDuration * tier.bytesPerSec);
}

export function formatEstimatedSizeLabel(
  totalBytes: number,
  itemCount: number,
): string {
  if (!Number.isFinite(totalBytes) || totalBytes <= 0) return "";
  if (itemCount > 1) {
    const perItem = Math.round(totalBytes / itemCount);
    return `~${formatBytes(totalBytes)} total (~${formatBytes(perItem)}/ep)`;
  }
  return `~${formatBytes(totalBytes)}`;
}

export function pickDefaultQuality(
  titleQuality?: string | null,
  savedQuality?: string | null,
): DownloadQualityTier["value"] {
  if (
    savedQuality === "1080p" ||
    savedQuality === "720p" ||
    savedQuality === "480p"
  ) {
    return savedQuality;
  }
  const lower = (titleQuality ?? "").toLowerCase();
  if (lower.includes("480") || lower.includes("sd")) return "480p";
  if (lower.includes("720")) return "720p";
  return "1080p";
}

export function readSavedDownloadQuality(): string | null {
  try {
    if (typeof localStorage === "undefined") return null;
    return localStorage.getItem(LAST_QUALITY_STORAGE_KEY);
  } catch {
    return null;
  }
}

export function writeSavedDownloadQuality(quality: string): void {
  try {
    if (typeof localStorage === "undefined") return;
    localStorage.setItem(LAST_QUALITY_STORAGE_KEY, quality);
  } catch {
    // ignore storage failures
  }
}

export function pickDefaultAudioLang(
  langs: readonly Lang[],
  preferredLang?: string | null,
): string {
  if (langs.length === 0) return (preferredLang ?? "").trim();
  const pref = (preferredLang ?? "").trim().toLowerCase();
  if (pref) {
    const match = langs.find(
      (l) =>
        l.code.trim().toLowerCase() === pref ||
        l.label.trim().toLowerCase() === pref,
    );
    if (match) return match.code;
  }
  return langs[0].code;
}

export function useExitPresence(open: boolean, exitMs = 130) {
  const rendered = useOverlayPresence(open, exitMs);
  return { rendered, exiting: !open && rendered };
}

export interface DownloadPickerTarget {
  title: string;
  subtitle: string;
  items: DownloadItemReq[];
  titleQuality?: string;
}

interface DownloadPickerModalProps {
  target: DownloadPickerTarget | null;
  langs: readonly Lang[];
  defaultAudioLang?: string;
  defaultQuality?: string | null;
  onConfirm: (selection: { quality: string; audioLang: string }, items: DownloadItemReq[]) => void;
  onClose: () => void;
}

export function DownloadPickerModal({
  target,
  langs,
  defaultAudioLang,
  defaultQuality,
  onConfirm,
  onClose,
}: DownloadPickerModalProps) {
  const open = target !== null;
  const { rendered, exiting } = useExitPresence(open, 130);
  const lastTargetRef = useRef<DownloadPickerTarget | null>(target);
  if (target) lastTargetRef.current = target;
  const activeTarget = target ?? lastTargetRef.current;

  const titleId = useId();
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const cancelBtnRef = useRef<HTMLButtonElement | null>(null);

  const [quality, setQuality] = useState<DownloadQualityTier["value"]>("1080p");
  const [audioLang, setAudioLang] = useState<string>("");

  useEffect(() => {
    if (!target) return;
    const saved = defaultQuality ?? readSavedDownloadQuality();
    setQuality(pickDefaultQuality(target.titleQuality, saved));
    setAudioLang(pickDefaultAudioLang(langs, defaultAudioLang));
  }, [target, langs, defaultAudioLang, defaultQuality]);

  useEffect(() => {
    if (!open) return;
    const prevFocus =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const frame = requestAnimationFrame(() => dialogRef.current?.focus());
    return () => {
      cancelAnimationFrame(frame);
      prevFocus?.focus?.();
    };
  }, [open]);

  if (!rendered || !activeTarget) return null;

  const itemCount = activeTarget.items.length;
  const totalDurationSec = activeTarget.items.reduce(
    (sum, item) =>
      sum +
      (Number.isFinite(item.durationHintSec) && item.durationHintSec > 0
        ? item.durationHintSec
        : DEFAULT_FALLBACK_DURATION_SEC),
    0,
  );
  const selectedEstBytes = estimateDownloadBytes(totalDurationSec, quality);
  const selectedSizeLabel = formatEstimatedSizeLabel(selectedEstBytes, itemCount);

  const handleConfirm = () => {
    writeSavedDownloadQuality(quality);
    onConfirm({ quality, audioLang }, activeTarget.items);
  };

  const handleKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === "Escape") {
      e.preventDefault();
      e.stopPropagation();
      onClose();
      return;
    }
    if (e.key === "Tab" && dialogRef.current) {
      const focusables = Array.from(
        dialogRef.current.querySelectorAll<HTMLElement>(
          'button:not(:disabled), [href], [tabindex]:not([tabindex="-1"])',
        ),
      );
      if (focusables.length === 0) return;
      const first = focusables[0];
      const last = focusables[focusables.length - 1];
      const active = document.activeElement as HTMLElement | null;
      if (e.shiftKey) {
        if (!active || !dialogRef.current.contains(active) || active === first) {
          e.preventDefault();
          last.focus();
        }
      } else if (!active || !dialogRef.current.contains(active) || active === last) {
        e.preventDefault();
        first.focus();
      }
    }
  };

  return (
    <div
      inert={exiting}
      className={`fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/70 transition-opacity duration-[130ms] ease-out ${
        exiting ? "opacity-0 pointer-events-none" : "animate-backdrop opacity-100"
      }`}
      onClick={onClose}
    >
      <div
        ref={dialogRef}
        tabIndex={-1}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        onClick={(e) => e.stopPropagation()}
        onKeyDown={handleKeyDown}
        className={`w-full max-w-[440px] max-h-[calc(100dvh-2rem)] overflow-y-auto rounded-2xl bg-[var(--surface-1)] border border-white/[0.11] shadow-[0_24px_64px_rgba(0,0,0,0.75)] overflow-x-hidden outline-none origin-center transition-[opacity,transform] duration-[130ms] ease-out ${
          exiting ? "opacity-0 scale-[0.97]" : "animate-modal opacity-100 scale-100"
        }`}
      >
        <div className="px-5 pt-5 pb-3.5 flex items-start justify-between gap-3 border-b border-[var(--hairline)]">
          <div className="min-w-0">
            <h2
              id={titleId}
              className="font-display text-[17px] font-semibold text-[var(--ink-primary)] truncate"
            >
              {activeTarget.title}
            </h2>
            {activeTarget.subtitle && (
              <p className="text-[13px] text-[var(--ink-secondary)] mt-0.5 truncate">
                {activeTarget.subtitle}
              </p>
            )}
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close download options"
            className="btn-press h-7.5 w-7.5 rounded-lg text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-white/[0.08] flex items-center justify-center shrink-0 cursor-pointer"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="px-5 py-4 space-y-5">
          <div className="space-y-2">
            <span className="block text-[13px] font-medium text-[#c8c8d2]">
              Quality
            </span>
            <div
              role="radiogroup"
              aria-label="Download quality"
              className="divide-y divide-white/[0.06] rounded-xl bg-[var(--surface-1)] border border-white/[0.075] overflow-hidden"
            >
              {DOWNLOAD_QUALITY_TIERS.map((tier) => {
                const selected = quality === tier.value;
                const estBytes = estimateDownloadBytes(totalDurationSec, tier.value);
                const estLabel = formatEstimatedSizeLabel(estBytes, itemCount);
                return (
                  <button
                    key={tier.value}
                    type="button"
                    role="radio"
                    aria-checked={selected}
                    onClick={() => setQuality(tier.value)}
                    className={`w-full px-3.5 py-2.5 flex items-center justify-between gap-3 text-left transition-colors duration-120 cursor-pointer ${
                      selected
                        ? "bg-white/[0.1] text-[var(--ink-primary)]"
                        : "hover:bg-white/[0.04] text-[#d4d4dc]"
                    }`}
                  >
                    <div className="min-w-0">
                      <div className="flex items-center gap-2">
                        <span className="text-[14px] font-medium tabular-nums">
                          {tier.label}
                        </span>
                        <span className="text-[12px] text-[var(--ink-secondary)]">
                          {tier.detail}
                        </span>
                      </div>
                      {estLabel && (
                        <div className="text-[12px] text-[var(--ink-muted)] tabular-nums mt-0.5">
                          {estLabel}
                        </div>
                      )}
                    </div>
                    <span
                      className={`h-5 w-5 rounded-full flex items-center justify-center shrink-0 transition-opacity duration-120 ${
                        selected
                          ? "bg-white/[0.18] text-[var(--ink-primary)] opacity-100"
                          : "opacity-0"
                      }`}
                      aria-hidden="true"
                    >
                      <Check className="h-3.5 w-3.5" />
                    </span>
                  </button>
                );
              })}
            </div>
          </div>

          {langs.length > 1 ? (
            <div className="space-y-2">
              <span className="block text-[13px] font-medium text-[#c8c8d2]">
                Audio language
              </span>
              <div
                role="radiogroup"
                aria-label="Audio language"
                className="flex flex-wrap gap-1.5"
              >
                {langs.map((lang) => {
                  const selected = audioLang === lang.code;
                  return (
                    <button
                      key={lang.code}
                      type="button"
                      role="radio"
                      aria-checked={selected}
                      onClick={() => setAudioLang(lang.code)}
                      className={`btn-press h-8 px-3 rounded-lg border text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer ${
                        selected
                          ? "bg-white/[0.13] border-white/[0.24] text-[var(--ink-primary)]"
                          : "bg-[var(--surface-1)] border-white/[0.08] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-white/[0.05]"
                      }`}
                    >
                      {selected && <Check className="h-3 w-3 shrink-0" />}
                      <span>{lang.label}</span>
                    </button>
                  );
                })}
              </div>
            </div>
          ) : langs.length === 1 ? (
            <div className="flex items-center justify-between text-[13px] text-[var(--ink-secondary)]">
              <span>Audio language</span>
              <span className="text-[var(--ink-primary)] font-medium">{langs[0].label}</span>
            </div>
          ) : null}

          <p className="text-[12px] text-[var(--ink-muted)] tabular-nums">
            {selectedSizeLabel
              ? `Estimated size: ${selectedSizeLabel}. Actual size depends on the source.`
              : "Size depends on the source stream."}
          </p>
        </div>

        <div className="px-5 py-3.5 border-t border-[var(--hairline)] bg-[#101014] flex items-center justify-end gap-2">
          <button
            ref={cancelBtnRef}
            type="button"
            onClick={onClose}
            className="btn-press h-9 px-3.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.11] text-[13px] font-medium text-[#d4d4dc] cursor-pointer"
          >
            Cancel
          </button>
          <button
            type="button"
            onClick={handleConfirm}
            className="btn-press h-9 px-4 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
          >
            <Download className="h-3.5 w-3.5" />
            <span>
              {itemCount > 1 ? `Download ${itemCount} episodes` : "Download"}
            </span>
          </button>
        </div>
      </div>
    </div>
  );
}

interface ConfirmActionModalProps {
  open: boolean;
  title: string;
  description: string;
  confirmLabel: string;
  cancelLabel?: string;
  onConfirm: () => void;
  onClose: () => void;
}

export function ConfirmActionModal({
  open,
  title,
  description,
  confirmLabel,
  cancelLabel = "Keep",
  onConfirm,
  onClose,
}: ConfirmActionModalProps) {
  const { rendered, exiting } = useExitPresence(open, 130);
  const titleId = useId();
  const descId = useId();
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const safeBtnRef = useRef<HTMLButtonElement | null>(null);

  useEffect(() => {
    if (!open) return;
    const prevFocus =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    // Default focus to the safe action so pressing Enter cannot accidentally discard progress.
    const frame = requestAnimationFrame(() => safeBtnRef.current?.focus());
    return () => {
      cancelAnimationFrame(frame);
      prevFocus?.focus?.();
    };
  }, [open]);

  if (!rendered) return null;

  const handleKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === "Escape") {
      e.preventDefault();
      e.stopPropagation();
      onClose();
      return;
    }
    if (e.key === "Tab" && dialogRef.current) {
      const focusables = Array.from(
        dialogRef.current.querySelectorAll<HTMLElement>("button:not(:disabled)"),
      );
      if (focusables.length < 2) return;
      const first = focusables[0];
      const last = focusables[focusables.length - 1];
      const active = document.activeElement as HTMLElement | null;
      if (e.shiftKey) {
        if (!active || !dialogRef.current.contains(active) || active === first) {
          e.preventDefault();
          last.focus();
        }
      } else if (!active || !dialogRef.current.contains(active) || active === last) {
        e.preventDefault();
        first.focus();
      }
    }
  };

  return (
    <div
      inert={exiting}
      className={`fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/70 transition-opacity duration-[130ms] ease-out ${
        exiting ? "opacity-0 pointer-events-none" : "animate-backdrop opacity-100"
      }`}
      onClick={onClose}
    >
      <div
        ref={dialogRef}
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descId}
        onClick={(e) => e.stopPropagation()}
        onKeyDown={handleKeyDown}
        className={`w-full max-w-[380px] rounded-2xl bg-[var(--surface-1)] border border-white/[0.11] shadow-[0_24px_64px_rgba(0,0,0,0.75)] overflow-x-hidden origin-center transition-[opacity,transform] duration-[130ms] ease-out ${
          exiting ? "opacity-0 scale-[0.97]" : "animate-modal opacity-100 scale-100"
        }`}
      >
        <div className="px-5 pt-5 pb-4 space-y-1.5">
          <h2 id={titleId} className="font-display text-[16px] font-semibold text-[var(--ink-primary)]">
            {title}
          </h2>
          <p id={descId} className="text-[13px] leading-relaxed text-[var(--ink-secondary)]">
            {description}
          </p>
        </div>
        <div className="px-5 py-3.5 border-t border-[var(--hairline)] bg-[#101014] flex items-center justify-end gap-2">
          <button
            ref={safeBtnRef}
            type="button"
            onClick={onClose}
            className="btn-press h-9 px-3.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[13px] font-medium text-[var(--ink-primary)] cursor-pointer"
          >
            {cancelLabel}
          </button>
          <button
            type="button"
            onClick={onConfirm}
            className="btn-press h-9 px-3.5 rounded-lg bg-rose-500/20 hover:bg-rose-500/30 border border-rose-400/40 text-[13px] font-semibold text-rose-100 cursor-pointer"
          >
            {confirmLabel}
          </button>
        </div>
      </div>
    </div>
  );
}
