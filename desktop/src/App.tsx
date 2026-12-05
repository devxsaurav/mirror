import { lazy, Suspense, useCallback, useEffect, useRef, useState } from "react";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWebview } from "@tauri-apps/api/webview";
import { CheckCircle2, Download, ExternalLink, FolderOpen, Loader2, RotateCw, X } from "lucide-react";
import pkg from "../package.json";
import { api, buildCastPlayRequest, formatBytes } from "./api";
import { CastMiniBar, isCastStatusActive, isCastStatusError } from "./components/CastMiniBar";
import { DiscoverView } from "./components/DiscoverView";
import { DownloadsView } from "./components/DownloadsView";
import { OtpModal } from "./components/OtpModal";
import { SearchPalette, SearchView } from "./components/SearchView";
import { SettingsView } from "./components/SettingsView";
import { MpvLiveStatus, NavTab, Sidebar } from "./components/Sidebar";
import { SplashScreen } from "./components/SplashScreen";
import { TitleDetailView } from "./components/TitleDetailView";
import { TvRemoteDrawer } from "./components/TvRemoteDrawer";
import { WatchlistView } from "./components/WatchlistView";

const VideoPlayer = lazy(() =>
  import("./components/VideoPlayer").then((m) => ({ default: m.VideoPlayer })),
);
import type {
  ActivePlaybackTarget,
  AppSettings,
  BootstrapInfo,
  CastPlayRequest,
  CastSnapshot,
  DepInstallProgress,
  DependencyStatus,
  DownloadRecord,
  InstalledUpdate,
  Ott,
  PlaybackSession,
  SystemTheme,
  TokenStatus,
  UpdateDownloadProgress,
  UpdateInfo,
  WatchProgress,
  WatchlistItem,
} from "./types";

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
};

const ZOOM_STORAGE_KEY = "netmirror.zoom";
const SIDEBAR_STORAGE_KEY = "netmirror.sidebarCollapsed";
const MIN_ZOOM = 0.7;
const MAX_ZOOM = 1.5;

function hexToRgbTriplet(hex: string): string {
  const clean = hex.replace(/^#/, "");
  if (clean.length < 6) return "18, 20, 20";
  const r = parseInt(clean.slice(0, 2), 16);
  const g = parseInt(clean.slice(2, 4), 16);
  const b = parseInt(clean.slice(4, 6), 16);
  if (Number.isNaN(r) || Number.isNaN(g) || Number.isNaN(b)) return "18, 20, 20";
  return `${r}, ${g}, ${b}`;
}

function applySystemTheme(theme: SystemTheme | null) {
  const root = document.documentElement;
  if (!theme) {
    delete root.dataset.dynamicTheme;
    delete root.dataset.glass;
    root.style.colorScheme = "dark";
    return;
  }

  root.dataset.dynamicTheme = theme.mode;
  root.dataset.glass = theme.glassEnabled ? "on" : "off";
  root.style.colorScheme = theme.mode;

  const isLight = theme.mode === "light";
  const vars: Record<string, string> = {
    "--canvas": theme.canvas,
    "--rail": theme.rail,
    "--surface-1": theme.surface1,
    "--surface-2": theme.surface2,
    "--surface-3": theme.surface3,
    "--surface-inset": theme.surfaceInset,
    "--ink-primary": theme.inkPrimary,
    "--ink-secondary": theme.inkSecondary,
    "--ink-muted": theme.inkMuted,
    "--accent": theme.accent,
    "--on-accent": theme.onAccent,
    "--accent-container": theme.accentContainer,
    "--on-accent-container": theme.onAccentContainer,
    "--tertiary": theme.tertiary,
    "--outline": theme.outline,
    "--outline-variant": theme.outlineVariant,
    "--canvas-rgb": hexToRgbTriplet(theme.canvas),
    "--rail-rgb": hexToRgbTriplet(theme.rail),
    "--surface-1-rgb": hexToRgbTriplet(theme.surface1),
    "--surface-2-rgb": hexToRgbTriplet(theme.surface2),
    "--surface-3-rgb": hexToRgbTriplet(theme.surface3),
    "--ink-rgb": hexToRgbTriplet(theme.inkPrimary),
    "--accent-rgb": hexToRgbTriplet(theme.accent),
    "--tertiary-rgb": hexToRgbTriplet(theme.tertiary),
    "--outline-rgb": hexToRgbTriplet(theme.outlineVariant),
    "--hairline": isLight
      ? `rgba(${hexToRgbTriplet(theme.outlineVariant)}, 0.34)`
      : `rgba(${hexToRgbTriplet(theme.outlineVariant)}, 0.42)`,
    "--hairline-strong": isLight
      ? `rgba(${hexToRgbTriplet(theme.outline)}, 0.45)`
      : `rgba(${hexToRgbTriplet(theme.outline)}, 0.38)`,
  };
  for (const [k, v] of Object.entries(vars)) {
    root.style.setProperty(k, v);
  }
}

function readSavedSidebarCollapsed(): boolean {
  try {
    return localStorage.getItem(SIDEBAR_STORAGE_KEY) === "1";
  } catch {
    return false;
  }
}

function readSavedZoom(): number {
  try {
    const v = parseFloat(localStorage.getItem(ZOOM_STORAGE_KEY) || "1");
    if (Number.isFinite(v)) return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, v));
  } catch {
    // ignore
  }
  return 1;
}

