import {
  CheckCircle2,
  Download,
  ExternalLink,
  FolderOpen,
  Loader2,
  RefreshCw,
  RotateCw,
  X,
} from "lucide-react";
import { formatBytes } from "@mirror/client";
import type { InstalledUpdate, UpdateDownloadProgress, UpdateInfo } from "../types";

export function getManualUpdateOpenLabel(filePath?: string | null): string {
  const lower = (filePath ?? "").toLowerCase();
  if (lower.endsWith(".dmg")) return "Open disk image";
  if (lower.endsWith(".exe") || lower.endsWith(".msi")) return "Open installer";
  return "Open package";
}

export interface UpdateBannersProps {
  updateInfo: UpdateInfo | null;
  updateProgress: UpdateDownloadProgress | null;
  installedUpdate: InstalledUpdate | null;
  restartingForUpdate: boolean;
  updateError?: string | null;
  isMac?: boolean;
  updateBannerDismissed: boolean;
  restartPromptDismissed: boolean;
  activePlayback: boolean;
  showCastMiniBar: boolean;
  onDismissBanner: () => void;
  onDownloadUpdate: () => void;
  onOpenUpdate: (openFolder?: boolean) => void;
  onOpenExternalUrl: (url: string) => void;
  onRestartForUpdate: () => void;
  onRestartLater: () => void;
}

export function UpdateBanners({
  updateInfo,
  updateProgress,
  installedUpdate,
  restartingForUpdate,
  updateError = null,
  isMac = false,
  updateBannerDismissed,
  restartPromptDismissed,
  activePlayback,
  showCastMiniBar,
  onDismissBanner,
  onDownloadUpdate,
  onOpenUpdate,
  onOpenExternalUrl,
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
                <div className="text-[14px] font-semibold text-[var(--ink-primary)]">
                  {updateProgress?.stage === "installing"
                    ? `Installing Mirror v${updateInfo.latestVersion}…`
                    : updateProgress
                      ? `Downloading Mirror v${updateInfo.latestVersion}…`
                      : `Mirror v${updateInfo.latestVersion} available`}
                </div>
                <div
                  className={`tabular-nums text-[11px] text-[var(--ink-secondary)] mt-0.5 ${
                    installedUpdate
                      ? "line-clamp-3 leading-relaxed break-words"
                      : "truncate"
                  }`}
                >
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
                  className="p-1 rounded-md text-[var(--ink-muted)] hover:text-[var(--ink-primary)] hover:bg-white/[0.06] cursor-pointer"
                >
                  <X className="h-3.5 w-3.5" />
                </button>
              )}
            </div>

            {updateError && (
              <p
                role="alert"
                className="text-[12px] leading-relaxed text-rose-200 bg-rose-500/10 border border-rose-400/20 rounded-lg px-2.5 py-2 break-words"
              >
                {updateError}
              </p>
            )}

            {updateProgress && (
              <div className="space-y-1.5">
                <div className="h-1.5 rounded-full bg-white/[0.08] overflow-hidden">
                  <div
                    className={`h-full bg-[var(--ink-primary)] origin-left transition-transform motion-reduce:transition-none duration-150 ${
                      updateProgress.stage === "installing" ? "animate-pulse" : ""
                    }`}
                    style={{
                      transform: `scaleX(${updateProgress.stage === "installing" ? 1 : Math.max(4, updateProgress.progress) / 100})`,
                    }}
                  />
                </div>
                <div className="flex items-center justify-between tabular-nums text-[11px] text-[var(--ink-secondary)]">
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

            <div className="flex flex-wrap items-center gap-2">
              {installedUpdate && !installedUpdate.needsRestart ? (
                <>
                  <button
                    type="button"
                    onClick={() => onOpenUpdate(false)}
                    className="btn-press flex-1 min-w-[140px] h-8.5 px-3 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[12px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
                  >
                    <Download className="h-3.5 w-3.5 shrink-0" />
                    <span>{getManualUpdateOpenLabel(installedUpdate.filePath)}</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => onOpenUpdate(true)}
                    className="btn-press h-8.5 px-2.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[var(--ink-primary)] text-[12px] font-medium inline-flex items-center gap-1 cursor-pointer"
                    title="Open folder"
                    aria-label="Open update folder"
                  >
                    <FolderOpen className="h-3.5 w-3.5" />
                  </button>
                  {updateInfo.assetUrl && (
                    <button
                      type="button"
                      disabled={updateProgress !== null}
                      onClick={onDownloadUpdate}
                      className="btn-press h-8.5 px-2.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[#d4d4dc] text-[12px] font-medium inline-flex items-center gap-1 cursor-pointer disabled:opacity-50"
                      title="Re-download update file"
                      aria-label="Re-download update"
                    >
                      <RefreshCw className="h-3.5 w-3.5" />
                      <span>Re-download</span>
                    </button>
                  )}
                </>
              ) : updateInfo.assetUrl ? (
                <button
                  type="button"
                  disabled={updateProgress !== null}
                  onClick={onDownloadUpdate}
                  className="btn-press flex-1 h-8.5 px-3 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[12px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer disabled:opacity-50"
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
                onClick={(e) => {
                  e.preventDefault();
                  onOpenExternalUrl(updateInfo.releaseUrl);
                }}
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
          role="region"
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
              <div className="text-[14px] font-semibold text-[var(--ink-primary)]">
                Mirror v{installedUpdate.version} is ready
              </div>
              <p className="text-[12px] text-[var(--ink-secondary)] leading-relaxed mt-0.5">
                {installedUpdate.mode === "installed"
                  ? isMac
                    ? "Installed in the background. Restart now to switch, or press ⌘Q to quit and reopen later (closing the window only hides Mirror in the Dock)."
                    : "Installed in the background. Restart now to switch to the new version, or choose Later to keep watching."
                  : "Downloaded and ready to install silently. Restart now to update, or choose Later to apply when you close Mirror."}
              </p>
            </div>
          </div>
          {updateError && (
            <p
              role="alert"
              className="text-[12px] leading-relaxed text-rose-200 bg-rose-500/10 border border-rose-400/20 rounded-lg px-2.5 py-2 break-words"
            >
              {updateError}
            </p>
          )}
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
              className="btn-press h-8.5 px-3.5 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-60"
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
