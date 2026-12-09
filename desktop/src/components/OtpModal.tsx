import { useEffect, useState } from "react";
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

  const loadImage = async () => {
    setLoadingImg(true);
    setError(null);
    try {
      const url = await api.getOtpImage();
      setImgUrl(`${url}&t=${Date.now()}`);
    } catch (e) {
      setError(`Could not load OTP prompt: ${e}`);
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
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onClose();
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [open, onClose]);

  if (!open) return null;

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!code.trim()) return;
    setSubmitting(true);
    setError(null);
    try {
      const status = await api.submitOtp(code.trim());
      onSuccess(status);
    } catch (err) {
      setError(String(err));
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div
      className="animate-backdrop fixed inset-0 z-[70] bg-black/75 flex items-center justify-center p-4"
      onClick={onClose}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby="otp-modal-title"
        className="animate-modal w-full max-w-[420px]"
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
