import { Check, Copy, Download, ExternalLink, Sparkles, X } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { formatBytes, type UpdateInfo } from "@mirror/client";
import { buildSideStoreSourceUrl, copyToClipboard } from "../updates";

interface UpdateBannerProps {
  updateInfo: UpdateInfo;
  isRegular?: boolean;
  onOpenExternalUrl: (url: string, fallbackMessage?: string) => void;
  onToast?: (msg: string) => void;
  onDismiss: () => void;
}

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function UpdateBanner({
  updateInfo,
  isRegular = false,
  onOpenExternalUrl,
  onToast,
  onDismiss,
}: UpdateBannerProps) {
  const ipaUrl = updateInfo.assetUrl;
  const [copiedIpa, setCopiedIpa] = useState(false);
  const copyTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    return () => {
      if (copyTimerRef.current) clearTimeout(copyTimerRef.current);
    };
  }, []);

  const handleCopyIpa = async () => {
    if (!ipaUrl) return;
    const ok = await copyToClipboard(ipaUrl);
    if (ok) {
      setCopiedIpa(true);
      if (copyTimerRef.current) clearTimeout(copyTimerRef.current);
      copyTimerRef.current = setTimeout(() => setCopiedIpa(false), 1800);
      onToast?.("IPA link copied for SideStore, Feather, ESign, or LiveContainer");
    } else {
      onToast?.("Couldn't copy IPA link");
    }
  };

  return (
    <div
      className={`fixed inset-x-0 z-40 pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] flex pointer-events-none ${
        isRegular
          ? "bottom-[calc(16px+env(safe-area-inset-bottom,0px))] justify-end"
          : "bottom-[calc(64px+env(safe-area-inset-bottom,0px)+12px)] justify-center"
      }`}
    >
      <div
        role="region"
        aria-label="App update available"
        className="pointer-events-auto surface-popover animate-modal w-full max-w-[440px] rounded-2xl p-3.5 space-y-3 border border-white/[0.1]"
      >
        <div className="flex items-start justify-between gap-3">
          <div className="flex items-start gap-2.5 min-w-0">
            <div className="h-9 w-9 rounded-xl bg-[#e5a93b]/15 border border-[#e5a93b]/30 flex items-center justify-center shrink-0 mt-0.5">
              <Sparkles className="h-4 w-4 text-[#e5a93b]" aria-hidden="true" />
            </div>
            <div className="min-w-0">
              <div className="text-[14px] font-semibold text-[#f4f4f6] leading-snug">
                Mirror {updateInfo.latestVersion} is ready
              </div>
              <div className="tabular-nums text-[12px] text-[#9b9ba8] leading-snug">
                {ipaUrl
                  ? updateInfo.assetSize
                    ? `${formatBytes(updateInfo.assetSize)} · Connect LocalDevVPN before updating in SideStore`
                    : "Connect LocalDevVPN before updating in SideStore"
                  : "New iOS release published on GitHub"}
              </div>
            </div>
          </div>

          <button
            type="button"
            onClick={onDismiss}
            aria-label="Dismiss update banner"
            className={`btn-press min-h-[44px] min-w-[44px] -mr-1.5 -mt-1.5 rounded-xl text-[#9b9ba8] active:bg-white/[0.08] flex items-center justify-center shrink-0 cursor-pointer ${FOCUS_RING}`}
          >
            <X className="h-4 w-4" aria-hidden="true" />
          </button>
        </div>

        {ipaUrl ? (
          <div className="space-y-2">
            <button
              type="button"
              onClick={() =>
                onOpenExternalUrl(
                  buildSideStoreSourceUrl(),
                  "SideStore isn't installed — tap Download IPA or Copy IPA Link instead",
                )
              }
              className={`btn-press w-full min-h-[44px] px-3.5 rounded-xl bg-[#e5a93b] text-[#08080a] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
            >
              <span>Update via SideStore Source</span>
            </button>
            <div className="grid grid-cols-2 gap-2">
              <button
                type="button"
                onClick={() =>
                  onOpenExternalUrl(
                    ipaUrl,
                    "Could not open download link in Safari",
                  )
                }
                className={`btn-press min-h-[44px] px-3 rounded-xl bg-white/[0.1] text-[#f4f4f6] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 text-center cursor-pointer ${FOCUS_RING}`}
              >
                <Download className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>Download IPA</span>
              </button>
              <button
                type="button"
                onClick={() => void handleCopyIpa()}
                className={`btn-press min-h-[44px] px-3 rounded-xl bg-white/[0.06] text-[#d4d4dc] text-[13px] font-medium inline-flex items-center justify-center gap-1.5 text-center cursor-pointer ${FOCUS_RING}`}
              >
                {copiedIpa ? (
                  <Check className="h-4 w-4 shrink-0 text-[#e5a93b]" aria-hidden="true" />
                ) : (
                  <Copy className="h-4 w-4 shrink-0" aria-hidden="true" />
                )}
                <span>{copiedIpa ? "Copied" : "Copy IPA Link"}</span>
              </button>
            </div>
          </div>
        ) : (
          <button
            type="button"
            onClick={() =>
              onOpenExternalUrl(
                updateInfo.releaseUrl,
                "Could not open release page in Safari",
              )
            }
            className={`btn-press w-full min-h-[44px] px-3.5 rounded-xl bg-[#e5a93b] text-[#08080a] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
          >
            <ExternalLink className="h-4 w-4" aria-hidden="true" />
            <span>View Release</span>
          </button>
        )}
      </div>
    </div>
  );
}
