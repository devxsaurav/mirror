import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  computeDownloadsSummary,
  DEFAULT_API_CONFIG,
  DEFAULT_IOS_CAPABILITIES,
  filterAnimeProvidersForAudio,
  findSeasonForSelection,
  formatAnimePlaybackError,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  isAnimeOtt,
  MIRROR_EVENTS,
  patchAnimePreferencesInSettings,
  pickInitialSeasonId,
  resolveAnimePreferences,
  resolveWatchProgressMs,
  switchAnimeEpisodeAudio,
  switchAnimeSeasonAudio,
  useAuthStore,
  useCatalogStore,
  useDownloadsStore,
  useLibraryStore,
  useSettingsStore,
  useUpdaterStore,
  type ActivePlaybackTarget,
  type AnimeAudioEdition,
  type AnimeProviderInfo,
  type AppSettings,
  type DownloadRecord,
  type EnqueueDownloadRequest,
  type NativePlayerAudioSwitchEvent,
  type NativePlayerClosedEvent,
  type NativePlayerErrorEvent,
  type NativePlayerProgressEvent,
  type Ott,
  type Slide,
  type TokenStatus,
} from "@mirror/client";
import { MirrorLogo, SplashScreen, type ExploreViewState } from "@mirror/ui";
import { api, registerListenersSafely, syncWidgets, takePendingWidgetAction } from "./api";
import {
  getValidDiscordInviteUrl,
  markDiscordInviteSeen,
  shouldShowDiscordInvite,
} from "./community";
import { AppShell } from "./components/AppShell";
import { DiscordInviteModal } from "./components/DiscordInviteModal";
import { DownloadsView } from "./components/DownloadsView";
import { ExploreView } from "./components/ExploreView";
import { HomeView } from "./components/HomeView";
import { OtpModal } from "./components/OtpModal";
import { SearchView } from "./components/SearchView";
import { SettingsView } from "./components/SettingsView";
import { TitleDetailView } from "./components/TitleDetailView";
import { UpdateBanner } from "./components/UpdateBanner";
import { UpNextBanner } from "./components/UpNextBanner";
import { buildOfflineByContentKey } from "./downloadState";
import {
  buildAnimeAudioSwitchTarget,
  buildPlayNativeRequest,
  getPosterGridColumns,
  isRegularWidth,
  isSplitDetailWidth,
  resolveNextEpisodeAfterEnd,
  type MobileTab,
} from "./layout";
import {
  createWidgetActionDeduper,
  executeWidgetAction,
  parseWidgetActionEnvelope,
  WIDGET_ACTION_EVENT,
} from "./widgetActions";

const DEFAULT_SETTINGS: AppSettings = {
  playerEngine: "embedded",
  hwAccel: true,
  autoNext: true,
  skipIntro: true,
  defaultAudioLang: "en",
  defaultSubLang: "en",
  subtitleStyle: { fontSize: 24, color: "#ffffff", bgOpacity: 0.72, bottomOffset: 76 },
  tmdbApiKey: "",
  downloadDir: "",
  smartRecommendations: false,
  personalizeRecommendations: true,
  autoUpdate: true,
  apiConfig: { ...DEFAULT_API_CONFIG },
};

interface AnimePlaybackRecovery {
  target: ActivePlaybackTarget;
  headline: string;
  detail: string;
  canSwitchAudio: boolean;
  canSwitchProvider: boolean;
  triedProviders: string[];
  otherAudio: "sub" | "dub" | null;
  providers: AnimeProviderInfo[];
}