export function App() {
  const [boot, setBoot] = useState<BootstrapInfo | null>(null);
  const [tokenStatus, setTokenStatus] = useState<TokenStatus>({
    hasToken: false,
    issuedAt: null,
    ageHours: null,
  });
  const [settings, setSettings] = useState<AppSettings>(DEFAULT_SETTINGS);
  const [nav, setNav] = useState<NavTab>("discover");
  const [sidebarCollapsed, setSidebarCollapsed] = useState<boolean>(readSavedSidebarCollapsed);
  const [ott, setOtt] = useState<Ott>("nf");
  const [detailTarget, setDetailTarget] = useState<{ ott: Ott; id: string } | null>(null);
  const [continueWatching, setContinueWatching] = useState<WatchProgress[]>([]);
  const [watchlist, setWatchlist] = useState<WatchlistItem[]>([]);
  const [downloads, setDownloads] = useState<DownloadRecord[]>([]);
  const [mpvStatus, setMpvStatus] = useState<MpvLiveStatus | null>(null);
  const [zoom, setZoom] = useState<number>(readSavedZoom);
  const [isOffline, setIsOffline] = useState<boolean>(
    typeof navigator !== "undefined" ? !navigator.onLine : false,
  );
  const [checkingOnline, setCheckingOnline] = useState(false);
  const [depProgress, setDepProgress] = useState<DepInstallProgress | null>(null);
  const [updateInfo, setUpdateInfo] = useState<UpdateInfo | null>(null);
  const [checkingUpdate, setCheckingUpdate] = useState(false);
  const [updateProgress, setUpdateProgress] = useState<UpdateDownloadProgress | null>(null);
  const [installedUpdate, setInstalledUpdate] = useState<InstalledUpdate | null>(null);
  const [restartingForUpdate, setRestartingForUpdate] = useState(false);
  const [restartPromptDismissed, setRestartPromptDismissed] = useState(false);
  const [updateError, setUpdateError] = useState<string | null>(null);
  const [updateBannerDismissed, setUpdateBannerDismissed] = useState(false);

  const [searchOpen, setSearchOpen] = useState(false);
  const [otpOpen, setOtpOpen] = useState(false);
  const [pendingAction, setPendingAction] = useState<(() => void) | null>(null);
  const [activePlayback, setActivePlayback] = useState<{
    target: ActivePlaybackTarget;
    session: PlaybackSession | null;
  } | null>(null);
  const [castSnapshot, setCastSnapshot] = useState<CastSnapshot>(EMPTY_CAST_SNAPSHOT);
  const castSnapshotRef = useRef<CastSnapshot>(EMPTY_CAST_SNAPSHOT);
  castSnapshotRef.current = castSnapshot;
  const [castDrawerOpen, setCastDrawerOpen] = useState(false);
  const [pendingCastPlay, setPendingCastPlay] = useState<CastPlayRequest | null>(null);
  const [castDrawerError, setCastDrawerError] = useState<string | null>(null);
  const [castingContentId, setCastingContentId] = useState<string | null>(null);
  const [progressSyncVersion, setProgressSyncVersion] = useState(0);
  const castFromPlayerRef = useRef(false);
  const reopenDrawerAfterOtpRef = useRef(false);
  const osMediaOwnedByTvRef = useRef(false);
  const toastTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  const showToast = useCallback((msg: string) => {
    setToast(msg);
    if (toastTimerRef.current) {
      clearTimeout(toastTimerRef.current);
    }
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

  const applyZoom = useCallback(
    (nextZoom: number, notify = true) => {
      const clamped = Math.round(Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, nextZoom)) * 100) / 100;
      setZoom(clamped);
      try {
        localStorage.setItem(ZOOM_STORAGE_KEY, String(clamped));
      } catch {
        // ignore
      }
      getCurrentWebview()
        .setZoom(clamped)
        .catch(() => {});
      if (notify) {
        showToast(`Zoom ${Math.round(clamped * 100)}%`);
      }
    },
    [showToast],
  );

  // Restore saved zoom on mount
  useEffect(() => {
    if (zoom !== 1) {
      getCurrentWebview()
        .setZoom(zoom)
        .catch(() => {});
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const refreshLibrary = useCallback(async () => {
    const [cw, wl, dls] = await Promise.all([
      api.getContinueWatching().catch(() => []),
      api.getWatchlist().catch(() => []),
      api.listDownloads().catch(() => []),
    ]);
    setContinueWatching(cw);
    setWatchlist(wl);
    setDownloads(dls);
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
      setCheckingUpdate(true);
      setUpdateError(null);
      try {
        const info = await api.checkForUpdates();
        setUpdateInfo(info);
        if (info.updateAvailable) {
          setUpdateBannerDismissed(false);
          if (!silent) {
            showToast(`Update v${info.latestVersion} available`);
          }
        } else if (!silent) {
          showToast(`Mirror v${info.currentVersion} is up to date`);
        }
      } catch (e) {
        const msg = String(e);
        setUpdateError(msg);
        if (!silent) {
          showToast(`Update check failed: ${msg}`);
        }
      } finally {
        setCheckingUpdate(false);
      }
    },
    [showToast],
  );

  const handleDownloadUpdate = useCallback(async () => {
    if (!updateInfo?.assetUrl || !updateInfo.assetName) return;
    setUpdateError(null);
    setInstalledUpdate(null);
    setRestartPromptDismissed(false);
    setUpdateProgress({
      stage: "downloading",
      fileName: updateInfo.assetName,
      downloadedBytes: 0,
      totalBytes: updateInfo.assetSize,
      progress: 0,
    });
    try {
      const done = await api.downloadAppUpdate(
        updateInfo.latestVersion,
        updateInfo.assetUrl,
        updateInfo.assetName,
      );
      setInstalledUpdate(done);
      setUpdateProgress(null);
      if (done.needsRestart) {
        setUpdateBannerDismissed(true);
        setRestartPromptDismissed(false);
      } else {
        showToast(`Downloaded ${done.fileName}`);
      }
    } catch (e) {
      setUpdateProgress(null);
      const msg = String(e);
      setUpdateError(msg);
      showToast(`Update failed: ${msg}`);
    }
  }, [updateInfo, showToast]);

  const handleRestartForUpdate = useCallback(async () => {
    setRestartingForUpdate(true);
    try {
      await api.restartAppForUpdate();
    } catch (e) {
      setRestartingForUpdate(false);
      showToast(`Could not restart automatically: ${e}`);
    }
  }, [showToast]);

  const handleRestartLater = useCallback(() => {
    setRestartPromptDismissed(true);
    if (installedUpdate) {
      showToast(
        installedUpdate.mode === "installed"
          ? `Mirror v${installedUpdate.version} will launch next time you open the app`
          : `Mirror v${installedUpdate.version} will apply automatically when you close the app`,
      );
    }
  }, [installedUpdate, showToast]);

  const handleOpenUpdate = useCallback(
    async (openFolder = false) => {
      if (!installedUpdate) return;
      try {
        await api.openDownloadedUpdate(installedUpdate.filePath, openFolder);
      } catch (e) {
        showToast(`Could not open update: ${e}`);
      }
    },
    [installedUpdate, showToast],
  );

  useEffect(() => {
    api
      .getBootstrap()
      .then((info) => {
        setBoot(info);
        setTokenStatus(info.tokenStatus);
        setSettings(info.settings);
        if (
          info.settings.autoUpdate &&
          (typeof navigator === "undefined" || navigator.onLine)
        ) {
          handleCheckUpdates(true);
        }
      })
      .catch((e) => showToast(`Startup failed: ${e}`));
    refreshLibrary();

    // Probe real connectivity at startup; if offline, open Downloads immediately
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
  }, [refreshLibrary, recheckConnectivity, showToast]);

  useEffect(() => {
    const u1 = listen<DownloadRecord>("download-updated", (ev) => {
      const rec = ev.payload;
      setDownloads((prev) => {
        const idx = prev.findIndex((d) => d.id === rec.id);
        if (idx >= 0) {
          const copy = [...prev];
          copy[idx] = rec;
          return copy;
        }
        return [rec, ...prev];
      });
    });

    const u2 = listen<MpvLiveStatus>("mpv-status", (ev) => {
      if (ev.payload.running) {
        setMpvStatus(ev.payload);
      } else {
        setMpvStatus(null);
        api.getContinueWatching().then(setContinueWatching).catch(() => {});
      }
    });

    const u3 = listen<DepInstallProgress>("dep-install-progress", (ev) => {
      setDepProgress(ev.payload);
    });

    api.getSystemTheme().then(applySystemTheme).catch(() => {});
    const u4 = listen<SystemTheme>("system-theme-changed", (ev) => {
      applySystemTheme(ev.payload);
    });

    const u5 = listen<UpdateDownloadProgress>("update-download-progress", (ev) => {
      setUpdateProgress(ev.payload);
    });

    api.castGetState().then(setCastSnapshot).catch(() => {});
    const u6 = listen<CastSnapshot>("tv-cast-state", (ev) => {
      setCastSnapshot(ev.payload);
    });
    const u7 = listen<string>("tv-cast-event", (ev) => {
      showToast(ev.payload);
    });
    const u8 = listen<void>("tv-cast-progress-synced", () => {
      setProgressSyncVersion((v) => v + 1);
      api.getContinueWatching().then(setContinueWatching).catch(() => {});
    });

    return () => {
      u1.then((f) => f());
      u2.then((f) => f());
      u3.then((f) => f());
      u4.then((f) => f());
      u5.then((f) => f());
      u6.then((f) => f());
      u7.then((f) => f());
      u8.then((f) => f());
    };
  }, [showToast]);

  // Global keyboard shortcuts including Ctrl + / Ctrl - / Ctrl 0 zoom
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.ctrlKey || e.metaKey) {
        if (e.key === "+" || e.key === "=" || e.code === "NumpadAdd") {
          e.preventDefault();
          applyZoom(zoom + 0.1);
          return;
        }
        if (e.key === "-" || e.key === "_" || e.code === "NumpadSubtract") {
          e.preventDefault();
          applyZoom(zoom - 0.1);
          return;
        }
        if (e.key === "0" || e.code === "Numpad0") {
          e.preventDefault();
          applyZoom(1);
          return;
        }
        if (!activePlayback && e.key.toLowerCase() === "k") {
          e.preventDefault();
          setCastDrawerOpen(false);
          setSearchOpen((v) => !v);
          return;
        }
        if (!activePlayback && e.key.toLowerCase() === "t") {
          e.preventDefault();
          setSearchOpen(false);
          setPendingCastPlay(null);
          setCastDrawerError(null);
          castFromPlayerRef.current = false;
          setCastDrawerOpen((v) => !v);
          return;
        }
        if (!activePlayback && e.key.toLowerCase() === "b") {
          e.preventDefault();
          setSidebarCollapsed((prev) => {
            const next = !prev;
            try {
              localStorage.setItem(SIDEBAR_STORAGE_KEY, next ? "1" : "0");
            } catch {
              // ignore
            }
            return next;
          });
          return;
        }
      }

      if (activePlayback || castDrawerOpen || searchOpen || otpOpen) return;

      if (
        e.target instanceof HTMLInputElement ||
        e.target instanceof HTMLTextAreaElement ||
        e.target instanceof HTMLSelectElement
      ) {
        return;
      }
      if (e.key === "/") {
        e.preventDefault();
        setCastDrawerOpen(false);
        setSearchOpen(true);
      } else if (e.key === "1") {
        setDetailTarget(null);
        setNav("discover");
        setOtt("nf");
      } else if (e.key === "2") {
        setDetailTarget(null);
        setNav("discover");
        setOtt("pv");
      } else if (e.key === "3") {
        setDetailTarget(null);
        setNav("discover");
        setOtt("hs");
      } else if (e.key === "Escape" && detailTarget) {
        setDetailTarget(null);
      }
    };

    const onWheel = (e: WheelEvent) => {
      if (e.ctrlKey || e.metaKey) {
        e.preventDefault();
        applyZoom(zoom + (e.deltaY < 0 ? 0.1 : -0.1));
      }
    };

    window.addEventListener("keydown", onKey);
    window.addEventListener("wheel", onWheel, { passive: false });
    return () => {
      window.removeEventListener("keydown", onKey);
      window.removeEventListener("wheel", onWheel);
    };
  }, [activePlayback, castDrawerOpen, searchOpen, otpOpen, detailTarget, zoom, applyZoom]);

  // Mirror active TV playback to OS media controls (MPRIS / SMTC / Now Playing)
  // whenever no local desktop player is active.
  useEffect(() => {
    if (activePlayback) {
      osMediaOwnedByTvRef.current = false;
      return;
    }
    const tv = castSnapshot.activeTv;
    const status = castSnapshot.status;
    if (tv && castSnapshot.reachable && isCastStatusActive(status.state)) {
      osMediaOwnedByTvRef.current = true;
      const artist = status.episodeLabel
        ? `${status.episodeLabel} · ${tv.name}`
        : `On ${tv.name}`;
      api
        .updateOsMedia(status.title || tv.name, artist, status.state === "playing")
        .catch(() => {});
    } else if (osMediaOwnedByTvRef.current) {
      osMediaOwnedByTvRef.current = false;
      api.clearOsMedia().catch(() => {});
    }
  }, [
    activePlayback,
    castSnapshot.activeTv,
    castSnapshot.reachable,
    castSnapshot.status.state,
    castSnapshot.status.title,
    castSnapshot.status.episodeLabel,
  ]);

  useEffect(() => {
    if (activePlayback) return;
    const unlistenPromise = listen<string>("os-media-control", (ev) => {
      const snap = castSnapshotRef.current;
      if (!snap.activeTv || !snap.reachable || !isCastStatusActive(snap.status.state)) {
        return;
      }
      const action = ev.payload;
      if (
        action === "play" ||
        action === "pause" ||
        action === "toggle" ||
        action === "next" ||
        action === "stop"
      ) {
        api.castControl({ action }).catch(() => {});
      }
    });
    return () => {
      unlistenPromise.then((u) => u());
    };
  }, [activePlayback]);

  const findCompletedDownload = useCallback(
    (ottVal: Ott, contentId: string, offlineDownloadId?: string) => {
      if (offlineDownloadId) {
        const byId = downloads.find(
          (d) =>
            d.id === offlineDownloadId &&
            d.status === "completed" &&
            d.fileExists,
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
      // Prefer local completed downloads automatically in the embedded player
      const localDownload = findCompletedDownload(
        target.ott,
        target.contentId,
        target.offlineDownloadId,
      );

      if (localDownload) {
        if (forceMpv && boot?.mpvAvailable) {
          try {
            await api.playInMpv({
              url: localDownload.filePath,
              referer: "",
              ott: target.ott,
              titleId: target.titleId,
              contentId: target.contentId,
              seasonId: target.seasonId,
              title: target.title,
              epLabel: target.epLabel,
              epTitle: target.epTitle,
              poster: target.poster,
              backdrop: target.backdrop,
              startSec: target.startSec,
              hwAccel: settings.hwAccel,
              audioLang: target.trackPref?.audioLang ?? settings.defaultAudioLang,
              subLang: target.trackPref?.subLang ?? settings.defaultSubLang,
            });
            showToast(`Playing offline file "${target.title}" in mpv`);
            setActivePlayback(null);
            return;
          } catch (e) {
            showToast(`mpv launch failed: ${e}`);
          }
        }
        setActivePlayback({
          target: { ...target, offlineDownloadId: localDownload.id },
          session: null,
        });
        return;
      }

      if (target.offlineDownloadId) {
        showToast("Downloaded file is missing from disk");
        return;
      }

      if (isOffline) {
        showToast("You're offline — only downloaded titles can be played");
        return;
      }

      try {
        const session =
          prefetchedSession ??
          (await api.resolvePlayback(target.ott, target.contentId));

        const missingEmbeddedCodecs = boot ? !boot.embeddedCodecsReady : false;
        const useMpv =
          forceMpv ||
          (settings.playerEngine === "mpv" && boot?.mpvAvailable) ||
          (missingEmbeddedCodecs && boot?.mpvAvailable);

        if (useMpv) {
          await api.playInMpv({
            url: session.directUrl,
            referer: session.referer,
            ott: target.ott,
            titleId: target.titleId,
            contentId: target.contentId,
            seasonId: target.seasonId,
            title: target.title,
            epLabel: target.epLabel,
            epTitle: target.epTitle,
            poster: target.poster,
            backdrop: target.backdrop,
            startSec: target.startSec,
            hwAccel: settings.hwAccel,
            audioLang: target.trackPref?.audioLang ?? settings.defaultAudioLang,
            subLang: target.trackPref?.subLang ?? settings.defaultSubLang,
          });
          showToast(
            missingEmbeddedCodecs && !forceMpv && settings.playerEngine === "embedded"
              ? `Opened in mpv (install gst-plugins-good & gst-libav for embedded playback)`
              : `Playing "${target.title}" in mpv`,
          );
          setActivePlayback(null);
        } else {
          setActivePlayback({ target, session });
        }
      } catch (err) {
        const msg = String(err);
        if (msg.includes("NO_TOKEN")) {
          setPendingAction(() => () => startPlayback(target, forceMpv));
          setOtpOpen(true);
        } else {
          if (
            msg.toLowerCase().includes("network") ||
            msg.toLowerCase().includes("dns") ||
            msg.toLowerCase().includes("connect")
          ) {
            setIsOffline(true);
          }
          showToast(`Playback failed: ${msg}`);
        }
      }
    },
    [
      findCompletedDownload,
      isOffline,
      settings,
      boot,
      showToast,
    ],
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
    }) => {
      try {
        await api.enqueueDownload({
          ...req,
          quality: "best",
          audioLang: settings.defaultAudioLang,
        });
        showToast(
          `Queued download: ${req.title}${req.epLabel ? ` (${req.epLabel})` : ""}`,
        );
      } catch (err) {
        const msg = String(err);
        if (msg.includes("NO_TOKEN")) {
          setPendingAction(() => () => handleEnqueueDownload(req));
          setOtpOpen(true);
        } else {
          showToast(`Download failed: ${msg}`);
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
      }[],
      label: string,
    ) => {
      if (items.length === 0) {
        showToast("All episodes are already downloaded or queued");
        return;
      }
      try {
        const queued = await api.enqueueDownloadsBatch(
          items.map((req) => ({
            ...req,
            quality: "best",
            audioLang: settings.defaultAudioLang,
          })),
        );
        if (queued.length === 0) {
          showToast("All episodes are already downloaded or queued");
        } else {
          showToast(`Queued ${queued.length} ${queued.length === 1 ? "episode" : "episodes"} (${label})`);
        }
      } catch (err) {
        const msg = String(err);
        if (msg.includes("NO_TOKEN")) {
          setPendingAction(() => () => handleEnqueueDownloadBatch(items, label));
          setOtpOpen(true);
        } else {
          showToast(`Batch download failed: ${msg}`);
        }
      }
    },
    [settings.defaultAudioLang, showToast],
  );

  const handlePauseDownload = useCallback(
    async (id: string) => {
      try {
        await api.pauseDownload(id);
      } catch (e) {
        showToast(`Pause failed: ${e}`);
      }
    },
    [showToast],
  );

  const handleResumeDownload = useCallback(
    async (id: string) => {
      try {
        await api.resumeDownload(id);
      } catch (err) {
        const msg = String(err);
        if (msg.includes("NO_TOKEN")) {
          setPendingAction(() => () => handleResumeDownload(id));
          setOtpOpen(true);
        } else {
          showToast(`Resume failed: ${msg}`);
        }
      }
    },
    [showToast],
  );

  const handleCancelDownload = useCallback(
    async (id: string) => {
      await api.cancelDownload(id).catch(() => {});
    },
    [],
  );

  const handleUpdateSettings = async (next: AppSettings) => {
    setSettings(next);
    try {
      await api.saveSettings(next);
    } catch (e) {
      showToast(`Failed to save settings: ${e}`);
    }
  };

  const applyDepsUpdate = useCallback((deps: DependencyStatus) => {
    setBoot((b) =>
      b
        ? {
            ...b,
            mpvAvailable: deps.mpvAvailable,
            ffmpegAvailable: deps.ffmpegAvailable,
            embeddedCodecsReady: deps.embeddedCodecsReady,
            dependencies: deps,
          }
        : b,
    );
  }, []);

  const handleRecheckDeps = useCallback(async () => {
    try {
      const deps = await api.checkDependencies();
      applyDepsUpdate(deps);
      showToast("Requirements refreshed");
    } catch (e) {
      showToast(`Check failed: ${e}`);
    }
  }, [applyDepsUpdate, showToast]);

  const handleInstallFfmpeg = useCallback(async () => {
    setDepProgress({ tool: "ffmpeg", stage: "Preparing…", progress: 2 });
    try {
      const deps = await api.installFfmpeg();
      applyDepsUpdate(deps);
      showToast("ffmpeg installed — offline downloads are ready");
    } catch (e) {
      showToast(String(e));
    } finally {
      setDepProgress(null);
    }
  }, [applyDepsUpdate, showToast]);

  const handleInstallMpv = useCallback(async () => {
    setDepProgress({ tool: "mpv", stage: "Starting winget…", progress: 10 });
    try {
      const deps = await api.installMpv();
      applyDepsUpdate(deps);
      showToast("mpv installed");
    } catch (e) {
      showToast(String(e));
    } finally {
      setDepProgress(null);
    }
  }, [applyDepsUpdate, showToast]);

  const handleClearCaches = async () => {
    try {
      const stats = await api.clearCaches();
      setBoot((b) => (b ? { ...b, cacheStats: stats } : b));
      showToast("Artwork & catalog caches cleared");
    } catch (e) {
      showToast(`Cache clear failed: ${e}`);
    }
  };

  const handleOpenTitle = useCallback((o: Ott, id: string) => {
    setDetailTarget({ ott: o, id });
  }, []);

  const handleOpenSearch = useCallback(() => {
    setCastDrawerOpen(false);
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

  const handleToggleSidebar = useCallback(() => {
    setSidebarCollapsed((prev) => {
      const next = !prev;
      try {
        localStorage.setItem(SIDEBAR_STORAGE_KEY, next ? "1" : "0");
      } catch {
        // ignore
      }
      return next;
    });
  }, []);

  const handleSelectNav = useCallback((tab: NavTab) => {
    setDetailTarget(null);
    setNav(tab);
  }, []);

  const handleStopMpv = useCallback(() => {
    api.stopMpv().catch(() => {});
    setMpvStatus(null);
  }, []);

  const dispatchCastPlayRequest = useCallback(
    async (req: CastPlayRequest, fromPlayer = false) => {
      const tv = castSnapshot.activeTv;
      if (!tv) {
        castFromPlayerRef.current = fromPlayer;
        setPendingCastPlay(req);
        setCastDrawerError(null);
        setSearchOpen(false);
        setCastDrawerOpen(true);
        return;
      }
      setCastingContentId(req.contentId);
      try {
        await api.castPlay(req);
        setPendingCastPlay(null);
        setCastDrawerError(null);
        showToast(`Playing on ${tv.name}`);
        if (mpvStatus?.running) {
          api.stopMpv().catch(() => {});
          setMpvStatus(null);
        }
        if (fromPlayer) {
          castFromPlayerRef.current = false;
          setActivePlayback(null);
          api.getContinueWatching().then(setContinueWatching).catch(() => {});
        }
      } catch (e) {
        const msg = String(e) || `Could not reach ${tv.name}`;
        castFromPlayerRef.current = fromPlayer;
        setPendingCastPlay(req);
        setCastDrawerError(msg);
        setSearchOpen(false);
        setCastDrawerOpen(true);
        showToast(msg);
      } finally {
        setCastingContentId((curr) => (curr === req.contentId ? null : curr));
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
      handleCastTarget(
        {
          ott: item.ott,
          titleId: item.titleId,
          contentId: item.contentId,
          seasonId: item.seasonId,
          title: item.title,
          epLabel: item.epLabel,
          epTitle: item.epTitle,
          poster: item.poster,
          backdrop: item.backdrop,
          startSec: item.positionSec,
        },
        item.positionSec,
        false,
      );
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

          if (latest?.seasonId && latest.seasonId !== targetSeasonId) {
            const matchedSeason = detail.seasons.find((s) => s.id === latest!.seasonId);
            if (matchedSeason) {
              targetSeasonId = matchedSeason.id;
              try {
                const loaded = await api.getSeason(o, matchedSeason.id, 1);
                if (loaded.items.length > 0) eps = loaded.items;
              } catch {
                // fall back to initial episodes
              }
            }
          }

          const seasonNum =
            detail.seasons.find((s) => s.id === targetSeasonId)?.number ?? 1;
          const epIdx = latest
            ? eps.findIndex((ep) => ep.id === latest!.contentId)
            : -1;
          const matchedEp = epIdx >= 0 ? eps[epIdx] : eps[0];
          const nextEp =
            epIdx >= 0 ? eps[epIdx + 1] : eps.length > 1 ? eps[1] : undefined;

          if (matchedEp) {
            const prog = progress[matchedEp.id];
            const ratio =
              prog && prog.durationSec > 0 ? prog.positionSec / prog.durationSec : 0;
            const startSec = prog && ratio < 0.95 ? prog.positionSec : 0;
            await startPlayback(
              {
                ott: o,
                titleId: id,
                contentId: matchedEp.id,
                seasonId: targetSeasonId,
                title: detail.title,
                epLabel: `S${seasonNum} · E${matchedEp.num}`,
                epTitle: matchedEp.title,
                poster,
                backdrop,
                startSec,
                nextEpisode: nextEp
                  ? {
                      contentId: nextEp.id,
                      seasonId: targetSeasonId,
                      epLabel: `S${seasonNum} · E${nextEp.num}`,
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
          // Series with no episodes loaded — fall back to details page
          setDetailTarget({ ott: o, id });
          return;
        }

        const prog = progress[id];
        const ratio =
          prog && prog.durationSec > 0 ? prog.positionSec / prog.durationSec : 0;
        const startSec = prog && ratio < 0.95 ? prog.positionSec : 0;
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
        showToast(`Could not start playback: ${e}`);
        setDetailTarget({ ott: o, id });
      }
    },
    [startPlayback, showToast],
  );

  const handleOpenTvRemote = useCallback(() => {
    setSearchOpen(false);
    setPendingCastPlay(null);
    setCastDrawerError(null);
    castFromPlayerRef.current = false;
    setCastDrawerOpen(true);
  }, []);

  const handleMiniBarUnlockTv = useCallback(async () => {
    const tv = castSnapshot.activeTv;
    if (!tv) return;
    if (castSnapshot.tokenSyncState === "needs_desktop_otp") {
      setOtpOpen(true);
      return;
    }
    try {
      await api.castSyncToken();
      const fresh = await api.castRefreshStatus();
      if (fresh.status.state === "otp_required") {
        setOtpOpen(true);
      } else {
        showToast(`Unlocked ${tv.name}`);
      }
    } catch {
      setOtpOpen(true);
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
    <div className="h-screen w-screen flex bg-[#08080a] text-[#f4f4f6] overflow-hidden">
      <SplashScreen
        ready={boot !== null}
        status={
          boot === null
            ? "Starting cinema engine…"
            : isOffline
              ? "Offline mode · Loading Downloads"
              : "Ready"
        }
      />
      <Sidebar
        active={nav}
        collapsed={sidebarCollapsed}
        isOffline={isOffline}
        offlineReadyCount={offlineReadyCount}
        onRetryOnline={handleRetryOnline}
        onToggleCollapse={handleToggleSidebar}
        onSelect={handleSelectNav}
        onOpenSearch={handleOpenSearch}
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
            <div
              className={
                detailTarget
                  ? "hidden"
                  : "h-full w-full animate-view"
              }
            >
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
                activeTv={castSnapshot.activeTv}
                tvReachable={castSnapshot.reachable}
                onMarkOffline={handleMarkOffline}
                onRetryOnline={handleRetryOnline}
                onOpenDownloads={handleOpenDownloads}
                onOpenSearch={handleOpenSearch}
                onPlayOffline={(target) => startPlayback(target, false)}
                onOpenTitle={handleOpenTitle}
                onPlayNow={handlePlayNow}
                onResumeProgress={(item) =>
                  startPlayback({
                    ott: item.ott,
                    titleId: item.titleId,
                    contentId: item.contentId,
                    seasonId: item.seasonId,
                    title: item.title,
                    epLabel: item.epLabel,
                    epTitle: item.epTitle,
                    poster: item.poster,
                    backdrop: item.backdrop,
                    startSec: item.positionSec,
                  })
                }
                onCastProgress={handleCastProgress}
                onRemoveContinue={async (o, tid) => {
                  await api.removeContinueWatching(o, tid).catch(() => {});
                  setContinueWatching((prev) =>
                    prev.filter((p) => !(p.ott === o && p.titleId === tid)),
                  );
                }}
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
                activeTv={castSnapshot.activeTv}
                tvReachable={castSnapshot.reachable}
                activeCastStatus={castSnapshot.status}
                castingContentId={castingContentId}
                progressSyncVersion={progressSyncVersion}
                onBack={() => setDetailTarget(null)}
                onOpenTitle={handleOpenTitle}
                onPlay={(target, forceMpv) => startPlayback(target, forceMpv)}
                onCastToTv={(target) => handleCastTarget(target, undefined, false)}
                onOpenTvRemote={handleOpenTvRemote}
                onEnqueueDownload={handleEnqueueDownload}
                onEnqueueDownloadBatch={handleEnqueueDownloadBatch}
                onPauseDownload={handlePauseDownload}
                onResumeDownload={handleResumeDownload}
                onCancelDownload={handleCancelDownload}
                onWatchlistChanged={() =>
                  api.getWatchlist().then(setWatchlist).catch(() => {})
                }
                onProgressChanged={() =>
                  api.getContinueWatching().then(setContinueWatching).catch(() => {})
                }
                onToast={showToast}
              />
            </div>
          ) : nav === "search" ? (
            <div key={viewKey} className="h-full w-full animate-view">
              <SearchView
                proxyBaseUrl={proxyBaseUrl}
                onOpenTitle={(o, id) => setDetailTarget({ ott: o, id })}
              />
            </div>
          ) : nav === "watchlist" ? (
            <div key={viewKey} className="h-full w-full animate-view">
              <WatchlistView
                items={watchlist}
                proxyBaseUrl={proxyBaseUrl}
                onOpenTitle={(o, id) => setDetailTarget({ ott: o, id })}
                onRemove={async (item) => {
                  await api.toggleWatchlist(item).catch(() => {});
                  setWatchlist((prev) =>
                    prev.filter(
                      (w) => !(w.ott === item.ott && w.titleId === item.titleId),
                    ),
                  );
                }}
                onGoDiscover={() => setNav("discover")}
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
                depProgress={depProgress}
                onInstallFfmpeg={handleInstallFfmpeg}
                isOffline={isOffline}
                checkingOnline={checkingOnline}
                onRetryOnline={() => recheckConnectivity(false)}
                onPlayOffline={(target) => startPlayback(target, false)}
                onPause={handlePauseDownload}
                onResume={handleResumeDownload}
                onCancel={handleCancelDownload}
                onDelete={async (id) => {
                  await api.deleteDownload(id, true).catch(() => {});
                  setDownloads((prev) => prev.filter((d) => d.id !== id));
                }}
                onOpenOtp={() => setOtpOpen(true)}
              />
            </div>
          ) : nav === "settings" ? (
            <div key={viewKey} className="h-full w-full animate-view">
              <SettingsView
                currentVersion={boot?.currentVersion ?? pkg.version}
                settings={settings}
                cacheStats={boot?.cacheStats ?? { fileCount: 0, totalBytes: 0 }}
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
                updateError={updateError}
                activeTv={castSnapshot.activeTv}
                tvReachable={castSnapshot.reachable}
                savedTvCount={castSnapshot.savedTvs.length}
                onOpenTvRemote={handleOpenTvRemote}
                onCheckUpdates={() => handleCheckUpdates(false)}
                onDownloadUpdate={handleDownloadUpdate}
                onRestartForUpdate={handleRestartForUpdate}
                onOpenUpdate={handleOpenUpdate}
                onRecheckDeps={handleRecheckDeps}
                onInstallFfmpeg={handleInstallFfmpeg}
                onInstallMpv={handleInstallMpv}
                onChangeZoom={(z) => applyZoom(z, false)}
                onOpenOtp={() => setOtpOpen(true)}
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
                showToast(String(e) || "Could not reach TV");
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
          <Suspense fallback={<div className="fixed inset-0 z-50 bg-[#08080a]" />}>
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
              onUpdateSubtitleStyle={(patch) =>
                handleUpdateSettings({
                  ...settings,
                  subtitleStyle: { ...settings.subtitleStyle, ...patch },
                })
              }
              onExit={() => {
                setActivePlayback(null);
                api.getContinueWatching().then(setContinueWatching).catch(() => {});
              }}
              onRetry={(t, pos) => startPlayback({ ...t, startSec: pos }, false)}
              onOpenSettings={() => {
                setDetailTarget(null);
                setNav("settings");
              }}
              onPlayNext={(nextTarget, prefetched) =>
                startPlayback(nextTarget, false, prefetched)
              }
              onHandoffMpv={(t, pos) =>
                startPlayback({ ...t, startSec: pos }, true)
              }
              onCastHandoff={(t, pos, tracks) => handleCastTarget(t, pos, true, tracks)}
              onNeedOtp={(resumeSec) => {
                const current = activePlayback.target;
                const nextTarget =
                  resumeSec !== undefined && resumeSec > 0
                    ? { ...current, startSec: resumeSec }
                    : current;
                setActivePlayback(null);
                setPendingAction(() => () => startPlayback(nextTarget, false));
                setOtpOpen(true);
              }}
              onProgressSaved={() =>
                api.getContinueWatching().then(setContinueWatching).catch(() => {})
              }
              onToast={showToast}
            />
          </Suspense>
        </div>
      )}

      <SearchPalette
        open={searchOpen}
        proxyBaseUrl={proxyBaseUrl}
        onClose={() => setSearchOpen(false)}
        onOpenTitle={(o, id) => setDetailTarget({ ott: o, id })}
      />

      <TvRemoteDrawer
        open={castDrawerOpen}
        snapshot={castSnapshot}
        proxyBaseUrl={proxyBaseUrl}
        pendingPlay={pendingCastPlay}
        initialError={castDrawerError}
        onClearInitialError={() => setCastDrawerError(null)}
        onNeedDesktopOtp={(queuedCast) => {
          setCastDrawerOpen(false);
          setPendingCastPlay(null);
          if (queuedCast) {
            reopenDrawerAfterOtpRef.current = false;
            const fromPlayer = castFromPlayerRef.current;
            setPendingAction(() => () => dispatchCastPlayRequest(queuedCast, fromPlayer));
          } else {
            reopenDrawerAfterOtpRef.current = true;
          }
          setOtpOpen(true);
        }}
        onPlaySent={(tvName) => {
          setPendingCastPlay(null);
          setCastDrawerError(null);
          showToast(`Playing on ${tvName}`);
          if (mpvStatus?.running) {
            api.stopMpv().catch(() => {});
            setMpvStatus(null);
          }
          if (castFromPlayerRef.current) {
            castFromPlayerRef.current = false;
            setActivePlayback(null);
            api.getContinueWatching().then(setContinueWatching).catch(() => {});
          }
        }}
        onToast={showToast}
        onClose={() => {
          setCastDrawerOpen(false);
          setPendingCastPlay(null);
          setCastDrawerError(null);
          castFromPlayerRef.current = false;
        }}
      />

      <OtpModal
        open={otpOpen}
        onClose={() => {
          setOtpOpen(false);
          setPendingAction(null);
          reopenDrawerAfterOtpRef.current = false;
          castFromPlayerRef.current = false;
        }}
        onSuccess={(status) => {
          setOtpOpen(false);
          setTokenStatus(status);
          showToast("Stream token updated");
          const retry = pendingAction;
          setPendingAction(null);
          if (retry) {
            retry();
          } else if (reopenDrawerAfterOtpRef.current) {
            reopenDrawerAfterOtpRef.current = false;
            setCastDrawerOpen(true);
          }
        }}
      />

      {updateInfo?.updateAvailable &&
        !installedUpdate?.needsRestart &&
        !updateBannerDismissed &&
        !activePlayback && (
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
                  onClick={() => setUpdateBannerDismissed(true)}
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
                    onClick={() => handleOpenUpdate(false)}
                    className="btn-press flex-1 h-8.5 px-3 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
                  >
                    <Download className="h-3.5 w-3.5" />
                    <span>Open package</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => handleOpenUpdate(true)}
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
                  onClick={handleDownloadUpdate}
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

      {installedUpdate?.needsRestart && !restartPromptDismissed && !activePlayback && (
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
              onClick={handleRestartLater}
              className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[#d4d4dc] text-[12px] font-medium cursor-pointer disabled:opacity-50"
            >
              Later
            </button>
            <button
              type="button"
              disabled={restartingForUpdate}
              onClick={handleRestartForUpdate}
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

      {toast && (
        <div
          role="status"
          aria-live="polite"
          aria-atomic="true"
          className={`animate-toast fixed left-1/2 z-[80] px-3.5 py-2 rounded-lg surface-popover text-[12.5px] font-medium text-[#f4f4f6] ${
            showCastMiniBar ? "bottom-20" : "bottom-6"
          }`}
        >
          {toast}
        </div>
      )}
    </div>
  );
}
