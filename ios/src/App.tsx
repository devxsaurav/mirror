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
  isVegaOtt,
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
  type WatchlistItem,
} from "@mirror/client";
import { MirrorLogo, SplashScreen, type ExploreViewState } from "@mirror/ui";
import { api, registerListenersSafely } from "./api";
import {
  dismissCommunityCard,
  getValidDiscordInviteUrl,
  recordFinishedPlayback,
  shouldShowCommunityCard,
} from "./community";
import { AppShell } from "./components/AppShell";
import { DiscordInviteModal } from "./components/DiscordInviteModal";
import { DownloadsView } from "./components/DownloadsView";
import { EdgeSwipeBack } from "./components/EdgeSwipeBack";
import { ExploreView } from "./components/ExploreView";
import { HomeView } from "./components/HomeView";
import { OtpModal } from "./components/OtpModal";
import { SearchView } from "./components/SearchView";
import { SettingsView } from "./components/SettingsView";
import { TitleDetailView } from "./components/TitleDetailView";
import { UpdateBanner } from "./components/UpdateBanner";
import { UpNextBanner } from "./components/UpNextBanner";
import { WatchlistView } from "./components/WatchlistView";
import { buildOfflineByContentKey } from "./downloadState";
import { formatUserError } from "./errors";
import { useProfiles } from "./profiles/context";
import { HistoryView } from "./profiles/HistoryView";
import { useContinueWatching } from "./profiles/useContinueWatching";
import {
  buildAnimeAudioSwitchTarget,
  buildPlayNativeRequest,
  getPosterGridColumns,
  isRegularWidth,
  isSplitDetailWidth,
  resolveNextEpisodeAfterEnd,
  type MobileTab,
} from "./layout";
import { usePresence } from "./usePresence";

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

interface PlaybackRecovery {
  target: ActivePlaybackTarget;
  isAnime: boolean;
  headline: string;
  detail: string;
  rawError: string;
  canSwitchAudio: boolean;
  canSwitchProvider: boolean;
  triedProviders: string[];
  otherAudio: "sub" | "dub" | null;
  providers: AnimeProviderInfo[];
}

interface ToastState {
  message: string;
  action?: {
    label: string;
    onClick: () => void;
  };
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

  const { visible: continueWatching, remove: deferRemoval } = useContinueWatching();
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
  const [visitedTabs, setVisitedTabs] = useState<Set<MobileTab>>(() => new Set(["home"]));
  const [watchlistOpen, setWatchlistOpen] = useState(false);
  const [searchSeed, setSearchSeed] = useState<{ query: string; nonce: number } | null>(null);
  const [viewport, setViewport] = useState<{ width: number; height: number }>(() => ({
    width: typeof window !== "undefined" ? window.innerWidth : 390,
    height: typeof window !== "undefined" ? window.innerHeight : 844,
  }));
  const [isOnline, setIsOnline] = useState<boolean>(() =>
    typeof navigator === "undefined" ? true : navigator.onLine !== false,
  );
  const [bootError, setBootError] = useState<string | null>(null);
  const [showBootErrorDetails, setShowBootErrorDetails] = useState(false);
  const [bootAttempt, setBootAttempt] = useState(0);
  const [upNextTarget, setUpNextTarget] = useState<ActivePlaybackTarget | null>(null);
  const [playbackRecovery, setPlaybackRecovery] = useState<PlaybackRecovery | null>(null);
  const [showRecoveryDetails, setShowRecoveryDetails] = useState(false);
  const [toast, setToast] = useState<ToastState | null>(null);
  const [toastOpen, setToastOpen] = useState(false);
  const [discordInviteOpen, setDiscordInviteOpen] = useState(false);
  const [showCommunityCard, setShowCommunityCard] = useState<boolean>(() =>
    shouldShowCommunityCard(),
  );
  const [exploreRefreshNonce, setExploreRefreshNonce] = useState(0);
  const exploreStateRef = useRef<ExploreViewState | null>(null);
  const [historyOpen, setHistoryOpen] = useState(false);
  const historyRequest = useProfiles()?.historyRequest ?? 0;

  const discordInviteUrl = useMemo(() => getValidDiscordInviteUrl(), []);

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
  const activeTabRef = useRef<MobileTab>(activeTab);
  activeTabRef.current = activeTab;

  const isRegular = isRegularWidth(viewport.width, viewport.height);
  const isSplitDetail = isSplitDetailWidth(viewport.width, viewport.height);
  const searchColumns = getPosterGridColumns(
    viewport.width,
    isSplitDetail && Boolean(detailTarget),
    viewport.height,
  );