export function App() {
  const boot = useSettingsStore((s) => s.boot);
  const settings = useSettingsStore((s) => s.settings) ?? DEFAULT_SETTINGS;
  const capabilities = useSettingsStore((s) => s.capabilities) ?? DEFAULT_IOS_CAPABILITIES;
  const cacheStats = useSettingsStore((s) => s.cacheStats);

  const ott = useCatalogStore((s) => s.ott);
  const homes = useCatalogStore((s) => s.homes);
  const loadingHome = useCatalogStore((s) => s.loadingHome);
  const homeError = useCatalogStore((s) => s.homeError);
  const detailTarget = useCatalogStore((s) => s.detailTarget);
  const discoverShelves = useCatalogStore((s) => s.discoverShelves);
  const setOtt = useCatalogStore((s) => s.setOtt);
  const openDetail = useCatalogStore((s) => s.openDetail);
  const closeDetail = useCatalogStore((s) => s.closeDetail);

  const continueWatching = useLibraryStore((s) => s.continueWatching);
  const watchlist = useLibraryStore((s) => s.watchlist);
  const progressSyncVersion = useLibraryStore((s) => s.progressSyncVersion);

  const downloads = useDownloadsStore((s) => s.downloads);

  const tokenStatus = useAuthStore((s) => s.tokenStatus);
  const otpOpen = useAuthStore((s) => s.otpOpen);

  const updateInfo = useUpdaterStore((s) => s.updateInfo);
  const checkingUpdate = useUpdaterStore((s) => s.checkingUpdate);
  const updateError = useUpdaterStore((s) => s.updateError);
  const updateBannerDismissed = useUpdaterStore((s) => s.updateBannerDismissed);

  const [activeTab, setActiveTab] = useState<MobileTab>("home");
  const [viewport, setViewport] = useState<{ width: number; height: number }>(() => ({
    width: typeof window !== "undefined" ? window.innerWidth : 390,
    height: typeof window !== "undefined" ? window.innerHeight : 844,
  }));
  const [bootError, setBootError] = useState<string | null>(null);
  const [bootAttempt, setBootAttempt] = useState(0);
  const [upNextTarget, setUpNextTarget] = useState<ActivePlaybackTarget | null>(null);
  const [animeRecovery, setAnimeRecovery] = useState<AnimePlaybackRecovery | null>(null);
  const [toast, setToast] = useState<string | null>(null);
  const [discordInviteOpen, setDiscordInviteOpen] = useState(false);
  const [exploreRefreshNonce, setExploreRefreshNonce] = useState(0);
  const exploreStateRef = useRef<ExploreViewState | null>(null);

  const discordInviteUrl = useMemo(() => getValidDiscordInviteUrl(), []);
  const discordPromptEvaluatedRef = useRef(false);

  const activePlaybackRef = useRef<ActivePlaybackTarget | null>(null);
  const lastPlaybackTargetRef = useRef<ActivePlaybackTarget | null>(null);
  const pendingUpNextSourceRef = useRef<ActivePlaybackTarget | null>(null);
  const lastPositionMsRef = useRef<number>(0);
  const launchSeqRef = useRef<number>(0);
  const handlingNoTokenRef = useRef<boolean>(false);
  const pendingAudioRef = useRef<AnimeAudioEdition | null>(null);
  const switchingNativeAudioRef = useRef<boolean>(false);
  const cachedAnimeProvidersRef = useRef<AnimeProviderInfo[]>([]);
  const downloadsLoadedRef = useRef<boolean>(false);
  const downloadsLoadPromiseRef = useRef<Promise<void> | null>(null);
  const toastTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const widgetDeduperRef = useRef(createWidgetActionDeduper());
  const activeTabRef = useRef<MobileTab>(activeTab);
  activeTabRef.current = activeTab;

  const isRegular = isRegularWidth(viewport.width, viewport.height);
  const isSplitDetail = isSplitDetailWidth(viewport.width, viewport.height);
  const isSplitDetailRef = useRef<boolean>(isSplitDetail);
  isSplitDetailRef.current = isSplitDetail;
  const searchColumns = getPosterGridColumns(
    viewport.width,
    isSplitDetail && Boolean(detailTarget),
    viewport.height,
  );

  const showToast = useCallback((msg: string) => {
    setToast(msg);
    if (toastTimerRef.current) clearTimeout(toastTimerRef.current);
    toastTimerRef.current = setTimeout(() => {
      toastTimerRef.current = null;
      setToast(null);
    }, 2600);
  }, []);

  useEffect(() => {
    const onResize = () => {
      setViewport({ width: window.innerWidth, height: window.innerHeight });
    };
    const onVisibilityChange = () => {
      if (document.visibilityState === "hidden") {
        void syncWidgets(false).catch(() => {});
      }
    };
    window.addEventListener("resize", onResize);
    window.addEventListener("orientationchange", onResize);
    document.addEventListener("visibilitychange", onVisibilityChange);
    return () => {
      window.removeEventListener("resize", onResize);
      window.removeEventListener("orientationchange", onResize);
      document.removeEventListener("visibilitychange", onVisibilityChange);
      if (toastTimerRef.current) clearTimeout(toastTimerRef.current);
    };
  }, []);

  const ensureDownloadsLoaded = useCallback(async () => {
    if (downloadsLoadedRef.current) return;
    if (!downloadsLoadPromiseRef.current) {
      downloadsLoadPromiseRef.current = useDownloadsStore
        .getState()
        .loadDownloads(api)
        .then(() => {
          downloadsLoadedRef.current = true;
        })
        .catch(() => {
          // Allow retry on next playback/widget trigger if initial load fails
        })
        .finally(() => {
          downloadsLoadPromiseRef.current = null;
        });
    }
    await downloadsLoadPromiseRef.current;
  }, []);

  const handleCheckUpdates = useCallback(
    async (silent = false) => {
      const info = await useUpdaterStore.getState().checkForUpdates(silent, api);
      if (info) {
        if (info.updateAvailable && !silent) {
          showToast(`Mirror v${info.latestVersion} available`);
        } else if (!info.updateAvailable && !silent) {
          showToast(`Mirror v${info.currentVersion} is up to date`);
        }
      } else if (!silent) {
        const err = useUpdaterStore.getState().updateError;
        if (err) showToast(`Update check failed: ${err}`);
      }
    },
    [showToast],
  );

  const handleOpenExternalUrl = useCallback(
    async (url: string, fallbackMessage?: string) => {
      try {
        await api.openExternalUrl(url);
      } catch (e) {
        showToast(fallbackMessage || `Could not open link: ${String(e)}`);
      }
    },
    [showToast],
  );

  const handleJoinDiscord = useCallback(
    async (url: string): Promise<boolean> => {
      const valid = getValidDiscordInviteUrl(url);
      if (!valid) return false;
      if (boot?.currentVersion) {
        markDiscordInviteSeen(boot.currentVersion);
      }
      try {
        await api.openExternalUrl(valid);
        return true;
      } catch {
        return false;
      }
    },
    [boot?.currentVersion],
  );

  const handleDismissDiscordInvite = useCallback(() => {
    if (boot?.currentVersion) {
      markDiscordInviteSeen(boot.currentVersion);
    }
    setDiscordInviteOpen(false);
  }, [boot?.currentVersion]);

  // Bootstrap stores and capabilities
  useEffect(() => {
    let cancelled = false;
    setBootError(null);
    Promise.all([api.getBootstrap(), useSettingsStore.getState().loadCapabilities(api)])
      .then(([info]) => {
        if (cancelled) return;
        setBootError(null);
        useSettingsStore.getState().applyBootstrap(info);
        useAuthStore.getState().setTokenStatus(info.tokenStatus);
        void useCatalogStore.getState().loadHome(useCatalogStore.getState().ott, false, api);
        void useLibraryStore.getState().refreshLibrary(api);
        void ensureDownloadsLoaded();
        if (info.settings.smartRecommendations) {
          void useCatalogStore.getState().loadDiscoverShelves(api);
        }
        if (
          info.settings.autoUpdate &&
          (typeof navigator === "undefined" || navigator.onLine)
        ) {
          void handleCheckUpdates(true);
        }
      })
      .catch((e) => {
        if (!cancelled) {
          setBootError(String(e));
        }
      });

    return () => {
      cancelled = true;
    };
  }, [bootAttempt, ensureDownloadsLoaded, handleCheckUpdates]);

  const openAnimeRecovery = useCallback(
    (target: ActivePlaybackTarget, rawError: string, resumeSec?: number) => {
      const audio = getAnimeAudioFromIds(target.contentId, target.seasonId);
      const otherAudio: "sub" | "dub" | null = audio === "sub" ? "dub" : audio === "dub" ? "sub" : null;
      const triedSet = new Set<string>(target.animeExcludeProviders ?? []);
      if (target.animeProvider && target.animeProvider !== "auto") {
        triedSet.add(target.animeProvider);
      }
      const triedProviders = Array.from(triedSet);
      const nextTarget: ActivePlaybackTarget =
        resumeSec !== undefined ? { ...target, startSec: Math.max(0, resumeSec) } : target;
      const formatted = formatAnimePlaybackError(rawError, {
        audio: audio ?? undefined,
        provider: target.animeProvider,
      });

      setAnimeRecovery({
        target: nextTarget,
        headline: formatted.headline,
        detail: formatted.detail,
        canSwitchAudio: formatted.canSwitchAudio,
        canSwitchProvider: formatted.canSwitchProvider,
        triedProviders,
        otherAudio,
        providers: [],
      });

      void api
        .listAnimeProviders()
        .then((list) => {
          if (!Array.isArray(list)) return;
          cachedAnimeProvidersRef.current = list;
          const filtered = audio ? filterAnimeProvidersForAudio(list, audio) : list.filter((p) => p.configured);
          setAnimeRecovery((curr) =>
            curr && curr.target.contentId === nextTarget.contentId
              ? { ...curr, providers: filtered }
              : curr,
          );
        })
        .catch(() => {});
    },
    [],
  );

  const rememberAnimeAudioPreference = useCallback((audio: AnimeAudioEdition) => {
    const currentSettings = useSettingsStore.getState().settings ?? DEFAULT_SETTINGS;
    const nextSettings = patchAnimePreferencesInSettings(currentSettings, {
      audioEdition: audio,
    });
    void useSettingsStore.getState().saveSettings(nextSettings, api).catch(() => {});
  }, []);

  const handleNativeAudioSwitch = useCallback(
    async (ev: NativePlayerAudioSwitchEvent) => {
      if (switchingNativeAudioRef.current) return;
      const targetAudio: AnimeAudioEdition | null =
        ev.audioEdition === "dub" ? "dub" : ev.audioEdition === "sub" ? "sub" : null;
      const currentTarget = activePlaybackRef.current;
      if (!targetAudio || !currentTarget || !isAnimeOtt(currentTarget.ott)) {
        void api
          .setNativeAudioSwitchFeedback({ audioEdition: null, errorMessage: null })
          .catch(() => {});
        return;
      }

      const currentAudio = getAnimeAudioFromIds(currentTarget.contentId, currentTarget.seasonId);
      if (currentAudio === targetAudio) {
        void api
          .setNativeAudioSwitchFeedback({ audioEdition: currentAudio, errorMessage: null })
          .catch(() => {});
        return;
      }

      switchingNativeAudioRef.current = true;
      try {
        if (cachedAnimeProvidersRef.current.length === 0) {
          const list = await api.listAnimeProviders().catch(() => []);
          if (Array.isArray(list)) {
            cachedAnimeProvidersRef.current = list;
          }
        }

        const posMs = ev.positionMs > 0 ? ev.positionMs : lastPositionMsRef.current;
        const switchedTarget = buildAnimeAudioSwitchTarget(
          currentTarget,
          targetAudio,
          posMs,
          cachedAnimeProvidersRef.current,
        );
        if (!switchedTarget) {
          void api
            .setNativeAudioSwitchFeedback({
              audioEdition: currentAudio,
              errorMessage: "Couldn't switch audio for this episode",
            })
            .catch(() => {});
          return;
        }

        const currentSettings = useSettingsStore.getState().settings ?? DEFAULT_SETTINGS;
        switchedTarget.offlineDownloadId = buildOfflineByContentKey(
          useDownloadsStore.getState().downloads,
        ).get(`${switchedTarget.ott}:${switchedTarget.contentId}`);
        const req = buildPlayNativeRequest(switchedTarget, currentSettings, switchedTarget.offlineDownloadId, {
          preservePosition: true,
          reuseActivePlayer: true,
          providers: cachedAnimeProvidersRef.current,
        });
        await api.playNative(req);

        if (activePlaybackRef.current !== currentTarget) return;
        activePlaybackRef.current = switchedTarget;
        lastPlaybackTargetRef.current = switchedTarget;
        lastPositionMsRef.current = Math.max(0, Math.round(posMs));
        pendingAudioRef.current = targetAudio;
        useLibraryStore.getState().bumpProgressSync();
      } catch (err) {
        const msg = String(err);
        if (
          !msg.toLowerCase().includes("player closed") &&
          activePlaybackRef.current === currentTarget
        ) {
          const formatted = formatAnimePlaybackError(msg, {
            audio: targetAudio,
            epLabel: currentTarget.epLabel,
          });
          void api
            .setNativeAudioSwitchFeedback({
              audioEdition: currentAudio,
              errorMessage: formatted.headline,
            })
            .catch(() => {});
        }
      } finally {
        switchingNativeAudioRef.current = false;
      }
    },
    [],
  );

  const launchNativePlayback = useCallback(
    async (rawTarget: ActivePlaybackTarget) => {
      const seq = ++launchSeqRef.current;
      const currentSettings = useSettingsStore.getState().settings ?? DEFAULT_SETTINGS;
      setUpNextTarget(null);
      setAnimeRecovery(null);
      pendingUpNextSourceRef.current = null;
      handlingNoTokenRef.current = false;

      const isAnime = isAnimeOtt(rawTarget.ott);

      if (!rawTarget.offlineDownloadId && !downloadsLoadedRef.current) {
        await ensureDownloadsLoaded();
      }
      if (isAnime && cachedAnimeProvidersRef.current.length === 0) {
        const list = await api.listAnimeProviders().catch(() => []);
        if (Array.isArray(list) && list.length > 0) {
          cachedAnimeProvidersRef.current = list;
        }
      }
      if (launchSeqRef.current !== seq) return;

      const offlineMap = buildOfflineByContentKey(useDownloadsStore.getState().downloads);
      const effectiveOfflineId =
        rawTarget.offlineDownloadId ??
        offlineMap.get(`${rawTarget.ott}:${rawTarget.contentId}`);
      const target: ActivePlaybackTarget = effectiveOfflineId
        ? { ...rawTarget, offlineDownloadId: effectiveOfflineId }
        : rawTarget;

      const req = buildPlayNativeRequest(target, currentSettings, effectiveOfflineId, {
        providers: cachedAnimeProvidersRef.current,
      });
      const effectiveTarget: ActivePlaybackTarget =
        isAnime && target.animeProvider === undefined && req.provider
          ? { ...target, animeProvider: req.provider }
          : target;

      pendingAudioRef.current = null;
      activePlaybackRef.current = effectiveTarget;
      lastPlaybackTargetRef.current = effectiveTarget;
      lastPositionMsRef.current = Math.round((effectiveTarget.startSec || 0) * 1000);

      try {
        await api.playNative(req);
      } catch (err) {
        if (launchSeqRef.current !== seq) return;
        activePlaybackRef.current = null;
        const msg = String(err);
        if (!isAnime && msg.includes("NO_TOKEN")) {
          if (!handlingNoTokenRef.current) {
            handlingNoTokenRef.current = true;
            useAuthStore.getState().openOtp(() => {
              handlingNoTokenRef.current = false;
              void launchNativePlayback(effectiveTarget);
            });
          }
          return;
        }
        lastPlaybackTargetRef.current = null;
        if (effectiveOfflineId && /offline|missing on device|does not match/i.test(msg)) {
          void useDownloadsStore.getState().loadDownloads(api).catch(() => {});
        }
        if (isAnime) {
          openAnimeRecovery(
            effectiveOfflineId ? { ...effectiveTarget, offlineDownloadId: undefined } : effectiveTarget,
            msg,
            effectiveTarget.startSec,
          );
          return;
        }
        showToast(`Playback failed: ${msg}`);
      }
    },
    [ensureDownloadsLoaded, openAnimeRecovery, showToast],
  );

  const handlePlayHeroNow = useCallback(
    async (targetOtt: Ott, id: string) => {
      try {
        if (!downloadsLoadedRef.current) {
          await ensureDownloadsLoaded();
        }
        const offlineMap = buildOfflineByContentKey(useDownloadsStore.getState().downloads);
        const bundle = await api.getTitle(targetOtt, id);
        const { detail } = bundle;
        if (detail.type === "movie") {
          const prog = bundle.progress[detail.id];
          const startSec = prog ? resolveWatchProgressMs(prog).positionMs / 1000 : 0;
          await launchNativePlayback({
            ott: targetOtt,
            titleId: detail.id,
            contentId: detail.id,
            seasonId: "",
            title: detail.title,
            epLabel: "",
            epTitle: "",
            poster: detail.poster,
            backdrop: detail.backdrop || detail.poster,
            startSec,
            offlineDownloadId: offlineMap.get(`${targetOtt}:${detail.id}`),
            trackPref: bundle.trackPref,
            skipRange: bundle.skipRange,
          });
          return;
        }

        const isAnime = isAnimeOtt(targetOtt);
        const currentSettings = useSettingsStore.getState().settings ?? DEFAULT_SETTINGS;
        const animePrefs = isAnime ? resolveAnimePreferences(currentSettings) : null;
        let seasonId = pickInitialSeasonId(detail.seasons, bundle.progress, detail.seasonId);
        if (isAnime && seasonId && animePrefs && Object.keys(bundle.progress).length === 0) {
          seasonId = switchAnimeSeasonAudio(seasonId, animePrefs.audioEdition) ?? seasonId;
        }
        const matchedSeason = findSeasonForSelection(detail.seasons, seasonId);
        const selectedSeason = matchedSeason
          ? { ...matchedSeason, id: seasonId || matchedSeason.id }
          : null;
        const eps =
          seasonId === detail.seasonId && detail.episodes
            ? detail.episodes.items
            : seasonId
              ? (await api.getSeason(targetOtt, seasonId, 1)).items
              : [];

        const cta = await api.resolveSeriesPrimaryCta({
          ott: targetOtt,
          titleId: detail.id,
          selectedSeason,
          episodes: eps,
          defaultStillUrl: detail.backdrop || detail.poster,
        });

        if (cta) {
          await launchNativePlayback({
            ott: targetOtt,
            titleId: detail.id,
            contentId: cta.contentId,
            seasonId: cta.seasonId,
            title: detail.title,
            epLabel: `S${cta.seasonNum} E${cta.episodeNum}`,
            epTitle: cta.episodeTitle,
            poster: detail.poster,
            backdrop: cta.stillUrl || detail.backdrop || detail.poster,
            startSec: cta.startPositionMs / 1000,
            offlineDownloadId: offlineMap.get(`${targetOtt}:${cta.contentId}`),
            trackPref: bundle.trackPref,
            skipRange: bundle.skipRange,
            animeProvider: isAnime && animePrefs ? animePrefs.provider : undefined,
          });
        } else {
          openDetail(targetOtt, id);
        }
      } catch (e) {
        if (isAnimeOtt(targetOtt)) {
          const formatted = formatAnimePlaybackError(String(e));
          showToast(formatted.detail ? `${formatted.headline}: ${formatted.detail}` : formatted.headline);
        } else {
          showToast(`Failed to start playback: ${String(e)}`);
        }
      }
    },
    [ensureDownloadsLoaded, launchNativePlayback, openDetail, showToast],
  );

  const handleToggleHeroBookmark = useCallback(
    async (slide: Slide) => {
      try {
        const existing = useLibraryStore
          .getState()
          .watchlist.find((w) => w.ott === slide.ott && w.titleId === slide.id);
        if (existing) {
          const added = await api.toggleWatchlist(existing);
          await useLibraryStore.getState().refreshLibrary(api);
          showToast(added ? "Added to Watchlist" : "Removed from Watchlist");
          return;
        }
        const bundle = await api.getTitle(slide.ott, slide.id).catch(() => null);
        const detail = bundle?.detail;
        const added = await api.toggleWatchlist({
          ott: slide.ott,
          titleId: slide.id,
          kind: detail?.type ?? "movie",
          title: detail?.title?.trim() || slide.title?.trim() || "Saved Title",
          year: detail?.year ?? "",
          poster: detail?.poster || slide.img,
          backdrop: detail?.backdrop || slide.img,
          addedAt: Math.floor(Date.now() / 1000),
        });
        await useLibraryStore.getState().refreshLibrary(api);
        showToast(added ? "Added to Watchlist" : "Removed from Watchlist");
      } catch (e) {
        showToast(`Failed to update Watchlist: ${String(e)}`);
      }
    },
    [showToast],
  );

  // Show the Discord community invitation once per install/update when Home settles cleanly.
  const currentVersion = boot?.currentVersion ?? "";
  const updateBannerVisible = Boolean(
    !upNextTarget &&
      !animeRecovery &&
      activeTab !== "settings" &&
      updateInfo?.updateAvailable &&
      !updateBannerDismissed,
  );
  useEffect(() => {
    if (
      !currentVersion ||
      discordPromptEvaluatedRef.current ||
      activeTab !== "home" ||
      detailTarget ||
      otpOpen ||
      upNextTarget ||
      animeRecovery ||
      updateBannerVisible
    ) {
      return;
    }
    const timer = setTimeout(() => {
      if (discordPromptEvaluatedRef.current) return;
      discordPromptEvaluatedRef.current = true;
      if (shouldShowDiscordInvite(currentVersion)) {
        setDiscordInviteOpen(true);
      }
    }, 650);
    return () => clearTimeout(timer);
  }, [currentVersion, activeTab, detailTarget, otpOpen, upNextTarget, animeRecovery, updateBannerVisible]);

  // Handle cold-start and warm-start iOS Home Screen Widget deep-link actions
  const handleWidgetEnvelope = useCallback(
    (raw: unknown) => {
      const envelope = parseWidgetActionEnvelope(raw);
      if (!envelope) return;
      if (!widgetDeduperRef.current.claim(envelope.id)) return;
      void executeWidgetAction(envelope.action, {
        isRegular: () => isSplitDetailRef.current,
        getActiveTab: () => activeTabRef.current,
        setActiveTab,
        openDetail,
        closeDetail,
        getContinueWatching: () => useLibraryStore.getState().continueWatching,
        refreshLibrary: () => useLibraryStore.getState().refreshLibrary(api),
        ensureDownloadsLoaded,
        launchNativePlayback,
        playHeroNow: handlePlayHeroNow,
      });
    },
    [closeDetail, ensureDownloadsLoaded, handlePlayHeroNow, launchNativePlayback, openDetail],
  );

  const handleWidgetEnvelopeRef = useRef(handleWidgetEnvelope);
  handleWidgetEnvelopeRef.current = handleWidgetEnvelope;

  const bootReady = Boolean(boot);
  useEffect(() => {
    if (!bootReady) return;
    let disposed = false;
    let unlisten: (() => void) | null = null;

    const setup = async () => {
      let unsub: (() => void) | null = null;
      try {
        unsub = await api.listen<unknown>(WIDGET_ACTION_EVENT, (payload) => {
          if (!disposed) {
            handleWidgetEnvelopeRef.current(payload);
          }
        });
      } catch {
        return;
      }
      if (disposed) {
        unsub();
        return;
      }
      unlisten = unsub;

      try {
        const pending = await takePendingWidgetAction();
        if (!disposed && pending) {
          handleWidgetEnvelopeRef.current(pending);
        }
      } catch {
        // Ignore if widget action queue is unavailable in non-Tauri preview environments
      }
    };

    void setup();
    return () => {
      disposed = true;
      if (unlisten) unlisten();
    };
  }, [bootReady]);

  // Subscribe to core + native player events once on mount (including NO_TOKEN recovery & Up Next)
  useEffect(() => {
    const unlisteners: Array<() => void> = [];
    let disposed = false;

    const triggerNoTokenRecovery = () => {
      if (handlingNoTokenRef.current) return;
      handlingNoTokenRef.current = true;
      const resumeTarget = activePlaybackRef.current ?? lastPlaybackTargetRef.current;
      const resumeSec = Math.max(0, lastPositionMsRef.current / 1000);
      void api.closeNativePlayer().catch(() => {});
      useAuthStore.getState().openOtp(
        resumeTarget
          ? () => {
              handlingNoTokenRef.current = false;
              void launchNativePlayback({ ...resumeTarget, startSec: resumeSec });
            }
          : null,
      );
    };

    const register = async () => {
      const activeSubs = await registerListenersSafely(
        [
          api.listen<DownloadRecord>(MIRROR_EVENTS.DOWNLOAD_UPDATED, (rec) => {
            useDownloadsStore.getState().upsertDownload(rec);
          }),
          api.listen<unknown>(MIRROR_EVENTS.PROGRESS_UPDATED, async () => {
            useLibraryStore.getState().bumpProgressSync();
            await useLibraryStore.getState().refreshLibrary(api);
            const pending = pendingUpNextSourceRef.current;
            if (pending) {
              const cw = useLibraryStore.getState().continueWatching;
              const offlineMap = buildOfflineByContentKey(useDownloadsStore.getState().downloads);
              const next = resolveNextEpisodeAfterEnd(pending, cw, offlineMap);
              if (next) {
                pendingUpNextSourceRef.current = null;
                setUpNextTarget(next);
              }
            }
          }),
          api.listen<unknown>(MIRROR_EVENTS.PROXY_NO_TOKEN, () => {
            const activeTarget = activePlaybackRef.current ?? lastPlaybackTargetRef.current;
            if (activeTarget && isAnimeOtt(activeTarget.ott)) {
              return;
            }
            triggerNoTokenRecovery();
          }),
          api.listen<NativePlayerProgressEvent>(MIRROR_EVENTS.NATIVE_PLAYER_PROGRESS, (ev) => {
            const audio = pendingAudioRef.current;
            if (audio && (ev.playing || ev.reason === "ready") && activePlaybackRef.current) {
              pendingAudioRef.current = null;
              rememberAnimeAudioPreference(audio);
            }
            if (ev.positionMs > 0) {
              lastPositionMsRef.current = ev.positionMs;
            }
          }),
          api.listen<NativePlayerErrorEvent>(MIRROR_EVENTS.NATIVE_PLAYER_ERROR, (ev) => {
            pendingAudioRef.current = null;
            const activeTarget = activePlaybackRef.current ?? lastPlaybackTargetRef.current;
            if (activeTarget && isAnimeOtt(activeTarget.ott)) {
              const resumeSec = Math.max(0, lastPositionMsRef.current / 1000);
              activePlaybackRef.current = null;
              void api.closeNativePlayer().catch(() => {});
              openAnimeRecovery(
                activeTarget,
                ev.message || `Stream error${ev.statusCode ? ` (HTTP ${ev.statusCode})` : ""}`,
                resumeSec,
              );
              return;
            }
            if (ev.code === "NO_TOKEN" || ev.statusCode === 401 || ev.statusCode === 403) {
              triggerNoTokenRecovery();
            } else if (ev.message) {
              showToast(`Playback error: ${ev.message}`);
            }
          }),
          api.listen<unknown>(MIRROR_EVENTS.NATIVE_PLAYER_ENDED, async () => {
            const finished = activePlaybackRef.current ?? lastPlaybackTargetRef.current;
            activePlaybackRef.current = null;
            lastPlaybackTargetRef.current = null;
            void api.closeNativePlayer().catch(() => {});
            await useLibraryStore.getState().refreshLibrary(api);
            useLibraryStore.getState().bumpProgressSync();
            if (finished) {
              const cw = useLibraryStore.getState().continueWatching;
              const offlineMap = buildOfflineByContentKey(useDownloadsStore.getState().downloads);
              const next = resolveNextEpisodeAfterEnd(finished, cw, offlineMap);
              if (next) {
                pendingUpNextSourceRef.current = null;
                setUpNextTarget(next);
              } else {
                // Rust resolves Up Next asynchronously and emits `progress-updated` when ready.
                pendingUpNextSourceRef.current = finished;
              }
            }
          }),
          api.listen<NativePlayerClosedEvent>(MIRROR_EVENTS.NATIVE_PLAYER_CLOSED, (ev) => {
            if (ev && ev.positionMs > 0) {
              lastPositionMsRef.current = ev.positionMs;
            }
            activePlaybackRef.current = null;
            void useLibraryStore.getState().refreshLibrary(api);
            useLibraryStore.getState().bumpProgressSync();
          }),
          api.listen<NativePlayerAudioSwitchEvent>(MIRROR_EVENTS.NATIVE_PLAYER_AUDIO_SWITCH, (ev) => {
            void handleNativeAudioSwitch(ev);
          }),
        ],
        () => disposed,
      );
      unlisteners.push(...activeSubs);
    };

    void register();
    return () => {
      disposed = true;
      unlisteners.forEach((u) => u());
    };
  }, [handleNativeAudioSwitch, rememberAnimeAudioPreference, launchNativePlayback, openAnimeRecovery, showToast]);

  const handleSelectOtt = useCallback(
    (nextOtt: Ott) => {
      setOtt(nextOtt);
      void useCatalogStore.getState().loadHome(nextOtt, false, api);
    },
    [setOtt],
  );

  const handleEnqueueDownload = useCallback(
    async (req: EnqueueDownloadRequest) => {
      try {
        await useDownloadsStore.getState().enqueueDownload(req, api);
        const animeAudio = isAnimeOtt(req.ott) ? getAnimeAudioFromIds(req.contentId) : null;
        const suffix = [req.epLabel, animeAudio ? getAnimeAudioLabel(animeAudio, true) : ""]
          .filter(Boolean)
          .join(" · ");
        showToast(`Queued ${suffix ? `${req.title} ${suffix}` : req.title}`);
      } catch (err) {
        const msg = String(err);
        if (!isAnimeOtt(req.ott) && msg.includes("NO_TOKEN")) {
          useAuthStore.getState().openOtp(() => {
            void handleEnqueueDownload(req);
          });
          return;
        }
        showToast(msg);
      }
    },
    [showToast],
  );

  const handlePauseDownload = useCallback(
    async (id: string) => {
      try {
        await useDownloadsStore.getState().pauseDownload(id, api);
      } catch (err) {
        showToast(String(err));
      }
    },
    [showToast],
  );

  const handleResumeDownload = useCallback(
    async (id: string) => {
      try {
        await useDownloadsStore.getState().resumeDownload(id, api);
      } catch (err) {
        const dl = useDownloadsStore.getState().downloads.find((d) => d.id === id);
        if (!isAnimeOtt(dl?.ott) && String(err).includes("NO_TOKEN")) {
          useAuthStore.getState().openOtp(() => {
            void useDownloadsStore
              .getState()
              .resumeDownload(id, api)
              .catch((retryErr) => {
                showToast(String(retryErr));
              });
          });
        } else {
          showToast(String(err));
        }
      }
    },
    [showToast],
  );

  const handleCancelDownload = useCallback(
    async (id: string) => {
      try {
        await useDownloadsStore.getState().cancelDownload(id, api);
      } catch (err) {
        showToast(String(err));
      }
    },
    [showToast],
  );

  const handleDeleteDownload = useCallback(
    async (id: string) => {
      try {
        await useDownloadsStore.getState().deleteDownload(id, true, api);
        showToast("Download deleted");
      } catch (err) {
        showToast(String(err));
      }
    },
    [showToast],
  );

  const handleOtpSuccess = useCallback(
    (status: TokenStatus) => {
      const pending = useAuthStore.getState().completeOtp(status);
      handlingNoTokenRef.current = false;
      showToast("Playback verified");
      void useDownloadsStore
        .getState()
        .loadDownloads(api)
        .then(() => {
          downloadsLoadedRef.current = true;
        })
        .catch(() => {});
      if (pending) pending();
    },
    [showToast],
  );

  const downloadsSummary = useMemo(() => computeDownloadsSummary(downloads), [downloads]);

  if (!boot) {
    if (bootError) {
      return (
        <div className="h-full w-full flex flex-col items-center justify-center bg-[#08080a] text-[#f4f4f6] px-6 text-center pt-safe pb-safe pl-safe pr-safe">
          <div className="w-full max-w-[340px] rounded-2xl bg-[#111115] border border-white/[0.08] p-6 flex flex-col items-center gap-4">
            <MirrorLogo className="h-10 w-10" />
            <div className="space-y-1.5">
              <h1 className="font-display text-[18px] font-semibold text-[#f4f4f6]">
                Couldn’t start Mirror
              </h1>
              <p className="text-[13px] text-[#9b9ba8] break-words leading-relaxed">
                {bootError}
              </p>
            </div>
            <button
              type="button"
              onClick={() => setBootAttempt((n) => n + 1)}
              className="btn-press w-full min-h-[44px] px-5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[14px] font-semibold cursor-pointer"
            >
              Retry
            </button>
          </div>
        </div>
      );
    }
    return <SplashScreen ready={false} status="Starting Mirror…" />;
  }

  const detailNode = detailTarget ? (
    <TitleDetailView
      ott={detailTarget.ott}
      titleId={detailTarget.id}
      proxyBaseUrl={boot.proxyBaseUrl}
      settings={settings}
      capabilities={capabilities}
      downloads={downloads}
      progressSyncVersion={progressSyncVersion}
      onBack={closeDetail}
      onOpenTitle={openDetail}
      onPlay={(t) => void launchNativePlayback(t)}
      onEnqueueDownload={handleEnqueueDownload}
      onPauseDownload={handlePauseDownload}
      onResumeDownload={handleResumeDownload}
      onOpenOtp={() => useAuthStore.getState().openOtp(null)}
      onWatchlistChanged={() => void useLibraryStore.getState().refreshLibrary(api)}
      onProgressChanged={() => {
        useLibraryStore.getState().bumpProgressSync();
        void useLibraryStore.getState().refreshLibrary(api);
      }}
      onToast={showToast}
    />
  ) : null;

  const overlayDetail = !isSplitDetail ? detailNode : null;

  const tabView = (() => {
    switch (activeTab) {
      case "home":
        return (
          <HomeView
            ott={ott}
            onSelectOtt={handleSelectOtt}
            home={homes[ott] ?? null}
            loading={loadingHome}
            error={homeError}
            proxyBaseUrl={boot.proxyBaseUrl}
            continueWatching={continueWatching}
            watchlist={watchlist}
            discoverShelves={discoverShelves}
            isRegular={isRegular}
            onRefresh={async () => {
              await Promise.all([
                useCatalogStore.getState().loadHome(ott, true, api),
                useLibraryStore.getState().refreshLibrary(api),
                syncWidgets().catch(() => {}),
              ]);
              const refreshErr = useCatalogStore.getState().homeError;
              if (refreshErr && useCatalogStore.getState().homes[ott]) {
                showToast(`Refresh failed: ${refreshErr}`);
              }
            }}
            onOpenTitle={openDetail}
            onPrefetchTitle={(o, id) => void api.prefetchTitle(o, id)}
            onPlayTarget={(t) => void launchNativePlayback(t)}
            onPlayHeroNow={handlePlayHeroNow}
            onToggleHeroBookmark={handleToggleHeroBookmark}
            onRemoveContinueWatching={(o, id) =>
              void useLibraryStore
                .getState()
                .removeContinueWatching(o, id, api)
                .catch((err) => showToast(`Could not remove title: ${String(err)}`))
            }
          />
        );
      case "explore":
        return (
          <ExploreView
            proxyBaseUrl={boot.proxyBaseUrl}
            isRegular={isRegular}
            visible={!overlayDetail}
            stateRef={exploreStateRef}
            refreshNonce={exploreRefreshNonce}
            onOpenTitle={openDetail}
            onPrefetchTitle={(o, id) => void api.prefetchTitle(o, id)}
            onOpenSearch={() => {
              setActiveTab("search");
              if (!isSplitDetail) closeDetail();
            }}
          />
        );
      case "search":
        return (
          <SearchView
            proxyBaseUrl={boot.proxyBaseUrl}
            columns={searchColumns}
            onOpenTitle={openDetail}
          />
        );
      case "downloads":
        return (
          <DownloadsView
            downloads={downloads}
            continueWatching={continueWatching}
            proxyBaseUrl={boot.proxyBaseUrl}
            onPlayOffline={(t) => void launchNativePlayback(t)}
            onPause={(id) => void handlePauseDownload(id)}
            onResume={(id) => void handleResumeDownload(id)}
            onCancel={(id) => void handleCancelDownload(id)}
            onDelete={(id) => void handleDeleteDownload(id)}
            onOpenOtp={() => useAuthStore.getState().openOtp(null)}
            onBrowse={() => {
              setActiveTab("home");
              if (!isSplitDetail) closeDetail();
            }}
          />
        );
      case "settings":
        return (
          <SettingsView
            version={boot.currentVersion}
            settings={settings}
            capabilities={capabilities}
            tokenStatus={tokenStatus}
            cacheStats={cacheStats}
            downloadsBytes={downloadsSummary.totalBytes}
            updateInfo={updateInfo}
            checkingUpdate={checkingUpdate}
            updateError={updateError}
            onCheckUpdates={() => void handleCheckUpdates(false)}
            onOpenExternalUrl={(url, fallback) => void handleOpenExternalUrl(url, fallback)}
            onSaveSettings={async (next) => {
              await useSettingsStore.getState().saveSettings(next, api);
            }}
            onClearCaches={async () => {
              try {
                await useSettingsStore.getState().clearCaches(api);
                exploreStateRef.current = null;
                setExploreRefreshNonce((n) => n + 1);
                showToast("Caches cleared");
              } catch (err) {
                showToast(`Could not clear caches: ${String(err)}`);
              }
            }}
            onOpenOtp={() => useAuthStore.getState().openOtp(null)}
            discordInviteAvailable={Boolean(discordInviteUrl)}
            onOpenDiscord={() => setDiscordInviteOpen(true)}
            onToast={showToast}
          />
        );
    }
  })();

  return (
    <>
      <AppShell
        activeTab={activeTab}
        onSelectTab={(tab) => {
          setActiveTab(tab);
          if (tab === "downloads") {
            void useDownloadsStore
              .getState()
              .loadDownloads(api)
              .then(() => {
                downloadsLoadedRef.current = true;
              })
              .catch(() => {});
          }
          if (!isSplitDetail) closeDetail();
        }}
        isRegular={isRegular}
        activeDownloadsCount={downloadsSummary.activeQueue.length}
        hasToken={tokenStatus.hasToken}
        onOpenOtp={() => useAuthStore.getState().openOtp(null)}
        splitDetail={isSplitDetail ? detailNode : undefined}
      >
        <div className="relative h-full w-full overflow-hidden">
          <div
            className={
              overlayDetail ? "h-full w-full invisible pointer-events-none" : "h-full w-full"
            }
            aria-hidden={Boolean(overlayDetail) || undefined}
            inert={Boolean(overlayDetail) || undefined}
          >
            {tabView}
          </div>
          {overlayDetail && (
            <div className="absolute inset-0 z-10 bg-[#08080a] overflow-hidden">
              {overlayDetail}
            </div>
          )}
        </div>
      </AppShell>

      {!upNextTarget &&
        !animeRecovery &&
        activeTab !== "settings" &&
        updateInfo?.updateAvailable &&
        !updateBannerDismissed && (
          <UpdateBanner
            updateInfo={updateInfo}
            isRegular={isRegular}
            onOpenExternalUrl={(url, fallback) => void handleOpenExternalUrl(url, fallback)}
            onDismiss={() => useUpdaterStore.getState().dismissBanner()}
          />
        )}

      {animeRecovery && (
        <div
          className={`fixed inset-x-0 z-40 pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] flex justify-center pointer-events-none ${
            isRegular
              ? "bottom-[calc(16px+env(safe-area-inset-bottom,0px))]"
              : "bottom-[calc(64px+env(safe-area-inset-bottom,0px)+12px)]"
          }`}
        >
          <div
            role="alertdialog"
            aria-label="Anime stream recovery"
            className="pointer-events-auto surface-popover animate-modal w-full max-w-[460px] rounded-2xl p-4 space-y-3"
          >
            <div className="flex items-start justify-between gap-3">
              <div className="min-w-0 space-y-0.5">
                <div className="text-[11px] font-semibold uppercase tracking-[0.06em] text-[#e5a93b]">
                  {animeRecovery.headline}
                </div>
                <div className="text-[14px] font-semibold text-[#f4f4f6] truncate">
                  {animeRecovery.target.title}
                  {animeRecovery.target.epLabel ? ` · ${animeRecovery.target.epLabel}` : ""}
                </div>
                <p className="text-[12.5px] text-[#c8c8d2] leading-snug break-words">
                  {animeRecovery.detail}
                </p>
              </div>
              <button
                type="button"
                onClick={() => setAnimeRecovery(null)}
                aria-label="Dismiss error"
                className="btn-press shrink-0 min-h-[36px] min-w-[36px] rounded-lg bg-white/[0.06] text-[#9b9ba8] text-[13px] font-medium flex items-center justify-center cursor-pointer"
              >
                ×
              </button>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <button
                type="button"
                onClick={() => {
                  const { target, triedProviders } = animeRecovery;
                  void launchNativePlayback({
                    ...target,
                    animeProvider: "auto",
                    animeExcludeProviders: triedProviders.length > 0 ? triedProviders : undefined,
                  });
                }}
                className="btn-press min-h-[44px] px-3.5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold cursor-pointer"
              >
                {animeRecovery.triedProviders.length > 0 ? "Try another source" : "Retry"}
              </button>

              {animeRecovery.otherAudio && animeRecovery.canSwitchAudio && (
                <button
                  type="button"
                  onClick={() => {
                    const { target, otherAudio } = animeRecovery;
                    if (!otherAudio) return;
                    void launchNativePlayback({
                      ...target,
                      contentId: switchAnimeEpisodeAudio(target.contentId, otherAudio) ?? target.contentId,
                      seasonId: switchAnimeSeasonAudio(target.seasonId, otherAudio) ?? target.seasonId,
                      preservePosition: target.startSec > 0,
                      animeProvider: "auto",
                      animeExcludeProviders: undefined,
                    });
                  }}
                  className="btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.08] border border-white/[0.1] text-[#f4f4f6] text-[13px] font-medium cursor-pointer"
                >
                  Switch to {getAnimeAudioLabel(animeRecovery.otherAudio)}
                </button>
              )}
            </div>

            {animeRecovery.canSwitchProvider && animeRecovery.providers.length > 0 && (
              <div className="flex items-center gap-1.5 overflow-x-auto no-scrollbar pt-0.5">
                {animeRecovery.providers
                  .filter((p) => !animeRecovery.triedProviders.includes(p.name))
                  .slice(0, 8)
                  .map((p) => (
                    <button
                      key={p.name}
                      type="button"
                      onClick={() =>
                        void launchNativePlayback({
                          ...animeRecovery.target,
                          animeProvider: p.name,
                          animeExcludeProviders: undefined,
                        })
                      }
                      className="btn-press shrink-0 min-h-[36px] px-3 rounded-lg bg-[#17171d] border border-white/[0.08] text-[12px] text-[#d4d4dc] cursor-pointer"
                    >
                      {p.label}
                    </button>
                  ))}
              </div>
            )}
          </div>
        </div>
      )}

      {upNextTarget && (
        <UpNextBanner
          key={`${upNextTarget.ott}:${upNextTarget.contentId}`}
          nextTarget={upNextTarget}
          proxyBaseUrl={boot.proxyBaseUrl}
          autoNext={settings.autoNext}
          isRegular={isRegular}
          onPlayNow={(t) => void launchNativePlayback(t)}
          onDismiss={() => {
            pendingUpNextSourceRef.current = null;
            setUpNextTarget(null);
          }}
        />
      )}

      <OtpModal
        open={otpOpen}
        onClose={() => {
          handlingNoTokenRef.current = false;
          lastPlaybackTargetRef.current = null;
          useAuthStore.getState().closeOtp();
        }}
        onSuccess={handleOtpSuccess}
      />

      <DiscordInviteModal
        open={discordInviteOpen && !otpOpen}
        inviteUrl={discordInviteUrl}
        onJoinDiscord={handleJoinDiscord}
        onDismiss={handleDismissDiscordInvite}
        onToast={showToast}
      />

      {toast && (
        <div className="fixed inset-x-0 top-[calc(env(safe-area-inset-top,0px)+12px)] z-50 pl-[calc(env(safe-area-inset-left,0px)+16px)] pr-[calc(env(safe-area-inset-right,0px)+16px)] flex justify-center pointer-events-none">
          <div
            role="status"
            aria-live="polite"
            className="animate-popover pointer-events-auto px-4 py-2.5 rounded-2xl bg-[#1a1a22] border border-white/[0.14] text-[13px] text-[#f4f4f6] shadow-xl max-w-[440px] text-center"
          >
            <span className="line-clamp-2">{toast}</span>
          </div>
        </div>
      )}
    </>
  );
}
