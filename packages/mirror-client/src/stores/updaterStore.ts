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

export const useUpdaterStore = create<UpdaterState>((set, get) => ({
  ...INITIAL_STATE,

  setUpdateProgress: (updateProgress) => set({ updateProgress }),

  setWhatsNewVersion: (whatsNewVersion) => set({ whatsNewVersion }),

  dismissBanner: () => set({ updateBannerDismissed: true }),

  checkForUpdates: async (silent = false, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    set({ checkingUpdate: true, ...(silent ? {} : { updateError: null }) });
    try {
      const info = await api.checkForUpdates();
      set((state) => ({
        updateInfo: info,
        checkingUpdate: false,
        updateBannerDismissed: info.updateAvailable ? false : state.updateBannerDismissed,
      }));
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
