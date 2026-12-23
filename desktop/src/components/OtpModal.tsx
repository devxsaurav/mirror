import { useExitPresence } from "@mirror/ui";
import { useEffect, useRef, useState } from "react";
import { OtpModalContent } from "@mirror/ui";
import { api } from "../api";
import type { TokenStatus } from "../types";

interface OtpModalProps {
  open: boolean;
  onClose: () => void;
  onSuccess: (status: TokenStatus) => void;
}

export function OtpModal({ open, onClose, onSuccess }: OtpModalProps) {
  const [imgUrl, setImgUrl] = useState<string>("");
  const [loadingImg, setLoadingImg] = useState(false);
  const [code, setCode] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const dialogRef = useRef<HTMLDivElement | null>(null);

  const loadImage = async () => {
    setLoadingImg(true);
    setError(null);
    try {
      const url = await api.getOtpImage();
      setImgUrl(`${url}&t=${Date.now()}`);
    } catch (e) {
      setError("Couldn’t load the picture. Reload it to try again.");
    } finally {
      setLoadingImg(false);
    }
  };

  useEffect(() => {
    if (open) {
      setCode("");
      loadImage();
    }
  }, [open]);

  useEffect(() => {
    if (!open) return;
    const prevFocus =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const frame = requestAnimationFrame(() => {
      const container = dialogRef.current;
      if (!container) return;
      if (!container.contains(document.activeElement)) {
        const firstFocusable = container.querySelector<HTMLElement>(
          'input:not(:disabled), button:not(:disabled), [href], [tabindex]:not([tabindex="-1"])',
        );
        (firstFocusable ?? container).focus();
      }
    });
    return () => {
      cancelAnimationFrame(frame);
      prevFocus?.focus?.();
    };
  }, [open]);

  useEffect(() => {
    if (!open) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onClose();
        return;
      }
      if (e.key === "Tab" && dialogRef.current) {
        const focusables = Array.from(
          dialogRef.current.querySelectorAll<HTMLElement>(
            'input:not(:disabled), button:not(:disabled), [href], [tabindex]:not([tabindex="-1"])',
          ),
        ).filter((el) => el.offsetParent !== null);
        if (focusables.length === 0) {
          e.preventDefault();
          dialogRef.current.focus();
          return;
        }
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
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [open, onClose]);

  const present = useExitPresence(open);
  if (!present) return null;

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!code.trim()) return;
    setSubmitting(true);
    setError(null);
    try {
      const status = await api.submitOtp(code.trim());
      onSuccess(status);
    } catch (err) {
      setError("Couldn’t verify playback. Check the digits or reload the picture.");
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div
      data-closing={!open}
      inert={!open}
      className="animate-backdrop fixed inset-0 z-[70] bg-black/75 flex items-center justify-center p-4"
      onClick={onClose}
    >
      <div
        ref={dialogRef}
        tabIndex={-1}
        role="dialog"
        aria-modal="true"
        aria-labelledby="otp-modal-title"
        className="animate-modal w-full max-w-[420px] outline-none"
        onClick={(e) => e.stopPropagation()}
      >
        <OtpModalContent
          imgUrl={imgUrl}
          loadingImg={loadingImg}
          code={code}
          submitting={submitting}
          error={error}
          onCodeChange={setCode}
          onReloadImage={loadImage}
          onSubmit={handleSubmit}
          onClose={onClose}
        />
      </div>
    </div>
  );
}
