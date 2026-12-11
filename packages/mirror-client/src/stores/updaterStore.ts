import { create } from "zustand";
import { getMirrorApi, type MirrorApi } from "../bridge.ts";
import type { InstalledUpdate, UpdateDownloadProgress, UpdateInfo } from "../types.ts";

export interface UpdaterState {
  updateInfo: UpdateInfo | null;
  checkingUpdate: boolean;
  updateProgress: UpdateDownloadProgress | null;
  installedUpdate: InstalledUpdate | null;
  restartingForUpdate: boolean;
  updateError: string | null;
  updateBannerDismissed: boolean;
  whatsNewVersion: string | null;

  setUpdateProgress: (progress: UpdateDownloadProgress | null) => void;
  setWhatsNewVersion: (version: string | null) => void;
  dismissBanner: () => void;
  checkForUpdates: (silent?: boolean, api?: MirrorApi) => Promise<UpdateInfo | null>;
  downloadUpdate: (infoOverride?: UpdateInfo | null, api?: MirrorApi) => Promise<InstalledUpdate | null>;
  restartForUpdate: (api?: MirrorApi) => Promise<void>;
  openDownloadedUpdate: (openFolder?: boolean, api?: MirrorApi) => Promise<void>;
  reset: () => void;
}

const INITIAL_STATE = {
  updateInfo: null as UpdateInfo | null,
  checkingUpdate: false,
  updateProgress: null as UpdateDownloadProgress | null,
  installedUpdate: null as InstalledUpdate | null,
  restartingForUpdate: false,
  updateError: null as string | null,
  updateBannerDismissed: false,
  whatsNewVersion: null as string | null,
};

function parseSemverTuple(raw: string): [number, number, number, number, string] | null {
  const cleaned = raw.trim().replace(/^(?:desktop|android|tv|ios)-/i, "").replace(/^v/i, "");
  if (!cleaned) return null;
  const [withoutBuild] = cleaned.split("+", 1);
  const dashIdx = withoutBuild.indexOf("-");
  const core = dashIdx >= 0 ? withoutBuild.slice(0, dashIdx) : withoutBuild;
  const pre = dashIdx >= 0 ? withoutBuild.slice(dashIdx + 1) : "";
  const parts = core.split(".");
  if (parts.length === 0 || parts.length > 3) return null;
  if (parts.some((p) => !/^\d+$/.test(p))) return null;
  const nums = parts.map((p) => Number(p));
  if (nums.some((n) => !Number.isSafeInteger(n) || n < 0)) return null;
  return [nums[0] ?? 0, nums[1] ?? 0, nums[2] ?? 0, pre ? 0 : 1, pre];
}

function isNewerSemver(candidate: string, baseline: string): boolean {
  const a = parseSemverTuple(candidate);
  const b = parseSemverTuple(baseline);
  if (!a || !b) return candidate.trim() !== baseline.trim();
  for (let i = 0; i < 4; i += 1) {
    if (a[i] !== b[i]) return (a[i] as number) > (b[i] as number);
  }
  return a[4] > b[4];
}

export const useUpdaterStore = create<UpdaterState>((set, get) => ({
  ...INITIAL_STATE,

  setUpdateProgress: (updateProgress) =>
    set((state) => {
      if (updateProgress === null) return { updateProgress: null };
      if (updateProgress.stage === "ready") {
        // Keep progress active ("Finishing…") while downloadUpdate() is still in flight;
        // ignore late "ready" events that arrive after downloadUpdate() already cleared progress.
        return { updateProgress: state.updateProgress ? updateProgress : null };
      }
      return { updateProgress };
    }),

  setWhatsNewVersion: (whatsNewVersion) => set({ whatsNewVersion }),

  dismissBanner: () => set({ updateBannerDismissed: true }),

  checkForUpdates: async (silent = false, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    set({ checkingUpdate: true, ...(silent ? {} : { updateError: null }) });
    try {
      const info = await api.checkForUpdates();
      set((state) => {
        const shouldClearInstalled =
          !info.updateAvailable ||
          (state.installedUpdate !== null &&
            isNewerSemver(info.latestVersion, state.installedUpdate.version));
        const hasNewerVersion =
          !state.updateInfo ||
          (info.latestVersion !== state.updateInfo.latestVersion &&
            isNewerSemver(info.latestVersion, state.updateInfo.latestVersion));
        const nextBannerDismissed = !info.updateAvailable
          ? state.updateBannerDismissed
          : !silent || hasNewerVersion
            ? false
            : state.updateBannerDismissed;
        return {
          updateInfo: info,
          checkingUpdate: false,
          installedUpdate: shouldClearInstalled ? null : state.installedUpdate,
          updateBannerDismissed: nextBannerDismissed,
        };
      });
      return info;
    } catch (e) {
      set({
        checkingUpdate: false,
        ...(silent ? {} : { updateError: String(e) }),
      });
      return null;
    }
  },

  downloadUpdate: async (infoOverride, apiOverride) => {
    if (get().updateProgress !== null) return null;
    const info = infoOverride ?? get().updateInfo;
    if (!info?.assetUrl || !info.assetName) return null;
    const api = apiOverride ?? getMirrorApi();
    set({
      updateError: null,
      updateProgress: {
        stage: "downloading",
        fileName: info.assetName,
        downloadedBytes: 0,
        totalBytes: info.assetSize,
        progress: 0,
      },
    });
    try {
      const installed = await api.downloadAppUpdate(
        info.latestVersion,
        info.assetUrl,
        info.assetName,
        info.assetSha256 ?? null,
      );
      set({ installedUpdate: installed, updateProgress: null });
      return installed;
    } catch (e) {
      set({ updateError: String(e), updateProgress: null });
      return null;
    }
  },

  restartForUpdate: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    set({ restartingForUpdate: true, updateError: null });
    try {
      await api.restartAppForUpdate();
    } catch (e) {
      set({ restartingForUpdate: false, updateError: String(e) });
    }
  },

  openDownloadedUpdate: async (openFolder = false, apiOverride) => {
    const installed = get().installedUpdate;
    if (!installed) return;
    const api = apiOverride ?? getMirrorApi();
    try {
      await api.openDownloadedUpdate(installed.filePath, openFolder);
    } catch (e) {
      set({ updateError: String(e) });
    }
  },

  reset: () => set({ ...INITIAL_STATE }),
}));
