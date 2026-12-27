import { useContinueWatching } from "@mirror/ui";
import { viewerError } from "./viewerError";
import { useDiscordPresence } from "./discord";
import { lazy, Suspense, useCallback, useEffect, useRef, useState } from "react";
import { RefreshCw } from "lucide-react";
import {
  buildContinueWatchingTarget,
  DEFAULT_API_CONFIG,
  findSeasonForSelection,
  formatAnimePlaybackError,
  getAnimeAudioFromIds,
  isAnimeOtt,
  isVegaOtt,
  isWatchProgressCompleted,
  parseEpisodeLabelNumbers,
  patchAnimePreferencesInSettings,
  resolveAnimePreferences,
  resolveSeasonEditionId,
  resolveWatchProgressMs,
  useAuthStore,
  useCastStore,
  useCatalogStore,
  useDownloadsStore,
  useLibraryStore,
  useSettingsStore,
  useUpdaterStore,
  type AnimeAudioEdition,
} from "@mirror/client";
import { type ExploreViewState } from "@mirror/ui";
import pkg from "../package.json";
import { api, buildCastPlayRequest } from "./api";
import { CastMiniBar, isCastStatusActive, isCastStatusError } from "./components/CastMiniBar";
import { DiscoverView } from "./components/DiscoverView";
import { DownloadsView } from "./components/DownloadsView";
import { ExploreView } from "./components/ExploreView";
import { HistoryView } from "./components/HistoryView";
import { OtpModal } from "./components/OtpModal";
import { SearchPalette, SearchView } from "./components/SearchView";
import { SettingsView } from "./components/SettingsView";
import { MpvLiveStatus, NavTab, Sidebar } from "./components/Sidebar";
import { TitleDetailView } from "./components/TitleDetailView";
import { TvRemoteDrawer } from "./components/TvRemoteDrawer";
import { UpdateBanners } from "./components/UpdateBanners";
import { resolveAnimeProviderRequest } from "./components/videoPlayerAnime";
import { WatchlistView } from "./components/WatchlistView";
import {
  readSavedSidebarCollapsed,
  useDesktopEvents,
  useDesktopShortcuts,
  useOsMediaMirror,
  useWindowFullscreen,
  useWindowZoom,
  writeSavedSidebarCollapsed,
} from "./hooks/useDesktopShell";
import { useViewer } from "./profiles/context";
import type {
  ActivePlaybackTarget,
  AppSettings,
  CastPlayRequest,
  CastSnapshot,
  Ott,
  PlaybackSession,
  WatchProgress,
} from "./types";

const VideoPlayer = lazy(() =>
  import("./components/VideoPlayer").then((m) => ({ default: m.VideoPlayer })),
);

const EMPTY_CAST_SNAPSHOT: CastSnapshot = {
  savedTvs: [],
  activeTv: null,
  discoveredTvs: [],
  status: {
    state: "idle",
    ott: "",
    titleId: "",
    contentId: "",
    title: "",
    episodeLabel: "",
    isSeries: false,
    seasonId: "",
    seasonNum: 0,
    episodeNum: 0,
    episodeTitle: "",
    positionMs: 0,
    durationMs: 0,
    hasNext: false,
    poster: "",
    backdrop: "",
    errorMessage: "",
    maxHeight: 0,
    audioTracks: [],
    subtitleTracks: [],
    activeSubtitleId: "",
  },
  reachable: false,
  isScanning: false,
  subnetScanProgress: null,
  lastSubnetScanFound: null,
  tokenSyncState: "idle",
};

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

