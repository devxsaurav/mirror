import { createProgressWriter } from "../api";
import { useExitPresence } from "@mirror/ui";
import { Fragment, ReactNode, useCallback, useEffect, useRef, useState } from "react";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWindow, LogicalSize } from "@tauri-apps/api/window";
import {
  exitElementFullscreen,
  exitVideoPip,
  filterAnimeProvidersForAudio,
  formatAnimePlaybackError,
  formatAnimeProviderName,
  getAnimeAudioFromIds,
  getAnimeAudioLabel,
  getFullscreenElement,
  isAnimeOtt,
  isCompletedMs,
  isDirectVideoSession,
  isVideoInPip,
  parseSubtitleLine,
  requestElementFullscreen,
  resolveAnimePreferences,
  resolveSkipSegments,
  SegmentSkipper,
  supportsVideoPip,
  switchAnimeEpisodeAudio,
  switchAnimeSeasonAudio,
  toggleVideoPip,
  type AnimeAudioEdition,
  type AnimeProviderInfo,
  type AnimeSkipRanges,
  type AutoplayOutcome,
  type SkipSegmentKind,
  type WebKitDocumentLike,
  type WebKitFullscreenElementLike,
  type WebKitVideoLike,
} from "@mirror/client";
import { MirrorLogo } from "@mirror/ui";
import {
  ArrowLeft,
  Captions,
  Cast,
  Check,
  EyeOff,
  FastForward,
  Gauge,
  Keyboard,
  KeyRound,
  Languages,
  Loader2,
  Maximize,
  Minimize,
  MoreHorizontal,
  Pause,
  PictureInPicture2,
  Play,
  RefreshCw,
  RotateCcw,
  RotateCw,
  Server,
  Settings,
  SkipForward,
  Tv,
  Upload,
  Volume1,
  Volume2,
  VolumeX,
} from "lucide-react";
import { api, formatTime } from "../api";
import { useDiscord } from "../discord";
import { subtitleHeightPercent, subtitleTextShadow } from "../subtitleStyle";
import { useEmbeddedPlaybackReporter } from "../hooks/useEmbeddedPlaybackReporter";
import {
  EXTERNAL_SUBTITLE_TRACK_LABEL,
  readAnimeHeight,
  usePlaybackEngine,
} from "../hooks/usePlaybackEngine";
import {
  buildAnimeProviderSwitchTarget,
  buildNextEpisodeTarget,
  resolveAnimeProviderRequest,
  resolveNextAnimeProvider,
} from "./videoPlayerAnime";
import {
  isBufferHealthy,
  isDataSaverOn,
  preloadFirstSegment,
} from "./nextEpisodePreload";
import type {
  ActivePlaybackTarget,
  AppSettings,
  PlaybackSession,
  SavedTvDevice,
  SkipRange,
  SubtitleStyle,
} from "../types";

interface VideoPlayerProps {
  target: ActivePlaybackTarget;
  session: PlaybackSession | null;
  proxyBaseUrl: string;
  settings: AppSettings;
  mpvAvailable: boolean;
  embeddedCodecsReady: boolean;
  platform?: string;
  activeTv: SavedTvDevice | null;
  tvReachable: boolean;
  overlayOpen?: boolean;
  isOffline?: boolean;
  initialError?: string | null;
  onUpdateSubtitleStyle: (patch: Partial<SubtitleStyle>) => void;
  onRememberAnimeAudio?: (audio: AnimeAudioEdition) => void;
  onExit: () => void;
  onRetry: (target: ActivePlaybackTarget, currentTime: number) => Promise<void> | void;
  onReplaceSession?: (nextTarget: ActivePlaybackTarget, nextSession: PlaybackSession) => void;
  onSearchPlatforms?: () => void;
  onOpenSettings?: () => void;
  onPlayNext: (next: ActivePlaybackTarget, prefetched?: PlaybackSession) => void;
  onHandoffMpv: (target: ActivePlaybackTarget, currentTime: number) => void;
  onCastHandoff: (
    target: ActivePlaybackTarget,
    currentTime: number,
    trackOverride?: { audioLang?: string; subtitleLang?: string },
  ) => void;
  onNeedOtp: (resumeSec?: number) => void;
  onProgressSaved: () => void;
  onToast: (msg: string) => void;
}

type PopoverKind = "tracks" | "settings" | "more" | "shortcuts" | null;

type HudPayload =
  | { kind: "text"; text: string; subtext?: string }
  | { kind: "volume"; value: number; muted: boolean }
  | { kind: "play"; playing: boolean };

interface SeekHudState {
  visible: boolean;
  side: "left" | "right";
  delta: number;
  timeText: string;
}

const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.5];
const VOL_STORAGE_KEY = "netmirror.player.volume";
const MUTE_STORAGE_KEY = "netmirror.player.muted";

const PLAYER_SHORTCUTS: [string, string][] = [
  ["Space / K", "Play or pause"],
  ["← / →", "Seek ±10s"],
  ["J / L", "Seek ±15s"],
  ["0 – 9", "Jump 0% – 90%"],
  [", / .", "Frame step (paused)"],
  ["↑ / ↓ / Scroll", "Volume ±5%"],
  ["M", "Mute / unmute"],
  ["F / Dbl-click", "Fullscreen"],
  ["P", "Mini-player"],
  ["C", "Toggle subtitles"],
  ["[ / ]", "Playback speed"],
  ["S", "Skip intro / outro"],
  ["Shift + N", "Next episode"],
];

function readSavedVolume(): number {
  try {
    const v = parseFloat(localStorage.getItem(VOL_STORAGE_KEY) || "1");
    if (Number.isFinite(v)) return Math.max(0, Math.min(1, v));
  } catch {
    // ignore
  }
  return 1;
}

function readSavedMuted(): boolean {
  try {
    return localStorage.getItem(MUTE_STORAGE_KEY) === "1";
  } catch {
    // ignore
  }
  return false;
}

function renderFormattedSubtitleLine(line: string, lineKey: string): ReactNode {
  const spans = parseSubtitleLine(line);
  return spans.map((span, idx) => {
    const cls = [
      span.italic ? "italic" : "",
      span.bold ? "font-semibold" : "",
      span.underline ? "underline underline-offset-4" : "",
    ]
      .filter(Boolean)
      .join(" ");
    return cls ? (
      <span key={`${lineKey}-${idx}`} className={cls}>
        {span.text}
      </span>
    ) : (
      <Fragment key={`${lineKey}-${idx}`}>{span.text}</Fragment>
    );
  });
}

