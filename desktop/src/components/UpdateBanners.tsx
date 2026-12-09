import {
  CheckCircle2,
  Download,
  ExternalLink,
  FolderOpen,
  Loader2,
  RotateCw,
  X,
} from "lucide-react";
import { formatBytes } from "@mirror/client";
import type { InstalledUpdate, UpdateDownloadProgress, UpdateInfo } from "../types";

export interface UpdateBannersProps {
  updateInfo: UpdateInfo | null;
  updateProgress: UpdateDownloadProgress | null;
  installedUpdate: InstalledUpdate | null;
  restartingForUpdate: boolean;
  updateBannerDismissed: boolean;
  restartPromptDismissed: boolean;
  activePlayback: boolean;
  showCastMiniBar: boolean;
  onDismissBanner: () => void;
  onDownloadUpdate: () => void;
  onOpenUpdate: (openFolder?: boolean) => void;
  onRestartForUpdate: () => void;
  onRestartLater: () => void;
}

export function UpdateBanners({
  updateInfo,
  updateProgress,
  installedUpdate,
  restartingForUpdate,
  updateBannerDismissed,
  restartPromptDismissed,
  activePlayback,
  showCastMiniBar,
  onDismissBanner,
  onDownloadUpdate,
  onOpenUpdate,
  onRestartForUpdate,
  onRestartLater,
}: UpdateBannersProps) {
  if (activePlayback) return null;

  return (
    <>
      {updateInfo?.updateAvailable &&
        !installedUpdate?.needsRestart &&
        !updateBannerDismissed && (
          <div
            className={`fixed right-5 z-40 w-[356px] rounded-xl surface-popover p-4 space-y-3 ${
              showCastMiniBar ? "bottom-20" : "bottom-5"
            }`}
          >
            <div className="flex items-start justify-between gap-2">
              <div className="min-w-0">
                <div className="text-[13.5px] font-semibold text-[#f4f4f6]">
                  {updateProgress?.stage === "installing"
                    ? `Installing Mirror v${updateInfo.latestVersion}…`
                    : updateProgress
                      ? `Downloading Mirror v${updateInfo.latestVersion}…`
                      : `Mirror v${updateInfo.latestVersion} available`}
                </div>
                <div className="font-mono-num text-[11px] text-[#8a8a98] truncate mt-0.5">
                  {updateProgress?.stage === "installing"
                    ? "Unpacking and staging in the background"
                    : installedUpdate
                      ? installedUpdate.message
                      : updateInfo.canInstallInPlace
                        ? `${updateInfo.assetSize ? `${formatBytes(updateInfo.assetSize)} · ` : ""}Installs without closing Mirror`
                        : updateInfo.assetName
                          ? `${updateInfo.assetName}${updateInfo.assetSize ? ` · ${formatBytes(updateInfo.assetSize)}` : ""}`
                          : "New GitHub Release published"}
                </div>
              </div>
              {!updateProgress && (
                <button
                  type="button"
                  aria-label="Dismiss update notice"
                  onClick={onDismissBanner}
                  className="p-1 rounded-md text-[#787886] hover:text-[#f4f4f6] hover:bg-white/[0.06] cursor-pointer"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              )}
            </div>

            {updateProgress && (
              <div className="space-y-1.5">
                <div className="h-1.5 rounded-full bg-white/[0.08] overflow-hidden">
                  <div
                    className={`h-full bg-[#f4f4f6] transition-[width] duration-150 ${
                      updateProgress.stage === "installing" ? "animate-pulse" : ""
                    }`}
                    style={{
                      width: `${
                        updateProgress.stage === "installing"
                          ? 100
                          : Math.max(4, updateProgress.progress)
                      }%`,
                    }}
                  />
                </div>
                <div className="flex items-center justify-between font-mono-num text-[10.5px] text-[#8a8a98]">
                  <span>
                    {updateProgress.stage === "installing"
                      ? "Applying update…"
                      : formatBytes(updateProgress.downloadedBytes)}
                  </span>
                  <span>
                    {updateProgress.stage === "installing"
                      ? "Almost done"
                      : updateProgress.totalBytes
                        ? `${Math.round(updateProgress.progress)}% · ${formatBytes(updateProgress.totalBytes)}`
                        : "Downloading…"}
                  </span>
                </div>
              </div>
            )}

            <div className="flex items-center gap-2">
              {installedUpdate && !installedUpdate.needsRestart ? (
                <>
                  <button
                    type="button"
                    onClick={() => onOpenUpdate(false)}
                    className="btn-press flex-1 h-8.5 px-3 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
                  >
                    <Download className="h-3.5 w-3.5" />
                    <span>Open package</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => onOpenUpdate(true)}
                    className="btn-press h-8.5 px-2.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[#f4f4f6] text-[12px] font-medium inline-flex items-center gap-1 cursor-pointer"
                    title="Open folder"
                    aria-label="Open update folder"
                  >
                    <FolderOpen className="h-3.5 w-3.5" />
                  </button>
                </>
              ) : updateInfo.assetUrl ? (
                <button
                  type="button"
                  disabled={updateProgress !== null}
                  onClick={onDownloadUpdate}
                  className="btn-press flex-1 h-8.5 px-3 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer disabled:opacity-50"
                >
                  {updateProgress ? (
                    <Loader2 className="h-3.5 w-3.5 animate-spin" />
                  ) : (
                    <Download className="h-3.5 w-3.5" />
                  )}
                  <span>
                    {updateProgress?.stage === "installing"
                      ? "Installing…"
                      : updateProgress
                        ? "Downloading…"
                        : updateInfo.canInstallInPlace
                          ? "Install update"
                          : "Download update"}
                  </span>
                </button>
              ) : null}
              <a
                href={updateInfo.releaseUrl}
                target="_blank"
                rel="noreferrer"
                className="btn-press h-8.5 px-2.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[#d4d4dc] text-[12px] font-medium inline-flex items-center gap-1"
                title="View release notes on GitHub"
              >
                <ExternalLink className="h-3.5 w-3.5" />
                <span>Notes</span>
              </a>
            </div>
          </div>
        )}

      {installedUpdate?.needsRestart && !restartPromptDismissed && (
        <div
          role="dialog"
          aria-label="Update ready to restart"
          className={`fixed right-5 z-40 w-[370px] rounded-xl surface-popover border-emerald-400/25 p-4 space-y-3 ${
            showCastMiniBar ? "bottom-20" : "bottom-5"
          }`}
        >
          <div className="flex items-start gap-2.5">
            <div className="h-8 w-8 rounded-lg bg-emerald-500/15 border border-emerald-400/20 flex items-center justify-center shrink-0 mt-0.5">
              <CheckCircle2 className="h-4 w-4 text-emerald-300" />
            </div>
            <div className="min-w-0 flex-1">
              <div className="text-[13.5px] font-semibold text-[#f4f4f6]">
                Mirror v{installedUpdate.version} is ready
              </div>
              <p className="text-[12px] text-[#9b9ba8] leading-relaxed mt-0.5">
                {installedUpdate.mode === "installed"
                  ? "Installed in the background. Restart now to switch to the new version, or choose Later to keep watching."
                  : "Downloaded and ready to install silently. Restart now to update, or choose Later to apply when you close Mirror."}
              </p>
            </div>
          </div>
          <div className="flex items-center justify-end gap-2">
            <button
              type="button"
              disabled={restartingForUpdate}
              onClick={onRestartLater}
              className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[#d4d4dc] text-[12px] font-medium cursor-pointer disabled:opacity-50"
            >
              Later
            </button>
            <button
              type="button"
              disabled={restartingForUpdate}
              onClick={onRestartForUpdate}
              className="btn-press h-8.5 px-3.5 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-60"
            >
              {restartingForUpdate ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <RotateCw className="h-3.5 w-3.5" />
              )}
              <span>{restartingForUpdate ? "Restarting…" : "Restart now"}</span>
            </button>
          </div>
        </div>
      )}
    </>
  );
}
