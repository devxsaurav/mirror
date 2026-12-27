import { useCallback, useEffect, useRef, useState } from "react";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWebview } from "@tauri-apps/api/webview";
import { getCurrentWindow } from "@tauri-apps/api/window";
import {
  MIRROR_EVENTS,
  useCastStore,
  useDownloadsStore,
  useLibraryStore,
  useSettingsStore,
  useUpdaterStore,
  type CastSnapshot,
  type DepInstallProgress,
  type DownloadRecord,
  type Ott,
  type SystemTheme,
  type UpdateDownloadProgress,
} from "@mirror/client";
import { api } from "../api";
import { getViewerId } from "../profiles/session";
import { isCastStatusActive } from "../components/CastMiniBar";
import type { MpvLiveStatus, NavTab } from "../components/Sidebar";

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

const themeProperties = new Set<string>();

export function applySystemTheme(theme: SystemTheme | null) {
  const root = document.documentElement;
  // Keep artwork overlays and controls on a consistent dark palette.
  if (!theme || theme.mode === "light") {
    for (const name of themeProperties) root.style.removeProperty(name);
    themeProperties.clear();
    delete root.dataset.dynamicTheme;
    delete root.dataset.glass;
    root.style.colorScheme = "dark";
    return;
  }

  root.dataset.dynamicTheme = theme.mode;
  root.dataset.glass = theme.glassEnabled ? "on" : "off";
  root.style.colorScheme = theme.mode;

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
    "--hairline": `rgba(${hexToRgbTriplet(theme.outlineVariant)}, 0.42)`,
    "--hairline-strong": `rgba(${hexToRgbTriplet(theme.outline)}, 0.38)`,
  };
  for (const [k, v] of Object.entries(vars)) {
    themeProperties.add(k);
    root.style.setProperty(k, v);
  }
}

export function readSavedSidebarCollapsed(): boolean {
  try {
    return localStorage.getItem(SIDEBAR_STORAGE_KEY) === "1";
  } catch {
    return false;
  }
}

