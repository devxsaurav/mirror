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

  it("backs through related titles and clears history on a tab change", () => {
    const { openDetail, closeDetail, clearDetails } = useCatalogStore.getState();
    openDetail("nf", "a");
    openDetail("pv", "b");
    openDetail("pv", "b");
    closeDetail();
    expect(useCatalogStore.getState().detailTarget).toEqual({ ott: "nf", id: "a" });
    clearDetails();
    closeDetail();
    expect(useCatalogStore.getState().detailTarget).toBeNull();
    expect(useCatalogStore.getState().detailStack).toEqual([]);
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

  it("keeps updateProgress active on in-flight ready stage, blocks concurrent downloads, and preserves silent banner dismissal", async () => {
    const sha = "a".repeat(64);
    let checkResponse = {
      currentVersion: "0.3.3",
      latestVersion: "0.3.4",
      updateAvailable: true,
      releaseName: "Mirror v0.3.4",
      releaseNotes: "Fix",
      releaseUrl: "https://github.com/devxsaurav/mirror/releases/tag/v0.3.4",
      publishedAt: "2026-12-11T00:00:00Z",
      assetName: "Mirror_0.3.4_universal.app.tar.gz",
      assetUrl:
        "https://github.com/devxsaurav/mirror/releases/download/v0.3.4/Mirror_0.3.4_universal.app.tar.gz",
      assetSize: 38_000_000,
      assetSha256: sha,
      canInstallInPlace: true,
    };
    let resolveDownload!: (val: unknown) => void;
    const { transport, invoke } = makeMockTransport({
      check_for_updates: () => checkResponse,
      download_app_update: () =>
        new Promise((resolve) => {
          resolveDownload = resolve;
        }),
    });
    setMirrorApi(createMirrorApi(transport));

    await useUpdaterStore.getState().checkForUpdates();

    // Start download and verify concurrent call is ignored while in-flight
    const pendingDownload = useUpdaterStore.getState().downloadUpdate();
    const duplicateDownload = await useUpdaterStore.getState().downloadUpdate();
    expect(duplicateDownload).toBeNull();
    expect(invoke).toHaveBeenCalledWith("download_app_update", {
      latestVersion: "0.3.4",
      downloadUrl: checkResponse.assetUrl,
      fileName: checkResponse.assetName,
      expectedSha256: sha,
    });
    expect(
      invoke.mock.calls.filter(([cmd]) => cmd === "download_app_update"),
    ).toHaveLength(1);

    // Non-ready progress events update normally while in-flight
    useUpdaterStore.getState().setUpdateProgress({
      stage: "installing",
      fileName: "Mirror_0.3.4_universal.app.tar.gz",
      downloadedBytes: 38_000_000,
      totalBytes: 38_000_000,
      progress: 100,
    });
    expect(useUpdaterStore.getState().updateProgress?.stage).toBe("installing");

    // In-flight "ready" progress event keeps updateProgress active until downloadUpdate resolves
    useUpdaterStore.getState().setUpdateProgress({
      stage: "ready",
      fileName: "Mirror_0.3.4_universal.app.tar.gz",
      downloadedBytes: 38_000_000,
      totalBytes: 38_000_000,
      progress: 100,
    });
    expect(useUpdaterStore.getState().updateProgress?.stage).toBe("ready");

    // Resolving downloadUpdate clears updateProgress atomically with installedUpdate
    resolveDownload({
      version: "0.3.4",
      mode: "installed",
      filePath: "/Applications/Mirror.app",
      fileName: "Mirror_0.3.4_universal.app.tar.gz",
      bytesDownloaded: 38_000_000,
      needsRestart: true,
      message: "Installed",
    });
    const installed = await pendingDownload;
    expect(installed?.version).toBe("0.3.4");
    expect(useUpdaterStore.getState().updateProgress).toBeNull();

    // Late async "ready" progress event after completion must not resurrect a stuck progress bar
    useUpdaterStore.getState().setUpdateProgress({
      stage: "ready",
      fileName: "Mirror_0.3.4_universal.app.tar.gz",
      downloadedBytes: 38_000_000,
      totalBytes: 38_000_000,
      progress: 100,
    });
    expect(useUpdaterStore.getState().updateProgress).toBeNull();

    // Dismissing banner stays dismissed on silent re-check for same version
    useUpdaterStore.getState().dismissBanner();
    expect(useUpdaterStore.getState().updateBannerDismissed).toBe(true);
    await useUpdaterStore.getState().checkForUpdates(true);
    expect(useUpdaterStore.getState().updateBannerDismissed).toBe(true);
    expect(useUpdaterStore.getState().installedUpdate?.version).toBe("0.3.4");

    // Explicit (non-silent) check resets dismissal
    await useUpdaterStore.getState().checkForUpdates(false);
    expect(useUpdaterStore.getState().updateBannerDismissed).toBe(false);

    // Silent check with a newer version resets dismissal and clears stale installedUpdate
    useUpdaterStore.getState().dismissBanner();
    checkResponse = { ...checkResponse, latestVersion: "0.3.5" };
    await useUpdaterStore.getState().checkForUpdates(true);
    expect(useUpdaterStore.getState().updateBannerDismissed).toBe(false);
    expect(useUpdaterStore.getState().installedUpdate).toBeNull();

    // Malformed semver strings (e.g. "1..2", "1.2.") do not falsely parse as equal/older
    const secondDownload = useUpdaterStore.getState().downloadUpdate();
    resolveDownload({
      version: "1.0.2",
      mode: "installed",
      filePath: "/Applications/Mirror.app",
      fileName: "Mirror_1.0.2_universal.app.tar.gz",
      bytesDownloaded: 38_000_000,
      needsRestart: true,
      message: "Installed",
    });
    await secondDownload;
    expect(useUpdaterStore.getState().installedUpdate?.version).toBe("1.0.2");
    checkResponse = { ...checkResponse, latestVersion: "1..2" };
    await useUpdaterStore.getState().checkForUpdates(true);
    expect(useUpdaterStore.getState().installedUpdate).toBeNull();

    // Up-to-date check clears installedUpdate
    const thirdDownload = useUpdaterStore.getState().downloadUpdate();
    resolveDownload({
      version: "0.3.5",
      mode: "installed",
      filePath: "/Applications/Mirror.app",
      fileName: "Mirror_0.3.5_universal.app.tar.gz",
      bytesDownloaded: 38_000_000,
      needsRestart: true,
      message: "Installed",
    });
    await thirdDownload;
    expect(useUpdaterStore.getState().installedUpdate).not.toBeNull();
    checkResponse = { ...checkResponse, latestVersion: "0.3.5", updateAvailable: false };
    await useUpdaterStore.getState().checkForUpdates();
    expect(useUpdaterStore.getState().installedUpdate).toBeNull();
  });

  it("prevents catalogStore tab-switch race from clobbering active OTT loading/error state", async () => {
    let resolveNf!: (val: Home) => void;
    let rejectPv!: (err: Error) => void;
    const { transport } = makeMockTransport({
      get_home: (args) => {
        if (args?.ott === "nf") {
          return new Promise<Home>((resolve) => {
            resolveNf = resolve;
          });
        }
        if (args?.ott === "pv") {
          return new Promise<Home>((_resolve, reject) => {
            rejectPv = reject;
          });
        }
        return { ott: "hs", slider: [], rows: [] };
      },
    });
    setMirrorApi(createMirrorApi(transport));

    // Start loading nf, then switch to pv and start loading pv
    useCatalogStore.getState().setOtt("nf");
    const nfPromise = useCatalogStore.getState().loadHome("nf");
    useCatalogStore.getState().setOtt("pv");
    const pvPromise = useCatalogStore.getState().loadHome("pv");
    expect(useCatalogStore.getState().loadingHome).toBe(true);

    // nf resolves while user is on pv: nf should be cached, but pv stays loadingHome=true
    const nfHome: Home = { ott: "nf", slider: [], rows: [] };
    resolveNf(nfHome);
    await nfPromise;
    expect(useCatalogStore.getState().homes.nf).toEqual(nfHome);
    expect(useCatalogStore.getState().loadingHome).toBe(true);
    expect(useCatalogStore.getState().homeError).toBeNull();

    // Switch to hs (already fast), then pv fails in background: hs must not receive pv's error
    useCatalogStore.getState().setOtt("hs");
    await useCatalogStore.getState().loadHome("hs");
    expect(useCatalogStore.getState().loadingHome).toBe(false);
    expect(useCatalogStore.getState().homeError).toBeNull();

    rejectPv(new Error("PV timeout"));
    await pvPromise;
    expect(useCatalogStore.getState().homeError).toBeNull();
    expect(useCatalogStore.getState().loadingHome).toBe(false);
  });
});
