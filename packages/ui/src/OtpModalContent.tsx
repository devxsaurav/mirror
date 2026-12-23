import { KeyRound, Loader2, RefreshCw, X } from "lucide-react";

export interface OtpModalContentProps {
  imgUrl: string;
  loadingImg: boolean;
  code: string;
  submitting: boolean;
  error: string | null;
  onCodeChange: (value: string) => void;
  onReloadImage: () => void;
  onSubmit: (e: React.FormEvent) => void;
  onClose: () => void;
  titleId?: string;
  /** Tighten vertical spacing and captcha image max-height when a mobile keyboard shrinks the viewport. */
  compact?: boolean;
  /** Enforce >=44pt touch targets for mobile/touch platforms while leaving desktop sizing unchanged. */
  touchTargets?: boolean;
}

export function OtpModalContent({
  imgUrl,
  loadingImg,
  code,
  submitting,
  error,
  onCodeChange,
  onReloadImage,
  onSubmit,
  onClose,
  titleId = "otp-modal-title",
  compact = false,
  touchTargets = false,
}: OtpModalContentProps) {
  return (
    <div className="w-full rounded-xl surface-popover overflow-hidden">
      <div
        className={`${compact ? "px-4 py-2" : "px-5 py-3.5"} border-b border-white/[0.07] flex items-center justify-between`}
      >
        <div className="flex items-center gap-2">
          <KeyRound className="h-4 w-4 text-[#f4f4f6]" />
          <h2 id={titleId} className="font-display text-[15px] font-semibold text-[#f4f4f6]">
            Verify playback
          </h2>
        </div>
        <button
          type="button"
          onClick={onClose}
          aria-label="Close playback verification"
          className={
            touchTargets
              ? "btn-press min-h-[44px] min-w-[44px] -mr-2 rounded-lg hover:bg-white/[0.07] text-[#858593] hover:text-[#f4f4f6] flex items-center justify-center cursor-pointer"
              : "h-7 w-7 rounded-md hover:bg-white/[0.07] text-[#858593] hover:text-[#f4f4f6] flex items-center justify-center cursor-pointer"
          }
        >
          <X className="h-4 w-4" />
        </button>
      </div>

      <form onSubmit={onSubmit} className={compact ? "p-3.5 space-y-2.5" : "p-5 space-y-4"}>
        <div
          className={`relative rounded-lg overflow-hidden bg-[#060608] border border-white/[0.08] ${
            compact ? "min-h-[84px]" : "min-h-[145px]"
          } flex items-center justify-center`}
        >
          {loadingImg ? (
            <Loader2 className="h-5 w-5 text-[#f4f4f6] animate-spin" />
          ) : imgUrl ? (
            <img
              src={imgUrl}
              alt="Playback verification code"
              className={`w-full ${compact ? "max-h-[116px]" : "max-h-[210px]"} object-contain`}
            />
          ) : (
            <span className="text-[12.5px] text-[#858593]">Image unavailable</span>
          )}
          <button
            type="button"
            onClick={onReloadImage}
            title="Reload verification image"
            aria-label="Reload verification image"
            className={
              touchTargets
                ? "btn-press absolute top-0.5 right-0.5 min-h-[44px] min-w-[44px] flex items-center justify-center cursor-pointer"
                : "btn-press absolute top-2 right-2 h-7 w-7 rounded-md bg-[#08080a]/90 text-[#9b9ba8] hover:text-white flex items-center justify-center cursor-pointer"
            }
          >
            {touchTargets ? (
              <span className="h-8 w-8 rounded-lg bg-[#08080a]/90 text-[#9b9ba8] hover:text-white flex items-center justify-center">
                <RefreshCw className="h-3.5 w-3.5" />
              </span>
            ) : (
              <RefreshCw className="h-3.5 w-3.5" />
            )}
          </button>
        </div>

        <div className={compact ? "space-y-1" : "space-y-1.5"}>
          <label htmlFor="otp-code-input" className="block text-[12px] text-[#9b9ba8]">
            Type the 6 digits in the picture. This keeps streaming unlocked.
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
            onChange={(e) => onCodeChange(e.target.value)}
            placeholder="6-digit code"
            className={`input-shell w-full ${
              touchTargets ? "min-h-[44px]" : "h-10.5"
            } px-3.5 rounded-lg font-mono-num text-[17px] tracking-[0.22em] text-center text-[#f4f4f6] placeholder-[#858593] outline-none`}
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
            className={
              touchTargets
                ? "btn-press min-h-[44px] px-4 rounded-xl bg-white/[0.06] hover:bg-white/[0.1] text-[13.5px] font-medium text-[#e4e4ec] cursor-pointer"
                : "btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.1] text-[12.5px] text-[#e4e4ec] cursor-pointer"
            }
          >
            Cancel
          </button>
          <button
            type="submit"
            disabled={submitting || !code.trim()}
            className={
              touchTargets
                ? "btn-press min-h-[44px] px-5 rounded-xl bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[13.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-45"
                : "btn-press h-8.5 px-4.5 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12.5px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-45"
            }
          >
            {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>Verify</span>
          </button>
        </div>
      </form>
    </div>
  );
}
