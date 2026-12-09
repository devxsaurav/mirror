import { beforeEach, describe, expect, it, vi } from "vitest";
import { createMirrorApi, setMirrorApi, type MirrorTransport } from "../bridge.ts";
import {
  useAuthStore,
  useCastStore,
  useCatalogStore,
  useDownloadsStore,
  useLibraryStore,
  useSettingsStore,
  useUpdaterStore,
} from "../stores/index.ts";
import { DEFAULT_API_CONFIG, type AppSettings, type DownloadRecord, type Home } from "../types.ts";

function makeMockTransport(handlers: Record<string, (args?: Record<string, unknown>) => unknown>) {
  const invoke = vi.fn(async (cmd: string, args?: Record<string, unknown>) => {
    const fn = handlers[cmd];
    if (!fn) throw new Error(`Unexpected command: ${cmd}`);
    return await fn(args);
  });
  const listen = vi.fn(async () => () => {});
  const transport: MirrorTransport = {
    invoke: <T>(cmd: string, args?: Record<string, unknown>) => invoke(cmd, args) as Promise<T>,
    listen,
  };
  return { transport, invoke, listen };
}

describe("mirror-client stores & bridge", () => {
  beforeEach(() => {
    useCatalogStore.getState().reset();
    useLibraryStore.getState().reset();
    useDownloadsStore.getState().reset();
    useSettingsStore.getState().reset();
    useAuthStore.getState().reset();
    useUpdaterStore.getState().reset();
    useCastStore.getState().reset();
  });

  it("loads and caches catalog home per OTT and deduplicates prefetch calls", async () => {
    const fakeHome: Home = { ott: "nf", slider: [], rows: [] };
    const { transport, invoke } = makeMockTransport({
      get_home: () => fakeHome,
      prefetch_title: () => undefined,
    });
    const api = createMirrorApi(transport);
    setMirrorApi(api);

    await useCatalogStore.getState().loadHome("nf");
    await useCatalogStore.getState().loadHome("nf"); // cached
    expect(invoke).toHaveBeenCalledTimes(1);
    expect(useCatalogStore.getState().homes.nf).toEqual(fakeHome);

    await api.prefetchTitle("nf", "123");
    await api.prefetchTitle("nf", "123"); // deduped within TTL
    expect(invoke).toHaveBeenCalledTimes(2);
  });

  it("manages library continue watching and watchlist updates", async () => {
    const { transport } = makeMockTransport({
      get_continue_watching: () => [
        {
          ott: "nf",
          contentId: "ep1",
          titleId: "show1",
          seasonId: "s1",
          title: "Dark",
          epLabel: "S1 E1",
          epTitle: "Secrets",
          poster: "",
          backdrop: "",
          positionSec: 100,
          durationSec: 3000,
          completed: false,
          updatedAt: 1,
        },
      ],
      get_watchlist: () => [],
      remove_continue_watching: () => undefined,
    });
    setMirrorApi(createMirrorApi(transport));

    await useLibraryStore.getState().refreshLibrary();
    expect(useLibraryStore.getState().continueWatching).toHaveLength(1);

    await useLibraryStore.getState().removeContinueWatching("nf", "show1");
    expect(useLibraryStore.getState().continueWatching).toHaveLength(0);
  });

  it("tracks downloads upserts and deletions", async () => {
    const rec: DownloadRecord = {
      id: "dl-1",
      ott: "nf",
      titleId: "t1",
      contentId: "c1",
      title: "Inception",
      epLabel: "",
      poster: "",
      quality: "best",
      audioLang: "en",
      status: "downloading",
      progress: 40,
      bytesWritten: 1024,
      filePath: "",
      fileExists: false,
      error: "",
      createdAt: 1,
      updatedAt: 1,
    };
    const { transport } = makeMockTransport({
      list_downloads: () => [rec],
      delete_download: () => undefined,
    });
    setMirrorApi(createMirrorApi(transport));

    await useDownloadsStore.getState().loadDownloads();
    useDownloadsStore.getState().upsertDownload({ ...rec, progress: 85 });
    expect(useDownloadsStore.getState().downloads[0].progress).toBe(85);

    await useDownloadsStore.getState().deleteDownload("dl-1", true);
    expect(useDownloadsStore.getState().downloads).toHaveLength(0);
  });

  it("normalizes and resets apiConfig in settings store", async () => {
    const saved: AppSettings[] = [];
    const { transport } = makeMockTransport({
      save_settings: (args) => {
        saved.push(args?.settings as AppSettings);
      },
    });
    setMirrorApi(createMirrorApi(transport));

    const initial: AppSettings = {
      playerEngine: "embedded",
      hwAccel: true,
      autoNext: true,
      skipIntro: true,
      defaultAudioLang: "en",
      defaultSubLang: "en",
      subtitleStyle: { fontSize: 24, color: "#fff", bgOpacity: 0.72, bottomOffset: 76 },
      tmdbApiKey: "",
      downloadDir: "/tmp",
      smartRecommendations: false,
      personalizeRecommendations: true,
      autoUpdate: true,
      apiConfig: {
        baseUrl: "https://custom.example/api",
        requestedWith: "",
        userAgent: "CustomUA",
        streamReferer: "https://ref.example",
      },
    };

    const result = await useSettingsStore.getState().saveSettings(initial);
    expect(result.apiConfig?.baseUrl).toBe("https://custom.example/api/");
    expect(result.apiConfig?.requestedWith).toBe(DEFAULT_API_CONFIG.requestedWith);

    const reset = await useSettingsStore.getState().resetApiConfig();
    expect(reset?.apiConfig).toEqual(DEFAULT_API_CONFIG);
    expect(saved).toHaveLength(2);
  });

  it("runs auth pendingAction on OTP completion and handles updater/cast stores", async () => {
    const retry = vi.fn();
    useAuthStore.getState().openOtp(retry);
    expect(useAuthStore.getState().otpOpen).toBe(true);
    const pending = useAuthStore.getState().completeOtp({
      hasToken: true,
      issuedAt: 1000,
      ageHours: 0,
    });
    pending?.();
    expect(retry).toHaveBeenCalledTimes(1);
    expect(useAuthStore.getState().otpOpen).toBe(false);

    const { transport } = makeMockTransport({
      check_for_updates: () => ({
        currentVersion: "0.3.3",
        latestVersion: "0.4.0",
        updateAvailable: true,
        releaseName: "v0.4.0",
        releaseNotes: "Notes",
        releaseUrl: "https://example.com",
        publishedAt: "",
        assetName: null,
        assetUrl: null,
        assetSize: null,
        canInstallInPlace: false,
      }),
      cast_play: () => undefined,
    });
    setMirrorApi(createMirrorApi(transport));

    const info = await useUpdaterStore.getState().checkForUpdates();
    expect(info?.updateAvailable).toBe(true);
    useUpdaterStore.getState().dismissBanner();
    expect(useUpdaterStore.getState().updateBannerDismissed).toBe(true);

    await useCastStore.getState().sendCastPlay({
      ott: "nf",
      titleId: "1",
      title: "Movie",
      isSeries: false,
      poster: "",
      backdrop: "",
      contentId: "1",
      seasonId: "",
      seasonNum: 0,
      episodeNum: 0,
      episodeTitle: "",
      stillUrl: "",
      positionMs: 0,
    });
    expect(useCastStore.getState().castingContentId).toBeNull();
  });
});