  const toastPresence = usePresence(toastOpen, 130);
  const recoveryPresence = usePresence(Boolean(playbackRecovery), 130);
  const upNextPresence = usePresence(Boolean(upNextTarget), 130);
  const lastRecoveryRef = useRef<PlaybackRecovery | null>(null);
  if (playbackRecovery) lastRecoveryRef.current = playbackRecovery;
  const lastUpNextRef = useRef<ActivePlaybackTarget | null>(null);
  if (upNextTarget) lastUpNextRef.current = upNextTarget;

  const clearDetails = useCatalogStore((s) => s.clearDetails);

  const selectTab = useCallback((tab: MobileTab) => {
    setActiveTab(tab);
    setVisitedTabs((prev) => {
      if (prev.has(tab)) return prev;
      const next = new Set(prev);
      next.add(tab);
      return next;
    });
  }, []);

  const showToast = useCallback(
    (msg: string, options?: { action?: { label: string; onClick: () => void }; durationMs?: number }) => {
      const duration = options?.durationMs ?? (options?.action ? 5000 : 2600);
      setToast({ message: msg, action: options?.action });
      setToastOpen(true);
      if (toastTimerRef.current) clearTimeout(toastTimerRef.current);
      toastTimerRef.current = setTimeout(() => {
        toastTimerRef.current = null;
        setToastOpen(false);
      }, duration);
    },
    [],
  );

  const dismissToast = useCallback(() => {
    if (toastTimerRef.current) {
      clearTimeout(toastTimerRef.current);
      toastTimerRef.current = null;
    }
    setToastOpen(false);
  }, []);

