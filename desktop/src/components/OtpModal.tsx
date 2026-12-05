import { useEffect, useState } from "react";
import { KeyRound, Loader2, RefreshCw, X } from "lucide-react";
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
        className="animate-modal w-full max-w-[420px] rounded-xl surface-popover overflow-hidden"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="px-5 py-3.5 border-b border-white/[0.07] flex items-center justify-between">
          <div className="flex items-center gap-2">
            <KeyRound className="h-4 w-4 text-[#f4f4f6]" />
            <h2
              id="otp-modal-title"
              className="font-display text-[15px] font-semibold text-[#f4f4f6]"
            >
              Playback verification
            </h2>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close playback verification"
            className="h-7 w-7 rounded-md hover:bg-white/[0.07] text-[#858593] hover:text-[#f4f4f6] flex items-center justify-center cursor-pointer"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <form onSubmit={handleSubmit} className="p-5 space-y-4">
          <div className="relative rounded-lg overflow-hidden bg-[#060608] border border-white/[0.08] min-h-[145px] flex items-center justify-center">
            {loadingImg ? (
              <Loader2 className="h-5 w-5 text-[#f4f4f6] animate-spin" />
            ) : imgUrl ? (
              <img
                src={imgUrl}
                alt="NetMirror OTP code"
                className="w-full max-h-[210px] object-contain"
              />
            ) : (
              <span className="text-[12.5px] text-[#858593]">
                Image unavailable
              </span>
            )}
            <button
              type="button"
              onClick={loadImage}
              title="Reload OTP image"
              aria-label="Reload verification image"
              className="btn-press absolute top-2 right-2 h-7 w-7 rounded-md bg-[#08080a]/90 text-[#9b9ba8] hover:text-white flex items-center justify-center cursor-pointer"
            >
              <RefreshCw className="h-3.5 w-3.5" />
            </button>
          </div>

          <div className="space-y-1.5">
            <label htmlFor="otp-code-input" className="block text-[12px] text-[#9b9ba8]">
              Enter the 6-digit code shown above
            </label>
            <input
              id="otp-code-input"
              name="otp"
              type="text"
              inputMode="numeric"
              autoComplete="one-time-code"
              spellCheck={false}
              autoFocus
              value={code}
              onChange={(e) => setCode(e.target.value)}
              placeholder="6-digit code"
              className="input-shell w-full h-10.5 px-3.5 rounded-lg font-mono-num text-[17px] tracking-[0.22em] text-center text-[#f4f4f6] placeholder-[#858593] outline-none"
            />
          </div>

          {error && (
            <p
              role="alert"
              className="text-[12px] text-rose-300 bg-rose-500/10 border border-rose-500/20 rounded-lg px-3 py-2"
            >
              {error}
            </p>
          )}

          <div className="flex justify-end gap-2 pt-1">
            <button
              type="button"
              onClick={onClose}
              className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.1] text-[12.5px] text-[#e4e4ec] cursor-pointer"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={submitting || !code.trim()}
              className="btn-press h-8.5 px-4.5 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-45"
            >
              {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>Verify</span>
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