export function writeSavedSidebarCollapsed(collapsed: boolean): void {
  try {
    localStorage.setItem(SIDEBAR_STORAGE_KEY, collapsed ? "1" : "0");
  } catch {
    // ignore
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

export function useWindowZoom(showToast: (msg: string) => void) {
  const [zoom, setZoom] = useState<number>(readSavedZoom);

  const applyZoom = useCallback(
    (nextZoom: number, notify = true) => {
      const clamped =
        Math.round(Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, nextZoom)) * 100) / 100;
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

  useEffect(() => {
    if (zoom !== 1) {
      getCurrentWebview()
        .setZoom(zoom)
        .catch(() => {});
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  return { zoom, applyZoom };
}

export function useWindowFullscreen(enabled: boolean): boolean {
  const [isFullscreen, setIsFullscreen] = useState(false);

  useEffect(() => {
    if (!enabled) {
      setIsFullscreen(false);
      return;
    }
    let disposed = false;
    const win = getCurrentWindow();
    const sync = () => {
      win
        .isFullscreen()
        .then((fs) => {
          if (!disposed) setIsFullscreen(fs);
        })
        .catch(() => {});
    };
    sync();
    const unlistenResize = win.onResized(() => {
      sync();
    });
    return () => {
      disposed = true;
      unlistenResize.then((u) => u()).catch(() => {});
    };
  }, [enabled]);

  return isFullscreen;
}

export function useDesktopEvents(
  showToast: (msg: string) => void,
  onMpvStatus: (status: MpvLiveStatus | null) => void,
  onOpenSettings?: () => void,
) {
  const onOpenSettingsRef = useRef(onOpenSettings);
  onOpenSettingsRef.current = onOpenSettings;

  useEffect(() => {
    const u1 = listen<DownloadRecord>(MIRROR_EVENTS.DOWNLOAD_UPDATED, (ev) => {
      useDownloadsStore.getState().upsertDownload(ev.payload);
    });

    const u2 = listen<MpvLiveStatus>(MIRROR_EVENTS.MPV_STATUS, (ev) => {
      if (ev.payload.running) {
        onMpvStatus(ev.payload);
      } else {
        onMpvStatus(null);
        useLibraryStore.getState().refreshLibrary().catch(() => {});
      }
    });

    const u3 = listen<DepInstallProgress>(MIRROR_EVENTS.DEP_INSTALL_PROGRESS, (ev) => {
      useSettingsStore.getState().setDepProgress(ev.payload);
    });

    api.getSystemTheme().then(applySystemTheme).catch(() => {});
    const u4 = listen<SystemTheme>(MIRROR_EVENTS.SYSTEM_THEME_CHANGED, (ev) => {
      applySystemTheme(ev.payload);
    });

    const u5 = listen<UpdateDownloadProgress>(
      MIRROR_EVENTS.UPDATE_DOWNLOAD_PROGRESS,
      (ev) => {
        useUpdaterStore.getState().setUpdateProgress(ev.payload);
      },
    );

    useCastStore.getState().loadCastState().catch(() => {});
    const u6 = listen<CastSnapshot>(MIRROR_EVENTS.TV_CAST_STATE, (ev) => {
      useCastStore.getState().setCastSnapshot(ev.payload);
    });
    const u7 = listen<string>(MIRROR_EVENTS.TV_CAST_EVENT, (ev) => {
      showToast(ev.payload);
    });
    const u8 = listen<void>(MIRROR_EVENTS.TV_CAST_PROGRESS_SYNCED, () => {
      useLibraryStore.getState().bumpProgressSync();
      useLibraryStore.getState().refreshLibrary().catch(() => {});
    });
    const u9 = listen<{ profileId?: string } | null>(MIRROR_EVENTS.PROGRESS_UPDATED, (ev) => {
      if (ev.payload?.profileId && ev.payload.profileId !== getViewerId()) return;
      useLibraryStore.getState().bumpProgressSync();
      useLibraryStore.getState().refreshLibrary().catch(() => {});
    });
    const u10 = listen<void>("open-settings", () => {
      onOpenSettingsRef.current?.();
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
      u9.then((f) => f());
      u10.then((f) => f());
    };
  }, [showToast, onMpvStatus]);
}

export function useOsMediaMirror(
  activePlaybackOpen: boolean,
  castSnapshot: CastSnapshot,
) {
  const osMediaOwnedByTvRef = useRef(false);
  const castSnapshotRef = useRef(castSnapshot);
  castSnapshotRef.current = castSnapshot;

  useEffect(() => {
    if (activePlaybackOpen) {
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
    activePlaybackOpen,
    castSnapshot.activeTv,
    castSnapshot.reachable,
    castSnapshot.status.state,
    castSnapshot.status.title,
    castSnapshot.status.episodeLabel,
  ]);

  useEffect(() => {
    if (activePlaybackOpen) return;
    const unlistenPromise = listen<string>(MIRROR_EVENTS.OS_MEDIA_CONTROL, (ev) => {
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
  }, [activePlaybackOpen]);
}

export function useDesktopShortcuts(params: {
  activePlaybackOpen: boolean;
  castDrawerOpen: boolean;
  searchOpen: boolean;
  otpOpen: boolean;
  discoveryPreviewOpen?: boolean;
  hasDetailTarget: boolean;
  zoom: number;
  applyZoom: (z: number) => void;
  onToggleSearch: () => void;
  onOpenSearch: () => void;
  onToggleCastDrawer: () => void;
  onToggleSidebar: () => void;
  onOpenSettings?: () => void;
  onSelectOtt: (ott: Ott) => void;
  onCloseDetail: () => void;
  onSetNav: (tab: NavTab) => void;
}) {
  const {
    activePlaybackOpen,
    castDrawerOpen,
    searchOpen,
    otpOpen,
    discoveryPreviewOpen = false,
    hasDetailTarget,
    zoom,
    applyZoom,
    onToggleSearch,
    onOpenSearch,
    onToggleCastDrawer,
    onToggleSidebar,
    onOpenSettings,
    onSelectOtt,
    onCloseDetail,
    onSetNav,
  } = params;

  const zoomRef = useRef(zoom);
  zoomRef.current = zoom;
  const wheelDeltaAccumRef = useRef(0);
  const lastWheelEventAtRef = useRef(0);
  const lastWheelZoomAtRef = useRef(0);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.ctrlKey || e.metaKey) {
        if (e.key === "+" || e.key === "=" || e.code === "NumpadAdd") {
          e.preventDefault();
          applyZoom(zoomRef.current + 0.1);
          return;
        }
        if (e.key === "-" || e.key === "_" || e.code === "NumpadSubtract") {
          e.preventDefault();
          applyZoom(zoomRef.current - 0.1);
          return;
        }
        if (e.key === "0" || e.code === "Numpad0") {
          e.preventDefault();
          applyZoom(1);
          return;
        }
        if (!activePlaybackOpen && !otpOpen && e.key.toLowerCase() === "k") {
          e.preventDefault();
          onToggleSearch();
          return;
        }
        if ((!activePlaybackOpen || castDrawerOpen) && !otpOpen && e.key.toLowerCase() === "t") {
          e.preventDefault();
          onToggleCastDrawer();
          return;
        }
        if (!activePlaybackOpen && !otpOpen && e.key.toLowerCase() === "b") {
          e.preventDefault();
          onToggleSidebar();
          return;
        }
        if (!activePlaybackOpen && !otpOpen && e.key === "," && onOpenSettings) {
          e.preventDefault();
          onOpenSettings();
          return;
        }
      }

      if (activePlaybackOpen || castDrawerOpen || searchOpen || otpOpen || discoveryPreviewOpen) {
        return;
      }

      if (
        e.target instanceof HTMLInputElement ||
        e.target instanceof HTMLTextAreaElement ||
        e.target instanceof HTMLSelectElement
      ) {
        return;
      }
      if (e.key === "/") {
        e.preventDefault();
        onOpenSearch();
      } else if (e.key === "1") {
        onCloseDetail();
        onSetNav("discover");
        onSelectOtt("nf");
      } else if (e.key === "2") {
        onCloseDetail();
        onSetNav("discover");
        onSelectOtt("pv");
      } else if (e.key === "3") {
        onCloseDetail();
        onSetNav("discover");
        onSelectOtt("hs");
      } else if (e.key === "4") {
        onCloseDetail();
        onSetNav("discover");
        onSelectOtt("anime");
      } else if (e.key === "5") {
        onCloseDetail();
        onSetNav("discover");
        onSelectOtt("vega");
      } else if (e.key === "Escape" && hasDetailTarget) {
        onCloseDetail();
      }
    };

    const onWheel = (e: WheelEvent) => {
      if (!(e.ctrlKey || e.metaKey)) return;
      e.preventDefault();
      const rawDelta =
        e.deltaMode === 1
          ? e.deltaY * 32
          : e.deltaMode === 2
            ? e.deltaY * 240
            : e.deltaY;
      if (rawDelta === 0) return;

      const now = Date.now();
      if (
        now - lastWheelEventAtRef.current > 350 ||
        (wheelDeltaAccumRef.current !== 0 &&
          Math.sign(wheelDeltaAccumRef.current) !== Math.sign(rawDelta))
      ) {
        wheelDeltaAccumRef.current = 0;
      }
      lastWheelEventAtRef.current = now;
      wheelDeltaAccumRef.current += rawDelta;

      const STEP_THRESHOLD = 40;
      if (
        Math.abs(wheelDeltaAccumRef.current) >= STEP_THRESHOLD &&
        now - lastWheelZoomAtRef.current >= 80
      ) {
        const dir = wheelDeltaAccumRef.current < 0 ? 1 : -1;
        wheelDeltaAccumRef.current = 0;
        lastWheelZoomAtRef.current = now;
        applyZoom(zoomRef.current + dir * 0.1);
      }
    };

    window.addEventListener("keydown", onKey);
    window.addEventListener("wheel", onWheel, { passive: false });
    return () => {
      window.removeEventListener("keydown", onKey);
      window.removeEventListener("wheel", onWheel);
    };
  }, [
    activePlaybackOpen,
    castDrawerOpen,
    searchOpen,
    otpOpen,
    discoveryPreviewOpen,
    hasDetailTarget,
    applyZoom,
    onToggleSearch,
    onOpenSearch,
    onToggleCastDrawer,
    onToggleSidebar,
    onOpenSettings,
    onSelectOtt,
    onCloseDetail,
    onSetNav,
  ]);
}