  useEffect(() => {
    const onResize = () => {
      setViewport({ width: window.innerWidth, height: window.innerHeight });
    };
    const onOnline = () => setIsOnline(true);
    const onOffline = () => setIsOnline(false);
    window.addEventListener("resize", onResize);
    window.addEventListener("orientationchange", onResize);
    window.addEventListener("online", onOnline);
    window.addEventListener("offline", onOffline);
    return () => {
      window.removeEventListener("resize", onResize);
      window.removeEventListener("orientationchange", onResize);
      window.removeEventListener("online", onOnline);
      window.removeEventListener("offline", onOffline);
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
          // Allow retry on next playback trigger if initial load fails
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
          showToast(`Mirror ${info.latestVersion} is ready`);
        } else if (!info.updateAvailable && !silent) {
          showToast(`Mirror ${info.currentVersion} is up to date`);
        }
      } else if (!silent) {
        const err = useUpdaterStore.getState().updateError;
        if (err) showToast(formatUserError(err, "Couldn't check for updates.").summary);
      }
    },
    [showToast],
  );

  const handleOpenExternalUrl = useCallback(
    async (url: string, fallbackMessage?: string) => {
      try {
        await api.openExternalUrl(url);
      } catch {
        showToast(fallbackMessage || "Couldn't open that link.");
      }
    },
    [showToast],
  );

  const handleJoinDiscord = useCallback(
    async (url: string): Promise<boolean> => {
      const valid = getValidDiscordInviteUrl(url);
      if (!valid) return false;
      try {
        await api.openExternalUrl(valid);
        return true;
      } catch {
        return false;
      }
    },
    [],
  );

  const handleDismissCommunityCard = useCallback(() => {
    dismissCommunityCard();
    setShowCommunityCard(false);
  }, []);

  useEffect(() => {
    if (!historyRequest) return;
    clearDetails();
    setWatchlistOpen(false);
    setHistoryOpen(true);
  }, [historyRequest, clearDetails]);

  // Bootstrap stores and capabilities
  useEffect(() => {
    let cancelled = false;
    setBootError(null);
    setShowBootErrorDetails(false);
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

  const openPlaybackRecovery = useCallback(
    (target: ActivePlaybackTarget, rawError: string, resumeSec?: number) => {
      const isAnime = isAnimeOtt(target.ott);
      const nextTarget: ActivePlaybackTarget =
        resumeSec !== undefined ? { ...target, startSec: Math.max(0, resumeSec) } : target;
      setShowRecoveryDetails(false);

      if (!isAnime) {
        setPlaybackRecovery({
          target: nextTarget,
          isAnime: false,
          headline: "Playback unavailable",
          detail: "This source isn't responding. Try again, or check another platform.",
          rawError,
          canSwitchAudio: false,
          canSwitchProvider: false,
          triedProviders: [],
          otherAudio: null,
          providers: [],
        });
        return;
      }

      const audio = getAnimeAudioFromIds(target.contentId, target.seasonId);
      const otherAudio: "sub" | "dub" | null =
        audio === "sub" ? "dub" : audio === "dub" ? "sub" : null;
      const triedSet = new Set<string>(target.animeExcludeProviders ?? []);
      if (target.animeProvider && target.animeProvider !== "auto") {
        triedSet.add(target.animeProvider);
      }
      const triedProviders = Array.from(triedSet);
      const formatted = formatAnimePlaybackError(rawError, {
        audio: audio ?? undefined,
        provider: target.animeProvider,
      });

      setPlaybackRecovery({
        target: nextTarget,
        isAnime: true,
        headline: formatted.headline,
        detail: formatted.detail,
        rawError,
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
          const filtered = audio
            ? filterAnimeProvidersForAudio(list, audio)
            : list.filter((p) => p.configured);
          setPlaybackRecovery((curr) =>
            curr && curr.isAnime && curr.target.contentId === nextTarget.contentId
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
        const req = buildPlayNativeRequest(
          switchedTarget,
          currentSettings,
          switchedTarget.offlineDownloadId,
          {
            preservePosition: true,
            reuseActivePlayer: true,
            providers: cachedAnimeProvidersRef.current,
          },
        );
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
      setPlaybackRecovery(null);
      pendingUpNextSourceRef.current = null;
      handlingNoTokenRef.current = false;

      if (isVegaOtt(rawTarget.ott)) {
        try {
          await api.openVegaPlay(rawTarget.contentId, rawTarget.title);
        } catch (err) {
          if (launchSeqRef.current === seq) {
            showToast(formatUserError(err, "Couldn't open the player. Try again.").summary);
          }
        }
        return;
      }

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
        openPlaybackRecovery(
          effectiveOfflineId ? { ...effectiveTarget, offlineDownloadId: undefined } : effectiveTarget,
          msg,
          effectiveTarget.startSec,
        );
      }
    },
    [ensureDownloadsLoaded, openPlaybackRecovery, showToast],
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
          showToast(formatUserError(e, "This source isn't responding. Try again.").summary);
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
          if (!added) {
            showToast("Removed from Watchlist", {
              action: {
                label: "Undo",
                onClick: () => {
                  void api
                    .addWatchlist(existing)
                    .then(() => useLibraryStore.getState().refreshLibrary(api))
                    .catch(() => showToast("Couldn't restore to Watchlist."));
                },
              },
            });
          } else {
            showToast("Added to Watchlist");
          }
          return;
        }
        const bundle = await api.getTitle(slide.ott, slide.id).catch(() => null);
        const detail = bundle?.detail;
        const title = detail?.title?.trim() || slide.title?.trim();
        if (!title) {
          showToast("Couldn’t save this. Try again.");
          return;
        }
        const added = await api.toggleWatchlist({
          ott: slide.ott,
          titleId: slide.id,
          kind: detail?.type ?? "movie",
          title,
          year: detail?.year ?? "",
          poster: detail?.poster || slide.img,
          backdrop: detail?.backdrop || slide.img,
          addedAt: Math.floor(Date.now() / 1000),
        });
        await useLibraryStore.getState().refreshLibrary(api);
        showToast(added ? "Added to Watchlist" : "Removed from Watchlist");
      } catch (e) {
        showToast(formatUserError(e, "Couldn't update Watchlist.").summary);
      }
    },
    [showToast],
  );

  const handleRemoveContinueWatching = useCallback(
    (targetOtt: Ott, titleId: string) => {
      const restore = deferRemoval(targetOtt, titleId, () => showToast("Couldn’t remove this title. Try again."));
      if (restore) showToast("Removed from Continue Watching", { action: { label: "Undo", onClick: restore } });
    },
    [deferRemoval, showToast],
  );

  const handleRemoveWatchlistItem = useCallback(
    (item: WatchlistItem) => {
      void api
        .toggleWatchlist(item)
        .then(async () => {
          await useLibraryStore.getState().refreshLibrary(api);
          showToast(`Removed ${item.title}`, {
            action: {
              label: "Undo",
              onClick: () => {
                void api
                  .addWatchlist(item)
                  .then(() => useLibraryStore.getState().refreshLibrary(api))
                  .catch(() => showToast("Couldn't restore to Watchlist."));
              },
            },
          });
        })
        .catch(() => showToast("Couldn't update Watchlist."));
    },
    [showToast],
  );

  const handleSearchOtherPlatforms = useCallback(
    (query: string) => {
      setPlaybackRecovery(null);
      clearDetails();
      setWatchlistOpen(false);
      setHistoryOpen(false);
      setSearchSeed({ query, nonce: Date.now() });
      selectTab("search");
    },
    [clearDetails, selectTab],
  );

  // Subscribe to core + native player events once on mount (including verification recovery & Up Next)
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
              openPlaybackRecovery(
                activeTarget,
                ev.message || `Stream error${ev.statusCode ? ` (HTTP ${ev.statusCode})` : ""}`,
                resumeSec,
              );
              return;
            }
            if (ev.code === "NO_TOKEN" || ev.statusCode === 401 || ev.statusCode === 403) {
              triggerNoTokenRecovery();
            } else if (activeTarget) {
              const resumeSec = Math.max(0, lastPositionMsRef.current / 1000);
              activePlaybackRef.current = null;
              void api.closeNativePlayer().catch(() => {});
              openPlaybackRecovery(
                activeTarget,
                ev.message || `Stream error${ev.statusCode ? ` (HTTP ${ev.statusCode})` : ""}`,
                resumeSec,
              );
            } else if (ev.message) {
              showToast(formatUserError(ev.message, "This source isn't responding. Try again.").summary);
            }
          }),
          api.listen<unknown>(MIRROR_EVENTS.NATIVE_PLAYER_ENDED, async () => {
            const finished = activePlaybackRef.current ?? lastPlaybackTargetRef.current;
            activePlaybackRef.current = null;
            lastPlaybackTargetRef.current = null;
            void api.closeNativePlayer().catch(() => {});
            if (finished) recordFinishedPlayback();
            setShowCommunityCard(shouldShowCommunityCard());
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
  }, [handleNativeAudioSwitch, rememberAnimeAudioPreference, launchNativePlayback, openPlaybackRecovery, showToast]);

  const handleSelectOtt = useCallback(
    (nextOtt: Ott) => {
      setOtt(nextOtt);
      void useCatalogStore.getState().loadHome(nextOtt, false, api);
    },
    [setOtt],
  );

  const handleEnqueueDownloads = useCallback(
    async (reqs: EnqueueDownloadRequest[]) => {
      const first = reqs[0];
      if (!first) return;
      try {
        if (reqs.length > 1) {
          const queued = await useDownloadsStore.getState().enqueueDownloadsBatch(reqs, api);
          showToast(
            queued.length > 0
              ? `Queued ${queued.length} ${queued.length === 1 ? "download" : "downloads"}`
              : "Everything is already downloaded or queued",
          );
          return;
        }
        await useDownloadsStore.getState().enqueueDownload(first, api);
        const animeAudio = isAnimeOtt(first.ott) ? getAnimeAudioFromIds(first.contentId) : null;
        const suffix = [first.epLabel, animeAudio ? getAnimeAudioLabel(animeAudio, true) : ""]
          .filter(Boolean)
          .join(" · ");
        showToast(`Queued ${suffix ? `${first.title} ${suffix}` : first.title}`);
      } catch (err) {
        const msg = String(err);
        if (!isAnimeOtt(first.ott) && msg.includes("NO_TOKEN")) {
          useAuthStore.getState().openOtp(() => {
            void handleEnqueueDownloads(reqs);
          });
          return;
        }
        showToast(formatUserError(msg, "Couldn't start download.").summary);
      }
    },
    [showToast],
  );

  const handlePauseDownload = useCallback(
    async (id: string) => {
      try {
        await useDownloadsStore.getState().pauseDownload(id, api);
      } catch (err) {
        showToast(formatUserError(err, "Couldn't pause download.").summary);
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
                showToast(formatUserError(retryErr, "Couldn't resume download.").summary);
              });
          });
        } else {
          showToast(formatUserError(err, "Couldn't resume download.").summary);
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
        showToast(formatUserError(err, "Couldn't cancel download.").summary);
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
        showToast(formatUserError(err, "Couldn't delete download.").summary);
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
  const bootFriendlyError = bootError
    ? formatUserError(bootError, "Mirror couldn't finish starting.")
    : null;

  if (!boot && bootError && bootFriendlyError) {
    return (
      <div className="h-full w-full flex flex-col items-center justify-center bg-[#08080a] text-[#f4f4f6] px-6 text-center pt-safe pb-safe pl-safe pr-safe">
        <div className="w-full max-w-[340px] rounded-2xl bg-[#111115] border border-white/[0.08] p-6 flex flex-col items-center gap-4">
          <MirrorLogo className="h-10 w-10" />
          <div className="space-y-1.5 w-full">
            <h1 className="font-display text-[18px] font-semibold text-[#f4f4f6]">
              Couldn’t start Mirror
            </h1>
            <p className="text-[13.5px] text-[#9b9ba8] leading-relaxed">
              {bootFriendlyError.summary}
            </p>
            {bootFriendlyError.detail && (
              <div className="pt-1">
                <button
                  type="button"
                  onClick={() => setShowBootErrorDetails((v) => !v)}
                  className="text-[12px] text-[#9b9ba8] underline underline-offset-2 cursor-pointer"
                >
                  {showBootErrorDetails ? "Hide details" : "Show details"}
                </button>
                {showBootErrorDetails && (
                  <p className="mt-1.5 rounded-lg bg-[#08080a] border border-white/[0.08] p-2.5 text-[11.5px] text-[#9b9ba8] break-words text-left">
                    {bootFriendlyError.detail}
                  </p>
                )}
              </div>
            )}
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

  const detailNode = boot && detailTarget ? (
    <TitleDetailView
      key={`${detailTarget.ott}:${detailTarget.id}`}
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
      onEnqueueDownloads={handleEnqueueDownloads}
      onPauseDownload={handlePauseDownload}
      onResumeDownload={handleResumeDownload}
      onOpenOtp={() => useAuthStore.getState().openOtp(null)}
      onWatchlistChanged={(added) => {
        const item = watchlist.find((entry) => entry.ott === detailTarget.ott && entry.titleId === detailTarget.id);
        void useLibraryStore.getState().refreshLibrary(api);
        if (added || !item) return;
        showToast("Removed from Watchlist", { action: {
          label: "Undo",
          onClick: () => {
            void api.addWatchlist(item)
              .then(() => useLibraryStore.getState().refreshLibrary(api))
              .catch(() => showToast("Couldn’t restore this title. Try adding it again."));
          },
        } });
      }}
      onProgressChanged={() => {
        useLibraryStore.getState().bumpProgressSync();
        void useLibraryStore.getState().refreshLibrary(api);
      }}
      onToast={showToast}
    />
  ) : null;

  const overlayDetail = !isSplitDetail ? detailNode : null;
  const tabHidden = Boolean(overlayDetail || watchlistOpen || historyOpen);
  const recovery = playbackRecovery ?? lastRecoveryRef.current;
  const activeUpNext = upNextTarget ?? lastUpNextRef.current;

  return (
    <>
      {boot && (
        <AppShell
          activeTab={activeTab}
          onSelectTab={(tab) => {
            selectTab(tab);
            setWatchlistOpen(false);
            setHistoryOpen(false);
            clearDetails();
            if (tab === "downloads") {
              void useDownloadsStore
                .getState()
                .loadDownloads(api)
                .then(() => {
                  downloadsLoadedRef.current = true;
                })
                .catch(() => {});
            }
          }}
          isRegular={isRegular}
          activeDownloadsCount={downloadsSummary.activeQueue.length}
          hasToken={tokenStatus.hasToken}
          onOpenOtp={() => useAuthStore.getState().openOtp(null)}
          splitDetail={isSplitDetail ? detailNode : undefined}
        >
          <div className="relative h-full w-full overflow-hidden">
            {/* Keep every visited tab mounted so scroll, search query, and filters survive navigation. */}
            <div
              className="relative h-full w-full"
              aria-hidden={tabHidden || undefined}
              inert={tabHidden || undefined}
            >
              {visitedTabs.has("home") && (
                <div
                  className={
                    activeTab === "home"
                      ? "absolute inset-0 z-[1] animate-ios-tab"
                      : "absolute inset-0 z-0 invisible pointer-events-none"
                  }
                  aria-hidden={activeTab !== "home" || undefined}
                  inert={activeTab !== "home" || undefined}
                >
                  <HomeView
                    ott={ott}
                    onSelectOtt={handleSelectOtt}
                    home={homes[ott] ?? null}
                    loading={loadingHome}
                    error={homeError}
                    isOnline={isOnline}
                    proxyBaseUrl={boot.proxyBaseUrl}
                    continueWatching={continueWatching}
                    watchlist={watchlist}
                    discoverShelves={discoverShelves}
                    isRegular={isRegular}
                    showCommunityCard={showCommunityCard}
                    discordInviteAvailable={Boolean(discordInviteUrl)}
                    onOpenCommunity={() => setDiscordInviteOpen(true)}
                    onJoinDiscord={() => {
                      if (!discordInviteUrl) return;
                      void handleJoinDiscord(discordInviteUrl).then((ok) => {
                        if (!ok) showToast("Couldn't open Discord right now.");
                      });
                    }}
                    onDismissCommunityCard={handleDismissCommunityCard}
                    onOpenDownloads={() => {
                      selectTab("downloads");
                      setWatchlistOpen(false);
                      clearDetails();
                    }}
                    onOpenWatchlist={() => setWatchlistOpen(true)}
                    onRefresh={async () => {
                      await Promise.all([
                        useCatalogStore.getState().loadHome(ott, true, api),
                        useLibraryStore.getState().refreshLibrary(api),
                      ]);
                      const refreshErr = useCatalogStore.getState().homeError;
                      if (refreshErr && useCatalogStore.getState().homes[ott]) {
                        showToast(formatUserError(refreshErr, "Couldn't refresh right now.").summary);
                      }
                    }}
                    onOpenTitle={openDetail}
                    onPrefetchTitle={(o, id) => void api.prefetchTitle(o, id)}
                    onPlayTarget={(t) => void launchNativePlayback(t)}
                    onPlayHeroNow={handlePlayHeroNow}
                    onToggleHeroBookmark={handleToggleHeroBookmark}
                    onRemoveContinueWatching={handleRemoveContinueWatching}
                  />
                </div>
              )}

              {visitedTabs.has("explore") && (
                <div
                  className={
                    activeTab === "explore"
                      ? "absolute inset-0 z-[1] animate-ios-tab"
                      : "absolute inset-0 z-0 invisible pointer-events-none"
                  }
                  aria-hidden={activeTab !== "explore" || undefined}
                  inert={activeTab !== "explore" || undefined}
                >
                  <ExploreView
                    proxyBaseUrl={boot.proxyBaseUrl}
                    isRegular={isRegular}
                    visible={activeTab === "explore" && !tabHidden}
                    stateRef={exploreStateRef}
                    refreshNonce={exploreRefreshNonce}
                    onOpenTitle={openDetail}
                    onPrefetchTitle={(o, id) => void api.prefetchTitle(o, id)}
                    onOpenSearch={() => {
                      selectTab("search");
                      setWatchlistOpen(false);
                      clearDetails();
                    }}
                  />
                </div>
              )}

              {visitedTabs.has("search") && (
                <div
                  className={
                    activeTab === "search"
                      ? "absolute inset-0 z-[1] animate-ios-tab"
                      : "absolute inset-0 z-0 invisible pointer-events-none"
                  }
                  aria-hidden={activeTab !== "search" || undefined}
                  inert={activeTab !== "search" || undefined}
                >
                  <SearchView
                    proxyBaseUrl={boot.proxyBaseUrl}
                    columns={searchColumns}
                    querySeed={searchSeed}
                    onOpenTitle={openDetail}
                  />
                </div>
              )}

              {visitedTabs.has("downloads") && (
                <div
                  className={
                    activeTab === "downloads"
                      ? "absolute inset-0 z-[1] animate-ios-tab"
                      : "absolute inset-0 z-0 invisible pointer-events-none"
                  }
                  aria-hidden={activeTab !== "downloads" || undefined}
                  inert={activeTab !== "downloads" || undefined}
                >
                  <DownloadsView
                    downloads={downloads}
                    continueWatching={continueWatching}
                    proxyBaseUrl={boot.proxyBaseUrl}
                    onPlayOffline={(t) => void launchNativePlayback(t)}
                    onPause={(id) => void handlePauseDownload(id)}
                    onResume={(id) => void handleResumeDownload(id)}
                    onCancel={(id) => void handleCancelDownload(id)}
                    onDelete={(id) => void handleDeleteDownload(id)}
                    onPrioritize={(id) => {
                      void api
                        .prioritizeDownload(id)
                        .then((moved) => showToast(moved ? "Next in line" : "This download has already started"))
                        .catch(() => {});
                    }}
                    onRedownload={(id) => {
                      void api
                        .redownload(id)
                        .then((rec) => useDownloadsStore.getState().upsertDownload(rec))
                        .catch((e) =>
                          showToast(formatUserError(e, "Couldn't start download.").summary),
                        );
                    }}
                    onOpenOtp={() => useAuthStore.getState().openOtp(null)}
                    onBrowse={() => {
                      selectTab("home");
                      setWatchlistOpen(false);
                      clearDetails();
                    }}
                  />
                </div>
              )}

              {visitedTabs.has("settings") && (
                <div
                  className={
                    activeTab === "settings"
                      ? "absolute inset-0 z-[1] animate-ios-tab"
                      : "absolute inset-0 z-0 invisible pointer-events-none"
                  }
                  aria-hidden={activeTab !== "settings" || undefined}
                  inert={activeTab !== "settings" || undefined}
                >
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
                        showToast(formatUserError(err, "Couldn't clear caches.").summary);
                      }
                    }}
                    onOpenOtp={() => useAuthStore.getState().openOtp(null)}
                    discordInviteAvailable={Boolean(discordInviteUrl)}
                    onOpenDiscord={() => setDiscordInviteOpen(true)}
                    onToast={showToast}
                  />
                </div>
              )}
            </div>

            {watchlistOpen && (
              <EdgeSwipeBack
                hidden={Boolean(overlayDetail)}
                onBack={() => setWatchlistOpen(false)}
                className="absolute inset-0 z-10 bg-[#08080a] overflow-hidden"
              >
                <WatchlistView
                  items={watchlist}
                  proxyBaseUrl={boot.proxyBaseUrl}
                  columns={searchColumns}
                  onBack={() => setWatchlistOpen(false)}
                  onOpenTitle={openDetail}
                  onRemoveItem={handleRemoveWatchlistItem}
                  onBrowseHome={() => {
                    setWatchlistOpen(false);
                    selectTab("home");
                  }}
                />
              </EdgeSwipeBack>
            )}

            {historyOpen && (
              <EdgeSwipeBack
                hidden={Boolean(overlayDetail)}
                onBack={() => setHistoryOpen(false)}
                className="absolute inset-0 z-10 bg-[#08080a] overflow-hidden"
              >
                <HistoryView
                  proxyBaseUrl={boot.proxyBaseUrl}
                  onBack={() => setHistoryOpen(false)}
                  onOpenTitle={openDetail}
                />
              </EdgeSwipeBack>
            )}

            {overlayDetail && (
              <EdgeSwipeBack
                onBack={closeDetail}
                className="absolute inset-0 z-20 bg-[#08080a] overflow-hidden"
              >
                {overlayDetail}
              </EdgeSwipeBack>
            )}
          </div>
        </AppShell>
      )}

      {boot &&
        !upNextTarget &&
        !playbackRecovery &&
        activeTab !== "settings" &&
        updateInfo?.updateAvailable &&
        !updateBannerDismissed && (
          <UpdateBanner
            updateInfo={updateInfo}
            isRegular={isRegular}
            onOpenExternalUrl={(url, fallback) => void handleOpenExternalUrl(url, fallback)}
            onToast={(msg) => showToast(msg)}
            onDismiss={() => useUpdaterStore.getState().dismissBanner()}
          />
        )}

      {recoveryPresence.shouldRender && recovery && (
        <div
          className={`fixed inset-x-0 z-40 pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] flex justify-center pointer-events-none ${
            isRegular
              ? "bottom-[calc(16px+env(safe-area-inset-bottom,0px))]"
              : "bottom-[calc(64px+env(safe-area-inset-bottom,0px)+12px)]"
          }`}
        >
          <div
            role="alertdialog"
            aria-label="Playback recovery"
            className={`pointer-events-auto surface-popover w-full max-w-[460px] rounded-2xl p-4 space-y-3 ${
              recoveryPresence.exiting ? "animate-modal-out" : "animate-modal"
            }`}
          >
            <div className="flex items-start justify-between gap-3">
              <div className="min-w-0 space-y-0.5">
                <div className="text-[12px] font-semibold text-[#e5a93b]">
                  {recovery.headline}
                </div>
                <div className="text-[14px] font-semibold text-[#f4f4f6] truncate">
                  {recovery.target.title}
                  {recovery.target.epLabel ? ` · ${recovery.target.epLabel}` : ""}
                </div>
                <p className="text-[13px] text-[#c8c8d2] leading-snug break-words">
                  {recovery.detail}
                </p>
              </div>
              <button
                type="button"
                onClick={() => setPlaybackRecovery(null)}
                aria-label="Close recovery dialog"
                className="btn-press shrink-0 min-h-[36px] min-w-[36px] rounded-lg bg-white/[0.06] text-[#9b9ba8] text-[15px] font-medium flex items-center justify-center cursor-pointer"
              >
                ×
              </button>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <button
                type="button"
                onClick={() => {
                  const { target, isAnime, triedProviders } = recovery;
                  void launchNativePlayback(
                    isAnime
                      ? {
                          ...target,
                          animeProvider: "auto",
                          animeExcludeProviders:
                            triedProviders.length > 0 ? triedProviders : undefined,
                        }
                      : target,
                  );
                }}
                className="btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold cursor-pointer"
              >
                {recovery.isAnime && recovery.triedProviders.length > 0
                  ? "Try another source"
                  : "Try again"}
              </button>

              <button
                type="button"
                onClick={() => handleSearchOtherPlatforms(recovery.target.title)}
                className="btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.08] border border-white/[0.1] text-[#f4f4f6] text-[13px] font-medium cursor-pointer"
              >
                Search other platforms
              </button>

              {recovery.isAnime && recovery.otherAudio && recovery.canSwitchAudio && (
                <button
                  type="button"
                  onClick={() => {
                    const { target, otherAudio } = recovery;
                    if (!otherAudio) return;
                    void launchNativePlayback({
                      ...target,
                      contentId:
                        switchAnimeEpisodeAudio(target.contentId, otherAudio) ?? target.contentId,
                      seasonId:
                        switchAnimeSeasonAudio(target.seasonId, otherAudio) ?? target.seasonId,
                      preservePosition: target.startSec > 0,
                      animeProvider: "auto",
                      animeExcludeProviders: undefined,
                    });
                  }}
                  className="btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.08] border border-white/[0.1] text-[#f4f4f6] text-[13px] font-medium cursor-pointer"
                >
                  Switch to {getAnimeAudioLabel(recovery.otherAudio)}
                </button>
              )}

              <button
                type="button"
                onClick={() => setPlaybackRecovery(null)}
                className="btn-press min-h-[44px] px-3 rounded-xl text-[#9b9ba8] text-[13px] font-medium cursor-pointer"
              >
                Back
              </button>
            </div>

            {recovery.isAnime && recovery.canSwitchProvider && recovery.providers.length > 0 && (
              <div className="flex items-center gap-1.5 overflow-x-auto no-scrollbar pt-0.5">
                {recovery.providers
                  .filter((p) => !recovery.triedProviders.includes(p.name))
                  .slice(0, 8)
                  .map((p) => (
                    <button
                      key={p.name}
                      type="button"
                      onClick={() =>
                        void launchNativePlayback({
                          ...recovery.target,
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

            {recovery.rawError && (
              <div className="pt-0.5">
                <button
                  type="button"
                  onClick={() => setShowRecoveryDetails((v) => !v)}
                  className="text-[12px] text-[#9b9ba8] underline underline-offset-2 cursor-pointer"
                >
                  {showRecoveryDetails ? "Hide details" : "Show details"}
                </button>
                {showRecoveryDetails && (
                  <p className="mt-1.5 rounded-lg bg-[#08080a] border border-white/[0.08] p-2.5 text-[11.5px] text-[#9b9ba8] break-words">
                    {recovery.rawError}
                  </p>
                )}
              </div>
            )}
          </div>
        </div>
      )}

      {boot && upNextPresence.shouldRender && activeUpNext && (
        <UpNextBanner
          key={`${activeUpNext.ott}:${activeUpNext.contentId}`}
          nextTarget={activeUpNext}
          proxyBaseUrl={boot.proxyBaseUrl}
          autoNext={settings.autoNext}
          isRegular={isRegular}
          exiting={upNextPresence.exiting}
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
        onDismiss={() => setDiscordInviteOpen(false)}
        onToast={showToast}
      />

      {toastPresence.shouldRender && toast && (
        <div className="fixed inset-x-0 top-[calc(env(safe-area-inset-top,0px)+12px)] z-50 pl-[calc(env(safe-area-inset-left,0px)+16px)] pr-[calc(env(safe-area-inset-right,0px)+16px)] flex justify-center pointer-events-none">
          <div
            role="status"
            aria-live="polite"
            className={`pointer-events-auto px-4 py-2 rounded-2xl bg-[#1a1a22] border border-white/[0.14] text-[13px] text-[#f4f4f6] shadow-xl max-w-[440px] flex items-center gap-3 ${
              toastPresence.exiting ? "animate-toast-out" : "animate-popover"
            }`}
          >
            <span className="line-clamp-2">{toast.message}</span>
            {toast.action && (
              <button
                type="button"
                onClick={() => {
                  const act = toast.action;
                  dismissToast();
                  act?.onClick();
                }}
                className="btn-press shrink-0 min-h-[32px] px-2.5 rounded-lg bg-[#f4f4f6] text-[#08080a] text-[12px] font-semibold cursor-pointer"
              >
                {toast.action.label}
              </button>
            )}
          </div>
        </div>
      )}

      {/* SplashScreen owns the minimum display time and unmounts after its exit. */}
      {!bootError && (
        <SplashScreen ready={Boolean(boot)} status="Starting Mirror…" />
      )}
    </>
  );
}
