import {
  formatBytes,
  getAnimeAudioFromIds,
  isAnimeOtt,
  writeShowLanguages,
  type DownloadChoice,
} from "@mirror/client";
import {
  DownloadOptions,
  useDownloadOptions,
  useExitPresence as useOverlayPresence,
} from "@mirror/ui";
import { useEffect, useId, useRef } from "react";
import { Download, X } from "lucide-react";
import type { Ott } from "../types";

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
  audioLangs?: string[];
  provider?: string;
}

export const CANCEL_CONFIRM_THRESHOLD_PCT = 10;

const LAST_QUALITY_STORAGE_KEY = "mirror.desktop.downloadQuality";

export function shouldConfirmDownloadCancel(progress: number): boolean {
  return Number.isFinite(progress) && progress > CANCEL_CONFIRM_THRESHOLD_PCT;
}

export function shouldConfirmBatchCancel(
  items: readonly { progress: number }[],
): boolean {
  return items.some((d) => shouldConfirmDownloadCancel(d.progress));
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

export function useExitPresence(open: boolean, exitMs = 130) {
  const rendered = useOverlayPresence(open, exitMs);
  return { rendered, exiting: !open && rendered };
}

export interface DownloadPickerTarget {
  title: string;
  subtitle: string;
  items: DownloadItemReq[];
}

interface DownloadPickerModalProps {
  target: DownloadPickerTarget | null;
  /** Languages preselected in Settings; empty means every language. */
  defaultLanguages?: string[];
  onConfirm: (choice: DownloadChoice, items: DownloadItemReq[]) => void;
  onClose: () => void;
}

export function DownloadPickerModal({
  target,
  defaultLanguages,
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

  const first = target?.items[0];
  const options = useDownloadOptions(
    first && target
      ? {
          ott: first.ott,
          titleId: first.titleId,
          contentId: first.contentId,
          episodeCount: target.items.length,
          provider: first.provider,
        }
      : null,
    readSavedDownloadQuality(),
    defaultLanguages,
  );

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
  const lead = activeTarget.items[0];
  const edition = lead && isAnimeOtt(lead.ott) ? getAnimeAudioFromIds(lead.contentId) : null;
  const size = options.totalBytes > 0 ? formatBytes(options.totalBytes) : "";

  const handleConfirm = () => {
    writeSavedDownloadQuality(options.choice.quality);
    if (lead && options.probe) {
      writeShowLanguages(lead.ott, lead.titleId, options.choice.audioLangs);
    }
    onConfirm(options.choice, activeTarget.items);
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

        <div className="px-5 py-4">
          <DownloadOptions
            options={options}
            episodeCount={itemCount}
            otherEdition={edition ? (edition === "sub" ? "dub" : "sub") : null}
          />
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
            <span className="tabular-nums">
              {itemCount > 1 ? `Download ${itemCount} episodes` : "Download"}
              {size && ` · ${size}`}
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