export function VideoPlayer({
  target,
  session,
  proxyBaseUrl,
  settings,
  mpvAvailable,
  embeddedCodecsReady,
  platform,
  activeTv,
  tvReachable,
  overlayOpen = false,
  isOffline = false,
  initialError = null,
  onUpdateSubtitleStyle,
  onRememberAnimeAudio,
  onExit,
  onRetry,
  onReplaceSession,
  onSearchPlatforms,
  onOpenSettings,
  onPlayNext,
  onHandoffMpv,
  onCastHandoff,
  onNeedOtp,
  onProgressSaved,
  onToast,
}: VideoPlayerProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const scrubRef = useRef<HTMLDivElement | null>(null);
  const progressFillRef = useRef<HTMLDivElement | null>(null);
  const bufferedFillRef = useRef<HTMLDivElement | null>(null);
  const hoverFillRef = useRef<HTMLDivElement | null>(null);
  const hoverTipRef = useRef<HTMLDivElement | null>(null);
  const scrubThumbRef = useRef<HTMLDivElement | null>(null);
  const peekFillRef = useRef<HTMLDivElement | null>(null);
  const timeTextRef = useRef<HTMLSpanElement | null>(null);
  const durTextRef = useRef<HTMLSpanElement | null>(null);

  const hideTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const hudTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const seekHudTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const seekCommitTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const bufferDelayTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const clickTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const stallTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const clearStallTimer = useCallback(() => {
    if (stallTimerRef.current) {
      clearTimeout(stallTimerRef.current);
      stallTimerRef.current = null;
    }
  }, []);

  const isLinux = platform === "linux";
  const isMac =
    platform === "macos" ||
    (platform === undefined &&
      typeof navigator !== "undefined" &&
      /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent));
  const mpvSuffix = mpvAvailable ? " or open in mpv." : " or install mpv in Settings.";
  const decodeErrorMessage = isLinux
    ? `Embedded player could not decode this stream. Install GStreamer codecs (gst-plugins-good, gst-libav)${mpvSuffix}`
    : `Embedded player could not decode this stream. Retry${mpvSuffix}`;

  const savedWindowSizeRef = useRef<{ width: number; height: number } | null>(null);
  const fullscreenRef = useRef(false);
  const enteredFullscreenByPlayerRef = useRef(false);
  const miniModeRef = useRef(false);
  const preResolvedRef = useRef<PlaybackSession | null>(null);
  const preResolvingRef = useRef<Promise<PlaybackSession | null> | null>(null);
  /** Bumped whenever the source changes, so late async work is ignored. */
  const nextEpisodeGenRef = useRef(0);
  const preloadRef = useRef<AbortController | null>(null);
  const playingNextRef = useRef(false);
  const lastCueSigRef = useRef("");
  const subOffsetMsRef = useRef(target.trackPref?.subOffsetMs ?? 0);

  // Non-reactive playback & interaction refs to avoid unnecessary React re-renders
  const currentTimeRef = useRef(target.startSec || 0);
  const durationRef = useRef(0);
  const scrubbingRef = useRef(false);
  const showRemainingRef = useRef(false);
  const controlsVisibleRef = useRef(true);
  const controlsHoverRef = useRef(false);
  const lastMousePosRef = useRef<{ x: number; y: number } | null>(null);
  const lastSubTrackRef = useRef<number>(0);

  // Coalesced rapid-seek tracking so multi-tap +10s/+20s/+30s never thrashes GStreamer
  const seekTargetRef = useRef<number | null>(null);
  const seekAccumRef = useRef<{ side: "left" | "right"; delta: number }>({
    side: "right",
    delta: 0,
  });

  const [playing, setPlaying] = useState(false);
  const [hasFirstFrame, setHasFirstFrame] = useState(false);
  const [buffering, setBuffering] = useState(true);
  const [volume, setVolume] = useState<number>(readSavedVolume);
  const [muted, setMuted] = useState<boolean>(readSavedMuted);
  const [speed, setSpeed] = useState(1);
  const [fullscreen, setFullscreen] = useState(false);
  const [miniMode, setMiniMode] = useState(false);
  const [nativePip, setNativePip] = useState(false);
  const [autoplayMutedFallback, setAutoplayMutedFallback] = useState(false);
  const [autoplayBlocked, setAutoplayBlocked] = useState(false);
  const [controlsVisible, setControlsVisible] = useState(true);
  const [popover, setPopover] = useState<PopoverKind>(null);
  const menuPresent = useExitPresence(Boolean(popover));
  const lastMenu = useRef<PopoverKind>(null);
  if (popover) lastMenu.current = popover;
  const displayedMenu = popover ?? lastMenu.current;
  const [dragOver, setDragOver] = useState(false);
  const [streamError, setStreamError] = useState<string | null>(initialError);
  const [retrying, setRetrying] = useState(false);
  const [scrubbing, setScrubbing] = useState(false);

  // Persistent HUD layers (kept mounted to prevent WebKitGTK layer-tree mutations)
  const [hudVisible, setHudVisible] = useState(false);
  const [hudPayload, setHudPayload] = useState<HudPayload>({ kind: "text", text: "" });
  const [seekHud, setSeekHud] = useState<SeekHudState>({
    visible: false,
    side: "right",
    delta: 0,
    timeText: "0:00",
  });
  const [peekBarVisible, setPeekBarVisible] = useState(false);

  const [externalSubUrl, setExternalSubUrl] = useState<string | null>(null);
  const [externalSubLabel, setExternalSubLabel] = useState<string>("");
  const [activeSubtitleCues, setActiveSubtitleCues] = useState<string[]>([]);
  const [subOffsetMs, setSubOffsetMs] = useState<number>(
    target.trackPref?.subOffsetMs ?? 0,
  );
  const subOffsetSaveTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const subOffsetDirtyRef = useRef(false);
  const subOffsetLatestRef = useRef(target.trackPref?.subOffsetMs ?? 0);
  const trackPrefTargetRef = useRef({ ott: target.ott, titleId: target.titleId });
  const [skipRange, setSkipRange] = useState<SkipRange | null>(
    target.skipRange ?? null,
  );
  const [animeSkipRanges, setAnimeSkipRanges] = useState<AnimeSkipRanges | null>(
    session?.skipRanges ?? target.animeSkipRanges ?? null,
  );
  const [activeSkipKind, setActiveSkipKind] = useState<SkipSegmentKind | null>(null);
  const [animeProviders, setAnimeProviders] = useState<AnimeProviderInfo[]>([]);
  const [switchingSource, setSwitchingSource] = useState(false);
  const [showErrorSources, setShowErrorSources] = useState(false);

  const segmentSkipperRef = useRef(new SegmentSkipper());
  const skipFetchKeyRef = useRef<string>("");
  const pendingAudioRef = useRef<{ contentId: string; audio: AnimeAudioEdition } | null>(null);
  const failedProvidersRef = useRef<string[]>([]);

  const isAnime = isAnimeOtt(target.ott);
  const animeAudio: AnimeAudioEdition | null = isAnime
    ? getAnimeAudioFromIds(target.contentId, target.seasonId) ??
      resolveAnimePreferences(settings).audioEdition
    : null;
  const discord = useDiscord();

  useEmbeddedPlaybackReporter({
    videoRef,
    target,
    sessionId: session?.sessionId ?? null,
    animeAudio,
    streamError,
  });
  const animePrefs = resolveAnimePreferences(settings);
  const useSessionSidecarTracks =
    !target.offlineDownloadId &&
    isDirectVideoSession(session) &&
    Boolean(session?.subtitles && session.subtitles.length > 0);

  const [upNextCountdown, setUpNextCountdown] = useState<number | null>(null);
  const [timingPopoverSec, setTimingPopoverSec] = useState<number>(0);
  const upNextDismissedRef = useRef(false);
  const upNextActiveRef = useRef(false);

  const setControlsShown = useCallback((visible: boolean) => {
    controlsVisibleRef.current = visible;
    setControlsVisible(visible);
  }, []);

  const scheduleHideControls = useCallback(
    (delayMs = 1900) => {
      if (hideTimerRef.current) clearTimeout(hideTimerRef.current);
      hideTimerRef.current = setTimeout(() => {
        if (!popover && !scrubbingRef.current && !controlsHoverRef.current) {
          setControlsShown(false);
        }
      }, delayMs);
    },
    [popover, setControlsShown],
  );

  const bumpControls = useCallback(
    (delayMs = 1900) => {
      setControlsShown(true);
      scheduleHideControls(delayMs);
    },
    [scheduleHideControls, setControlsShown],
  );

  const hideControlsNow = useCallback(() => {
    if (hideTimerRef.current) clearTimeout(hideTimerRef.current);
    if (!popover && !scrubbingRef.current && !controlsHoverRef.current) {
      setControlsShown(false);
    }
  }, [popover, setControlsShown]);

  const syncTimelineDom = useCallback((pos: number, dur: number, bufEnd?: number) => {
    const ratio = dur > 0 ? Math.min(1, Math.max(0, pos / dur)) : 0;
    const pct = ratio * 100;
    if (progressFillRef.current) {
      progressFillRef.current.style.transform = `scaleX(${ratio})`;
    }
    if (peekFillRef.current) {
      peekFillRef.current.style.transform = `scaleX(${ratio})`;
    }
    if (scrubThumbRef.current) {
      scrubThumbRef.current.style.left = `${pct}%`;
    }
    if (bufEnd !== undefined && bufferedFillRef.current && dur > 0) {
      const br = Math.min(1, Math.max(0, bufEnd / dur));
      bufferedFillRef.current.style.transform = `scaleX(${br})`;
    }
    if (timeTextRef.current) {
      timeTextRef.current.textContent = formatTime(pos);
    }
    if (durTextRef.current && dur > 0) {
      durTextRef.current.textContent = showRemainingRef.current
        ? ` / -${formatTime(Math.max(0, dur - pos))}`
        : ` / ${formatTime(dur)}`;
    }
    if (scrubRef.current) {
      const roundedPos = Math.round(Math.max(0, pos));
      const roundedDur = Math.round(Math.max(0, dur));
      scrubRef.current.setAttribute("aria-valuenow", String(roundedPos));
      scrubRef.current.setAttribute("aria-valuemax", String(roundedDur));
      scrubRef.current.setAttribute(
        "aria-valuetext",
        dur > 0 ? `${formatTime(pos)} of ${formatTime(dur)}` : formatTime(pos),
      );
    }
  }, []);

  const flashHud = useCallback((payload: HudPayload, durationMs = 750) => {
    setHudPayload(payload);
    setHudVisible(true);
    if (hudTimerRef.current) clearTimeout(hudTimerRef.current);
    hudTimerRef.current = setTimeout(() => setHudVisible(false), durationMs);
  }, []);

  const flashTextHud = useCallback(
    (text: string, subtext?: string, durationMs = 750) => {
      flashHud({ kind: "text", text, subtext }, durationMs);
    },
    [flashHud],
  );

  const showBufferingDebounced = useCallback((delayMs = 260) => {
    if (bufferDelayTimerRef.current) clearTimeout(bufferDelayTimerRef.current);
    bufferDelayTimerRef.current = setTimeout(() => {
      setBuffering(true);
    }, delayMs);
  }, []);

  const clearBuffering = useCallback(() => {
    if (bufferDelayTimerRef.current) {
      clearTimeout(bufferDelayTimerRef.current);
      bufferDelayTimerRef.current = null;
    }
    setBuffering(false);
  }, []);

  // Apply persisted volume/mute to <video>
  useEffect(() => {
    const v = videoRef.current;
    if (!v) return;
    v.volume = volume;
    v.muted = muted;
  }, [volume, muted]);

  const applyVolume = useCallback(
    (nextVol: number, nextMuted?: boolean, showHud = true) => {
      const clamped = Math.max(0, Math.min(1, Math.round(nextVol * 100) / 100));
      const isMuted = nextMuted !== undefined ? nextMuted : clamped === 0;
      if (videoRef.current) {
        videoRef.current.volume = clamped;
        videoRef.current.muted = isMuted;
      }
      setVolume(clamped);
      setMuted(isMuted);
      setAutoplayMutedFallback(false);
      try {
        localStorage.setItem(VOL_STORAGE_KEY, String(clamped));
        localStorage.setItem(MUTE_STORAGE_KEY, isMuted ? "1" : "0");
      } catch {
        // ignore
      }
      if (showHud) {
        flashHud({ kind: "volume", value: clamped, muted: isMuted }, 900);
      }
    },
    [flashHud],
  );

  useEffect(() => {
    const root = document.documentElement.style;
    root.setProperty("--sub-size", `${settings.subtitleStyle.fontSize}px`);
    root.setProperty("--sub-color", settings.subtitleStyle.color);
    root.setProperty(
      "--sub-bg",
      `rgba(8, 8, 10, ${settings.subtitleStyle.bgOpacity})`,
    );
  }, [settings.subtitleStyle]);

  const [saveProgress] = useState(createProgressWriter);
  const persistProgress = useCallback(
    (pos: number, dur: number, forceComplete = false) => {
      if (pos < 2 && !forceComplete) return;
      const posMs = Math.max(0, Math.round(pos * 1000));
      const durMs = Math.max(0, Math.round(dur * 1000));
      const completed = forceComplete || isCompletedMs(posMs, durMs);
      saveProgress({
        ott: target.ott,
        contentId: target.contentId,
        titleId: target.titleId,
        seasonId: target.seasonId,
        title: target.title,
        epLabel: target.epLabel,
        epTitle: target.epTitle,
        poster: target.poster,
        backdrop: target.backdrop,
        positionSec: pos,
        durationSec: dur,
        positionMs: posMs,
        durationMs: durMs,
        completed,
        updatedAt: 0,
      })
        .then(onProgressSaved)
        .catch(() => {});
    },
    [target, onProgressSaved, saveProgress],
  );

  // Cleanup timers on unmount
  useEffect(() => {
    return () => {
      if (hideTimerRef.current) clearTimeout(hideTimerRef.current);
      if (hudTimerRef.current) clearTimeout(hudTimerRef.current);
      if (seekHudTimerRef.current) clearTimeout(seekHudTimerRef.current);
      if (seekCommitTimerRef.current) clearTimeout(seekCommitTimerRef.current);
      if (bufferDelayTimerRef.current) clearTimeout(bufferDelayTimerRef.current);
      if (clickTimerRef.current) clearTimeout(clickTimerRef.current);
      clearStallTimer();
    };
  }, [clearStallTimer]);

  // Reset anime-specific skip & provider recovery tracking when switching episode/session
  useEffect(() => {
    setSkipRange(target.skipRange ?? null);
    setAnimeSkipRanges(session?.skipRanges ?? target.animeSkipRanges ?? null);
    setActiveSkipKind(null);
    setShowErrorSources(false);
    skipFetchKeyRef.current = "";
  }, [target.contentId, session?.sessionId, target.skipRange, session?.skipRanges, target.animeSkipRanges]);

  useEffect(() => {
    failedProvidersRef.current = [];
  }, [target.contentId]);

  // Lazily load configured anime providers for source switcher & error recovery
  useEffect(() => {
    if (!isAnime || target.offlineDownloadId) return;
    let active = true;
    api
      .listAnimeProviders()
      .then((list) => {
        if (active && Array.isArray(list)) setAnimeProviders(list);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, [isAnime, target.offlineDownloadId]);

  // D3: Persist subtitle sync offset changes (debounced + flush on unmount or title switch)
  const flushSubOffsetSave = useCallback(() => {
    if (subOffsetSaveTimerRef.current) {
      clearTimeout(subOffsetSaveTimerRef.current);
      subOffsetSaveTimerRef.current = null;
    }
    if (!subOffsetDirtyRef.current) return;
    subOffsetDirtyRef.current = false;
    const { ott, titleId } = trackPrefTargetRef.current;
    api
      .saveTrackPref({
        ott,
        titleId,
        audioLang: null,
        subLang: null,
        subOffsetMs: subOffsetLatestRef.current,
      })
      .catch(() => {});
  }, []);

  useEffect(() => {
    const prev = trackPrefTargetRef.current;
    if (prev.ott !== target.ott || prev.titleId !== target.titleId) {
      flushSubOffsetSave();
      trackPrefTargetRef.current = { ott: target.ott, titleId: target.titleId };
      const initial = target.trackPref?.subOffsetMs ?? 0;
      subOffsetLatestRef.current = initial;
      subOffsetDirtyRef.current = false;
      setSubOffsetMs(initial);
    }
  }, [target.ott, target.titleId, target.trackPref?.subOffsetMs, flushSubOffsetSave]);

  useEffect(() => {
    return () => {
      flushSubOffsetSave();
    };
  }, [flushSubOffsetSave]);

  const updateSubOffsetMs = useCallback(
    (nextOrUpdater: number | ((prev: number) => number)) => {
      const raw = typeof nextOrUpdater === "function" ? nextOrUpdater(subOffsetLatestRef.current) : nextOrUpdater;
      const clamped = Math.max(-5000, Math.min(5000, raw));
      subOffsetLatestRef.current = clamped;
      setSubOffsetMs(clamped);
      subOffsetDirtyRef.current = true;
      if (subOffsetSaveTimerRef.current) clearTimeout(subOffsetSaveTimerRef.current);
      subOffsetSaveTimerRef.current = setTimeout(flushSubOffsetSave, 250);
    },
    [flushSubOffsetSave],
  );

  // Keep SegmentSkipper synchronized with resolved skip ranges and unified user skip modes (D15)
  useEffect(() => {
    const segments = resolveSkipSegments(
      animeSkipRanges,
      skipRange,
      durationRef.current > 0 ? durationRef.current : undefined,
    );
    segmentSkipperRef.current.load(target.contentId, segments, {
      intro: animePrefs.skipIntroMode,
      outro: animePrefs.skipOutroMode,
    });
  }, [
    target.contentId,
    animeSkipRanges,
    skipRange,
    animePrefs.skipIntroMode,
    animePrefs.skipOutroMode,
  ]);

  const fetchAnimeSkipTimesForDuration = useCallback(
    (durSec: number) => {
      if (!isAnime || target.offlineDownloadId || durSec <= 0) return;
      if (animePrefs.skipIntroMode === "off" && animePrefs.skipOutroMode === "off") return;
      const fetchKey = `${target.contentId}:${session?.sessionId ?? "none"}`;
      if (skipFetchKeyRef.current === fetchKey) return;
      skipFetchKeyRef.current = fetchKey;
      const durationMs = Math.round(durSec * 1000);
      api
        .getAnimeSkipTimes({
          contentId: target.contentId,
          durationMs,
          sessionId: session?.sessionId ?? null,
        })
        .then((ranges) => {
          if (skipFetchKeyRef.current !== fetchKey) return;
          if (ranges && (ranges.intro || ranges.outro)) {
            setAnimeSkipRanges((prev) => ({
              intro: ranges.intro ?? prev?.intro ?? null,
              outro: ranges.outro ?? prev?.outro ?? null,
            }));
          }
        })
        .catch(() => {});
    },
    [
      isAnime,
      target.offlineDownloadId,
      target.contentId,
      session?.sessionId,
      animePrefs.skipIntroMode,
      animePrefs.skipOutroMode,
    ],
  );

  const handleSwitchAnimeProvider = useCallback(
    async (providerSlug: string | null, resumeAtSec?: number, extraExclude?: string[]) => {
      if (!isAnime || switchingSource) return false;
      setSwitchingSource(true);
      const livePos =
        videoRef.current && (videoRef.current.currentTime > 0 || hasFirstFrame)
          ? videoRef.current.currentTime
          : currentTimeRef.current;
      const pos = Math.max(0, resumeAtSec ?? livePos);
      const requestedProvider =
        providerSlug && providerSlug !== "auto"
          ? providerSlug.trim().toLowerCase()
          : null;
      const isFallbackSwitch = extraExclude !== undefined && requestedProvider === null;
      const exclude = Array.from(
        new Set([...(extraExclude ?? []), ...(requestedProvider ? [] : failedProvidersRef.current)]),
      );
      try {
        const nextSession = await api.resolveAnimePlayback({
          contentId: target.contentId,
          provider: requestedProvider,
          excludeProviders: exclude.length > 0 ? exclude : undefined,
        });
        const resolvedClean = nextSession.provider?.trim().toLowerCase();
        if (resolvedClean) {
          failedProvidersRef.current = failedProvidersRef.current.filter(
            (p) => p !== resolvedClean,
          );
        }
        const nextTarget = buildAnimeProviderSwitchTarget({
          target,
          nextSession,
          requestedProviderSlug: providerSlug,
          isFallbackSwitch,
          positionSec: pos,
          excludeProviders: exclude,
          skipRange,
        });
        setStreamError(null);
        setShowErrorSources(false);
        setPopover(null);
        if (onReplaceSession) {
          onReplaceSession(nextTarget, nextSession);
        } else {
          onPlayNext(nextTarget, nextSession);
        }
        if (nextSession.provider) {
          flashTextHud("Source", formatAnimeProviderName(nextSession.provider), 1100);
        }
        return true;
      } catch (err) {
        if (requestedProvider && !failedProvidersRef.current.includes(requestedProvider)) {
          failedProvidersRef.current = [...failedProvidersRef.current, requestedProvider];
        }
        const formatted = formatAnimePlaybackError(err, {
          audio: animeAudio,
          provider: providerSlug,
          epLabel: target.epLabel,
        });
        setStreamError(String(err) || formatted.detail);
        if (String(err).toLowerCase().includes("unknown anime provider")) {
          api
            .listAnimeProviders()
            .then((list) => Array.isArray(list) && setAnimeProviders(list))
            .catch(() => {});
        }
        return false;
      } finally {
        setSwitchingSource(false);
      }
    },
    [
      isAnime,
      switchingSource,
      hasFirstFrame,
      target,
      skipRange,
      animeAudio,
      onReplaceSession,
      onPlayNext,
      flashTextHud,
    ],
  );

  const handleAnimeSourceFallback = useCallback(
    async (resumeSec: number, failedProvider: string | undefined, _reason: string) => {
      if (!isAnime || target.offlineDownloadId) return false;
      if (failedProvider) {
        const clean = failedProvider.trim().toLowerCase();
        if (clean && !failedProvidersRef.current.includes(clean)) {
          failedProvidersRef.current = [...failedProvidersRef.current, clean];
        }
      }
      // Cap automatic fallback retries to avoid endless loops on an offline network
      if (failedProvidersRef.current.length > 3) return false;
      return handleSwitchAnimeProvider(null, resumeSec, failedProvidersRef.current);
    },
    [isAnime, target.offlineDownloadId, handleSwitchAnimeProvider],
  );

  const handleSwitchAnimeAudioEdition = useCallback(
    async (nextAudio: AnimeAudioEdition, rememberChoice = true) => {
      if (!isAnime || switchingSource || animeAudio === nextAudio) return;
      const nextContentId = switchAnimeEpisodeAudio(target.contentId, nextAudio);
      if (!nextContentId) return;
      const nextSeasonId = switchAnimeSeasonAudio(target.seasonId, nextAudio) ?? target.seasonId;
      const livePos =
        videoRef.current && (videoRef.current.currentTime > 0 || hasFirstFrame)
          ? videoRef.current.currentTime
          : currentTimeRef.current;
      const pos = Math.max(0, livePos);
      setSwitchingSource(true);
      try {
        const preferredProvider = resolveAnimeProviderRequest(
          target.animeProvider,
          animePrefs.provider,
        );
        // Check if pinned provider supports the target audio; otherwise let auto-race pick
        const pinnedMeta = preferredProvider
          ? animeProviders.find((p) => p.name === preferredProvider)
          : undefined;
        const effectiveProvider =
          pinnedMeta && ((nextAudio === "dub" && !pinnedMeta.supportsDub) || (nextAudio === "sub" && !pinnedMeta.supportsSub))
            ? null
            : preferredProvider;
        const nextSession = await api.resolveAnimePlayback({
          contentId: nextContentId,
          provider: effectiveProvider,
        });
        const nextEp = target.nextEpisode
          ? {
              ...target.nextEpisode,
              contentId:
                switchAnimeEpisodeAudio(target.nextEpisode.contentId, nextAudio) ??
                target.nextEpisode.contentId,
              seasonId:
                switchAnimeSeasonAudio(target.nextEpisode.seasonId, nextAudio) ??
                target.nextEpisode.seasonId,
            }
          : undefined;
        const nextTarget: ActivePlaybackTarget = {
          ...target,
          contentId: nextContentId,
          seasonId: nextSeasonId,
          startSec: pos,
          preservePosition: pos >= 0.5,
          skipRange,
          nextEpisode: nextEp,
          animeProvider:
            effectiveProvider ?? (target.animeProvider === "auto" ? "auto" : null),
          animeExcludeProviders: undefined,
          animeSkipRanges: nextSession.skipRanges ?? null,
        };
        failedProvidersRef.current = [];
        setStreamError(null);
        setShowErrorSources(false);
        setPopover(null);
        pendingAudioRef.current = rememberChoice ? { contentId: nextContentId, audio: nextAudio } : null;
        if (onReplaceSession) {
          onReplaceSession(nextTarget, nextSession);
        } else {
          onPlayNext(nextTarget, nextSession);
        }
        flashTextHud("Audio", getAnimeAudioLabel(nextAudio), 1100);
      } catch (err) {
        const formatted = formatAnimePlaybackError(err, {
          audio: nextAudio,
          epLabel: target.epLabel,
        });
        onToast(`${formatted.headline} — ${formatted.detail}`);
      } finally {
        setSwitchingSource(false);
      }
    },
    [
      isAnime,
      switchingSource,
      hasFirstFrame,
      animeAudio,
      target,
      skipRange,
      animePrefs,
      animeProviders,
      onReplaceSession,
      onPlayNext,
      flashTextHud,
      onToast,
    ],
  );

  const handleResetForSource = useCallback(() => {
    const video = videoRef.current;
    nextEpisodeGenRef.current += 1;
    preResolvedRef.current = null;
    preResolvingRef.current = null;
    playingNextRef.current = false;
    preloadRef.current?.abort();
    preloadRef.current = null;
    upNextDismissedRef.current = false;
    upNextActiveRef.current = false;
    seekTargetRef.current = null;
    currentTimeRef.current = target.startSec || 0;
    durationRef.current = 0;
    const hasInitialFailure = !session && !target.offlineDownloadId && Boolean(initialError);
    setStreamError(hasInitialFailure ? initialError : null);
    setHasFirstFrame(false);
    setBuffering(!hasInitialFailure);
    setAutoplayMutedFallback(false);
    setAutoplayBlocked(false);
    setActiveSkipKind(null);
    setUpNextCountdown(null);
    syncTimelineDom(target.startSec || 0, 0, 0);
    if (video) {
      video.volume = volume;
      video.muted = muted;
    }
  }, [target.startSec, target.offlineDownloadId, session, initialError, syncTimelineDom, volume, muted]);

  useEffect(() => {
    if (!session && !target.offlineDownloadId && initialError) {
      setStreamError(initialError);
      clearBuffering();
    }
  }, [session, target.offlineDownloadId, initialError, clearBuffering]);

  const clearExternalSub = useCallback(() => {
    setExternalSubUrl(null);
  }, []);

  const handleAutoplayOutcome = useCallback(
    (outcome: AutoplayOutcome) => {
      if (outcome === "muted-fallback") {
        setMuted(true);
        setAutoplayMutedFallback(true);
        setAutoplayBlocked(false);
      } else if (outcome === "blocked") {
        clearBuffering();
        setAutoplayBlocked(true);
        setControlsShown(true);
      } else if (outcome === "playing") {
        setAutoplayBlocked(false);
        setAutoplayMutedFallback(false);
      }
    },
    [clearBuffering, setControlsShown],
  );

  const handleUnmuteFromAutoplay = useCallback(() => {
    const restoreVol = volume > 0 ? volume : 0.8;
    applyVolume(restoreVol, false, true);
    setAutoplayMutedFallback(false);
  }, [volume, applyVolume]);

  const {
    hlsRef,
    engineKindRef,
    audioTracks,
    activeAudio,
    subTracks,
    activeSub,
    levels,
    activeLevel,
    autoLevelHeight,
    selectAudioTrack: engineSelectAudioTrack,
    selectSubTrack: engineSelectSubTrack,
    selectQuality: engineSelectQuality,
    disableEmbeddedSubtitles,
  } = usePlaybackEngine({
    videoRef,
    target,
    session,
    proxyBaseUrl,
    settings,
    mpvAvailable,
    embeddedCodecsReady,
    decodeErrorMessage,
    mpvSuffix,
    currentTimeRef,
    durationRef,
    lastSubTrackRef,
    subOffsetMs,
    externalSubUrl,
    clearStallTimer,
    stallTimerRef,
    clearBuffering,
    syncTimelineDom,
    persistProgress,
    onResetForSource: handleResetForSource,
    onStreamError: setStreamError,
    onClearExternalSub: clearExternalSub,
    onNeedOtp,
    onAutoplayOutcome: handleAutoplayOutcome,
    onAnimeSourceFallback: isAnime ? handleAnimeSourceFallback : undefined,
  });

  // Save progress every 5s without causing re-renders
  useEffect(() => {
    const iv = setInterval(() => {
      const v = videoRef.current;
      if (v && !v.paused && v.currentTime > 2) {
        persistProgress(v.currentTime, v.duration || 0);
      }
    }, 5000);
    return () => clearInterval(iv);
  }, [persistProgress]);

  const triggerPlayNext = useCallback(() => {
    const nextTarget = buildNextEpisodeTarget({
      target,
      isAnime,
      sessionProvider: session?.provider,
      failedProviders: failedProvidersRef.current,
      hasStreamError: Boolean(streamError),
      skipRange,
    });
    if (!nextTarget) return;
    const pending = preResolvingRef.current;
    if (!pending) {
      onPlayNext(nextTarget, preResolvedRef.current ?? undefined);
      return;
    }
    // Reuse the in-flight resolution instead of starting a second one.
    if (playingNextRef.current) return;
    playingNextRef.current = true;
    const gen = nextEpisodeGenRef.current;
    void pending.then((next) => {
      if (gen === nextEpisodeGenRef.current) onPlayNext(nextTarget, next ?? undefined);
    });
  }, [target, isAnime, session?.provider, streamError, skipRange, onPlayNext]);

  useEffect(
    () => () => {
      nextEpisodeGenRef.current += 1;
      preloadRef.current?.abort();
      preloadRef.current = null;
    },
    [],
  );

  useEffect(() => {
    if (!settings.autoNext) {
      preloadRef.current?.abort();
      preloadRef.current = null;
    }
  }, [settings.autoNext]);

  const maybePreloadNext = (video: HTMLVideoElement) => {
    const next = preResolvedRef.current;
    if (
      !isAnime ||
      !next ||
      preloadRef.current ||
      !settings.autoNext ||
      upNextDismissedRef.current ||
      engineKindRef.current !== "hls.js" ||
      isDataSaverOn(navigator) ||
      !isBufferHealthy(video)
    ) {
      return;
    }
    const controller = new AbortController();
    preloadRef.current = controller;
    void preloadFirstSegment({
      masterUrl: next.proxyMasterUrl,
      proxyBaseUrl,
      height: readAnimeHeight(),
      signal: controller.signal,
    });
  };

  /** Current playback needs the bandwidth back; retried once the buffer recovers. */
  const cancelNextPreload = () => {
    preloadRef.current?.abort();
    preloadRef.current = null;
  };

  useEffect(() => {
    if (upNextCountdown === null) return;
    if (upNextCountdown <= 0) {
      triggerPlayNext();
      return;
    }
    const t = setTimeout(
      () => setUpNextCountdown((c) => (c !== null ? c - 1 : null)),
      1000,
    );
    return () => clearTimeout(t);
  }, [upNextCountdown, triggerPlayNext]);

  useEffect(() => {
    subOffsetMsRef.current = subOffsetMs;
  }, [subOffsetMs]);

  useEffect(() => {
    if (popover !== "settings") return;
    const syncSec = () => {
      const sec = Math.floor(videoRef.current?.currentTime ?? currentTimeRef.current);
      setTimingPopoverSec((prev) => (prev === sec ? prev : sec));
    };
    syncSec();
    const iv = setInterval(syncSec, 500);
    return () => clearInterval(iv);
  }, [popover]);

  const syncCustomSubtitles = useCallback(() => {
    const video = videoRef.current;
    if (!video || (activeSub < 0 && !externalSubUrl)) {
      if (lastCueSigRef.current !== "") {
        lastCueSigRef.current = "";
        setActiveSubtitleCues([]);
      }
      return;
    }

    const effectiveTime = video.currentTime - subOffsetMsRef.current / 1000;
    const found: string[] = [];
    const seen = new Set<string>();

    const externalTrackEl = externalSubUrl
      ? (video.querySelector(
          'track[data-mirror-external="true"]',
        ) as HTMLTrackElement | null)
      : null;

    for (let i = 0; i < video.textTracks.length; i++) {
      const track = video.textTracks[i];
      // Force any 'showing' track to 'hidden' so native bottom-clipped cues never paint
      if (track.mode === "showing") {
        track.mode = "hidden";
      }
      if (externalSubUrl) {
        const expectedLabel = externalSubLabel || EXTERNAL_SUBTITLE_TRACK_LABEL;
        const isExternalTrack = externalTrackEl
          ? track === externalTrackEl.track
          : track.label === expectedLabel;
        if (isExternalTrack) {
          if (track.mode !== "hidden") track.mode = "hidden";
        } else {
          if (track.mode !== "disabled") track.mode = "disabled";
          continue;
        }
      } else if (track.mode !== "hidden") {
        continue;
      }

      if (subOffsetMsRef.current === 0 && track.activeCues) {
        const activeList = track.activeCues;
        for (let j = 0; j < activeList.length; j++) {
          const cue = activeList[j] as VTTCue;
          const text = (cue.text || "").trim();
          if (text && !seen.has(text)) {
            seen.add(text);
            found.push(text);
          }
        }
      } else {
        const cues = track.cues;
        if (!cues) continue;
        for (let j = 0; j < cues.length; j++) {
          const cue = cues[j] as VTTCue;
          if (cue.startTime <= effectiveTime && effectiveTime <= cue.endTime) {
            const text = (cue.text || "").trim();
            if (text && !seen.has(text)) {
              seen.add(text);
              found.push(text);
            }
          }
        }
      }
    }

    const sig = found.join("\n---\n");
    if (sig !== lastCueSigRef.current) {
      lastCueSigRef.current = sig;
      setActiveSubtitleCues(found);
    }
  }, [activeSub, externalSubUrl, externalSubLabel]);

  // Keep custom subtitle cues tightly synced (100ms precision + cuechange events)
  useEffect(() => {
    const video = videoRef.current;
    if (!video) return;

    if (hlsRef.current) {
      hlsRef.current.subtitleDisplay = false;
    }

    const onTracksChanged = () => syncCustomSubtitles();
    const attachTrackListeners = () => {
      for (let i = 0; i < video.textTracks.length; i++) {
        const track = video.textTracks[i];
        track.oncuechange = onTracksChanged;
      }
      syncCustomSubtitles();
    };

    attachTrackListeners();
    video.textTracks.addEventListener("addtrack", attachTrackListeners);
    video.textTracks.addEventListener("change", onTracksChanged);

    let iv: ReturnType<typeof setInterval> | null = null;
    if (activeSub >= 0 || externalSubUrl) {
      iv = setInterval(() => {
        if (!video.paused) syncCustomSubtitles();
      }, 100);
    } else if (lastCueSigRef.current !== "") {
      lastCueSigRef.current = "";
      setActiveSubtitleCues([]);
    }

    return () => {
      if (iv) clearInterval(iv);
      for (let i = 0; i < video.textTracks.length; i++) {
        video.textTracks[i].oncuechange = null;
      }
      video.textTracks.removeEventListener("addtrack", attachTrackListeners);
      video.textTracks.removeEventListener("change", onTracksChanged);
    };
  }, [activeSub, externalSubUrl, subOffsetMs, syncCustomSubtitles]);

  useEffect(() => {
    fullscreenRef.current = fullscreen;
  }, [fullscreen]);

  useEffect(() => {
    miniModeRef.current = miniMode;
  }, [miniMode]);

  // Focus management: focus player container on mount & restore previous focus on unmount
  useEffect(() => {
    const prevFocus =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    containerRef.current?.focus({ preventScroll: true });
    return () => {
      prevFocus?.focus?.();
    };
  }, []);

  // Keep native window fullscreen, DOM/WebKit fullscreen, and PiP state in sync
  useEffect(() => {
    let disposed = false;
    const win = getCurrentWindow();
    const isDomOrVideoFullscreen = () => {
      const vEl = videoRef.current as unknown as WebKitVideoLike | null;
      return (
        Boolean(getFullscreenElement(document as unknown as WebKitDocumentLike)) ||
        vEl?.webkitPresentationMode === "fullscreen"
      );
    };
    const syncFullscreen = () => {
      win
        .isFullscreen()
        .then((nativeFs) => {
          if (disposed) return;
          const nextFs = nativeFs || isDomOrVideoFullscreen();
          if (!nextFs) enteredFullscreenByPlayerRef.current = false;
          setFullscreen(nextFs);
        })
        .catch(() => {
          if (disposed) return;
          const nextFs = isDomOrVideoFullscreen();
          if (!nextFs) enteredFullscreenByPlayerRef.current = false;
          setFullscreen(nextFs);
        });
    };
    syncFullscreen();
    const unlistenResize = win.onResized(() => {
      syncFullscreen();
    });
    const onFsChange = () => syncFullscreen();
    document.addEventListener("fullscreenchange", onFsChange);
    document.addEventListener("webkitfullscreenchange", onFsChange);

    const video = videoRef.current;
    const onPipChange = () => {
      if (!video) return;
      setNativePip(
        isVideoInPip(
          video as unknown as WebKitVideoLike,
          document as unknown as WebKitDocumentLike,
        ),
      );
      syncFullscreen();
    };
    video?.addEventListener("enterpictureinpicture", onPipChange);
    video?.addEventListener("leavepictureinpicture", onPipChange);
    video?.addEventListener("webkitpresentationmodechanged", onPipChange);

    return () => {
      disposed = true;
      unlistenResize.then((u) => u()).catch(() => {});
      document.removeEventListener("fullscreenchange", onFsChange);
      document.removeEventListener("webkitfullscreenchange", onFsChange);
      video?.removeEventListener("enterpictureinpicture", onPipChange);
      video?.removeEventListener("leavepictureinpicture", onPipChange);
      video?.removeEventListener("webkitpresentationmodechanged", onPipChange);
    };
  }, []);

  // Pause active playback if the macOS window is hidden via Cmd+W / red close button
  // (unless the video is actively floating in native Picture-in-Picture)
  useEffect(() => {
    const unlisten = listen<void>("window-hidden", () => {
      const v = videoRef.current;
      if (!v) return;
      if (
        isVideoInPip(
          v as unknown as WebKitVideoLike,
          document as unknown as WebKitDocumentLike,
        )
      ) {
        return;
      }
      v.pause();
    });
    return () => {
      unlisten.then((u) => u()).catch(() => {});
    };
  }, []);

  const restorePlayerWindow = useCallback(async () => {
    const win = getCurrentWindow();
    const previous = savedWindowSizeRef.current;
    miniModeRef.current = false;
    await win.setAlwaysOnTop(false).catch(() => {});
    await win.setMinSize(new LogicalSize(760, 480)).catch(() => {});
    if (previous) {
      await win.setSize(new LogicalSize(previous.width, previous.height)).catch(() => {});
    }
  }, []);

  // Always restore native fullscreen / PiP / always-on-top / window size on unmount
  // (covers Cast handoff, mpv handoff, OTP modal exit, and OS media stop).
  useEffect(() => {
    const videoEl = videoRef.current;
    return () => {
      const doc = document as unknown as WebKitDocumentLike;
      const webKitVideo = videoEl as unknown as WebKitVideoLike | null;
      if (webKitVideo) {
        exitVideoPip(webKitVideo, doc).catch(() => {});
      }
      const win = getCurrentWindow();
      if (miniModeRef.current) void restorePlayerWindow();
      if (enteredFullscreenByPlayerRef.current && fullscreenRef.current) {
        win.setFullscreen(false).catch(() => {});
        enteredFullscreenByPlayerRef.current = false;
      }
      if (
        getFullscreenElement(doc) ||
        webKitVideo?.webkitPresentationMode === "fullscreen"
      ) {
        exitElementFullscreen(doc, webKitVideo).catch(() => {});
      }
    };
  }, [restorePlayerWindow]);

  const toggleMiniMode = useCallback(async () => {
    const videoEl = videoRef.current as unknown as WebKitVideoLike | null;
    const doc = document as unknown as WebKitDocumentLike;
    if (isMac && !miniMode && supportsVideoPip(videoEl, doc)) {
      try {
        const res = await toggleVideoPip(videoEl, doc);
        if (res.supported) {
          setNativePip(res.active);
          return;
        }
      } catch {
        // Fall through to always-on-top mini-player window
      }
    }

    const win = getCurrentWindow();
    if (!miniMode) {
      try {
        const sz = await win.innerSize();
        const factor = await win.scaleFactor();
        const logical = sz.toLogical(factor);
        savedWindowSizeRef.current = { width: logical.width, height: logical.height };
        await win.setFullscreen(false);
        enteredFullscreenByPlayerRef.current = false;
        await win.setMinSize(new LogicalSize(420, 240));
        await win.setAlwaysOnTop(true);
        await win.setSize(new LogicalSize(480, 270));
        setFullscreen(false);
        setMiniMode(true);
      } catch {
        await restorePlayerWindow();
        onToast("Couldn’t open the mini player. Try again.");
      }
    } else {
      await restorePlayerWindow();
      setMiniMode(false);
    }
  }, [isMac, miniMode, onToast, restorePlayerWindow]);

  const handleExit = useCallback(async () => {
    const win = getCurrentWindow();
    const doc = document as unknown as WebKitDocumentLike;
    const videoEl = videoRef.current as unknown as WebKitVideoLike | null;
    if (videoEl) {
      await exitVideoPip(videoEl, doc).catch(() => {});
    }
    if (miniMode) await restorePlayerWindow();
    if (enteredFullscreenByPlayerRef.current && fullscreen) {
      try {
        await win.setFullscreen(false);
      } catch {
        // ignore
      }
      enteredFullscreenByPlayerRef.current = false;
    }
    if (
      getFullscreenElement(doc) ||
      videoEl?.webkitPresentationMode === "fullscreen"
    ) {
      await exitElementFullscreen(doc, videoEl).catch(() => {});
    }
    onExit();
  }, [miniMode, fullscreen, onExit, restorePlayerWindow]);

  useEffect(() => {
    const unlistenPromise = listen<string>("os-media-control", (ev) => {
      const v = videoRef.current;
      if (!v) return;
      switch (ev.payload) {
        case "play":
          v.play().catch(() => {});
          break;
        case "pause":
          v.pause();
          break;
        case "toggle":
          if (v.paused) v.play().catch(() => {});
          else v.pause();
          break;
        case "next":
          triggerPlayNext();
          break;
        case "stop":
          handleExit();
          break;
      }
    });
    return () => {
      unlistenPromise.then((u) => u());
    };
  }, [triggerPlayNext, handleExit]);

  const toggleFullscreen = useCallback(async () => {
    const win = getCurrentWindow();
    const doc = document as unknown as WebKitDocumentLike;
    const videoEl = videoRef.current as unknown as WebKitVideoLike | null;
    try {
      const next = !fullscreen;
      if (miniMode && next) await toggleMiniMode();
      await win.setFullscreen(next);
      enteredFullscreenByPlayerRef.current = next;
      if (
        !next &&
        (getFullscreenElement(doc) ||
          videoEl?.webkitPresentationMode === "fullscreen")
      ) {
        await exitElementFullscreen(doc, videoEl).catch(() => {});
      }
      setFullscreen(next);
    } catch {
      const inElementFs =
        Boolean(getFullscreenElement(doc)) ||
        videoEl?.webkitPresentationMode === "fullscreen";
      if (!inElementFs) {
        const ok = await requestElementFullscreen(
          containerRef.current as unknown as WebKitFullscreenElementLike | null,
          videoEl,
        ).catch(() => false);
        if (ok) {
          enteredFullscreenByPlayerRef.current = true;
          setFullscreen(true);
        }
      } else {
        await exitElementFullscreen(doc, videoEl).catch(() => {});
        enteredFullscreenByPlayerRef.current = false;
        setFullscreen(false);
      }
    }
  }, [fullscreen, miniMode, toggleMiniMode]);

  const togglePlay = useCallback(
    (fromKeyboard = false) => {
      const v = videoRef.current;
      if (!v) return;
      if (v.paused) {
        v.play().catch(() => {});
        flashHud({ kind: "play", playing: true }, 600);
        // On resume from keyboard/canvas click, get controls out of the way quickly
        if (fromKeyboard || !controlsHoverRef.current) {
          hideControlsNow();
        }
      } else {
        v.pause();
        flashHud({ kind: "play", playing: false }, 650);
      }
    },
    [flashHud, hideControlsNow],
  );

  // Coalesced, cumulative seek — keyboard seeks NEVER pop up full player controls
  const seekBy = useCallback(
    (delta: number, fromKeyboard = false) => {
      const v = videoRef.current;
      if (!v) return;
      const dur = Number.isFinite(v.duration) && v.duration > 0 ? v.duration : durationRef.current;
      const maxTime = dur > 0 ? dur : 999999;

      const side: "left" | "right" = delta < 0 ? "left" : "right";
      const base = seekTargetRef.current !== null ? seekTargetRef.current : v.currentTime;
      const next = Math.max(0, Math.min(maxTime, base + delta));
      seekTargetRef.current = next;
      segmentSkipperRef.current.manualSeek(next, dur);

      // Accumulate delta while HUD is still active on the same side
      if (seekHudTimerRef.current && seekAccumRef.current.side === side) {
        seekAccumRef.current.delta += delta;
      } else {
        seekAccumRef.current = { side, delta };
      }

      currentTimeRef.current = next;
      syncTimelineDom(next, dur);

      // Coalesce rapid taps (e.g. triple-tap +10s -> single +30s GStreamer seek)
      if (seekCommitTimerRef.current) clearTimeout(seekCommitTimerRef.current);
      seekCommitTimerRef.current = setTimeout(() => {
        if (videoRef.current && seekTargetRef.current !== null) {
          videoRef.current.currentTime = seekTargetRef.current;
        }
        seekCommitTimerRef.current = null;
      }, 65);

      setSeekHud({
        visible: true,
        side,
        delta: seekAccumRef.current.delta,
        timeText: formatTime(next),
      });

      // Whisper-thin 2px bottom edge progress peek when full controls are hidden
      if (fromKeyboard && !controlsVisibleRef.current) {
        setPeekBarVisible(true);
      } else if (controlsVisibleRef.current) {
        scheduleHideControls();
      }

      if (seekHudTimerRef.current) clearTimeout(seekHudTimerRef.current);
      seekHudTimerRef.current = setTimeout(() => {
        seekHudTimerRef.current = null;
        seekTargetRef.current = null;
        seekAccumRef.current = { side: "right", delta: 0 };
        setSeekHud((prev) => ({ ...prev, visible: false }));
        setPeekBarVisible(false);
      }, 900);
    },
    [scheduleHideControls, syncTimelineDom],
  );

  const seekToPercent = useCallback(
    (pct: number) => {
      const v = videoRef.current;
      const dur = durationRef.current;
      if (!v || dur <= 0) return;
      const next = Math.max(0, Math.min(dur, dur * pct));
      segmentSkipperRef.current.manualSeek(next, dur);
      v.currentTime = next;
      currentTimeRef.current = next;
      syncTimelineDom(next, dur);
      flashTextHud(`${Math.round(pct * 100)}%`, formatTime(next), 850);
      if (!controlsVisibleRef.current) {
        setPeekBarVisible(true);
        if (seekHudTimerRef.current) clearTimeout(seekHudTimerRef.current);
        seekHudTimerRef.current = setTimeout(() => {
          seekHudTimerRef.current = null;
          setPeekBarVisible(false);
        }, 900);
      } else {
        scheduleHideControls();
      }
    },
    [flashTextHud, scheduleHideControls, syncTimelineDom],
  );

  const stepFrame = useCallback(
    (dir: -1 | 1) => {
      const v = videoRef.current;
      if (!v) return;
      if (!v.paused) v.pause();
      const dur = durationRef.current;
      const next = Math.max(0, Math.min(dur || 999999, v.currentTime + dir * (1 / 24)));
      v.currentTime = next;
      currentTimeRef.current = next;
      syncTimelineDom(next, dur);
      flashTextHud(dir > 0 ? "+1 frame" : "−1 frame", formatTime(next), 600);
    },
    [flashTextHud, syncTimelineDom],
  );

  const ratioFromClientX = (clientX: number) => {
    const el = scrubRef.current;
    if (!el) return 0;
    const rect = el.getBoundingClientRect();
    return Math.max(0, Math.min(1, (clientX - rect.left) / rect.width));
  };

  const updateScrubHoverDom = (ratio: number | null) => {
    const dur = durationRef.current;
    if (hoverFillRef.current) {
      hoverFillRef.current.style.transform = ratio !== null ? `scaleX(${ratio})` : "scaleX(0)";
    }
    if (hoverTipRef.current) {
      if (ratio !== null && dur > 0 && !miniMode) {
        hoverTipRef.current.style.opacity = "1";
        hoverTipRef.current.style.left = `${Math.max(4, Math.min(96, ratio * 100))}%`;
        hoverTipRef.current.textContent = formatTime(ratio * dur);
      } else {
        hoverTipRef.current.style.opacity = "0";
      }
    }
  };

  const applyScrub = (ratio: number) => {
    const dur = durationRef.current;
    if (videoRef.current && dur > 0) {
      const t = ratio * dur;
      segmentSkipperRef.current.manualSeek(t, dur);
      videoRef.current.currentTime = t;
      currentTimeRef.current = t;
      syncTimelineDom(t, dur);
    }
  };

  const selectAudioTrack = (id: number) => {
    engineSelectAudioTrack(id);
    setPopover(null);
  };

  const selectSubTrack = useCallback(
    (id: number) => {
      engineSelectSubTrack(id);
      setPopover(null);
    },
    [engineSelectSubTrack],
  );

  const selectQuality = (id: number) => {
    engineSelectQuality(id);
    setPopover(null);
  };

  const changeSpeed = useCallback(
    (s: number) => {
      if (videoRef.current) videoRef.current.playbackRate = s;
      setSpeed(s);
      flashTextHud(`${s}×`);
      setPopover(null);
    },
    [flashTextHud],
  );

  const handleSubtitleFile = async (file: File) => {
    try {
      const text = await file.text();
      const isSrt = file.name.toLowerCase().endsWith(".srt");
      const url = await api.registerExternalSubtitle(text, isSrt);
      disableEmbeddedSubtitles();
      setExternalSubUrl(url);
      setExternalSubLabel(file.name);
      onToast(`Loaded subtitles: ${file.name}`);
    } catch (e) {
      onToast(`Subtitle load failed: ${e}`);
    }
  };

  const handleMarkIntroEnd = async () => {
    const pos = currentTimeRef.current;
    if (pos < 15) return;
    const range: SkipRange = {
      ott: target.ott,
      titleId: target.titleId,
      introStart: 5,
      introEnd: Math.round(pos),
    };
    setSkipRange(range);
    await api.saveSkipRange(range).catch(() => {});
    onToast(`Saved intro skip up to ${formatTime(range.introEnd)}`);
  };

  const handleSkipSegment = useCallback(
    (kindOverride?: SkipSegmentKind) => {
      const video = videoRef.current;
      const kind = kindOverride ?? activeSkipKind;
      if (!video || !kind) return;
      const dur = durationRef.current || video.duration || 0;
      const targetSec = segmentSkipperRef.current.skip(kind, video.currentTime, dur);
      if (targetSec === null) return;
      video.currentTime = targetSec;
      currentTimeRef.current = targetSec;
      syncTimelineDom(targetSec, dur);
      setActiveSkipKind(null);
      flashTextHud(
        kind === "intro" ? "Skipped intro" : "Skipped outro",
        formatTime(targetSec),
        850,
      );
    },
    [activeSkipKind, syncTimelineDom, flashTextHud],
  );

  const handleMouseMove = useCallback(
    (e: React.MouseEvent) => {
      const prev = lastMousePosRef.current;
      const x = e.clientX;
      const y = e.clientY;
      lastMousePosRef.current = { x, y };
      // Ignore tiny 1-5px desk/sensor jitters when controls are hidden
      if (!controlsVisibleRef.current && prev) {
        const dist = Math.hypot(x - prev.x, y - prev.y);
        if (dist < 6) return;
      }
      bumpControls();
    },
    [bumpControls],
  );

  const handleVideoCanvasClick = useCallback(() => {
    if (popover) {
      setPopover(null);
      return;
    }
    if (clickTimerRef.current) {
      clearTimeout(clickTimerRef.current);
      clickTimerRef.current = null;
      return;
    }
    // Wait briefly so double-click fullscreen never triggers a play/pause toggle
    clickTimerRef.current = setTimeout(() => {
      clickTimerRef.current = null;
      togglePlay(false);
    }, 180);
  }, [popover, togglePlay]);

  const handleVideoDoubleClick = useCallback(() => {
    if (clickTimerRef.current) {
      clearTimeout(clickTimerRef.current);
      clickTimerRef.current = null;
    }
    toggleFullscreen();
  }, [toggleFullscreen]);

  const handleCanvasWheel = useCallback(
    (e: React.WheelEvent) => {
      if (e.ctrlKey || e.metaKey || popover) return;
      const delta = e.deltaY < 0 ? 0.05 : -0.05;
      const base = muted ? 0 : volume;
      applyVolume(base + delta, base + delta <= 0, true);
    },
    [popover, muted, volume, applyVolume],
  );

  const buildLiveTrackOverride = useCallback(() => {
    const audio = audioTracks.find((a) => a.id === activeAudio);
    const sub = activeSub >= 0 ? subTracks.find((s) => s.id === activeSub) : null;
    return {
      audioLang: audio ? audio.lang || audio.name : undefined,
      subtitleLang: activeSub === -1 && !externalSubUrl ? "off" : sub ? sub.lang || sub.name : undefined,
    };
  }, [audioTracks, activeAudio, subTracks, activeSub, externalSubUrl]);

  // Keyboard shortcuts — single stable window listener backed by a ref to avoid listener churn
  const keyHandlerRef = useRef<(e: KeyboardEvent) => void>(() => {});
  keyHandlerRef.current = (e: KeyboardEvent) => {
    if (overlayOpen) return;
    if (e.key === "Tab") {
      const root = containerRef.current;
      if (!root) return;
      bumpControls(3000);
      const focusables = Array.from(
        root.querySelectorAll<HTMLElement>(
          'button:not([disabled]), input:not([disabled]), [tabindex]:not([tabindex="-1"])',
        ),
      ).filter((el) => {
        const style = window.getComputedStyle(el);
        return (
          style.display !== "none" &&
          style.visibility !== "hidden" &&
          el.offsetParent !== null
        );
      });
      if (focusables.length === 0) {
        e.preventDefault();
        root.focus();
        return;
      }
      const first = focusables[0];
      const last = focusables[focusables.length - 1];
      const active = document.activeElement as HTMLElement | null;
      if (e.shiftKey) {
        if (!active || active === first || !root.contains(active)) {
          e.preventDefault();
          last.focus();
        }
      } else if (!active || active === last || !root.contains(active)) {
        e.preventDefault();
        first.focus();
      }
      return;
    }
    if (e.ctrlKey || e.metaKey) {
      if (e.key.toLowerCase() === "t" && !isOffline) {
        e.preventDefault();
        videoRef.current?.pause();
        onCastHandoff(target, currentTimeRef.current, buildLiveTrackOverride());
      }
      return;
    }
    if (
      e.target instanceof HTMLInputElement ||
      e.target instanceof HTMLTextAreaElement
    ) {
      return;
    }

    if (e.key >= "0" && e.key <= "9" && !e.shiftKey && !e.altKey) {
      e.preventDefault();
      seekToPercent(Number(e.key) / 10);
      return;
    }

    switch (e.key) {
      case " ":
      case "k":
      case "K":
        e.preventDefault();
        togglePlay(true);
        break;
      case "ArrowLeft":
        e.preventDefault();
        seekBy(-10, true);
        break;
      case "ArrowRight":
        e.preventDefault();
        seekBy(10, true);
        break;
      case "j":
      case "J":
        e.preventDefault();
        seekBy(-15, true);
        break;
      case "l":
      case "L":
        e.preventDefault();
        seekBy(15, true);
        break;
      case ",":
        e.preventDefault();
        stepFrame(-1);
        break;
      case ".":
        e.preventDefault();
        stepFrame(1);
        break;
      case "ArrowUp":
        e.preventDefault();
        applyVolume((muted ? 0 : volume) + 0.05, false, true);
        break;
      case "ArrowDown":
        e.preventDefault();
        applyVolume(volume - 0.05, volume - 0.05 <= 0, true);
        break;
      case "m":
      case "M":
        e.preventDefault();
        applyVolume(volume === 0 && muted ? 0.5 : volume, !muted, true);
        break;
      case "f":
      case "F":
        e.preventDefault();
        toggleFullscreen();
        break;
      case "p":
      case "P":
        e.preventDefault();
        toggleMiniMode();
        break;
      case "c":
      case "C":
        e.preventDefault();
        if (activeSub >= 0 || Boolean(externalSubUrl)) {
          selectSubTrack(-1);
          flashTextHud("Subtitles off");
        } else if (subTracks.length > 0) {
          const pick =
            lastSubTrackRef.current < subTracks.length
              ? lastSubTrackRef.current
              : 0;
          selectSubTrack(pick);
          flashTextHud("Subtitles", subTracks[pick].name);
        } else {
          flashTextHud("No subtitles");
        }
        break;
      case "[": {
        e.preventDefault();
        const idx = SPEEDS.indexOf(speed);
        if (idx > 0) changeSpeed(SPEEDS[idx - 1]);
        break;
      }
      case "]": {
        e.preventDefault();
        const idx = SPEEDS.indexOf(speed);
        if (idx >= 0 && idx < SPEEDS.length - 1) changeSpeed(SPEEDS[idx + 1]);
        break;
      }
      case "s":
      case "S":
        if (activeSkipKind && !(upNextCountdown !== null && Boolean(target.nextEpisode) && !miniMode)) {
          e.preventDefault();
          handleSkipSegment(activeSkipKind);
        }
        break;
      case "N":
        if (e.shiftKey && target.nextEpisode) {
          e.preventDefault();
          triggerPlayNext();
        }
        break;
      case "?":
        e.preventDefault();
        setPopover((p) => (p === "shortcuts" ? null : "shortcuts"));
        bumpControls(4000);
        break;
      case "Escape":
        if (popover) setPopover(null);
        else if (fullscreen) toggleFullscreen();
        else handleExit();
        break;
    }
  };

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => keyHandlerRef.current(e);
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const showTopBar = controlsVisible || !playing || Boolean(popover);
  const showBottomBar = controlsVisible || !playing || Boolean(popover) || scrubbing;
  const hideCursor = !controlsVisible && playing && !popover && !scrubbing;
  const showUpNext = upNextCountdown !== null && Boolean(target.nextEpisode) && !miniMode;
  const showSkipButton = Boolean(activeSkipKind) && !showUpNext && !miniMode;
  const qualityLabel =
    activeLevel === -1
      ? autoLevelHeight
        ? `Auto · ${autoLevelHeight}p`
        : "Auto"
      : `${levels[activeLevel]?.height || "?"}p`;

  // Elevated subtitle positioning with automatic smooth lift above controls
  const subHeightPct = subtitleHeightPercent(settings.subtitleStyle);
  const playerHeight = containerRef.current?.clientHeight || window.innerHeight;
  // Until the slider is used, subtitles stay at the pixel margin saved by older versions.
  const subBottomPx = miniMode
    ? 18
    : settings.subtitleStyle.heightPercent == null
      ? Math.max(28, settings.subtitleStyle.bottomOffset || 76)
      : null;
  const baseSubBottom = subBottomPx ?? (playerHeight * subHeightPct) / 100;
  const targetSubBottom =
    showBottomBar && !miniMode
      ? Math.max(baseSubBottom, 134)
      : showBottomBar && miniMode
        ? 58
        : baseSubBottom;
  const subLiftPx = targetSubBottom - baseSubBottom;
  const subFontSizePx = miniMode
    ? Math.max(13, Math.round(settings.subtitleStyle.fontSize * 0.6))
    : settings.subtitleStyle.fontSize;

  return (
    <div
      ref={containerRef}
      tabIndex={-1}
      role="dialog"
      aria-modal="true"
      aria-label={`Playing ${target.title}`}
      onMouseMove={handleMouseMove}
      onMouseLeave={() => {
        if (playing && !popover && !scrubbingRef.current) {
          controlsHoverRef.current = false;
          hideControlsNow();
        }
      }}
      onWheel={handleCanvasWheel}
      onDragOver={(e) => {
        e.preventDefault();
        setDragOver(true);
      }}
      onDragLeave={() => setDragOver(false)}
      onDrop={(e) => {
        e.preventDefault();
        setDragOver(false);
        const f = e.dataTransfer.files?.[0];
        if (f && /\.(srt|vtt)$/i.test(f.name)) {
          handleSubtitleFile(f);
        }
      }}
      className="fixed inset-0 z-40 bg-black select-none flex items-center justify-center overflow-hidden"
    >
      {/* Dedicated GPU-pinned video plane — never repainted by overlay state changes */}
      <video
        ref={videoRef}
        crossOrigin="anonymous"
        playsInline
        preload="auto"
        onLoadedData={() => {
          clearStallTimer();
          setHasFirstFrame(true);
          clearBuffering();
        }}
        onPlay={() => {
          setPlaying(true);
          setAutoplayBlocked(false);
          if (videoRef.current && !videoRef.current.muted) {
            setAutoplayMutedFallback(false);
          }
          clearBuffering();
          scheduleHideControls(1600);
          api.updateOsMedia(target.title, target.epLabel, true);
        }}
        onPause={() => {
          setPlaying(false);
          const v = videoRef.current;
          if (v) persistProgress(v.currentTime, v.duration || 0);
          api.updateOsMedia(target.title, target.epLabel, false);
        }}
        onWaiting={() => {
          showBufferingDebounced(260);
          cancelNextPreload();
        }}
        onPlaying={() => {
          const pending = pendingAudioRef.current;
          if (pending?.contentId === target.contentId) {
            pendingAudioRef.current = null;
            onRememberAnimeAudio?.(pending.audio);
          }
          clearStallTimer();
          setHasFirstFrame(true);
          clearBuffering();
        }}
        onCanPlay={() => {
          clearStallTimer();
          clearBuffering();
        }}
        onSeeked={() => {
          clearBuffering();
          syncCustomSubtitles();
        }}
        onError={(e) => {
          if (target.offlineDownloadId) {
            clearStallTimer();
            setStreamError(
              "Could not play the downloaded file. It may have been moved or deleted from disk.",
            );
            clearBuffering();
            return;
          }
          if (
            engineKindRef.current === "hls.js" ||
            engineKindRef.current === "native-hls" ||
            engineKindRef.current === "direct"
          ) {
            return;
          }
          clearStallTimer();
          const code = e.currentTarget.error?.code;
          if (
            code === MediaError.MEDIA_ERR_DECODE ||
            code === MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED
          ) {
            setStreamError(decodeErrorMessage);
          } else {
            setStreamError(
              `Playback failed (media error${code ? ` ${code}` : ""}). Retry, verify your session,${mpvSuffix}`,
            );
          }
          clearBuffering();
        }}
        onTimeUpdate={(e) => {
          if (scrubbingRef.current || seekCommitTimerRef.current) return;
          const v = e.currentTarget;
          const pos = v.currentTime;
          const dur =
            Number.isFinite(v.duration) && v.duration > 0
              ? v.duration
              : durationRef.current;
          currentTimeRef.current = pos;
          if (dur > 0) {
            durationRef.current = dur;
            if (isAnime) {
              fetchAnimeSkipTimesForDuration(dur);
            }
          }

          const bufEnd =
            v.buffered.length > 0 ? v.buffered.end(v.buffered.length - 1) : 0;
          syncTimelineDom(pos, dur, bufEnd);

          const nextSkipKind = segmentSkipperRef.current.active(pos, dur);
          if (nextSkipKind && !v.paused && segmentSkipperRef.current.shouldAutoSkip(nextSkipKind)) {
            const skipToSec = segmentSkipperRef.current.skip(nextSkipKind, pos, dur);
            if (skipToSec !== null) {
              v.currentTime = skipToSec;
              currentTimeRef.current = skipToSec;
              syncTimelineDom(skipToSec, dur, bufEnd);
              setActiveSkipKind(null);
              flashTextHud(
                nextSkipKind === "intro" ? "Auto-skipped intro" : "Auto-skipped outro",
                formatTime(skipToSec),
                1100,
              );
            }
          } else {
            setActiveSkipKind((prev) => (prev === nextSkipKind ? prev : nextSkipKind));
          }

          if (target.nextEpisode && dur > 60) {
            const rem = dur - pos;
            if (
              !target.offlineDownloadId &&
              navigator.onLine &&
              (!isAnime || (settings.autoNext && !upNextDismissedRef.current && !isDataSaverOn(navigator))) &&
              rem <= 60 &&
              rem > 5 &&
              !preResolvedRef.current &&
              !preResolvingRef.current
            ) {
              const gen = nextEpisodeGenRef.current;
              const nextAnimeProvider = resolveAnimeProviderRequest(
                resolveNextAnimeProvider({
                  isAnime,
                  targetProvider: target.animeProvider,
                  sessionProvider: session?.provider,
                  excludeProviders: target.animeExcludeProviders,
                  failedProviders: failedProvidersRef.current,
                  hasStreamError: Boolean(streamError),
                }),
                animePrefs.provider,
              );
              const nextPromise = isAnime
                ? api.resolveAnimePlayback({
                    contentId: target.nextEpisode.contentId,
                    provider: nextAnimeProvider,
                  })
                : api.resolvePlayback(target.ott, target.nextEpisode.contentId);
              const pending: Promise<PlaybackSession | null> = nextPromise
                .then((res) => {
                  if (gen === nextEpisodeGenRef.current) preResolvedRef.current = res;
                  return res;
                })
                .catch(() => null)
                .finally(() => {
                  if (preResolvingRef.current === pending) preResolvingRef.current = null;
                });
              preResolvingRef.current = pending;
            }
            if (rem <= 60 && rem > 5) maybePreloadNext(v);
            if (
              settings.autoNext &&
              !upNextDismissedRef.current &&
              !upNextActiveRef.current &&
              rem <= 15 &&
              rem > 0
            ) {
              upNextActiveRef.current = true;
              setUpNextCountdown(10);
            }
          }
        }}
        onEnded={() => {
          const v = videoRef.current;
          persistProgress(
            v?.duration || currentTimeRef.current,
            v?.duration || durationRef.current,
            true,
          );
          if (
            target.nextEpisode &&
            settings.autoNext &&
            !upNextDismissedRef.current
          ) {
            triggerPlayNext();
          }
        }}
        className="player-video-layer w-full h-full object-contain"
      >
        {target.offlineDownloadId &&
          !target.offlineIsHls &&
          (target.offlineSubtitleTracks ?? []).map((sub) => (
            <track
              key={`${target.offlineDownloadId}-${sub.id}`}
              data-mirror-offline-sub="true"
              kind="subtitles"
              label={sub.name}
              srcLang={sub.lang || undefined}
              src={`${proxyBaseUrl}/offline/${target.offlineDownloadId}/sub/${encodeURIComponent(sub.id)}.vtt`}
              onLoad={() => {
                syncCustomSubtitles();
              }}
            />
          ))}
        {useSessionSidecarTracks &&
          (session?.subtitles ?? []).map((sub, idx) => (
            <track
              key={`${session?.sessionId ?? "session"}-sub-${idx}-${sub.url}`}
              data-mirror-session-sub="true"
              data-mirror-default={sub.default ? "true" : undefined}
              kind="subtitles"
              label={sub.label || sub.language || `Subtitle ${idx + 1}`}
              srcLang={sub.language || sub.lang || undefined}
              src={sub.url}
              onLoad={() => {
                syncCustomSubtitles();
              }}
            />
          ))}
        {externalSubUrl && (
          <track
            key={externalSubUrl}
            data-mirror-external="true"
            kind="subtitles"
            label={externalSubLabel || EXTERNAL_SUBTITLE_TRACK_LABEL}
            src={externalSubUrl}
            onLoad={(e) => {
              e.currentTarget.track.mode = "hidden";
              syncCustomSubtitles();
            }}
          />
        )}
      </video>

      {/* Single persistent GPU-composited overlay layer — prevents WebKitGTK black flashes */}
      <div
        className={`player-overlay-root absolute inset-0 z-10 ${
          hideCursor ? "cursor-none" : ""
        }`}
      >
        {/* Microscopic always-alive compositing anchor keeps the overlay layer promoted on Wayland */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute top-0 left-0 w-px h-px bg-black/[0.01]"
        />

        {/* Click / double-click hit surface covering the video canvas */}
        <div
          onClick={handleVideoCanvasClick}
          onDoubleClick={handleVideoDoubleClick}
          className="absolute inset-0 z-0"
        />

        {/* Persistent top-edge drag strip so window stays draggable even when OSD hides */}
        {(miniMode || (isMac && !fullscreen)) && (
          <div
            data-tauri-drag-region
            className={`absolute top-0 inset-x-0 z-[18] ${
              miniMode ? "h-7" : "h-8"
            }`}
          />
        )}

        {/* Custom elevated subtitle renderer — readable, crisp, auto-lifts above controls */}
        <div
          aria-live="off"
          className={`player-subtitle-layer pointer-events-none absolute inset-x-0 z-[12] flex flex-col items-center gap-1.5 px-8 ${
            activeSubtitleCues.length > 0 ? "opacity-100" : "opacity-[0.0001]"
          }`}
          style={{
            // Sliding by the same share of its own height keeps the text inside both edges.
            bottom: subBottomPx !== null ? `${subBottomPx}px` : `${subHeightPct}%`,
            transform: `translate3d(0, calc(${subBottomPx !== null ? 0 : subHeightPct}% - ${subLiftPx}px), 0)`,
          }}
        >
          {activeSubtitleCues.map((cueText, cueIdx) => {
            const lines = cueText.split(/\r?\n/);
            return (
              <div
                key={`${cueIdx}-${cueText}`}
                className="max-w-[78%] px-3.5 py-1.5 rounded-lg text-center font-medium leading-[1.42] tracking-[-0.005em]"
                style={{
                  fontSize: `${subFontSizePx}px`,
                  color: settings.subtitleStyle.color,
                  backgroundColor: `rgba(8, 8, 10, ${settings.subtitleStyle.bgOpacity})`,
                  textShadow: subtitleTextShadow(settings.subtitleStyle),
                }}
              >
                {lines.map((line, lIdx) => (
                  <div key={lIdx}>
                    {renderFormattedSubtitleLine(line, `${cueIdx}-${lIdx}`)}
                  </div>
                ))}
              </div>
            );
          })}
        </div>

        {/* Persistent directional Seek HUDs (Left rewind / Right forward — zero layout jump) */}
        <div
          className={`player-osd-layer pointer-events-none absolute inset-y-0 left-[12%] flex items-center z-20 ${
            seekHud.visible && seekHud.side === "left"
              ? "player-osd-visible"
              : "player-osd-hidden"
          }`}
        >
          <div className="px-4 py-2.5 rounded-2xl bg-[#111116]/90 border border-white/[0.12] shadow-2xl flex flex-col items-center gap-0.5 min-w-[92px]">
            <div className="flex items-center gap-1.5 text-[#f4f4f6]">
              <RotateCcw className="h-4 w-4 text-[#d4d4dc]" />
              <span className="tabular-nums text-[14.5px] font-semibold tracking-tight">
                {seekHud.delta}s
              </span>
            </div>
            <span className="tabular-nums text-[11px] text-[#8a8a98]">
              {seekHud.timeText}
            </span>
          </div>
        </div>

        <div
          className={`player-osd-layer pointer-events-none absolute inset-y-0 right-[12%] flex items-center z-20 ${
            seekHud.visible && seekHud.side === "right"
              ? "player-osd-visible"
              : "player-osd-hidden"
          }`}
        >
          <div className="px-4 py-2.5 rounded-2xl bg-[#111116]/90 border border-white/[0.12] shadow-2xl flex flex-col items-center gap-0.5 min-w-[92px]">
            <div className="flex items-center gap-1.5 text-[#f4f4f6]">
              <RotateCw className="h-4 w-4 text-[#d4d4dc]" />
              <span className="tabular-nums text-[14.5px] font-semibold tracking-tight">
                +{seekHud.delta}s
              </span>
            </div>
            <span className="tabular-nums text-[11px] text-[#8a8a98]">
              {seekHud.timeText}
            </span>
          </div>
        </div>

        {/* Persistent Center HUD pill (Volume / Play-Pause / Speed / Subs / Percent) */}
        <div
          className={`player-osd-layer pointer-events-none absolute inset-0 flex items-center justify-center z-20 ${
            hudVisible && !buffering ? "player-osd-visible" : "player-osd-hidden"
          }`}
        >
          <div className="px-4 py-2.5 rounded-2xl bg-[#111116]/90 border border-white/[0.12] shadow-2xl flex items-center gap-2.5 text-[#f4f4f6]">
            {hudPayload.kind === "volume" ? (
              <>
                {hudPayload.muted || hudPayload.value === 0 ? (
                  <VolumeX className="h-4 w-4 text-[#9b9ba8] shrink-0" />
                ) : hudPayload.value < 0.5 ? (
                  <Volume1 className="h-4 w-4 text-[#f4f4f6] shrink-0" />
                ) : (
                  <Volume2 className="h-4 w-4 text-[#f4f4f6] shrink-0" />
                )}
                <div className="w-24 h-1.5 rounded-full bg-white/15 overflow-hidden">
                  <div
                    className="h-full bg-[#f4f4f6] origin-left transition-transform duration-75"
                    style={{
                      transform: `scaleX(${hudPayload.muted ? 0 : hudPayload.value})`,
                    }}
                  />
                </div>
                <span className="tabular-nums text-[12px] font-medium w-9 text-right">
                  {hudPayload.muted ? "Mute" : `${Math.round(hudPayload.value * 100)}%`}
                </span>
              </>
            ) : hudPayload.kind === "play" ? (
              <div className="h-8 w-8 flex items-center justify-center">
                {hudPayload.playing ? (
                  <Play className="h-5 w-5 fill-current translate-x-[1px]" />
                ) : (
                  <Pause className="h-5 w-5 fill-current" />
                )}
              </div>
            ) : (
              <div className="flex flex-col items-center">
                <span className="tabular-nums text-[13.5px] font-medium">
                  {hudPayload.text}
                </span>
                {hudPayload.subtext && (
                  <span className="tabular-nums text-[11px] text-[#8a8a98]">
                    {hudPayload.subtext}
                  </span>
                )}
              </div>
            )}
          </div>
        </div>

        {/* Whisper-thin 2px bottom progress peek bar on keyboard seek while controls stay hidden */}
        <div
          className={`player-osd-layer pointer-events-none absolute bottom-0 inset-x-0 h-[3px] bg-white/[0.14] z-20 ${
            peekBarVisible && !showBottomBar
              ? "player-osd-visible"
              : "player-osd-hidden"
          }`}
        >
          <div
            ref={peekFillRef}
            className="h-full w-full bg-[#f4f4f6] origin-left"
            style={{ transform: "scaleX(0)" }}
          />
        </div>

        {/* Persistent debounced buffering indicator (branded Mirror mark on initial load) */}
        <div
          className={`player-osd-layer pointer-events-none absolute inset-0 flex flex-col items-center justify-center gap-3 z-20 ${
            buffering && !streamError ? "player-osd-visible" : "player-osd-hidden"
          }`}
        >
          {!hasFirstFrame ? (
            <div className="flex flex-col items-center gap-3">
              <MirrorLogo size={44} className="shadow-2xl" />
              <div className="w-24 h-[2px] rounded-full bg-white/[0.1] overflow-hidden">
                <div className="splash-bar h-full w-1/2 rounded-full bg-[#e5a93b]" />
              </div>
              <span className="text-[12px] text-[#9b9ba8] font-medium">
                {target.offlineDownloadId ? "Opening offline file…" : "Loading stream…"}
              </span>
            </div>
          ) : (
            <div className="h-12 w-12 rounded-full bg-[#0c0c10]/85 border border-white/[0.1] flex items-center justify-center">
              <Loader2 className="h-5 w-5 text-[#f4f4f6] motion-safe:animate-spin" />
            </div>
          )}
        </div>

        {/* Subtitle drag-drop indicator */}
        {dragOver && (
          <div className="absolute inset-4 rounded-xl border-2 border-dashed border-white/50 bg-[#08080a]/90 flex flex-col items-center justify-center gap-2 z-50 pointer-events-none">
            <Upload className="h-7 w-7 text-[#f4f4f6]" />
            <p className="font-display text-[16px] text-[#f4f4f6]">
              Drop .srt or .vtt subtitle file
            </p>
          </div>
        )}

        {/* Stream Error Card */}
        {streamError && (
          <div className="absolute inset-0 bg-black/80 flex items-center justify-center p-6 z-40">
            {isAnime && !target.offlineDownloadId ? (
              (() => {
                const formatted = formatAnimePlaybackError(streamError, {
                  audio: animeAudio,
                  provider: session?.provider ?? target.animeProvider,
                  epLabel: target.epLabel,
                });
                const otherAudio: AnimeAudioEdition = animeAudio === "dub" ? "sub" : "dub";
                const eligibleProviders = filterAnimeProvidersForAudio(animeProviders, animeAudio);
                return (
                  <div className="animate-modal max-w-lg w-full rounded-xl surface-popover p-6 space-y-4 text-center">
                    <div className="space-y-1.5">
                      <h2 className="font-display text-[16px] font-semibold text-[#f4f4f6]">
                        {formatted.headline}
                      </h2>
                      <p className="text-[13px] leading-relaxed text-[#c8c8d2]">
                        {formatted.detail}
                      </p>
                      {session?.provider && (
                        <p className="tabular-nums text-[11px] text-[#858593]">
                          Last source: {formatAnimeProviderName(session.provider)}
                        </p>
                      )}
                    </div>

                    <div className="flex flex-wrap items-center justify-center gap-2">
                      <button
                        type="button"
                        onClick={handleExit}
                        className="btn-press h-9 px-4 rounded-lg bg-white/[0.08] text-[13px] text-[#f4f4f6] cursor-pointer"
                      >
                        Back
                      </button>

                      {formatted.canSwitchProvider && (
                        <button
                          type="button"
                          disabled={switchingSource}
                          onClick={() => {
                            const failedProv =
                              session?.provider ??
                              (target.animeProvider && target.animeProvider !== "auto"
                                ? target.animeProvider
                                : undefined);
                            const exclude = failedProv
                              ? Array.from(new Set([...failedProvidersRef.current, failedProv]))
                              : failedProvidersRef.current;
                            failedProvidersRef.current = exclude;
                            void handleSwitchAnimeProvider(null, currentTimeRef.current, exclude);
                          }}
                          className="btn-press h-9 px-4 rounded-lg bg-[#f4f4f6] hover:bg-white disabled:opacity-60 text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                        >
                          <RefreshCw className={`h-3.5 w-3.5 ${switchingSource ? "motion-safe:animate-spin" : ""}`} />
                          <span>{switchingSource ? "Switching…" : "Try another source"}</span>
                        </button>
                      )}

                      {formatted.canSwitchAudio && (
                        <button
                          type="button"
                          disabled={switchingSource}
                          onClick={() => void handleSwitchAnimeAudioEdition(otherAudio, false)}
                          className="btn-press h-9 px-4 rounded-lg bg-[#e5a93b]/18 hover:bg-[#e5a93b]/26 border border-[#e5a93b]/40 text-[#f3ca74] text-[13px] font-medium cursor-pointer disabled:opacity-50"
                        >
                          Switch to {getAnimeAudioLabel(otherAudio)}
                        </button>
                      )}

                      {eligibleProviders.length > 0 && (
                        <button
                          type="button"
                          onClick={() => setShowErrorSources((v) => !v)}
                          className="btn-press h-9 px-3.5 rounded-lg bg-white/[0.1] hover:bg-white/[0.16] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer"
                        >
                          <Server className="h-3.5 w-3.5" />
                          <span>Pick source</span>
                        </button>
                      )}

                      <button
                        type="button"
                        disabled={retrying || switchingSource}
                        onClick={async () => {
                          setRetrying(true);
                          try {
                            await onRetry(target, currentTimeRef.current);
                          } finally {
                            setRetrying(false);
                          }
                        }}
                        className="btn-press h-9 px-3.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] disabled:opacity-60 text-[#d4d4dc] text-[13px] font-medium cursor-pointer"
                      >
                        {retrying ? "Retrying…" : "Try again"}
                      </button>

                      {mpvAvailable && (
                        <button
                          type="button"
                          onClick={() => onHandoffMpv(target, currentTimeRef.current)}
                          className="btn-press h-9 px-3.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[#d4d4dc] text-[13px] font-medium cursor-pointer"
                        >
                          Open in mpv
                        </button>
                      )}
                    </div>

                    {showErrorSources && eligibleProviders.length > 0 && (
                      <div className="pt-3 border-t border-white/[0.08] flex flex-wrap justify-center gap-1.5">
                        {eligibleProviders.map((p) => {
                          const wasFailed = failedProvidersRef.current.includes(p.name);
                          return (
                            <button
                              key={p.name}
                              type="button"
                              disabled={switchingSource}
                              onClick={() => void handleSwitchAnimeProvider(p.name, currentTimeRef.current)}
                              className={`btn-press h-7.5 px-2.5 rounded-md text-[12px] font-medium cursor-pointer disabled:opacity-50 ${
                                wasFailed
                                  ? "bg-white/[0.04] text-[#858593] border border-white/[0.06]"
                                  : "bg-white/[0.09] hover:bg-white/[0.16] text-[#f4f4f6] border border-white/[0.1]"
                              }`}
                            >
                              {p.label || formatAnimeProviderName(p.name)}
                            </button>
                          );
                        })}
                      </div>
                    )}
                  </div>
                );
              })()
            ) : (
              <div className="animate-modal max-w-md rounded-xl surface-popover p-6 space-y-4 text-center">
                <p role="alert" className="text-[14px] text-white">
                  {target.offlineDownloadId ? "Couldn’t play this download. Download it again." : "This source isn’t responding. Try again, or check another platform."}
                </p>
                <details className="text-[13px] text-white/70">
                  <summary className="cursor-pointer">Show details</summary>
                  <p className="mt-2 max-h-28 overflow-auto break-all select-text">{streamError}</p>
                </details>
                {!target.offlineDownloadId && onSearchPlatforms && (
                  <button type="button" className="btn-press cursor-pointer text-[13px] underline" onClick={async () => {
                    await handleExit();
                    onSearchPlatforms();
                  }}>Search other platforms</button>
                )}
                <div className="flex flex-wrap items-center justify-center gap-2.5">
                  <button
                    type="button"
                    onClick={handleExit}
                    className="btn-press h-9 px-4 rounded-lg bg-white/[0.08] text-[13px] text-[#f4f4f6] cursor-pointer"
                  >
                    Back
                  </button>
                  {!target.offlineDownloadId && (
                    <button
                      type="button"
                      disabled={retrying}
                      onClick={async () => {
                        setRetrying(true);
                        try {
                          await onRetry(target, currentTimeRef.current);
                        } finally {
                          setRetrying(false);
                        }
                      }}
                      className="btn-press h-9 px-4 rounded-lg bg-white/[0.1] hover:bg-white/[0.16] disabled:opacity-60 text-[#f4f4f6] text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer"
                    >
                      <RefreshCw className={`h-3.5 w-3.5 ${retrying ? "animate-spin" : ""}`} />
                      <span>{retrying ? "Retrying…" : "Try again"}</span>
                    </button>
                  )}
                  {!target.offlineDownloadId && (
                    <button
                      type="button"
                      onClick={() => onNeedOtp(currentTimeRef.current)}
                      className="btn-press h-9 px-4 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                    >
                      <KeyRound className="h-3.5 w-3.5" />
                      <span>Verify playback</span>
                    </button>
                  )}
                  {mpvAvailable && !target.offlineDownloadId && (
                    <button
                      type="button"
                      onClick={() => onHandoffMpv(target, currentTimeRef.current)}
                      className="btn-press h-9 px-4 rounded-lg bg-white/[0.1] hover:bg-white/[0.16] text-[#f4f4f6] text-[13px] font-medium cursor-pointer"
                    >
                      Open in mpv
                    </button>
                  )}
                  {!mpvAvailable && !target.offlineDownloadId && onOpenSettings && (
                    <button
                      type="button"
                      onClick={async () => {
                        await handleExit();
                        onOpenSettings();
                      }}
                      className="btn-press h-9 px-4 rounded-lg bg-white/[0.1] hover:bg-white/[0.16] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer"
                    >
                      <Settings className="h-3.5 w-3.5" />
                      <span>Settings</span>
                    </button>
                  )}
                </div>
              </div>
            )}
          </div>
        )}

        {/* Skip Intro / Skip Outro Button (D5: hidden while Up next card is visible) */}
        {showSkipButton && activeSkipKind && (
          <button
            type="button"
            onClick={() => handleSkipSegment(activeSkipKind)}
            className="animate-popover origin-bottom-right btn-press absolute right-8 bottom-28 z-30 h-9.5 px-4 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] font-semibold text-[13px] inline-flex items-center gap-2 cursor-pointer shadow-lg"
          >
            <FastForward className="h-4 w-4" />
            <span>{activeSkipKind === "intro" ? "Skip intro" : "Skip outro"}</span>
            <kbd className="tabular-nums text-[11px] px-1.5 py-0.5 rounded bg-black/10 text-[#08080a]/80">
              S
            </kbd>
          </button>
        )}

        {/* Up Next Countdown Card */}
        {showUpNext && target.nextEpisode && (
          <div className="animate-popover origin-bottom-right absolute right-8 bottom-28 z-30 w-[300px] rounded-xl surface-popover p-4 space-y-3">
            <div className="flex items-center justify-between">
              <span className="tabular-nums text-[12px] font-medium text-[#e5a93b]">
                Up next in {upNextCountdown}s
              </span>
              <button
                type="button"
                onClick={() => {
                  setUpNextCountdown(null);
                  upNextDismissedRef.current = true;
                  cancelNextPreload();
                }}
                className="text-[12px] text-[#8a8a98] hover:text-white cursor-pointer"
              >
                Cancel
              </button>
            </div>
            <p className="text-[14px] font-semibold text-[#f4f4f6] truncate">
              {target.nextEpisode.epLabel} · {target.nextEpisode.epTitle}
            </p>
            <button
              type="button"
              onClick={triggerPlayNext}
              className="btn-press w-full h-8.5 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[13px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
            >
              <SkipForward className="h-3.5 w-3.5" />
              <span>Play next now</span>
            </button>
          </div>
        )}

        {/* WKWebView autoplay muted-fallback pill — 1-click unmute */}
        {autoplayMutedFallback && muted && !streamError && !autoplayBlocked && (
          <button
            type="button"
            onClick={handleUnmuteFromAutoplay}
            className="btn-press absolute top-20 left-1/2 -translate-x-1/2 z-30 h-9 px-4 rounded-full bg-[#111116]/92 hover:bg-[#1a1a22] border border-white/[0.16] text-[#f4f4f6] text-[12.5px] font-medium inline-flex items-center gap-2 cursor-pointer shadow-xl"
          >
            <VolumeX className="h-3.5 w-3.5 text-[#e5a93b]" />
            <span>Muted for autoplay · Click to unmute</span>
          </button>
        )}

        {/* WKWebView autoplay blocked overlay — single click initiates playback with audio */}
        {autoplayBlocked && !playing && !streamError && (
          <div className="absolute inset-0 z-[15] flex items-center justify-center bg-black/45">
            <button
              type="button"
              onClick={() => {
                setAutoplayBlocked(false);
                const v = videoRef.current;
                if (v) {
                  v.muted = muted;
                  v.play().catch(() => {});
                }
              }}
              className="btn-press h-16 w-16 rounded-full bg-[#f4f4f6] hover:bg-white text-[#08080a] flex items-center justify-center shadow-2xl cursor-pointer"
              aria-label="Start playback"
              title="Click to play"
            >
              <Play className="h-7 w-7 fill-current translate-x-[2px]" />
            </button>
          </div>
        )}

        {/* Top OSD Bar (always mounted, GPU-pinned) */}
        <div
          data-tauri-drag-region={miniMode || (isMac && !fullscreen) ? true : undefined}
          onMouseEnter={() => {
            controlsHoverRef.current = true;
            if (hideTimerRef.current) clearTimeout(hideTimerRef.current);
          }}
          onMouseLeave={() => {
            controlsHoverRef.current = false;
            if (playing) scheduleHideControls();
          }}
          className={`player-osd-layer absolute top-0 inset-x-0 z-20 ${
            isMac && !fullscreen ? "pl-[88px] pr-6 pt-4" : "px-6 pt-5"
          } pb-12 bg-gradient-to-b from-black/80 via-black/35 to-transparent flex items-center justify-between gap-4 ${
            showTopBar ? "player-osd-visible" : "player-osd-hidden-top"
          }`}
        >
          <div className="flex items-center gap-3 min-w-0">
            <button
              type="button"
              onClick={handleExit}
              className="btn-press h-8.5 w-8.5 rounded-lg bg-[#14141a]/90 hover:bg-[#1f1f28] border border-white/[0.1] text-[#f4f4f6] flex items-center justify-center shrink-0 cursor-pointer"
              title="Exit player (Esc)"
              aria-label="Exit player"
            >
              <ArrowLeft className="h-4 w-4" />
            </button>
            {!miniMode && (
              <div className="min-w-0">
                <p className="font-display text-[15.5px] font-semibold text-[#f4f4f6] truncate">
                  {target.title}
                </p>
                {(target.epLabel || target.epTitle || target.offlineDownloadId || (isAnime && (animeAudio || session?.provider))) && (
                  <p className="text-[12px] text-[#9b9ba8] truncate">
                    {target.epLabel}
                    {target.epTitle ? ` · ${target.epTitle}` : ""}
                    {isAnime && animeAudio ? ` · ${getAnimeAudioLabel(animeAudio, true)}` : ""}
                    {isAnime && session?.provider
                      ? ` · ${formatAnimeProviderName(session.provider)}`
                      : ""}
                    {target.offlineDownloadId ? " · Offline" : ""}
                  </p>
                )}
              </div>
            )}
          </div>

          {(miniMode || nativePip) && (
            <div className="flex items-center gap-2 shrink-0">
              <button
                type="button"
                onClick={toggleMiniMode}
                className="btn-press h-8 px-2.5 rounded-lg bg-[#f4f4f6] text-[#08080a] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                title={
                  isMac
                    ? "Exit Picture-in-Picture / Mini-player (P)"
                    : "Exit mini-player (P)"
                }
                aria-label={miniMode ? "Exit mini-player" : "Exit Picture-in-Picture"}
              >
                <PictureInPicture2 className="h-3.5 w-3.5" />
                <span>{miniMode ? "Expand" : "PiP"}</span>
              </button>
            </div>
          )}
        </div>

        {/* Bottom OSD Controls (always mounted, GPU-pinned) */}
        <div
          onMouseEnter={() => {
            controlsHoverRef.current = true;
            if (hideTimerRef.current) clearTimeout(hideTimerRef.current);
          }}
          onMouseLeave={() => {
            controlsHoverRef.current = false;
            if (playing && !popover && !scrubbingRef.current) {
              scheduleHideControls();
            }
          }}
          className={`player-osd-layer absolute bottom-0 inset-x-0 z-20 px-3 sm:px-6 pb-5 pt-16 bg-gradient-to-t from-black/88 via-black/48 to-transparent space-y-2.5 ${
            showBottomBar ? "player-osd-visible" : "player-osd-hidden-bottom"
          }`}
        >
          {/* GPU-composited scrub bar — zero React re-renders on hover or drag */}
          <div
            ref={scrubRef}
            role="slider"
            tabIndex={0}
            aria-label="Seek timeline"
            aria-valuemin={0}
            aria-valuemax={Math.round(durationRef.current)}
            aria-valuenow={Math.round(currentTimeRef.current)}
            className="group/bar relative h-5 flex items-center cursor-pointer touch-none rounded-sm focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/70"
            onKeyDown={(e) => {
              if (e.key === "ArrowLeft") {
                e.preventDefault();
                e.stopPropagation();
                seekBy(e.shiftKey ? -30 : -10, true);
              } else if (e.key === "ArrowRight") {
                e.preventDefault();
                e.stopPropagation();
                seekBy(e.shiftKey ? 30 : 10, true);
              } else if (e.key === "Home") {
                e.preventDefault();
                e.stopPropagation();
                seekToPercent(0);
              } else if (e.key === "End") {
                e.preventDefault();
                e.stopPropagation();
                seekToPercent(1);
              }
            }}
            onPointerDown={(e) => {
              e.currentTarget.setPointerCapture(e.pointerId);
              scrubbingRef.current = true;
              setScrubbing(true);
              const r = ratioFromClientX(e.clientX);
              updateScrubHoverDom(r);
              applyScrub(r);
            }}
            onPointerMove={(e) => {
              const r = ratioFromClientX(e.clientX);
              updateScrubHoverDom(r);
              if (scrubbingRef.current) applyScrub(r);
            }}
            onPointerUp={(e) => {
              if (scrubbingRef.current) {
                e.currentTarget.releasePointerCapture(e.pointerId);
                scrubbingRef.current = false;
                setScrubbing(false);
              }
            }}
            onPointerLeave={() => {
              if (!scrubbingRef.current) updateScrubHoverDom(null);
            }}
          >
            <div
              ref={hoverTipRef}
              className="pointer-events-none absolute -top-7 -translate-x-1/2 px-2 py-0.5 rounded bg-[#141419] border border-white/[0.14] tabular-nums text-[11px] text-[#f4f4f6] transition-opacity duration-100"
              style={{ opacity: 0, left: "0%" }}
            >
              0:00
            </div>

            <div className="relative w-full h-1 group-hover/bar:h-1.5 rounded-full bg-white/20 overflow-hidden transition-[height] duration-150">
              <div
                ref={bufferedFillRef}
                className="absolute inset-0 bg-white/22 origin-left"
                style={{ transform: "scaleX(0)" }}
              />
              <div
                ref={hoverFillRef}
                className="absolute inset-0 bg-white/25 origin-left"
                style={{ transform: "scaleX(0)" }}
              />
              <div
                ref={progressFillRef}
                className="absolute inset-0 bg-[#f4f4f6] origin-left"
                style={{ transform: "scaleX(0)" }}
              />
            </div>
            <div
              ref={scrubThumbRef}
              className={`absolute top-1/2 -translate-y-1/2 -translate-x-1/2 h-3 w-3 rounded-full bg-[#f4f4f6] shadow transition-opacity duration-120 pointer-events-none ${
                scrubbing ? "opacity-100" : "opacity-0 group-hover/bar:opacity-100"
              }`}
              style={{ left: "0%" }}
            />
          </div>

          {/* Control row (D13: play, seek, volume, time, audio & subtitles, settings, more, fullscreen) */}
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-1.5 min-w-0">
              <button
                type="button"
                onClick={() => togglePlay(false)}
                className="btn-press h-8.5 w-8.5 rounded-lg bg-white/[0.12] hover:bg-white/[0.2] text-white flex items-center justify-center cursor-pointer shrink-0"
                title="Play/Pause (Space)"
                aria-label={playing ? "Pause" : "Play"}
              >
                {playing ? (
                  <Pause className="h-4 w-4 fill-current" />
                ) : (
                  <Play className="h-4 w-4 fill-current translate-x-[1px]" />
                )}
              </button>

              {!miniMode && (
                <div className="flex items-center gap-1.5 ml-1">
                  <button
                    type="button"
                    onClick={() =>
                      applyVolume(volume === 0 && muted ? 0.5 : volume, !muted, false)
                    }
                    className="btn-press h-8.5 w-8.5 rounded-lg hover:bg-white/[0.1] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
                    title="Mute (M)"
                    aria-label={muted || volume === 0 ? "Unmute" : "Mute"}
                  >
                    {muted || volume === 0 ? (
                      <VolumeX className="h-4 w-4" />
                    ) : volume < 0.5 ? (
                      <Volume1 className="h-4 w-4" />
                    ) : (
                      <Volume2 className="h-4 w-4" />
                    )}
                  </button>
                  <input
                    type="range"
                    min={0}
                    max={1}
                    step={0.05}
                    value={muted ? 0 : volume}
                    onChange={(e) => {
                      const val = Number(e.target.value);
                      applyVolume(val, val === 0, false);
                    }}
                    className="player-range hidden sm:block w-20"
                    aria-label="Volume"
                  />
                </div>
              )}

              <button
                type="button"
                onClick={() => {
                  showRemainingRef.current = !showRemainingRef.current;
                  syncTimelineDom(currentTimeRef.current, durationRef.current);
                }}
                title="Click to toggle remaining time"
                className="tabular-nums text-[12px] text-[#e4e4ec] hover:text-white ml-1 sm:ml-2 px-1.5 py-0.5 rounded hover:bg-white/[0.08] cursor-pointer transition-colors motion-reduce:transition-none shrink-0"
              >
                <span ref={timeTextRef}>{formatTime(target.startSec || 0)}</span>
                <span ref={durTextRef} className="text-[#858593]">
                  {" "}
                  / 0:00
                </span>
              </button>
            </div>

            {!miniMode && (
              <div className="relative flex items-center gap-1 shrink-0">
                <button
                  type="button"
                  onClick={() => setPopover(popover === "tracks" ? null : "tracks")}
                  aria-expanded={popover === "tracks"}
                  className={`btn-press h-8.5 px-2.5 rounded-lg text-[12px] inline-flex items-center gap-1.5 cursor-pointer transition-colors motion-reduce:transition-none ${
                    popover === "tracks"
                      ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                      : activeSub >= 0 || externalSubUrl
                        ? "bg-white/[0.14] text-[#f4f4f6]"
                        : "hover:bg-white/[0.1] text-[#e4e4ec]"
                  }`}
                  title="Audio & subtitles (C to toggle subtitles)"
                  aria-label="Audio and subtitles"
                >
                  <Captions className="h-4 w-4" />
                  <span className="hidden md:inline">Audio &amp; subs</span>
                </button>

                <button
                  type="button"
                  onClick={() => setPopover(popover === "settings" ? null : "settings")}
                  aria-expanded={popover === "settings"}
                  className={`btn-press h-8.5 w-8.5 rounded-lg flex items-center justify-center cursor-pointer transition-colors motion-reduce:transition-none ${
                    popover === "settings"
                      ? "bg-[#f4f4f6] text-[#08080a]"
                      : speed !== 1 || subOffsetMs !== 0
                        ? "bg-white/[0.14] text-[#f4f4f6]"
                        : "hover:bg-white/[0.1] text-[#e4e4ec]"
                  }`}
                  title="Playback settings"
                  aria-label="Playback settings"
                >
                  <Settings className="h-4 w-4" />
                </button>

                <button
                  type="button"
                  onClick={() =>
                    setPopover(
                      popover === "more" || popover === "shortcuts" ? null : "more",
                    )
                  }
                  aria-expanded={popover === "more" || popover === "shortcuts"}
                  className={`btn-press h-8.5 w-8.5 rounded-lg flex items-center justify-center cursor-pointer transition-colors motion-reduce:transition-none ${
                    popover === "more" || popover === "shortcuts"
                      ? "bg-[#f4f4f6] text-[#08080a]"
                      : "hover:bg-white/[0.1] text-[#e4e4ec]"
                  }`}
                  title="More controls"
                  aria-label="More controls"
                >
                  <MoreHorizontal className="h-4 w-4" />
                </button>

                <button
                  type="button"
                  onClick={toggleFullscreen}
                  className="btn-press h-8.5 w-8.5 rounded-lg hover:bg-white/[0.1] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
                  title="Fullscreen (F)"
                  aria-label={fullscreen ? "Exit fullscreen" : "Enter fullscreen"}
                >
                  {fullscreen ? (
                    <Minimize className="h-4 w-4" />
                  ) : (
                    <Maximize className="h-4 w-4" />
                  )}
                </button>

                {menuPresent && (
                  <div inert={!popover} data-closing={!popover} className="animate-popover origin-bottom-right absolute bottom-12 right-0 w-[292px] max-h-[min(440px,70vh)] overflow-y-auto rounded-xl surface-popover p-2 space-y-2 z-50">
                    {displayedMenu === "tracks" && (
                      <>
                        {isAnime && !target.offlineDownloadId && (
                          <div className="space-y-1.5 pb-2 border-b border-white/[0.08]">
                            <div className="px-2 pt-0.5 text-[11px] font-medium text-[#8a8a98]">
                              Edition
                            </div>
                            <div
                              role="group"
                              aria-label="Audio edition"
                              className="grid grid-cols-2 gap-1 px-1"
                            >
                              {(
                                [
                                  ["sub", "Subtitled"],
                                  ["dub", "English dub"],
                                ] as const
                              ).map(([code, label]) => {
                                const active = animeAudio === code;
                                return (
                                  <button
                                    key={code}
                                    type="button"
                                    aria-pressed={active}
                                    disabled={switchingSource}
                                    onClick={() => void handleSwitchAnimeAudioEdition(code, true)}
                                    className={`btn-press h-8 rounded-lg text-[12px] font-medium cursor-pointer disabled:opacity-50 ${
                                      active
                                        ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                                        : "bg-white/[0.06] text-[#c8c8d2] hover:bg-white/[0.12] hover:text-[#f4f4f6]"
                                    }`}
                                  >
                                    {label}
                                  </button>
                                );
                              })}
                            </div>
                          </div>
                        )}

                        {audioTracks.length > 0 && (
                          <div className="space-y-0.5 pb-2 border-b border-white/[0.08]">
                            <div className="px-2 py-1 text-[11px] font-medium text-[#8a8a98] flex items-center gap-1.5">
                              <Languages className="h-3 w-3" />
                              <span>Audio</span>
                            </div>
                            {audioTracks.map((t) => (
                              <button
                                key={t.id}
                                type="button"
                                onClick={() => selectAudioTrack(t.id)}
                                className={`w-full px-2.5 py-2 rounded-lg text-left text-[13px] flex items-center justify-between gap-2 cursor-pointer transition-colors motion-reduce:transition-none ${
                                  activeAudio === t.id
                                    ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                    : "text-[#c8c8d2] hover:bg-white/[0.06] hover:text-[#f4f4f6]"
                                }`}
                              >
                                <span className="truncate">{t.name}</span>
                                {activeAudio === t.id && (
                                  <Check className="h-3.5 w-3.5 shrink-0 text-[#f4f4f6]" />
                                )}
                              </button>
                            ))}
                          </div>
                        )}

                        <div className="space-y-0.5">
                          <div className="px-2 py-1 text-[11px] font-medium text-[#8a8a98]">
                            Subtitles
                          </div>
                          <button
                            type="button"
                            onClick={() => selectSubTrack(-1)}
                            className={`w-full px-2.5 py-2 rounded-lg text-left text-[13px] flex items-center justify-between cursor-pointer transition-colors motion-reduce:transition-none ${
                              activeSub === -1 && !externalSubUrl
                                ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                : "text-[#c8c8d2] hover:bg-white/[0.06] hover:text-[#f4f4f6]"
                            }`}
                          >
                            <span>Off</span>
                            {activeSub === -1 && !externalSubUrl && (
                              <Check className="h-3.5 w-3.5 text-[#f4f4f6]" />
                            )}
                          </button>
                          {subTracks.map((t) => (
                            <button
                              key={t.id}
                              type="button"
                              onClick={() => selectSubTrack(t.id)}
                              className={`w-full px-2.5 py-2 rounded-lg text-left text-[13px] flex items-center justify-between gap-2 cursor-pointer transition-colors motion-reduce:transition-none ${
                                activeSub === t.id && !externalSubUrl
                                  ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                  : "text-[#c8c8d2] hover:bg-white/[0.06] hover:text-[#f4f4f6]"
                              }`}
                            >
                              <span className="truncate">{t.name}</span>
                              {activeSub === t.id && !externalSubUrl && (
                                <Check className="h-3.5 w-3.5 shrink-0 text-[#f4f4f6]" />
                              )}
                            </button>
                          ))}
                          <label className="mt-1 pt-2 border-t border-white/[0.08] px-2.5 py-2 rounded-lg text-[12px] text-[#9b9ba8] hover:text-white hover:bg-white/[0.06] flex items-center gap-2 cursor-pointer transition-colors motion-reduce:transition-none">
                            <Upload className="h-3.5 w-3.5" />
                            <span>Load local .srt / .vtt</span>
                            <input
                              type="file"
                              accept=".srt,.vtt"
                              className="hidden"
                              onChange={(e) => {
                                const f = e.target.files?.[0];
                                if (f) handleSubtitleFile(f);
                                setPopover(null);
                              }}
                            />
                          </label>
                        </div>
                      </>
                    )}

                    {displayedMenu === "settings" && (
                      <div className="space-y-3 p-1">
                        {levels.length > 0 && (
                          <div className="space-y-1 pb-2.5 border-b border-white/[0.08]">
                            <div className="px-1.5 text-[11px] font-medium text-[#8a8a98] flex items-center justify-between">
                              <span>Video quality</span>
                              <span className="tabular-nums text-[#c8c8d2]">{qualityLabel}</span>
                            </div>
                            <div className="space-y-0.5 max-h-[140px] overflow-y-auto">
                              <button
                                type="button"
                                onClick={() => selectQuality(-1)}
                                className={`w-full px-2.5 py-1.5 rounded-lg text-left text-[12px] flex items-center justify-between cursor-pointer transition-colors motion-reduce:transition-none ${
                                  activeLevel === -1
                                    ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                    : "text-[#c8c8d2] hover:bg-white/[0.06] hover:text-[#f4f4f6]"
                                }`}
                              >
                                <span>
                                  Auto{autoLevelHeight ? ` (${autoLevelHeight}p)` : ""}
                                </span>
                                {activeLevel === -1 && (
                                  <Check className="h-3.5 w-3.5 text-[#f4f4f6]" />
                                )}
                              </button>
                              {levels.map((l) => (
                                <button
                                  key={l.id}
                                  type="button"
                                  onClick={() => selectQuality(l.id)}
                                  className={`w-full px-2.5 py-1.5 rounded-lg text-left text-[12px] flex items-center justify-between cursor-pointer transition-colors motion-reduce:transition-none ${
                                    activeLevel === l.id
                                      ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                      : "text-[#c8c8d2] hover:bg-white/[0.06] hover:text-[#f4f4f6]"
                                  }`}
                                >
                                  <span className="tabular-nums">{l.height}p</span>
                                  <span className="tabular-nums text-[11px] text-[#858593]">
                                    {l.bitrate > 0 && `${Math.round(l.bitrate / 1000)} kbps`}
                                  </span>
                                </button>
                              ))}
                            </div>
                          </div>
                        )}

                        <div className="space-y-1.5 pb-2.5 border-b border-white/[0.08]">
                          <div className="px-1.5 flex items-center justify-between text-[11px] font-medium text-[#8a8a98]">
                            <span className="inline-flex items-center gap-1.5">
                              <Gauge className="h-3 w-3" />
                              <span>Playback speed</span>
                            </span>
                            <span className="tabular-nums text-[#f4f4f6]">{speed}×</span>
                          </div>
                          <div className="grid grid-cols-4 gap-1 px-1">
                            {SPEEDS.map((s) => (
                              <button
                                key={s}
                                type="button"
                                aria-pressed={speed === s}
                                onClick={() => changeSpeed(s)}
                                className={`btn-press h-7 rounded-md tabular-nums text-[12px] font-medium cursor-pointer transition-colors motion-reduce:transition-none ${
                                  speed === s
                                    ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                                    : "bg-white/[0.06] text-[#c8c8d2] hover:bg-white/[0.12] hover:text-[#f4f4f6]"
                                }`}
                              >
                                {s}×
                              </button>
                            ))}
                          </div>
                        </div>

                        {isAnime && !target.offlineDownloadId && (
                          <div className="space-y-1 pb-2.5 border-b border-white/[0.08]">
                            <div className="px-1.5 text-[11px] font-medium text-[#8a8a98] flex items-center gap-1.5">
                              <Server className="h-3 w-3" />
                              <span>Stream source</span>
                            </div>
                            <button
                              type="button"
                              disabled={switchingSource}
                              onClick={() => void handleSwitchAnimeProvider(null)}
                              className={`w-full px-2.5 py-1.5 rounded-lg text-left text-[12px] flex items-center justify-between gap-2 cursor-pointer transition-colors motion-reduce:transition-none disabled:opacity-50 ${
                                !target.animeProvider || target.animeProvider === "auto"
                                  ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                  : "text-[#c8c8d2] hover:bg-white/[0.06] hover:text-[#f4f4f6]"
                              }`}
                            >
                              <span className="truncate">
                                Auto{session?.provider ? ` · ${formatAnimeProviderName(session.provider)}` : ""}
                              </span>
                              {(!target.animeProvider || target.animeProvider === "auto") && (
                                <Check className="h-3.5 w-3.5 shrink-0 text-[#f4f4f6]" />
                              )}
                            </button>
                            {filterAnimeProvidersForAudio(animeProviders, animeAudio).map((p) => {
                              const isPinned = target.animeProvider === p.name;
                              const isActive = session?.provider === p.name;
                              const wasFailed = failedProvidersRef.current.includes(p.name);
                              return (
                                <button
                                  key={p.name}
                                  type="button"
                                  disabled={switchingSource}
                                  onClick={() => void handleSwitchAnimeProvider(p.name)}
                                  className={`w-full px-2.5 py-1.5 rounded-lg text-left text-[12px] flex items-center justify-between gap-2 cursor-pointer transition-colors motion-reduce:transition-none disabled:opacity-50 ${
                                    isPinned || isActive
                                      ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                      : "text-[#c8c8d2] hover:bg-white/[0.06] hover:text-[#f4f4f6]"
                                  }`}
                                >
                                  <span className="truncate">
                                    {p.label || formatAnimeProviderName(p.name)}
                                  </span>
                                  <span className="flex items-center gap-1.5 shrink-0">
                                    {wasFailed && !isActive && (
                                      <span className="text-[11px] text-rose-300/90">Failed</span>
                                    )}
                                    {isActive && (
                                      <Check className="h-3.5 w-3.5 text-[#e5a93b]" />
                                    )}
                                  </span>
                                </button>
                              );
                            })}
                          </div>
                        )}

                        {/* Subtitle position spans the whole picture; size moves in 2px steps */}
                        <div className="px-1 space-y-2.5">
                          <div className="space-y-1.5">
                            <div className="flex items-center justify-between text-[12px]">
                              <span className="text-[#d4d4dc]">Subtitle position</span>
                              <span className="tabular-nums text-[#f4f4f6]">
                                {subHeightPct}%
                              </span>
                            </div>
                            <input
                              type="range"
                              aria-label="Subtitle position"
                              aria-valuetext={`${subHeightPct}% up`}
                              min={0}
                              max={100}
                              step={1}
                              value={subHeightPct}
                              onChange={(e) =>
                                onUpdateSubtitleStyle({ heightPercent: Number(e.target.value) })
                              }
                              className="player-range w-full"
                            />
                            <div className="flex items-center justify-between text-[11px] text-[#9b9ba8]">
                              <span>Bottom</span>
                              <span>Top</span>
                            </div>
                          </div>

                          <div className="flex items-center gap-1.5">
                            <button
                              type="button"
                              aria-pressed={settings.subtitleStyle.shadow !== false}
                              onClick={() => onUpdateSubtitleStyle({ shadow: !(settings.subtitleStyle.shadow !== false) })}
                              className={`btn-press flex-1 h-7 rounded text-[11px] cursor-pointer ${
                                settings.subtitleStyle.shadow !== false
                                  ? "bg-[#f4f4f6] text-[#0a0a0c] font-medium"
                                  : "bg-white/[0.07] hover:bg-white/[0.12]"
                              }`}
                            >
                              Shadow
                            </button>
                            <button
                              type="button"
                              aria-pressed={Boolean(settings.subtitleStyle.outline)}
                              onClick={() => onUpdateSubtitleStyle({ outline: !(Boolean(settings.subtitleStyle.outline)) })}
                              className={`btn-press flex-1 h-7 rounded text-[11px] cursor-pointer ${
                                Boolean(settings.subtitleStyle.outline)
                                  ? "bg-[#f4f4f6] text-[#0a0a0c] font-medium"
                                  : "bg-white/[0.07] hover:bg-white/[0.12]"
                              }`}
                            >
                              Outline
                            </button>
                          </div>

                          <div className="space-y-1.5">
                            <div className="flex items-center justify-between text-[12px]">
                              <span className="text-[#d4d4dc]">Subtitle size</span>
                              <span className="tabular-nums text-[#f4f4f6]">
                                {settings.subtitleStyle.fontSize}px
                              </span>
                            </div>
                            <div className="flex items-center gap-1.5">
                              <button
                                type="button"
                                aria-label="Decrease subtitle size by 2px"
                                onClick={() =>
                                  onUpdateSubtitleStyle({
                                    fontSize: Math.max(
                                      16,
                                      settings.subtitleStyle.fontSize - 2,
                                    ),
                                  })
                                }
                                className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] tabular-nums text-[11px] cursor-pointer"
                              >
                                −2px
                              </button>
                              <button
                                type="button"
                                onClick={() => onUpdateSubtitleStyle({ fontSize: 24 })}
                                className="btn-press h-7 px-2 rounded bg-white/[0.07] hover:bg-white/[0.12] tabular-nums text-[11px] cursor-pointer"
                              >
                                24px
                              </button>
                              <button
                                type="button"
                                aria-label="Increase subtitle size by 2px"
                                onClick={() =>
                                  onUpdateSubtitleStyle({
                                    fontSize: Math.min(
                                      40,
                                      settings.subtitleStyle.fontSize + 2,
                                    ),
                                  })
                                }
                                className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] tabular-nums text-[11px] cursor-pointer"
                              >
                                +2px
                              </button>
                            </div>
                          </div>

                          {/* D3: Debounced persistent subtitle sync */}
                          <div className="pt-2 border-t border-white/[0.08] space-y-1.5">
                            <div className="flex items-center justify-between text-[12px]">
                              <span className="text-[#d4d4dc]">Subtitle sync</span>
                              <span className="tabular-nums text-[#f4f4f6]">
                                {subOffsetMs > 0 ? `+${subOffsetMs}` : subOffsetMs} ms
                              </span>
                            </div>
                            <div className="flex items-center gap-1.5">
                              <button
                                type="button"
                                onClick={() => updateSubOffsetMs((v) => v - 200)}
                                className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] tabular-nums text-[11px] cursor-pointer"
                              >
                                −200ms
                              </button>
                              <button
                                type="button"
                                onClick={() => updateSubOffsetMs(0)}
                                className="btn-press h-7 px-2 rounded bg-white/[0.07] hover:bg-white/[0.12] tabular-nums text-[11px] cursor-pointer"
                              >
                                0
                              </button>
                              <button
                                type="button"
                                onClick={() => updateSubOffsetMs((v) => v + 200)}
                                className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] tabular-nums text-[11px] cursor-pointer"
                              >
                                +200ms
                              </button>
                            </div>
                          </div>

                          <div className="pt-2 border-t border-white/[0.08] space-y-1.5">
                            <div className="text-[12px] text-[#9b9ba8]">Intro skip marker</div>
                            <button
                              type="button"
                              disabled={timingPopoverSec < 15}
                              title={timingPopoverSec < 15 ? "Available after 0:15" : undefined}
                              onClick={handleMarkIntroEnd}
                              className="btn-press w-full h-8 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] disabled:opacity-45 disabled:cursor-not-allowed text-[12px] text-[#f4f4f6] cursor-pointer"
                            >
                              Mark intro ends at{" "}
                              <span className="tabular-nums">
                                {formatTime(timingPopoverSec)}
                              </span>
                            </button>
                          </div>
                        </div>
                      </div>
                    )}

                    {displayedMenu === "more" && (
                      <div className="space-y-0.5">
                        <div className="grid grid-cols-2 gap-1 pb-2 mb-1 border-b border-white/[0.08]">
                          <button
                            type="button"
                            onClick={() => {
                              seekBy(-10, false);
                              setPopover(null);
                            }}
                            className="btn-press h-8 px-2.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] text-[12px] text-[#f4f4f6] inline-flex items-center justify-center gap-1.5 cursor-pointer"
                          >
                            <RotateCcw className="h-3.5 w-3.5" />
                            <span>Back 10s</span>
                          </button>
                          <button
                            type="button"
                            onClick={() => {
                              seekBy(10, false);
                              setPopover(null);
                            }}
                            className="btn-press h-8 px-2.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] text-[12px] text-[#f4f4f6] inline-flex items-center justify-center gap-1.5 cursor-pointer"
                          >
                            <RotateCw className="h-3.5 w-3.5" />
                            <span>Fwd 10s</span>
                          </button>
                        </div>

                        {target.nextEpisode && (
                          <button
                            type="button"
                            onClick={() => {
                              setPopover(null);
                              triggerPlayNext();
                            }}
                            className="w-full px-2.5 py-2 rounded-lg text-left text-[13px] text-[#e4e4ec] hover:bg-white/[0.07] hover:text-white flex items-center justify-between gap-2 cursor-pointer transition-colors motion-reduce:transition-none"
                          >
                            <span className="inline-flex items-center gap-2 min-w-0">
                              <SkipForward className="h-3.5 w-3.5 shrink-0" />
                              <span className="truncate">
                                Next: {target.nextEpisode.epLabel}
                              </span>
                            </span>
                            <kbd className="tabular-nums text-[11px] text-[#8a8a98] shrink-0">
                              ⇧N
                            </kbd>
                          </button>
                        )}

                        {!isOffline && (
                          <button
                            type="button"
                            onClick={() => {
                              setPopover(null);
                              videoRef.current?.pause();
                              onCastHandoff(target, currentTimeRef.current, buildLiveTrackOverride());
                            }}
                            className="w-full px-2.5 py-2 rounded-lg text-left text-[13px] text-[#e4e4ec] hover:bg-white/[0.07] hover:text-white flex items-center justify-between gap-2 cursor-pointer transition-colors motion-reduce:transition-none"
                          >
                            <span className="inline-flex items-center gap-2 min-w-0">
                              <Cast
                                className={`h-3.5 w-3.5 shrink-0 ${
                                  activeTv && tvReachable ? "text-[#e5a93b]" : ""
                                }`}
                              />
                              <span className="truncate">
                                {activeTv ? `Play on ${activeTv.name}` : "Play on TV"}
                              </span>
                            </span>
                            <kbd className="tabular-nums text-[11px] text-[#8a8a98] shrink-0">
                              {isMac ? "⌘T" : "Ctrl T"}
                            </kbd>
                          </button>
                        )}

                        {mpvAvailable && !target.offlineDownloadId && (
                          <button
                            type="button"
                            onClick={() => {
                              setPopover(null);
                              onHandoffMpv(target, currentTimeRef.current);
                            }}
                            className="w-full px-2.5 py-2 rounded-lg text-left text-[13px] text-[#e4e4ec] hover:bg-white/[0.07] hover:text-white flex items-center gap-2 cursor-pointer transition-colors motion-reduce:transition-none"
                          >
                            <Tv className="h-3.5 w-3.5 shrink-0" />
                            <span>Open in mpv</span>
                          </button>
                        )}

                        <button
                          type="button"
                          onClick={() => {
                            setPopover(null);
                            void toggleMiniMode();
                          }}
                          className="w-full px-2.5 py-2 rounded-lg text-left text-[13px] text-[#e4e4ec] hover:bg-white/[0.07] hover:text-white flex items-center justify-between gap-2 cursor-pointer transition-colors motion-reduce:transition-none"
                        >
                          <span className="inline-flex items-center gap-2">
                            <PictureInPicture2 className="h-3.5 w-3.5 shrink-0" />
                            <span>{isMac ? "Picture-in-Picture" : "Mini-player"}</span>
                          </span>
                          <kbd className="tabular-nums text-[11px] text-[#8a8a98] shrink-0">
                            P
                          </kbd>
                        </button>

                        {discord.settings.enabled && (
                          <button
                            type="button"
                            aria-pressed={discord.privateSession}
                            onClick={() => {
                              const next = !discord.privateSession;
                              discord.setPrivateSession(next);
                              flashTextHud(
                                next ? "Private mode on" : "Discord sharing on",
                                undefined,
                                900,
                              );
                            }}
                            className="w-full px-2.5 py-2 rounded-lg text-left text-[13px] text-[#e4e4ec] hover:bg-white/[0.07] hover:text-white flex items-center justify-between gap-2 cursor-pointer transition-colors motion-reduce:transition-none"
                          >
                            <span className="inline-flex items-center gap-2">
                              <EyeOff className="h-3.5 w-3.5 shrink-0" />
                              <span>Discord private mode</span>
                            </span>
                            {discord.privateSession && (
                              <Check className="h-3.5 w-3.5 text-[#f4f4f6]" />
                            )}
                          </button>
                        )}

                        <div className="pt-1 mt-1 border-t border-white/[0.08]">
                          <button
                            type="button"
                            onClick={() => setPopover("shortcuts")}
                            className="w-full px-2.5 py-2 rounded-lg text-left text-[13px] text-[#e4e4ec] hover:bg-white/[0.07] hover:text-white flex items-center justify-between gap-2 cursor-pointer transition-colors motion-reduce:transition-none"
                          >
                            <span className="inline-flex items-center gap-2">
                              <Keyboard className="h-3.5 w-3.5 shrink-0" />
                              <span>Keyboard shortcuts</span>
                            </span>
                            <kbd className="tabular-nums text-[11px] text-[#8a8a98] shrink-0">
                              ?
                            </kbd>
                          </button>
                        </div>
                      </div>
                    )}

                    {displayedMenu === "shortcuts" && (
                      <div className="space-y-1">
                        <div className="px-1.5 pb-1.5 mb-1 border-b border-white/[0.08] flex items-center justify-between">
                          <span className="text-[11px] font-medium text-[#8a8a98]">
                            Player shortcuts
                          </span>
                          <button
                            type="button"
                            onClick={() => setPopover("more")}
                            className="text-[11px] text-[#c8c8d2] hover:text-white cursor-pointer"
                          >
                            Back
                          </button>
                        </div>
                        {PLAYER_SHORTCUTS.map(([keys, desc]) => (
                          <div
                            key={keys}
                            className="px-1.5 py-1 flex items-center justify-between gap-2 text-[12px]"
                          >
                            <span className="text-[#c8c8d2]">
                              {keys === "P" && isMac
                                ? "Picture-in-Picture / Mini-player"
                                : desc}
                            </span>
                            <kbd className="tabular-nums text-[11px] px-1.5 py-0.5 rounded bg-white/[0.07] text-[#f4f4f6] shrink-0">
                              {keys}
                            </kbd>
                          </div>
                        ))}
                      </div>
                    )}
                  </div>
                )}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
