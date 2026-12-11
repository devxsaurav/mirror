import { useCallback, useEffect, useState } from "react";
import type { TokenStatus } from "@mirror/client";
import { OtpModalContent } from "@mirror/ui";
import { api } from "../api";

interface OtpModalProps {
  open: boolean;
  onClose: () => void;
  onSuccess: (status: TokenStatus) => void;
}

export function OtpModal({ open, onClose, onSuccess }: OtpModalProps) {
  const [imgUrl, setImgUrl] = useState("");
  const [loadingImg, setLoadingImg] = useState(false);
  const [code, setCode] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const loadImage = useCallback(async () => {
    setLoadingImg(true);
    setError(null);
    try {
      const url = await api.getOtpImage();
      setImgUrl(`${url}&t=${Date.now()}`);
    } catch (e) {
      setError(`Could not load verification image: ${String(e)}`);
    } finally {
      setLoadingImg(false);
    }
  }, []);

  useEffect(() => {
    if (open) {
      setCode("");
      setError(null);
      void loadImage();
    }
  }, [open, loadImage]);

  if (!open) return null;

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
      setError(String(err));
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-labelledby="ios-otp-modal-title"
      className="animate-backdrop fixed inset-0 z-50 bg-black/75 backdrop-blur-sm flex items-end sm:items-center justify-center p-4 pb-safe pt-safe"
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div className="animate-modal w-full max-w-[400px]">
        <OtpModalContent
          titleId="ios-otp-modal-title"
          imgUrl={imgUrl}
          loadingImg={loadingImg}
          code={code}
          submitting={submitting}
          error={error}
          onCodeChange={setCode}
          onReloadImage={() => void loadImage()}
          onSubmit={handleSubmit}
          onClose={onClose}
        />
      </div>
    </div>
  );
}
