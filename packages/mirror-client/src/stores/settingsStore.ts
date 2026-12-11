import { create } from "zustand";
import { getMirrorApi, type MirrorApi } from "../bridge.ts";
import { DEFAULT_DESKTOP_CAPABILITIES, type PlatformCapabilities } from "../capabilities.ts";
import {
  DEFAULT_API_CONFIG,
  normalizeApiConfig,
  type AppSettings,
  type BootstrapInfo,
  type CacheStats,
  type DepInstallProgress,
  type DependencyStatus,
} from "../types.ts";

export interface SettingsState {
  boot: BootstrapInfo | null;
  settings: AppSettings | null;
  capabilities: PlatformCapabilities | null;
  cacheStats: CacheStats;
  deps: DependencyStatus | null;
  depInstalling: "ffmpeg" | "mpv" | null;
  depProgress: DepInstallProgress | null;

  applyBootstrap: (info: BootstrapInfo) => void;
  setCapabilities: (caps: PlatformCapabilities) => void;
  loadCapabilities: (api?: MirrorApi) => Promise<PlatformCapabilities>;
  setSettings: (settings: AppSettings) => void;
  saveSettings: (next: AppSettings, api?: MirrorApi) => Promise<AppSettings>;
  resetApiConfig: (api?: MirrorApi) => Promise<AppSettings | null>;
  refreshCacheStats: (api?: MirrorApi) => Promise<CacheStats>;
  clearCaches: (api?: MirrorApi) => Promise<CacheStats>;
  refreshDependencies: (api?: MirrorApi) => Promise<DependencyStatus>;
  setDepProgress: (progress: DepInstallProgress | null) => void;
  installFfmpeg: (api?: MirrorApi) => Promise<DependencyStatus>;
  installMpv: (api?: MirrorApi) => Promise<DependencyStatus>;
  reset: () => void;
}

const INITIAL_STATE = {
  boot: null as BootstrapInfo | null,
  settings: null as AppSettings | null,
  capabilities: null as PlatformCapabilities | null,
  cacheStats: { fileCount: 0, totalBytes: 0 } as CacheStats,
  deps: null as DependencyStatus | null,
  depInstalling: null as "ffmpeg" | "mpv" | null,
  depProgress: null as DepInstallProgress | null,
};

export const useSettingsStore = create<SettingsState>((set, get) => ({
  ...INITIAL_STATE,

  applyBootstrap: (info) => {
    const normalizedSettings: AppSettings = {
      ...info.settings,
      apiConfig: normalizeApiConfig(info.settings.apiConfig),
    };
    set({
      boot: { ...info, settings: normalizedSettings },
      settings: normalizedSettings,
      cacheStats: info.cacheStats,
      deps: info.dependencies,
    });
  },

  setCapabilities: (capabilities) => set({ capabilities }),

  loadCapabilities: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    try {
      const caps = await api.platformCapabilities();
      set({ capabilities: caps });
      return caps;
    } catch {
      const fallback = { ...DEFAULT_DESKTOP_CAPABILITIES };
      set({ capabilities: fallback });
      return fallback;
    }
  },

  setSettings: (settings) =>
    set({
      settings: {
        ...settings,
        apiConfig: normalizeApiConfig(settings.apiConfig),
      },
    }),

  saveSettings: async (next, apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    const normalized: AppSettings = {
      ...next,
      apiConfig: normalizeApiConfig(next.apiConfig),
    };
    set({ settings: normalized });
    await api.saveSettings(normalized);
    return normalized;
  },

  resetApiConfig: async (apiOverride) => {
    const cur = get().settings;
    if (!cur) return null;
    const next: AppSettings = {
      ...cur,
      apiConfig: { ...DEFAULT_API_CONFIG },
    };
    return get().saveSettings(next, apiOverride);
  },

  refreshCacheStats: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    const stats = await api.getCacheStats();
    set({ cacheStats: stats });
    return stats;
  },

  clearCaches: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    const stats = await api.clearCaches();
    set({ cacheStats: stats });
    return stats;
  },

  refreshDependencies: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    const next = await api.checkDependencies();
    set((state) => ({
      deps: next,
      boot: state.boot
        ? {
            ...state.boot,
            mpvAvailable: next.mpvAvailable,
            ffmpegAvailable: next.ffmpegAvailable,
            embeddedCodecsReady: next.embeddedCodecsReady,
            dependencies: next,
          }
        : state.boot,
    }));
    return next;
  },

  setDepProgress: (progress) => set({ depProgress: progress }),

  installFfmpeg: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    set({ depInstalling: "ffmpeg" });
    try {
      const next = await api.installFfmpeg();
      set((state) => ({
        deps: next,
        depInstalling: null,
        depProgress: null,
        boot: state.boot
          ? {
              ...state.boot,
              ffmpegAvailable: next.ffmpegAvailable,
              dependencies: next,
            }
          : state.boot,
      }));
      return next;
    } catch (e) {
      set({ depInstalling: null, depProgress: null });
      throw e;
    }
  },

  installMpv: async (apiOverride) => {
    const api = apiOverride ?? getMirrorApi();
    set({ depInstalling: "mpv" });
    try {
      const next = await api.installMpv();
      set((state) => ({
        deps: next,
        depInstalling: null,
        depProgress: null,
        boot: state.boot
          ? {
              ...state.boot,
              mpvAvailable: next.mpvAvailable,
              dependencies: next,
            }
          : state.boot,
      }));
      return next;
    } catch (e) {
      set({ depInstalling: null, depProgress: null });
      throw e;
    }
  },

  reset: () => set({ ...INITIAL_STATE }),
}));
