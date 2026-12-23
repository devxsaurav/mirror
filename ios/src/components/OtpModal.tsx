import { useCallback, useEffect, useRef, useState } from "react";
import type { TokenStatus } from "@mirror/client";
import { OtpModalContent } from "@mirror/ui";
import { api } from "../api";
import { formatUserError } from "../errors";
import { computeOtpViewportLayout, type OtpViewportLayout } from "../layout";
import { usePresence } from "../usePresence";

interface OtpModalProps {
  open: boolean;
  onClose: () => void;
  onSuccess: (status: TokenStatus) => void;
}

function readOtpViewportLayout(): OtpViewportLayout {
  if (typeof window === "undefined") {
    return computeOtpViewportLayout(667, null);
  }
  const vv = window.visualViewport;
  return computeOtpViewportLayout(
    window.innerHeight,
    vv ? { height: vv.height, offsetTop: vv.offsetTop } : null,
  );
}

function useOtpViewportLayout(open: boolean): OtpViewportLayout {
  const [layout, setLayout] = useState<OtpViewportLayout>(readOtpViewportLayout);

  useEffect(() => {
    if (!open || typeof window === "undefined") return;
    const update = () => setLayout(readOtpViewportLayout());
    update();

    const vv = window.visualViewport;
    window.addEventListener("resize", update);
    window.addEventListener("orientationchange", update);
    vv?.addEventListener("resize", update);
    vv?.addEventListener("scroll", update);
    return () => {
      window.removeEventListener("resize", update);
      window.removeEventListener("orientationchange", update);
      vv?.removeEventListener("resize", update);
      vv?.removeEventListener("scroll", update);
    };
  }, [open]);

  return layout;
}

export function OtpModal({ open, onClose, onSuccess }: OtpModalProps) {
  const [imgUrl, setImgUrl] = useState("");
  const [loadingImg, setLoadingImg] = useState(false);
  const [code, setCode] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const loadSeqRef = useRef(0);
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const viewportLayout = useOtpViewportLayout(open);
  const { shouldRender, exiting } = usePresence(open, 130);

  const loadImage = useCallback(async () => {
    const seq = ++loadSeqRef.current;
    setLoadingImg(true);
    setError(null);
    try {
      const url = await api.getOtpImage();
      if (loadSeqRef.current !== seq) return;
      const sep = url.includes("?") ? "&" : "?";
      setImgUrl(`${url}${sep}t=${Date.now()}`);
    } catch (e) {
      if (loadSeqRef.current !== seq) return;
      setError(formatUserError(e, "Couldn't load verification image. Try again.").summary);
    } finally {
      if (loadSeqRef.current === seq) {
        setLoadingImg(false);
      }
    }
  }, []);

  useEffect(() => {
    if (open) {
      setCode("");
      setError(null);
      void loadImage();
    } else {
      loadSeqRef.current += 1;
    }
    return () => {
      loadSeqRef.current += 1;
    };
  }, [open, loadImage]);

  useEffect(() => {
    if (!open || typeof window === "undefined") return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onClose();
        return;
      }
      if (e.key === "Tab" && dialogRef.current) {
        const focusables = Array.from(
          dialogRef.current.querySelectorAll<HTMLElement>(
            'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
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
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [open, onClose]);

  if (!shouldRender) return null;

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const cleaned = code.trim();
    if (!cleaned || submitting) return;
    setSubmitting(true);
    setError(null);
    try {
      const status = await api.submitOtp(cleaned);
      onSuccess(status);
    } catch (err) {
      setError(formatUserError(err, "That code didn't work. Try again.").summary);
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div
      className={`fixed inset-0 z-50 bg-black/75 backdrop-blur-sm ${
        exiting ? "animate-backdrop-out pointer-events-none" : "animate-backdrop"
      }`}
    >
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby="ios-otp-modal-title"
        style={{
          top: `${viewportLayout.topPx}px`,
          height: `${viewportLayout.heightPx}px`,
        }}
        className={`fixed inset-x-0 overflow-y-auto scroll-touch flex items-start justify-center pl-[calc(env(safe-area-inset-left,0px)+16px)] pr-[calc(env(safe-area-inset-right,0px)+16px)] pt-[calc(env(safe-area-inset-top,0px)+16px)] ${
          viewportLayout.keyboardHeightPx > 0
            ? "pb-3"
            : "pb-[calc(env(safe-area-inset-bottom,0px)+16px)]"
        }`}
        onClick={(e) => {
          if (e.target === e.currentTarget) onClose();
        }}
      >
        <div
          className={`w-full max-w-[400px] ${
            viewportLayout.align === "center" ? "my-auto" : "my-0"
          } ${exiting ? "animate-modal-out" : "animate-modal"}`}
        >
          <OtpModalContent
            titleId="ios-otp-modal-title"
            imgUrl={imgUrl}
            loadingImg={loadingImg}
            code={code}
            submitting={submitting}
            error={error}
            compact={viewportLayout.isCompact}
            touchTargets
            onCodeChange={setCode}
            onReloadImage={() => void loadImage()}
            onSubmit={handleSubmit}
            onClose={onClose}
          />
        </div>
      </div>
    </div>
  );
}