export function App() {
  // Shared domain stores (@mirror/client)
  const boot = useSettingsStore((s) => s.boot);
  const settings = useSettingsStore((s) => s.settings) ?? DEFAULT_SETTINGS;
  const cacheStats = useSettingsStore((s) => s.cacheStats);
  const depProgress = useSettingsStore((s) => s.depProgress);

  const ott = useCatalogStore((s) => s.ott);
  const detailTarget = useCatalogStore((s) => s.detailTarget);
  const setOtt = useCatalogStore((s) => s.setOtt);
  const openDetail = useCatalogStore((s) => s.openDetail);
  const clearDetails = useCatalogStore((s) => s.clearDetails);
  const closeDetail = useCatalogStore((s) => s.closeDetail);

  const { visible: continueWatching, remove: deferRemoval, flush: flushRemovals } = useContinueWatching();
  const watchlist = useLibraryStore((s) => s.watchlist);
  const progressSyncVersion = useLibraryStore((s) => s.progressSyncVersion);

  const downloads = useDownloadsStore((s) => s.downloads);

  const tokenStatus = useAuthStore((s) => s.tokenStatus);
  const otpOpen = useAuthStore((s) => s.otpOpen);

  const updateInfo = useUpdaterStore((s) => s.updateInfo);
  const checkingUpdate = useUpdaterStore((s) => s.checkingUpdate);
  const updateProgress = useUpdaterStore((s) => s.updateProgress);
  const installedUpdate = useUpdaterStore((s) => s.installedUpdate);
  const restartingForUpdate = useUpdaterStore((s) => s.restartingForUpdate);
  const updateError = useUpdaterStore((s) => s.updateError);
  const updateBannerDismissed = useUpdaterStore((s) => s.updateBannerDismissed);

  const castSnapshot = useCastStore((s) => s.castSnapshot) ?? EMPTY_CAST_SNAPSHOT;
  const castDrawerOpen = useCastStore((s) => s.castDrawerOpen);
  const pendingCastPlay = useCastStore((s) => s.pendingCastPlay);
  const castDrawerError = useCastStore((s) => s.castDrawerError);
  const castingContentId = useCastStore((s) => s.castingContentId);

  // Desktop-only UI shell state
  const [nav, setNav] = useState<NavTab>("discover");
  const [compact, setCompact] = useState(() => window.innerWidth < 900);
  useEffect(() => {
    const resize = () => setCompact(window.innerWidth < 900);
    window.addEventListener("resize", resize);
    return () => window.removeEventListener("resize", resize);
  }, []);
  const [sidebarCollapsed, setSidebarCollapsed] = useState<boolean>(readSavedSidebarCollapsed);
  const [mpvStatus, setMpvStatus] = useState<MpvLiveStatus | null>(null);
  useDiscordPresence(mpvStatus, castSnapshot);
  const viewer = useViewer();
  useEffect(() => viewer.registerFlush(flushRemovals), [viewer, flushRemovals]);
  const [isOffline, setIsOffline] = useState<boolean>(
    typeof navigator !== "undefined" ? !navigator.onLine : false,
  );
  const [checkingOnline, setCheckingOnline] = useState(false);
  const [bootError, setBootError] = useState<string | null>(null);
  const [retryingBoot, setRetryingBoot] = useState(false);
  const [restartPromptDismissed, setRestartPromptDismissed] = useState(false);
  const [searchSeed, setSearchSeed] = useState("");
  const [searchOpen, setSearchOpen] = useState(false);
  useEffect(() => { if (!searchOpen) setSearchSeed(""); }, [searchOpen]);
  const [discoveryPreviewOpen, setDiscoveryPreviewOpen] = useState(false);
  const [exploreRefreshNonce, setExploreRefreshNonce] = useState(0);
  const exploreStateRef = useRef<ExploreViewState | null>(null);
  const [activePlayback, setActivePlayback] = useState<{
    target: ActivePlaybackTarget;
    session: PlaybackSession | null;
    initialError?: string | null;
  } | null>(null);

  const playing = Boolean(activePlayback) || Boolean(mpvStatus?.running);
  useEffect(() => viewer.setPlaybackActive(playing), [viewer, playing]);

  const castFromPlayerRef = useRef(false);
  const reopenDrawerAfterOtpRef = useRef(false);
  const toastTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  const [undo, setUndo] = useState<{ label: string; restore: () => Promise<unknown> } | null>(null);
  useEffect(() => {
    if (!undo) return;
    const timer = window.setTimeout(() => setUndo(null), 5000);
    return () => window.clearTimeout(timer);
  }, [undo]);

  const showToast = useCallback((msg: string) => {
    setToast(msg);
    if (toastTimerRef.current) clearTimeout(toastTimerRef.current);
    toastTimerRef.current = setTimeout(() => {
      toastTimerRef.current = null;
      setToast(null);
    }, 2600);
  }, []);

  useEffect(() => {
    return () => {
      if (toastTimerRef.current) clearTimeout(toastTimerRef.current);
    };
  }, []);

  const isMac =
    boot?.dependencies.platform === "macos" ||
    (!boot &&
      typeof navigator !== "undefined" &&
      /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent));
  const isWindowFullscreen = useWindowFullscreen(isMac);

  const handleOpenSettingsTab = useCallback(() => {
    if (activePlayback) return;
    setSearchOpen(false);
    useCastStore.getState().closeCastDrawer();
    setActivePlayback(null);
    clearDetails();
    setNav("settings");
  }, [activePlayback, clearDetails]);

  const { zoom, applyZoom } = useWindowZoom(showToast);
  useDesktopEvents(showToast, setMpvStatus, handleOpenSettingsTab);
  useOsMediaMirror(Boolean(activePlayback), castSnapshot);

  const refreshLibraryAndDownloads = useCallback(async () => {
    await Promise.all([
      useLibraryStore.getState().refreshLibrary(),
      useDownloadsStore.getState().loadDownloads().catch(() => []),
    ]);
  }, []);

  const recheckConnectivity = useCallback(
    async (silent = false) => {
      setCheckingOnline(true);
      try {
        const reachable = await api.checkConnectivity();
        setIsOffline(!reachable);
        if (!silent) {
          showToast(reachable ? "Back online" : "Still offline — showing Downloads");
        }
        return reachable;
      } catch {
        setIsOffline(true);
        if (!silent) showToast("Still offline");
        return false;
      } finally {
        setCheckingOnline(false);
      }
    },
    [showToast],
  );

  const handleCheckUpdates = useCallback(
    async (silent = false) => {
      const info = await useUpdaterStore.getState().checkForUpdates(silent);
      if (info) {
        if (info.updateAvailable && !silent) {
          showToast(`Update v${info.latestVersion} available`);
        } else if (!info.updateAvailable && !silent) {
          showToast(`Mirror v${info.currentVersion} is up to date`);
        }
      } else if (!silent) {
        const err = useUpdaterStore.getState().updateError;
        if (err) showToast(viewerError(err, "Couldn’t check for updates. Try again later."));
      }
    },
    [showToast],
  );

  const handleDownloadUpdate = useCallback(async () => {
    setRestartPromptDismissed(false);
    const done = await useUpdaterStore.getState().downloadUpdate();
    if (done) {
      if (done.needsRestart) {
        useUpdaterStore.getState().dismissBanner();
        setRestartPromptDismissed(false);
      } else {
        showToast(`Downloaded ${done.fileName}`);
      }
    } else {
      const err = useUpdaterStore.getState().updateError;
      if (err) showToast(viewerError(err, "Couldn’t download the update. Try again."));
    }
  }, [showToast]);

  const handleRestartForUpdate = useCallback(async () => {
    await useUpdaterStore.getState().restartForUpdate();
    const err = useUpdaterStore.getState().updateError;
    if (err) showToast(viewerError(err, "Close Mirror and reopen it to finish updating."));
  }, [showToast]);

  const handleRestartLater = useCallback(() => {
    setRestartPromptDismissed(true);
    if (installedUpdate) {
      if (installedUpdate.mode === "installed" && isMac) {
        showToast(
          `Mirror v${installedUpdate.version} is ready — closing the window hides Mirror in the Dock, so quit (⌘Q) and reopen to switch`,
        );
      } else {
        showToast(
          installedUpdate.mode === "installed"
            ? `Mirror v${installedUpdate.version} will launch next time you open the app`
            : `Mirror v${installedUpdate.version} will apply automatically when you close the app`,
        );
      }
    }
  }, [installedUpdate, isMac, showToast]);

  const handleOpenExternalUrl = useCallback(
    async (url: string) => {
      try {
        await api.openExternalUrl(url);
      } catch (e) {
        showToast(viewerError(e, "Couldn’t open this link. Check your default browser."));
      }
    },
    [showToast],
  );

  const handleOpenUpdate = useCallback(
    async (openFolder = false) => {
      await useUpdaterStore.getState().openDownloadedUpdate(openFolder);
      const err = useUpdaterStore.getState().updateError;
      if (err) showToast(viewerError(err, "Couldn’t open the update. Try downloading it again."));
    },
    [showToast],
  );

  const runBootstrap = useCallback(async () => {
    setRetryingBoot(true);
    try {
      const info = await api.getBootstrap();
      setBootError(null);
      useSettingsStore.getState().applyBootstrap(info);
      useAuthStore.getState().setTokenStatus(info.tokenStatus);
      if (
        info.settings.autoUpdate &&
        (typeof navigator === "undefined" || navigator.onLine)
      ) {
        handleCheckUpdates(true);
      }
    } catch (e) {
      setBootError(viewerError(e, "Try again or restart the app."));
    } finally {
      setRetryingBoot(false);
    }
  }, [handleCheckUpdates, showToast]);

  // Boot sequence + online/offline probes
  useEffect(() => {
    void runBootstrap();
    refreshLibraryAndDownloads();

    if (typeof navigator !== "undefined" && !navigator.onLine) {
      setIsOffline(true);
      setNav("downloads");
    } else {
      api
        .checkConnectivity()
        .then((online) => {
          setIsOffline(!online);
          if (!online) {
            setNav((curr) => (curr === "discover" ? "downloads" : curr));
          }
        })
        .catch(() => {});
    }

    const onOnline = () => {
      recheckConnectivity(true);
    };
    const onOffline = () => {
      setIsOffline(true);
    };
    window.addEventListener("online", onOnline);
    window.addEventListener("offline", onOffline);
    return () => {
      window.removeEventListener("online", onOnline);
      window.removeEventListener("offline", onOffline);
    };
  }, [runBootstrap, refreshLibraryAndDownloads, recheckConnectivity]);

  const handleToggleSidebar = useCallback(() => {
    setSidebarCollapsed((prev) => {
      const next = !prev;
      writeSavedSidebarCollapsed(next);
      return next;
    });
  }, []);

  useDesktopShortcuts({
    activePlaybackOpen: Boolean(activePlayback),
    castDrawerOpen,
    searchOpen,
    otpOpen,
    discoveryPreviewOpen,
    hasDetailTarget: Boolean(detailTarget),
    zoom,
    applyZoom,
    onToggleSearch: () => {
      useCastStore.getState().closeCastDrawer();
      setSearchOpen((v) => !v);
    },
    onOpenSearch: () => {
      useCastStore.getState().closeCastDrawer();
      setSearchOpen(true);
    },
    onToggleCastDrawer: () => {
      setSearchOpen(false);
      castFromPlayerRef.current = false;
      const store = useCastStore.getState();
      if (store.castDrawerOpen) store.closeCastDrawer();
      else store.openCastDrawer(null);
    },
    onToggleSidebar: () => { if (!compact) handleToggleSidebar(); },
    onOpenSettings: handleOpenSettingsTab,
    onSelectOtt: setOtt,
    onCloseDetail: closeDetail,
    onSetNav: (tab) => { clearDetails(); setNav(tab); },
  });

  const findCompletedDownload = useCallback(
    (ottVal: Ott, contentId: string, offlineDownloadId?: string) => {
      if (offlineDownloadId) {
        const byId = downloads.find(
          (d) =>
            d.id === offlineDownloadId && d.status === "completed" && d.fileExists,
        );
        if (byId) return byId;
      }
      return downloads.find(
        (d) =>
          d.status === "completed" &&
          d.fileExists &&
          d.ott === ottVal &&
          d.contentId === contentId,
      );
    },
    [downloads],
  );

  const startPlayback = useCallback(
    async (
      target: ActivePlaybackTarget,
      forceMpv = false,
      prefetchedSession?: PlaybackSession,
    ) => {
      if (isVegaOtt(target.ott)) {
        if (isOffline) {
          showToast("You're offline — only downloaded titles can be played");
          return;
        }
        try {
          await api.openVegaPlay(
            target.contentId,
            [target.title, target.epLabel].filter(Boolean).join(" · "),
          );
        } catch (e) {
          showToast(viewerError(e, "Couldn’t open the player. Try again."));
        }
        return;
      }

      const localDownload = findCompletedDownload(
        target.ott,
        target.contentId,
        target.offlineDownloadId,
      );

      const { seasonNum, episodeNum } = parseEpisodeLabelNumbers(target.epLabel);
      const isSeries = Boolean(
        target.seasonId ||
          target.epLabel ||
          (target.titleId && target.contentId !== target.titleId),
      );
      let resolvedTarget = target;
      if (!target.preservePosition) {
        try {
          const resolved = await api.resolveResumeTarget({
            ott: target.ott,
            titleId: target.titleId,
            isRestoringInstance: false,
            isOffline: Boolean(localDownload),
            intentTarget: {
              contentId: target.contentId,
              seasonId: target.seasonId,
              seasonNum,
              episodeNum,
              episodeTitle: target.epTitle,
              stillUrl: target.backdrop || target.poster,
              startPositionMs: Math.round(Math.max(0, target.startSec) * 1000),
              isSeries,
            },
            fallbackStillUrl: target.backdrop || target.poster,
          });
          resolvedTarget = {
            ...target,
            contentId: resolved.contentId || target.contentId,
            seasonId: resolved.seasonId || target.seasonId,
            epTitle: resolved.episodeTitle || target.epTitle,
            backdrop: resolved.stillUrl || target.backdrop,
            startSec: Math.max(0, resolved.startPositionMs / 1000),
          };
        } catch {
          // Fall back to caller-supplied target if core resume resolution fails
        }
      }

      if (localDownload) {
        if (forceMpv && boot?.mpvAvailable) {
          try {
            await api.playInMpv({
              url: localDownload.filePath,
              referer: "",
              ott: resolvedTarget.ott,
              titleId: resolvedTarget.titleId,
              contentId: resolvedTarget.contentId,
              seasonId: resolvedTarget.seasonId,
              title: resolvedTarget.title,
              epLabel: resolvedTarget.epLabel,
              epTitle: resolvedTarget.epTitle,
              poster: resolvedTarget.poster,
              backdrop: resolvedTarget.backdrop,
              startSec: resolvedTarget.startSec,
              hwAccel: settings.hwAccel,
              audioLang:
                resolvedTarget.trackPref?.audioLang ?? settings.defaultAudioLang,
              subLang: resolvedTarget.trackPref?.subLang ?? settings.defaultSubLang,
            });
            showToast(`Playing offline file "${resolvedTarget.title}" in mpv`);
            setActivePlayback(null);
            return;
          } catch (e) {
            showToast(viewerError(e, "Couldn’t open mpv. Check your player in Settings."));
          }
        }
        setActivePlayback({
          target: {
            ...resolvedTarget,
            offlineDownloadId: localDownload.id,
            offlineIsHls: localDownload.filePath.toLowerCase().endsWith(".m3u8"),
            offlineAudioTracks: localDownload.audioTracks ?? [],
            offlineSubtitleTracks: localDownload.subtitleTracks ?? [],
          },
          session: null,
        });
        return;
      }

      if (resolvedTarget.offlineDownloadId) {
        showToast("Downloaded file is missing from disk");
        return;
      }
      if (isOffline) {
        showToast("You're offline — only downloaded titles can be played");
        return;
      }

      try {
        const isAnime = isAnimeOtt(resolvedTarget.ott);
        const animePrefs = resolveAnimePreferences(settings);
        const preferredAnimeProvider = resolveAnimeProviderRequest(
          resolvedTarget.animeProvider,
          animePrefs.provider,
        );
        const excludeProviders = resolvedTarget.animeExcludeProviders ?? [];

        const session =
          prefetchedSession ??
          (isAnime && (preferredAnimeProvider || excludeProviders.length > 0)
            ? await api.resolveAnimePlayback({
                contentId: resolvedTarget.contentId,
                provider: preferredAnimeProvider,
                excludeProviders: excludeProviders.length > 0 ? excludeProviders : undefined,
              })
            : await api.resolvePlayback(resolvedTarget.ott, resolvedTarget.contentId));

        const missingEmbeddedCodecs = boot ? !boot.embeddedCodecsReady : false;
        const useMpv =
          forceMpv ||
          (settings.playerEngine === "mpv" && boot?.mpvAvailable) ||
          (missingEmbeddedCodecs && boot?.mpvAvailable);

        if (useMpv) {
          await api.playInMpv({
            url: session.directUrl,
            referer: session.referer,
            ott: resolvedTarget.ott,
            titleId: resolvedTarget.titleId,
            contentId: resolvedTarget.contentId,
            seasonId: resolvedTarget.seasonId,
            title: resolvedTarget.title,
            epLabel: resolvedTarget.epLabel,
            epTitle: resolvedTarget.epTitle,
            poster: resolvedTarget.poster,
            backdrop: resolvedTarget.backdrop,
            startSec: resolvedTarget.startSec,
            hwAccel: settings.hwAccel,
            audioLang:
              resolvedTarget.trackPref?.audioLang ?? settings.defaultAudioLang,
            subLang: resolvedTarget.trackPref?.subLang ?? settings.defaultSubLang,
            headers: session.headers,
            subtitles: session.subtitles,
          });
          showToast(
            missingEmbeddedCodecs && !forceMpv && settings.playerEngine === "embedded"
              ? "Opened in mpv (install gst-plugins-good & gst-libav for embedded playback)"
              : `Playing "${resolvedTarget.title}" in mpv`,
          );
          setActivePlayback(null);
        } else {
          setActivePlayback({
            target: {
              ...resolvedTarget,
              animeSkipRanges: session.skipRanges ?? resolvedTarget.animeSkipRanges ?? null,
            },
            session,
            initialError: null,
          });
        }
      } catch (err) {
        const msg = String(err);
        if (isAnimeOtt(resolvedTarget.ott)) {
          if (!forceMpv) {
            setActivePlayback({
              target: resolvedTarget,
              session: null,
              initialError: msg,
            });
          } else {
            const formatted = formatAnimePlaybackError(msg, {
              audio: getAnimeAudioFromIds(resolvedTarget.contentId, resolvedTarget.seasonId),
              provider:
                resolvedTarget.animeProvider === "auto"
                  ? "auto"
                  : resolvedTarget.animeProvider ?? resolveAnimePreferences(settings).provider,
              epLabel: resolvedTarget.epLabel,
            });
            showToast(`${formatted.headline} — ${formatted.detail}`);
          }
        } else if (msg.includes("NO_TOKEN")) {
          useAuthStore.getState().openOtp(() => startPlayback(resolvedTarget, forceMpv));
        } else {
          setActivePlayback({ target: resolvedTarget, session: null, initialError: msg });
        }
      }
    },
    [findCompletedDownload, isOffline, settings, boot, showToast],
  );

  const handleEnqueueDownload = useCallback(
    async (req: {
      ott: Ott;
      titleId: string;
      contentId: string;
      title: string;
      epLabel: string;
      poster: string;
      durationHintSec: number;
      quality?: string;
      audioLang?: string;
      audioLangs?: string[];
      provider?: string;
    }) => {
      try {
        await useDownloadsStore.getState().enqueueDownload({
          ...req,
          quality: req.quality ?? "best",
          audioLang: req.audioLang ?? settings.defaultAudioLang,
        });
        showToast(
          `Queued download: ${req.title}${req.epLabel ? ` (${req.epLabel})` : ""}`,
        );
      } catch (err) {
        const msg = String(err);
        if (msg.includes("NO_TOKEN")) {
          useAuthStore.getState().openOtp(() => handleEnqueueDownload(req));
        } else {
          showToast(viewerError(msg, "Couldn’t start the download. Try again."));
        }
      }
    },
    [settings.defaultAudioLang, showToast],
  );

  const handleEnqueueDownloadBatch = useCallback(
    async (
      items: {
        ott: Ott;
        titleId: string;
        contentId: string;
        title: string;
        epLabel: string;
        poster: string;
        durationHintSec: number;
        quality?: string;
        audioLang?: string;
        audioLangs?: string[];
        provider?: string;
      }[],
      label: string,
    ) => {
      if (items.length === 0) {
        showToast("All episodes are already downloaded or queued");
        return;
      }
      try {
        const queued = await useDownloadsStore.getState().enqueueDownloadsBatch(
          items.map((req) => ({
            ...req,
            quality: req.quality ?? "best",
            audioLang: req.audioLang ?? settings.defaultAudioLang,
          })),
        );
        if (queued.length === 0) {
          showToast("All episodes are already downloaded or queued");
        } else {
          showToast(
            `Queued ${queued.length} ${queued.length === 1 ? "episode" : "episodes"} (${label})`,
          );
        }
      } catch (err) {
        const msg = String(err);
        if (msg.includes("NO_TOKEN")) {
          useAuthStore.getState().openOtp(() => handleEnqueueDownloadBatch(items, label));
        } else {
          showToast(viewerError(msg, "Couldn’t queue the episodes. Try again."));
        }
      }
    },
    [settings.defaultAudioLang, showToast],
  );

  const handlePauseDownload = useCallback(
    async (id: string) => {
      try {
        await useDownloadsStore.getState().pauseDownload(id);
      } catch (e) {
        showToast(viewerError(e, "Couldn’t pause this download. Try again."));
      }
    },
    [showToast],
  );

  const handleResumeDownload = useCallback(
    async (id: string) => {
      try {
        await useDownloadsStore.getState().resumeDownload(id);
      } catch (err) {
        const msg = String(err);
        if (msg.includes("NO_TOKEN")) {
          useAuthStore.getState().openOtp(() => handleResumeDownload(id));
        } else {
          showToast(viewerError(msg, "Couldn’t resume this download. Try again."));
        }
      }
    },
    [showToast],
  );

  const handlePrioritizeDownload = useCallback(
    async (id: string) => {
      const moved = await api.prioritizeDownload(id).catch(() => false);
      showToast(moved ? "Next in line" : "This download has already started");
    },
    [showToast],
  );

  const handleRedownload = useCallback(
    async (id: string) => {
      try {
        useDownloadsStore.getState().upsertDownload(await api.redownload(id));
      } catch (e) {
        showToast(viewerError(e, "Couldn’t start this download. Try again."));
      }
    },
    [showToast],
  );

  const handleCancelDownload = useCallback(async (id: string) => {
    await useDownloadsStore.getState().cancelDownload(id).catch(() => {});
  }, []);

  const handleUpdateSettings = useCallback(
    async (next: AppSettings) => {
      try {
        await useSettingsStore.getState().saveSettings(next);
      } catch (e) {
        showToast(viewerError(e, "Couldn’t save your settings. Try again."));
      }
    },
    [showToast],
  );

  const handleRememberAnimeAudio = useCallback((audio: AnimeAudioEdition) => {
    const current = useSettingsStore.getState().settings ?? DEFAULT_SETTINGS;
    const next = patchAnimePreferencesInSettings(current, { audioEdition: audio });
    void useSettingsStore.getState().saveSettings(next).catch(() => {});
  }, []);

  const handleRecheckDeps = useCallback(async () => {
    try {
      await useSettingsStore.getState().refreshDependencies();
      showToast("Requirements refreshed");
    } catch (e) {
      showToast(viewerError(e, "Couldn’t check installed tools. Try again."));
    }
  }, [showToast]);

  const handleInstallFfmpeg = useCallback(async () => {
    const mac = boot?.dependencies.platform === "macos";
    if (!mac) {
      useSettingsStore
        .getState()
        .setDepProgress({ tool: "ffmpeg", stage: "Preparing…", progress: 2 });
    }
    try {
      const next = await useSettingsStore.getState().installFfmpeg();
      if (next.ffmpegAvailable) {
        showToast("ffmpeg installed — offline downloads are ready");
      } else if (next.platform === "macos") {
        showToast("Opened Terminal to run brew install ffmpeg — click Recheck when done");
      }
    } catch (e) {
      showToast(viewerError(e, "Installation failed. Check your connection and try again."));
    }
  }, [boot?.dependencies.platform, showToast]);

  const handleInstallMpv = useCallback(async () => {
    useSettingsStore
      .getState()
      .setDepProgress({ tool: "mpv", stage: "Starting winget…", progress: 10 });
    try {
      await useSettingsStore.getState().installMpv();
      showToast("mpv installed");
    } catch (e) {
      showToast(viewerError(e, "Installation failed. Check your connection and try again."));
    }
  }, [showToast]);

  const handleClearCaches = useCallback(async () => {
    try {
      await useSettingsStore.getState().clearCaches();
      useCatalogStore.getState().clearHomes();
      exploreStateRef.current = null;
      setExploreRefreshNonce((n) => n + 1);
      showToast("Artwork & catalog caches cleared");
    } catch (e) {
      showToast(viewerError(e, "Couldn’t clear the cache. Try again."));
    }
  }, [showToast]);

  const handleOpenSearch = useCallback(() => {
    useCastStore.getState().closeCastDrawer();
    setSearchOpen(true);
  }, []);

  const handleOpenDownloads = useCallback(() => {
    setNav("downloads");
  }, []);

  const handleMarkOffline = useCallback(() => {
    setIsOffline(true);
  }, []);

  const handleRetryOnline = useCallback(() => {
    recheckConnectivity(false);
  }, [recheckConnectivity]);

  const handleSelectNav = useCallback(
    (tab: NavTab) => {
      clearDetails();
      setNav(tab);
    },
    [clearDetails],
  );

  const handleStopMpv = useCallback(() => {
    api.stopMpv().catch(() => {});
    setMpvStatus(null);
  }, []);

  const dispatchCastPlayRequest = useCallback(
    async (req: CastPlayRequest, fromPlayer = false) => {
      const tv = castSnapshot.activeTv;
      if (!tv) {
        castFromPlayerRef.current = fromPlayer;
        setSearchOpen(false);
        useCastStore.getState().openCastDrawer(req);
        return;
      }
      try {
        await useCastStore.getState().sendCastPlay(req);
        showToast(`Playing on ${tv.name}`);
        if (mpvStatus?.running) {
          api.stopMpv().catch(() => {});
          setMpvStatus(null);
        }
        if (fromPlayer) {
          castFromPlayerRef.current = false;
          setActivePlayback(null);
          useLibraryStore.getState().refreshLibrary().catch(() => {});
        }
      } catch (e) {
        const msg = viewerError(e, `Couldn’t reach ${tv.name}. Check your TV and try again.`);
        castFromPlayerRef.current = fromPlayer;
        setSearchOpen(false);
        useCastStore.getState().openCastDrawer(req);
        useCastStore.getState().setCastDrawerError(msg);
        showToast(msg);
      }
    },
    [castSnapshot.activeTv, mpvStatus?.running, showToast],
  );

  const handleCastTarget = useCallback(
    (
      target: ActivePlaybackTarget,
      positionSecOverride?: number,
      fromPlayer = false,
      trackOverride?: { audioLang?: string; subtitleLang?: string },
    ) => {
      const req = buildCastPlayRequest(target, positionSecOverride, trackOverride);
      dispatchCastPlayRequest(req, fromPlayer);
    },
    [dispatchCastPlayRequest],
  );

  const handleCastProgress = useCallback(
    (item: WatchProgress) => {
      const target = buildContinueWatchingTarget(item);
      handleCastTarget(target, target.startSec, false);
    },
    [handleCastTarget],
  );

  const handlePlayNow = useCallback(
    async (o: Ott, id: string) => {
      try {
        const bundle = await api.getTitle(o, id);
        const detail = bundle.detail;
        const progress = bundle.progress;
        const poster = detail.poster || "";
        const backdrop = detail.backdrop || poster;

        if (detail.type === "series") {
          let latest: WatchProgress | null = null;
          for (const p of Object.values(progress)) {
            if (!latest || p.updatedAt > latest.updatedAt) {
              latest = p;
            }
          }

          let eps = detail.episodes?.items ?? [];
          let targetSeasonId = detail.seasonId || detail.seasons[0]?.id || "";
          const preferredSeasonId =
            latest && isWatchProgressCompleted(latest) && latest.nextSeasonId
              ? latest.nextSeasonId
              : latest?.seasonId;

          if (preferredSeasonId && preferredSeasonId !== targetSeasonId) {
            const matchedSeason = findSeasonForSelection(detail.seasons, preferredSeasonId);
            if (matchedSeason) {
              targetSeasonId = preferredSeasonId;
              try {
                const loaded = await api.getSeason(o, targetSeasonId, 1);
                if (loaded.items.length > 0) eps = loaded.items;
              } catch {
                // fall back to initial episodes
              }
            }
          } else if (!latest && isAnimeOtt(o)) {
            const prefAudio = resolveAnimePreferences(settings).audioEdition;
            const matchedSeason = findSeasonForSelection(detail.seasons, targetSeasonId);
            if (matchedSeason) {
              const desiredId = resolveSeasonEditionId(matchedSeason, prefAudio, o);
              if (desiredId !== targetSeasonId) {
                targetSeasonId = desiredId;
                try {
                  const loaded = await api.getSeason(o, desiredId, 1);
                  if (loaded.items.length > 0) eps = loaded.items;
                } catch {
                  // fall back to initial episodes
                }
              }
            }
          }

          const matchedSelectedSeason = findSeasonForSelection(detail.seasons, targetSeasonId);
          const selectedSeason = matchedSelectedSeason
            ? { ...matchedSelectedSeason, id: targetSeasonId }
            : null;
          const cta = await api
            .resolveSeriesPrimaryCta({
              ott: o,
              titleId: id,
              selectedSeason,
              episodes: eps,
              defaultStillUrl: backdrop,
            })
            .catch(() => null);

          if (cta) {
            const epIdx = eps.findIndex((ep) => ep.id === cta.contentId);
            const nextEp = epIdx >= 0 ? eps[epIdx + 1] : undefined;
            await startPlayback(
              {
                ott: o,
                titleId: id,
                contentId: cta.contentId,
                seasonId: cta.seasonId || targetSeasonId,
                title: detail.title,
                epLabel: `S${cta.seasonNum} E${cta.episodeNum}`,
                epTitle: cta.episodeTitle,
                poster,
                backdrop: cta.stillUrl || backdrop,
                startSec: cta.startPositionMs / 1000,
                nextEpisode: nextEp
                  ? {
                      contentId: nextEp.id,
                      seasonId: cta.seasonId || targetSeasonId,
                      epLabel: `S${cta.seasonNum} E${nextEp.num}`,
                      epTitle: nextEp.title,
                    }
                  : undefined,
                trackPref: bundle.trackPref,
                skipRange: bundle.skipRange,
              },
              false,
            );
            return;
          }
          openDetail(o, id);
          return;
        }

        const prog = progress[id];
        const { positionMs } = prog ? resolveWatchProgressMs(prog) : { positionMs: 0 };
        const startSec =
          prog && !isWatchProgressCompleted(prog) ? positionMs / 1000 : 0;
        await startPlayback(
          {
            ott: o,
            titleId: id,
            contentId: id,
            seasonId: "",
            title: detail.title,
            epLabel: "",
            epTitle: "",
            poster,
            backdrop,
            startSec,
            trackPref: bundle.trackPref,
            skipRange: bundle.skipRange,
          },
          false,
        );
      } catch (e) {
        showToast(viewerError(e, "Couldn’t load this title. Try again on its details page."));
        openDetail(o, id);
      }
    },
    [startPlayback, showToast, openDetail, settings],
  );

  const handleOpenTvRemote = useCallback(() => {
    setSearchOpen(false);
    castFromPlayerRef.current = false;
    useCastStore.getState().openCastDrawer(null);
  }, []);

  const handleMiniBarUnlockTv = useCallback(async () => {
    const tv = castSnapshot.activeTv;
    if (!tv) return;
    if (castSnapshot.tokenSyncState === "needs_desktop_otp") {
      useAuthStore.getState().openOtp();
      return;
    }
    try {
      await api.castSyncToken();
      const fresh = await api.castRefreshStatus();
      if (fresh.status.state === "otp_required") {
        useAuthStore.getState().openOtp();
      } else {
        showToast(`Playback verified on ${tv.name}`);
      }
    } catch {
      useAuthStore.getState().openOtp();
    }
  }, [castSnapshot.activeTv, castSnapshot.tokenSyncState, showToast]);

  const showCastMiniBar =
    Boolean(castSnapshot.activeTv) &&
    !castDrawerOpen &&
    !activePlayback &&
    (isCastStatusActive(castSnapshot.status.state) ||
      isCastStatusError(castSnapshot.status.state) ||
      castSnapshot.tokenSyncState === "auto_syncing");

  const proxyBaseUrl = boot?.proxyBaseUrl ?? "";
  const activeDownloads = downloads.filter(
    (d) => d.status === "queued" || d.status === "downloading",
  ).length;
  const offlineReadyCount = downloads.filter(
    (d) => d.status === "completed" && d.fileExists,
  ).length;
  const viewKey = detailTarget
    ? `detail:${detailTarget.ott}:${detailTarget.id}`
    : nav;

  return (
    <div className="h-screen w-screen flex bg-[var(--canvas)] text-[var(--ink-primary)] overflow-hidden">
      {boot === null && bootError && (
        <div
          role="alertdialog"
          aria-modal="true"
          aria-label="Startup failed"
          className="fixed inset-0 z-[75] bg-[var(--canvas)] flex flex-col items-center justify-center p-6"
        >
          {isMac && !isWindowFullscreen && (
            <div
              data-tauri-drag-region
              className="fixed top-0 inset-x-0 h-10"
              aria-hidden="true"
            />
          )}
          <div className="max-w-md w-full rounded-2xl bg-[var(--surface-1)] border border-white/[0.08] p-6 space-y-4 text-center shadow-2xl">
            <h1 className="font-display text-[18px] font-semibold text-[var(--ink-primary)]">
              Could not start Mirror
            </h1>
            <p className="text-[13px] leading-relaxed text-rose-200 break-words">
              {bootError}
            </p>
            <div className="flex items-center justify-center pt-1">
              <button
                type="button"
                disabled={retryingBoot}
                onClick={() => void runBootstrap()}
                className="btn-press h-9.5 px-5 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center gap-2 cursor-pointer disabled:opacity-60"
              >
                <RefreshCw className={`h-3.5 w-3.5 ${retryingBoot ? "animate-spin" : ""}`} />
                <span>{retryingBoot ? "Retrying…" : "Retry"}</span>
              </button>
            </div>
          </div>
        </div>
      )}

      <Sidebar
        active={nav}
        collapsed={compact || sidebarCollapsed}
        isMac={isMac}
        isFullscreen={isWindowFullscreen}
        isOffline={isOffline}
        offlineReadyCount={offlineReadyCount}
        onRetryOnline={handleRetryOnline}
        onToggleCollapse={handleToggleSidebar}
        onSelect={handleSelectNav}
        activeDownloadCount={activeDownloads}
        watchlistCount={watchlist.length}
        updateBadge={
          installedUpdate?.needsRestart
            ? "restart"
            : updateInfo?.updateAvailable
              ? "available"
              : null
        }
        mpvStatus={mpvStatus}
        onStopMpv={handleStopMpv}
        activeTv={castSnapshot.activeTv}
        tvReachable={castSnapshot.reachable}
        tvPlaybackState={castSnapshot.status.state}
        onOpenTvRemote={handleOpenTvRemote}
      />

      <main className="flex-1 min-w-0 h-full flex flex-col overflow-hidden">
        <div className="flex-1 min-h-0 w-full relative">
          {nav === "discover" && (
            <div className={detailTarget ? "hidden" : "h-full w-full animate-view"}>
              <DiscoverView
                ott={ott}
                onChangeOtt={setOtt}
                proxyBaseUrl={proxyBaseUrl}
                smartRecommendations={settings.smartRecommendations}
                personalizeRecommendations={settings.personalizeRecommendations}
                continueWatching={continueWatching}
                downloads={downloads}
                isOffline={isOffline}
                checkingOnline={checkingOnline}
                isMac={isMac}
                isWindowFullscreen={isWindowFullscreen}
                activeTv={castSnapshot.activeTv}
                tvReachable={castSnapshot.reachable}
                onMarkOffline={handleMarkOffline}
                onRetryOnline={handleRetryOnline}
                onOpenDownloads={handleOpenDownloads}
                onPlayOffline={(target) => startPlayback(target, false)}
                onOpenTitle={openDetail}
                onPlayNow={handlePlayNow}
                onResumeProgress={(item) =>
                  startPlayback(buildContinueWatchingTarget(item))
                }
                onCastProgress={handleCastProgress}
                onRemoveContinue={(o, tid) => {
                  const restore = deferRemoval(o, tid, () => showToast("Couldn’t remove this title. Try again."));
                  if (restore) setUndo({ label: "Removed from Continue Watching", restore: async () => restore() });
                }}
              />
            </div>
          )}

          {nav === "explore" && (
            <div
              className={
                detailTarget
                  ? "invisible pointer-events-none absolute inset-0"
                  : "h-full w-full animate-view"
              }
              aria-hidden={Boolean(detailTarget) || undefined}
              inert={Boolean(detailTarget) || undefined}
            >
              <ExploreView
                proxyBaseUrl={proxyBaseUrl}
                isOffline={isOffline}
                checkingOnline={checkingOnline}
                isMac={isMac}
                isWindowFullscreen={isWindowFullscreen}
                visible={!detailTarget}
                stateRef={exploreStateRef}
                refreshNonce={exploreRefreshNonce}
                onRetryOnline={handleRetryOnline}
                onOpenDownloads={handleOpenDownloads}
                onOpenSearch={handleOpenSearch}
                onOpenTitle={openDetail}
                onPreviewOpenChange={setDiscoveryPreviewOpen}
              />
            </div>
          )}

          {nav === "search" && (
            <div className={detailTarget ? "hidden" : "h-full w-full animate-view"}>
              <SearchView
                proxyBaseUrl={proxyBaseUrl}
                isMac={isMac}
                isWindowFullscreen={isWindowFullscreen}
                onOpenTitle={openDetail}
              />
            </div>
          )}
          {nav === "watchlist" && (
            <div className={detailTarget ? "hidden" : "h-full w-full animate-view"}>
              <WatchlistView
                items={watchlist}
                proxyBaseUrl={proxyBaseUrl}
                isMac={isMac}
                isWindowFullscreen={isWindowFullscreen}
                onOpenTitle={openDetail}
                onRemove={async (item) => {
                  try {
                    if (!await useLibraryStore.getState().toggleWatchlist(item)) {
                      setUndo({ label: "Removed from Watchlist", restore: () => api.addWatchlist(item) });
                    }
                  } catch {
                    showToast("Couldn’t update Watchlist. Try again.");
                  }
                }}
                onGoDiscover={() => setNav("discover")}
              />
            </div>
          )}

          {nav === "history" && (
            <div className={detailTarget ? "hidden" : "h-full w-full animate-view"}>
              <HistoryView
                proxyBaseUrl={proxyBaseUrl}
                isMac={isMac}
                isWindowFullscreen={isWindowFullscreen}
                onPlay={(target) => startPlayback(target)}
                onOpenTitle={openDetail}
                onToast={showToast}
                onGoDiscover={() => setNav("discover")}
              />
            </div>
          )}

          {detailTarget ? (
            <div key={viewKey} className="h-full w-full animate-view">
              <TitleDetailView
                ott={detailTarget.ott}
                titleId={detailTarget.id}
                proxyBaseUrl={proxyBaseUrl}
                settings={settings}
                downloads={downloads}
                mpvAvailable={boot?.mpvAvailable ?? false}
                ffmpegAvailable={boot?.ffmpegAvailable ?? false}
                isMac={isMac}
                isWindowFullscreen={isWindowFullscreen}
                activeTv={castSnapshot.activeTv}
                tvReachable={castSnapshot.reachable}
                activeCastStatus={castSnapshot.status}
                castingContentId={castingContentId}
                progressSyncVersion={progressSyncVersion}
                onBack={closeDetail}
                onOpenTitle={openDetail}
                onPlay={(target, forceMpv) => startPlayback(target, forceMpv)}
                onCastToTv={(target) => handleCastTarget(target, undefined, false)}
                onOpenTvRemote={handleOpenTvRemote}
                onEnqueueDownload={handleEnqueueDownload}
                onEnqueueDownloadBatch={handleEnqueueDownloadBatch}
                onPauseDownload={handlePauseDownload}
                onResumeDownload={handleResumeDownload}
                onCancelDownload={handleCancelDownload}
                onWatchlistChanged={(added) => {
                  const item = watchlist.find((entry) => entry.ott === detailTarget.ott && entry.titleId === detailTarget.id);
                  if (!added && item) setUndo({ label: "Removed from Watchlist", restore: () => api.addWatchlist(item) });
                  void useLibraryStore.getState().refreshLibrary();
                }}
                onProgressChanged={() => {
                  useLibraryStore.getState().refreshLibrary().catch(() => {});
                }}
                onToast={showToast}
              />
            </div>
          ) : nav === "downloads" ? (
            <div key={viewKey} className="h-full w-full animate-view">
              <DownloadsView
                downloads={downloads}
                continueWatching={continueWatching}
                proxyBaseUrl={proxyBaseUrl}
                ffmpegAvailable={boot?.ffmpegAvailable ?? false}
                canAutoInstallFfmpeg={boot?.dependencies.canAutoInstallFfmpeg ?? false}
                platform={boot?.dependencies.platform}
                isMac={isMac}
                isWindowFullscreen={isWindowFullscreen}
                depProgress={depProgress}
                onInstallFfmpeg={handleInstallFfmpeg}
                onRecheckDeps={handleRecheckDeps}
                onToast={showToast}
                isOffline={isOffline}
                checkingOnline={checkingOnline}
                onRetryOnline={() => recheckConnectivity(false)}
                onPlayOffline={(target) => startPlayback(target, false)}
                onPause={handlePauseDownload}
                onResume={handleResumeDownload}
                onCancel={handleCancelDownload}
                onPrioritize={handlePrioritizeDownload}
                onRedownload={handleRedownload}
                onDelete={async (id) => {
                  await useDownloadsStore
                    .getState()
                    .deleteDownload(id, true)
                    .catch(() => {});
                }}
                onOpenOtp={() => useAuthStore.getState().openOtp()}
              />
            </div>
          ) : nav === "settings" ? (
            <div key={viewKey} className="h-full w-full animate-view">
              <SettingsView
                currentVersion={boot?.currentVersion ?? pkg.version}
                settings={settings}
                cacheStats={cacheStats}
                tokenStatus={tokenStatus}
                zoom={zoom}
                mpvAvailable={boot?.mpvAvailable ?? false}
                ffmpegAvailable={boot?.ffmpegAvailable ?? false}
                embeddedCodecsReady={boot?.embeddedCodecsReady ?? true}
                dependencies={boot?.dependencies ?? null}
                depProgress={depProgress}
                updateInfo={updateInfo}
                checkingUpdate={checkingUpdate}
                updateProgress={updateProgress}
                installedUpdate={installedUpdate}
                restartingForUpdate={restartingForUpdate}
                updateError={updateError && viewerError(updateError, "Couldn’t update Mirror. Try again later.")}
                activeTv={castSnapshot.activeTv}
                tvReachable={castSnapshot.reachable}
                savedTvCount={castSnapshot.savedTvs.length}
                isMac={isMac}
                isWindowFullscreen={isWindowFullscreen}
                onOpenTvRemote={handleOpenTvRemote}
                onCheckUpdates={() => handleCheckUpdates(false)}
                onDownloadUpdate={handleDownloadUpdate}
                onRestartForUpdate={handleRestartForUpdate}
                onOpenUpdate={handleOpenUpdate}
                onRecheckDeps={handleRecheckDeps}
                onInstallFfmpeg={handleInstallFfmpeg}
                onInstallMpv={handleInstallMpv}
                onChangeZoom={(z) => applyZoom(z, false)}
                onOpenOtp={() => useAuthStore.getState().openOtp()}
                onUpdateSettings={handleUpdateSettings}
                onClearCaches={handleClearCaches}
                onToast={showToast}
              />
            </div>
          ) : null}
        </div>

        {showCastMiniBar && castSnapshot.activeTv && (
          <CastMiniBar
            tv={castSnapshot.activeTv}
            status={castSnapshot.status}
            tokenSyncState={castSnapshot.tokenSyncState}
            proxyBaseUrl={proxyBaseUrl}
            onTogglePlayPause={() => {
              api.castControl({ action: "toggle" }).catch((e) => {
                showToast(viewerError(e, "Couldn’t reach your TV. Check the connection and try again."));
              });
            }}
            onOpenRemote={handleOpenTvRemote}
            onUnlockTv={handleMiniBarUnlockTv}
            onDismissError={() => {
              api.castClearError().catch(() => {});
            }}
          />
        )}
      </main>

      {activePlayback && (
        <div className="mirror-video-stage">
          <Suspense fallback={<div className="fixed inset-0 z-50 bg-[var(--canvas)]" />}>
            <VideoPlayer
              target={activePlayback.target}
              session={activePlayback.session}
              proxyBaseUrl={proxyBaseUrl}
              settings={settings}
              mpvAvailable={boot?.mpvAvailable ?? false}
              embeddedCodecsReady={boot?.embeddedCodecsReady ?? true}
              platform={boot?.dependencies.platform}
              activeTv={castSnapshot.activeTv}
              tvReachable={castSnapshot.reachable}
              overlayOpen={castDrawerOpen || otpOpen}
              isOffline={isOffline}
              initialError={activePlayback.initialError ?? null}
              onUpdateSubtitleStyle={(patch) =>
                handleUpdateSettings({
                  ...settings,
                  subtitleStyle: { ...settings.subtitleStyle, ...patch },
                })
              }
              onRememberAnimeAudio={handleRememberAnimeAudio}
              onExit={() => {
                setActivePlayback(null);
                useLibraryStore.getState().refreshLibrary().catch(() => {});
              }}
              onRetry={(t, pos) =>
                startPlayback({ ...t, startSec: pos, preservePosition: pos >= 0.5 }, false)
              }
              onReplaceSession={(nextTarget, nextSession) =>
                setActivePlayback({
                  target: nextTarget,
                  session: nextSession,
                  initialError: null,
                })
              }
              onSearchPlatforms={() => {
                setSearchSeed(activePlayback.target.title);
                setSearchOpen(true);
              }}
              onOpenSettings={() => {
                clearDetails();
                setNav("settings");
              }}
              onPlayNext={(nextTarget, prefetched) =>
                startPlayback(nextTarget, false, prefetched)
              }
              onHandoffMpv={(t, pos) => startPlayback({ ...t, startSec: pos }, true)}
              onCastHandoff={(t, pos, tracks) => handleCastTarget(t, pos, true, tracks)}
              onNeedOtp={(resumeSec) => {
                const current = activePlayback.target;
                const nextTarget =
                  resumeSec !== undefined && resumeSec > 0
                    ? { ...current, startSec: resumeSec }
                    : current;
                setActivePlayback(null);
                useAuthStore.getState().openOtp(() => startPlayback(nextTarget, false));
              }}
              onProgressSaved={() => {
                useLibraryStore.getState().refreshLibrary().catch(() => {});
              }}
              onToast={showToast}
            />
          </Suspense>
        </div>
      )}

      <SearchPalette
        initialQuery={searchSeed}
        open={searchOpen}
        proxyBaseUrl={proxyBaseUrl}
        onClose={() => { setSearchOpen(false); setSearchSeed(""); }}
        onOpenTitle={openDetail}
      />

      <TvRemoteDrawer
        open={castDrawerOpen}
        snapshot={castSnapshot}
        proxyBaseUrl={proxyBaseUrl}
        pendingPlay={pendingCastPlay}
        initialError={castDrawerError}
        isMac={isMac}
        onClearInitialError={() => useCastStore.getState().setCastDrawerError(null)}
        onNeedDesktopOtp={(queuedCast) => {
          useCastStore.getState().closeCastDrawer();
          if (queuedCast) {
            reopenDrawerAfterOtpRef.current = false;
            const fromPlayer = castFromPlayerRef.current;
            useAuthStore
              .getState()
              .openOtp(() => dispatchCastPlayRequest(queuedCast, fromPlayer));
          } else {
            reopenDrawerAfterOtpRef.current = true;
            useAuthStore.getState().openOtp();
          }
        }}
        onPlaySent={(tvName) => {
          useCastStore.getState().setPendingCastPlay(null);
          useCastStore.getState().setCastDrawerError(null);
          showToast(`Playing on ${tvName}`);
          if (mpvStatus?.running) {
            api.stopMpv().catch(() => {});
            setMpvStatus(null);
          }
          if (castFromPlayerRef.current) {
            castFromPlayerRef.current = false;
            setActivePlayback(null);
            useLibraryStore.getState().refreshLibrary().catch(() => {});
          }
        }}
        onToast={showToast}
        onClose={() => {
          useCastStore.getState().closeCastDrawer();
          castFromPlayerRef.current = false;
        }}
      />

      <OtpModal
        open={otpOpen}
        onClose={() => {
          useAuthStore.getState().closeOtp();
          reopenDrawerAfterOtpRef.current = false;
          castFromPlayerRef.current = false;
        }}
        onSuccess={(status) => {
          const retry = useAuthStore.getState().completeOtp(status);
          showToast("Playback verified");
          if (retry) {
            retry();
          } else if (reopenDrawerAfterOtpRef.current) {
            reopenDrawerAfterOtpRef.current = false;
            useCastStore.getState().openCastDrawer(null);
          }
        }}
      />

      <UpdateBanners
        updateInfo={updateInfo}
        updateProgress={updateProgress}
        installedUpdate={installedUpdate}
        restartingForUpdate={restartingForUpdate}
        updateError={updateError && viewerError(updateError, "Couldn’t update Mirror. Try again later.")}
        isMac={isMac}
        updateBannerDismissed={updateBannerDismissed}
        restartPromptDismissed={restartPromptDismissed}
        activePlayback={Boolean(activePlayback)}
        showCastMiniBar={showCastMiniBar}
        onDismissBanner={() => useUpdaterStore.getState().dismissBanner()}
        onDownloadUpdate={handleDownloadUpdate}
        onOpenUpdate={handleOpenUpdate}
        onOpenExternalUrl={handleOpenExternalUrl}
        onRestartForUpdate={handleRestartForUpdate}
        onRestartLater={handleRestartLater}
      />

      {undo && (
        <div role="status" className="fixed bottom-16 left-1/2 -translate-x-1/2 z-[81] surface-popover rounded-lg px-4 py-2 text-[13px]">
          {undo.label}
          <button className="ml-4 py-1 font-semibold underline cursor-pointer" onClick={async () => {
            setUndo(null);
            try {
              await undo.restore();
              await useLibraryStore.getState().refreshLibrary();
            } catch {
              showToast("Couldn’t restore this title. Try adding it again.");
            }
          }}>Undo</button>
        </div>
      )}
      {toast && (
        <div
          role="status"
          aria-live="polite"
          aria-atomic="true"
          className={`animate-toast fixed left-1/2 z-[80] px-3.5 py-2 rounded-lg surface-popover text-[13px] font-medium text-[var(--ink-primary)] ${
            showCastMiniBar ? "bottom-20" : "bottom-6"
          }`}
        >
          {toast}
        </div>
      )}
    </div>
  );
}
