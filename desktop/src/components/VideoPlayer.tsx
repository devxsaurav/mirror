import { Fragment, ReactNode, useCallback, useEffect, useRef, useState } from "react";
import Hls from "hls.js";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWindow, LogicalSize } from "@tauri-apps/api/window";
import {
  ArrowLeft,
  Captions,
  Cast,
  Check,
  FastForward,
  Gauge,
  Keyboard,
  KeyRound,
  Languages,
  Loader2,
  Maximize,
  Minimize,
  Pause,
  PictureInPicture2,
  Play,
  RefreshCw,
  RotateCcw,
  RotateCw,
  Settings,
  SkipForward,
  SlidersHorizontal,
  Tv,
  Upload,
  Volume1,
  Volume2,
  VolumeX,
} from "lucide-react";
import { api, formatTime } from "../api";
import { MirrorLogo } from "./MirrorLogo";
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
  onUpdateSubtitleStyle: (patch: Partial<SubtitleStyle>) => void;
  onExit: () => void;
  onRetry: (target: ActivePlaybackTarget, currentTime: number) => Promise<void> | void;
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

type PopoverKind = "audio" | "subs" | "quality" | "speed" | "timing" | "shortcuts" | null;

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
  ["S", "Skip intro"],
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

function decodeHtmlEntities(input: string): string {
  return input
    .replace(/&nbsp;/gi, " ")
    .replace(/&amp;/gi, "&")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/&quot;/gi, '"')
    .replace(/&#39;|&apos;/gi, "'")
    .replace(/&#(\d+);/g, (_m, dec) => {
      const code = Number(dec);
      return Number.isFinite(code) ? String.fromCodePoint(code) : "";
    });
}

function renderFormattedSubtitleLine(line: string, lineKey: string): ReactNode {
  // Strip ASS/SSA override blocks like {\an8} and WebVTT voice/class/timestamp tags
  const cleaned = line
    .replace(/\{\\[^}]*\}/g, "")
    .replace(/<\/?(?:c|v|lang|ruby|rt)\b[^>]*>/gi, "")
    .replace(/<\d{1,2}:\d{2}(?::\d{2})?\.\d{3}>/g, "");

  const tokenRe = /(<\/?(?:i|b|u)>)/gi;
  const parts = cleaned.split(tokenRe);
  let italic = false;
  let bold = false;
  let underline = false;

  return parts.map((part, idx) => {
    const lower = part.toLowerCase();
    if (lower === "<i>") {
      italic = true;
      return null;
    }
    if (lower === "</i>") {
      italic = false;
      return null;
    }
    if (lower === "<b>") {
      bold = true;
      return null;
    }
    if (lower === "</b>") {
      bold = false;
      return null;
    }
    if (lower === "<u>") {
      underline = true;
      return null;
    }
    if (lower === "</u>") {
      underline = false;
      return null;
    }
    const text = decodeHtmlEntities(part.replace(/<[^>]+>/g, ""));
    if (!text) return null;
    const cls = [
      italic ? "italic" : "",
      bold ? "font-semibold" : "",
      underline ? "underline underline-offset-4" : "",
    ]
      .filter(Boolean)
      .join(" ");
    return cls ? (
      <span key={`${lineKey}-${idx}`} className={cls}>
        {text}
      </span>
    ) : (
      <Fragment key={`${lineKey}-${idx}`}>{text}</Fragment>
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
  onUpdateSubtitleStyle,
  onExit,
  onRetry,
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
  const hlsRef = useRef<Hls | null>(null);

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
  const mpvSuffix = mpvAvailable ? " or open in mpv." : " or install mpv in Settings.";
  const decodeErrorMessage = isLinux
    ? `Embedded player could not decode this stream. Install GStreamer codecs (gst-plugins-good, gst-libav)${mpvSuffix}`
    : `Embedded player could not decode this stream. Retry${mpvSuffix}`;

  const savedWindowSizeRef = useRef<{ width: number; height: number } | null>(null);
  const fullscreenRef = useRef(false);
  const miniModeRef = useRef(false);
  const recoveredOnceRef = useRef(false);
  const lastRecoveryAtRef = useRef(0);
  const preResolvedRef = useRef<PlaybackSession | null>(null);
  const preResolvingRef = useRef(false);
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
  const [controlsVisible, setControlsVisible] = useState(true);
  const [popover, setPopover] = useState<PopoverKind>(null);
  const [dragOver, setDragOver] = useState(false);
  const [streamError, setStreamError] = useState<string | null>(null);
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

  // Tracks from hls.js
  const [audioTracks, setAudioTracks] = useState<{ id: number; name: string; lang: string }[]>([]);
  const [activeAudio, setActiveAudio] = useState<number>(-1);
  const [subTracks, setSubTracks] = useState<{ id: number; name: string; lang: string }[]>([]);
  const [activeSub, setActiveSub] = useState<number>(-1);
  const [externalSubUrl, setExternalSubUrl] = useState<string | null>(null);
  const [externalSubLabel, setExternalSubLabel] = useState<string>("");
  const [activeSubtitleCues, setActiveSubtitleCues] = useState<string[]>([]);
  const [levels, setLevels] = useState<{ id: number; height: number; bitrate: number }[]>([]);
  const [activeLevel, setActiveLevel] = useState<number>(-1);
  const [autoLevelHeight, setAutoLevelHeight] = useState<number | null>(null);
  const [subOffsetMs, setSubOffsetMs] = useState<number>(
    target.trackPref?.subOffsetMs ?? 0,
  );
  const [skipRange, setSkipRange] = useState<SkipRange | null>(
    target.skipRange ?? null,
  );
  const [showSkipIntro, setShowSkipIntro] = useState(false);

  const [upNextCountdown, setUpNextCountdown] = useState<number | null>(null);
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

  const persistProgress = useCallback(
    (pos: number, dur: number, forceComplete = false) => {
      if (pos < 2 && !forceComplete) return;
      api
        .saveProgress({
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
          completed: forceComplete,
          updatedAt: 0,
        })
        .then(onProgressSaved)
        .catch(() => {});
    },
    [target, onProgressSaved],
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

  // Attach HLS or offline stream with desktop high-performance tuning
  useEffect(() => {
    const video = videoRef.current;
    if (!video) return;

    recoveredOnceRef.current = false;
    lastRecoveryAtRef.current = 0;
    preResolvedRef.current = null;
    preResolvingRef.current = false;
    upNextDismissedRef.current = false;
    upNextActiveRef.current = false;
    seekTargetRef.current = null;
    currentTimeRef.current = target.startSec || 0;
    durationRef.current = 0;
    setStreamError(null);
    setHasFirstFrame(false);
    setBuffering(true);
    setShowSkipIntro(false);
    setUpNextCountdown(null);
    setAutoLevelHeight(null);
    syncTimelineDom(target.startSec || 0, 0, 0);

    video.volume = volume;
    video.muted = muted;

    clearStallTimer();
    let onOfflineMeta: (() => void) | null = null;
    let manifestParsed = false;
    let fragLoaded = false;
    let lastHlsError: string | null = null;
    let fatalErrorShown = false;
    let mediaRecoveryAttempts = 0;

    const showFatalError = (msg: string) => {
      fatalErrorShown = true;
      clearStallTimer();
      setStreamError(msg);
      clearBuffering();
    };

    const armStallTimer = (timeoutMs: number) => {
      clearStallTimer();
      stallTimerRef.current = setTimeout(() => {
        stallTimerRef.current = null;
        if (fatalErrorShown || video.readyState >= 2) return;
        if (hlsRef.current) {
          hlsRef.current.stopLoad();
        }
        if (!manifestParsed || !fragLoaded) {
          const detail = lastHlsError ? ` (${lastHlsError})` : "";
          showFatalError(
            `Stream timed out while loading${detail}. Check your connection, retry, verify your session,${mpvSuffix}`,
          );
        } else {
          showFatalError(decodeErrorMessage);
        }
      }, timeoutMs);
    };

    const mountSource = (hlsUrl: string) => {
      if (hlsRef.current) {
        hlsRef.current.destroy();
        hlsRef.current = null;
      }

      if (!embeddedCodecsReady) {
        showFatalError(
          `Embedded player requires GStreamer MP4/H.264/AAC plugins (install gst-plugins-good and gst-libav)${mpvSuffix}`,
        );
        return;
      }

      if (target.offlineDownloadId) {
        onOfflineMeta = () => {
          const dur = Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 0;
          if (dur > 0) durationRef.current = dur;
          if (target.startSec > 5 && (dur === 0 || target.startSec < dur - 2)) {
            video.currentTime = target.startSec;
            currentTimeRef.current = target.startSec;
          }
          syncTimelineDom(video.currentTime, dur);
        };
        video.addEventListener("loadedmetadata", onOfflineMeta, { once: true });
        video.src = `${proxyBaseUrl}/offline/${target.offlineDownloadId}`;
        video.load();
        video.play().catch(() => {});
        return;
      }

      const mseOk =
        Hls.isSupported() &&
        typeof MediaSource !== "undefined" &&
        MediaSource.isTypeSupported('video/mp4; codecs="avc1.640028,mp4a.40.2"');

      if (mseOk) {
        const hls = new Hls({
          enableWorker: true,
          lowLatencyMode: false,
          startFragPrefetch: false,
          abrEwmaDefaultEstimate: 1_500_000,
          // Larger forward + back buffer makes ±10s / ±30s seeks instant from RAM
          maxBufferLength: 45,
          maxMaxBufferLength: 90,
          backBufferLength: 60,
          maxBufferHole: 0.5,
          highBufferWatchdogPeriod: 1,
          nudgeMaxRetry: 5,
          fragLoadingMaxRetry: 4,
          manifestLoadingMaxRetry: 3,
          startPosition: target.startSec > 5 ? target.startSec : -1,
        });
        // Keep tracks in 'hidden' mode so hls.js parses cues while our elevated overlay renders them
        hls.subtitleDisplay = false;
        hlsRef.current = hls;
        hls.loadSource(hlsUrl);
        hls.attachMedia(video);

        // Stall watchdog: never spin forever if system codecs or CDN stall at load
        armStallTimer(18_000);

        hls.on(Hls.Events.MANIFEST_PARSED, (_ev, data) => {
          manifestParsed = true;
          if (video.readyState < 2 && !fatalErrorShown) {
            armStallTimer(18_000);
          }
          setLevels(
            data.levels.map((l, idx) => ({
              id: idx,
              height: l.height,
              bitrate: l.bitrate,
            })),
          );
          setActiveLevel(-1);
          video.play().catch(() => {});
        });

        hls.on(Hls.Events.FRAG_LOADED, () => {
          fragLoaded = true;
        });

        hls.on(Hls.Events.LEVEL_SWITCHED, (_ev, data) => {
          const lvl = hls.levels[data.level];
          if (lvl?.height) {
            setAutoLevelHeight(lvl.height);
          }
        });

        hls.on(Hls.Events.AUDIO_TRACKS_UPDATED, () => {
          const list = hls.audioTracks.map((t, idx) => ({
            id: idx,
            name: t.name || t.lang || `Audio ${idx + 1}`,
            lang: (t.lang || "").toLowerCase(),
          }));
          setAudioTracks(list);

          const preferred = (
            target.trackPref?.audioLang ||
            settings.defaultAudioLang ||
            ""
          ).toLowerCase();
          if (preferred && list.length > 0) {
            const match = list.find(
              (a) =>
                a.lang.startsWith(preferred) ||
                a.name.toLowerCase().includes(preferred),
            );
            if (match) {
              hls.audioTrack = match.id;
              setActiveAudio(match.id);
              return;
            }
          }
          if (hls.audioTrack < 0 && list.length > 0) {
            hls.audioTrack = 0;
            setActiveAudio(0);
          } else {
            setActiveAudio(hls.audioTrack);
          }
        });

        hls.on(Hls.Events.SUBTITLE_TRACKS_UPDATED, () => {
          const list = hls.subtitleTracks.map((t, idx) => ({
            id: idx,
            name: t.name || t.lang || `Subtitle ${idx + 1}`,
            lang: (t.lang || "").toLowerCase(),
          }));
          setSubTracks(list);

          const preferred = (
            target.trackPref?.subLang ??
            settings.defaultSubLang ??
            "off"
          ).toLowerCase();
          if (preferred === "off" || !preferred) {
            hls.subtitleTrack = -1;
            setActiveSub(-1);
          } else {
            const match = list.find(
              (s) =>
                s.lang.startsWith(preferred) ||
                s.name.toLowerCase().includes(preferred),
            );
            if (match) {
              hls.subtitleTrack = match.id;
              setActiveSub(match.id);
              lastSubTrackRef.current = match.id;
            } else {
              hls.subtitleTrack = -1;
              setActiveSub(-1);
            }
          }
        });

        hls.on(Hls.Events.ERROR, async (_ev, data) => {
          const respCode = data.response?.code ?? 0;
          lastHlsError = respCode ? `${data.details}, HTTP ${respCode}` : data.details;

          if (!data.fatal) return;
          if (data.type === Hls.ErrorTypes.MEDIA_ERROR) {
            if (mediaRecoveryAttempts < 2) {
              mediaRecoveryAttempts += 1;
              hls.recoverMediaError();
              return;
            }
            hls.stopLoad();
            showFatalError(decodeErrorMessage);
            return;
          }
          const resumeAt = video.currentTime || currentTimeRef.current;

          // Proxy explicitly signalled NO_TOKEN (HTTP 401) -> jump straight to OTP verification
          if (respCode === 401) {
            fatalErrorShown = true;
            clearStallTimer();
            onNeedOtp(resumeAt);
            return;
          }

          const now = Date.now();
          if (
            data.type === Hls.ErrorTypes.NETWORK_ERROR &&
            (!recoveredOnceRef.current || now - lastRecoveryAtRef.current > 20_000)
          ) {
            recoveredOnceRef.current = true;
            lastRecoveryAtRef.current = now;
            try {
              const fresh = await api.resolvePlayback(target.ott, target.contentId);
              hls.loadSource(fresh.proxyMasterUrl);
              video.currentTime = resumeAt;
              video.play().catch(() => {});
              if (video.readyState < 2 && !fatalErrorShown) {
                armStallTimer(18_000);
              }
              return;
            } catch (e) {
              if (String(e).includes("NO_TOKEN")) {
                fatalErrorShown = true;
                clearStallTimer();
                onNeedOtp(resumeAt);
                return;
              }
            }
          }

          if (respCode === 403 || respCode === 410) {
            showFatalError(
              "Your playback session expired. Verify once to resume where you left off.",
            );
            return;
          }
          showFatalError(
            `Playback interrupted (${lastHlsError || data.details}). Retry, verify your session,${mpvSuffix}`,
          );
        });
      } else if (video.canPlayType("application/vnd.apple.mpegurl")) {
        video.src = hlsUrl;
        if (target.startSec > 5) video.currentTime = target.startSec;
        armStallTimer(18_000);
        video.play().catch(() => {});
      } else {
        showFatalError(
          mpvAvailable
            ? "HLS playback is unsupported in this webview. Open in mpv."
            : "HLS playback is unsupported in this webview. Install mpv in Settings.",
        );
      }
    };

    if (target.offlineDownloadId) {
      mountSource("");
    } else if (session?.proxyMasterUrl) {
      mountSource(session.proxyMasterUrl);
    }

    return () => {
      clearStallTimer();
      if (onOfflineMeta) {
        video.removeEventListener("loadedmetadata", onOfflineMeta);
      }
      const v = videoRef.current;
      if (v && v.currentTime > 2) {
        persistProgress(v.currentTime, v.duration || 0);
      }
      if (hlsRef.current) {
        hlsRef.current.destroy();
        hlsRef.current = null;
      }
      api.clearOsMedia();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [target.contentId, target.offlineDownloadId, session?.sessionId]);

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
    if (!target.nextEpisode) return;
    const nextTarget: ActivePlaybackTarget = {
      ott: target.ott,
      titleId: target.titleId,
      contentId: target.nextEpisode.contentId,
      seasonId: target.nextEpisode.seasonId,
      title: target.title,
      epLabel: target.nextEpisode.epLabel,
      epTitle: target.nextEpisode.epTitle,
      poster: target.poster,
      backdrop: target.backdrop,
      startSec: 0,
      trackPref: target.trackPref,
      skipRange,
    };
    onPlayNext(nextTarget, preResolvedRef.current ?? undefined);
  }, [target, skipRange, onPlayNext]);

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

    for (let i = 0; i < video.textTracks.length; i++) {
      const track = video.textTracks[i];
      // Force any 'showing' track to 'hidden' so native bottom-clipped cues never paint
      if (track.mode === "showing") {
        track.mode = "hidden";
      }
      if (externalSubUrl) {
        const expectedLabel = externalSubLabel || "External";
        if (track.label === expectedLabel) {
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

  // Always restore native fullscreen / always-on-top / window size on unmount
  // (covers Cast handoff, mpv handoff, OTP modal exit, and OS media stop).
  useEffect(() => {
    return () => {
      const win = getCurrentWindow();
      if (miniModeRef.current) {
        win.setAlwaysOnTop(false).catch(() => {});
        const prev = savedWindowSizeRef.current;
        if (prev) {
          win
            .setSize(
              new LogicalSize(Math.max(960, prev.width), Math.max(640, prev.height)),
            )
            .catch(() => {});
        }
      }
      if (fullscreenRef.current) {
        win.setFullscreen(false).catch(() => {});
      }
    };
  }, []);

  const toggleMiniMode = useCallback(async () => {
    const win = getCurrentWindow();
    if (!miniMode) {
      try {
        const sz = await win.innerSize();
        savedWindowSizeRef.current = { width: sz.width, height: sz.height };
        await win.setFullscreen(false);
        await win.setAlwaysOnTop(true);
        await win.setSize(new LogicalSize(480, 270));
        setFullscreen(false);
        setMiniMode(true);
      } catch {
        setMiniMode(true);
      }
    } else {
      try {
        await win.setAlwaysOnTop(false);
        const prev = savedWindowSizeRef.current;
        if (prev) {
          await win.setSize(
            new LogicalSize(Math.max(960, prev.width), Math.max(640, prev.height)),
          );
        }
      } catch {
        // ignore
      }
      setMiniMode(false);
    }
  }, [miniMode]);

  const handleExit = useCallback(async () => {
    const win = getCurrentWindow();
    if (miniMode) {
      try {
        await win.setAlwaysOnTop(false);
        const prev = savedWindowSizeRef.current;
        if (prev) {
          await win.setSize(
            new LogicalSize(Math.max(960, prev.width), Math.max(640, prev.height)),
          );
        }
      } catch {
        // ignore
      }
    }
    if (fullscreen) {
      try {
        await win.setFullscreen(false);
      } catch {
        // ignore
      }
    }
    onExit();
  }, [miniMode, fullscreen, onExit]);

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
    try {
      const next = !fullscreen;
      if (miniMode && next) await toggleMiniMode();
      await win.setFullscreen(next);
      setFullscreen(next);
    } catch {
      if (!document.fullscreenElement) {
        containerRef.current?.requestFullscreen?.().catch(() => {});
        setFullscreen(true);
      } else {
        document.exitFullscreen?.().catch(() => {});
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
      videoRef.current.currentTime = t;
      currentTimeRef.current = t;
      syncTimelineDom(t, dur);
    }
  };

  const selectAudioTrack = (id: number) => {
    const hls = hlsRef.current;
    if (!hls) return;
    hls.audioTrack = id;
    setActiveAudio(id);
    const chosen = audioTracks.find((a) => a.id === id);
    if (chosen) {
      api
        .saveTrackPref({
          ott: target.ott,
          titleId: target.titleId,
          audioLang: chosen.lang || chosen.name,
          subLang: null,
          subOffsetMs,
        })
        .catch(() => {});
    }
    setPopover(null);
  };

  const selectSubTrack = useCallback(
    (id: number) => {
      setExternalSubUrl(null);
      const hls = hlsRef.current;
      if (hls) {
        hls.subtitleDisplay = false;
        hls.subtitleTrack = id;
      }
      setActiveSub(id);
      if (id >= 0) lastSubTrackRef.current = id;
      const chosen = id === -1 ? null : subTracks.find((s) => s.id === id);
      api
        .saveTrackPref({
          ott: target.ott,
          titleId: target.titleId,
          audioLang: null,
          subLang: chosen ? chosen.lang || chosen.name : "off",
          subOffsetMs,
        })
        .catch(() => {});
      setPopover(null);
    },
    [subTracks, target.ott, target.titleId, subOffsetMs],
  );

  const selectQuality = (id: number) => {
    if (hlsRef.current) hlsRef.current.currentLevel = id;
    setActiveLevel(id);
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
      if (hlsRef.current) hlsRef.current.subtitleTrack = -1;
      setActiveSub(-1);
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

  const handleSkipIntro = useCallback(() => {
    if (videoRef.current && skipRange) {
      videoRef.current.currentTime = skipRange.introEnd;
      currentTimeRef.current = skipRange.introEnd;
      syncTimelineDom(skipRange.introEnd, durationRef.current);
      setShowSkipIntro(false);
      flashTextHud("Skipped intro", formatTime(skipRange.introEnd), 800);
    }
  }, [skipRange, syncTimelineDom, flashTextHud]);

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
        if (activeSub >= 0) {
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
        if (showSkipIntro) {
          e.preventDefault();
          handleSkipIntro();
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
  const qualityLabel =
    activeLevel === -1
      ? autoLevelHeight
        ? `Auto · ${autoLevelHeight}p`
        : "Auto"
      : `${levels[activeLevel]?.height || "?"}p`;

  // Elevated subtitle positioning with automatic smooth lift above controls
  const baseSubBottom = miniMode
    ? 18
    : Math.max(28, settings.subtitleStyle.bottomOffset || 76);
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
        onWaiting={() => showBufferingDebounced(260)}
        onPlaying={() => {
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
          if (hlsRef.current) return;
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
          if (dur > 0) durationRef.current = dur;

          const bufEnd =
            v.buffered.length > 0 ? v.buffered.end(v.buffered.length - 1) : 0;
          syncTimelineDom(pos, dur, bufEnd);

          if (settings.skipIntro && skipRange) {
            const inside =
              pos >= skipRange.introStart && pos < skipRange.introEnd - 1;
            setShowSkipIntro((prev) => (prev === inside ? prev : inside));
          }

          if (target.nextEpisode && dur > 60) {
            const rem = dur - pos;
            if (
              !target.offlineDownloadId &&
              navigator.onLine &&
              rem <= 60 &&
              rem > 5 &&
              !preResolvedRef.current &&
              !preResolvingRef.current
            ) {
              preResolvingRef.current = true;
              api
                .resolvePlayback(target.ott, target.nextEpisode.contentId)
                .then((res) => {
                  preResolvedRef.current = res;
                })
                .catch(() => {})
                .finally(() => {
                  preResolvingRef.current = false;
                });
            }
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
        {externalSubUrl && (
          <track
            key={externalSubUrl}
            kind="subtitles"
            label={externalSubLabel || "External"}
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

        {/* Custom elevated subtitle renderer — readable, crisp, auto-lifts above controls */}
        <div
          aria-live="off"
          className={`player-subtitle-layer pointer-events-none absolute inset-x-0 z-15 flex flex-col items-center gap-1.5 px-8 ${
            activeSubtitleCues.length > 0 ? "opacity-100" : "opacity-[0.0001]"
          }`}
          style={{
            bottom: `${baseSubBottom}px`,
            transform: `translate3d(0, ${-subLiftPx}px, 0)`,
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
                  textShadow:
                    "0 2px 6px rgba(0, 0, 0, 0.94), 0 0 2px rgba(0, 0, 0, 0.98)",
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
              <span className="font-mono-num text-[14.5px] font-semibold tracking-tight">
                {seekHud.delta}s
              </span>
            </div>
            <span className="font-mono-num text-[11px] text-[#8a8a98]">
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
              <span className="font-mono-num text-[14.5px] font-semibold tracking-tight">
                +{seekHud.delta}s
              </span>
            </div>
            <span className="font-mono-num text-[11px] text-[#8a8a98]">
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
                <span className="font-mono-num text-[12px] font-medium w-9 text-right">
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
                <span className="font-mono-num text-[13.5px] font-medium">
                  {hudPayload.text}
                </span>
                {hudPayload.subtext && (
                  <span className="font-mono-num text-[11px] text-[#8a8a98]">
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
                <div className="splash-bar h-full w-1/2 rounded-full bg-[#e5a93c]" />
              </div>
              <span className="text-[12px] text-[#9b9ba8] font-medium">
                {target.offlineDownloadId ? "Opening offline file…" : "Loading stream…"}
              </span>
            </div>
          ) : (
            <div className="h-12 w-12 rounded-full bg-[#0c0c10]/85 border border-white/[0.1] flex items-center justify-center">
              <Loader2 className="h-5 w-5 text-[#f4f4f6] animate-spin" />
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
            <div className="animate-modal max-w-md rounded-xl surface-popover p-6 space-y-4 text-center">
              <p className="text-[13.5px] text-rose-200">{streamError}</p>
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
                    <span>{retrying ? "Retrying…" : "Retry"}</span>
                  </button>
                )}
                {!target.offlineDownloadId && (
                  <button
                    type="button"
                    onClick={() => onNeedOtp(currentTimeRef.current)}
                    className="btn-press h-9 px-4 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                  >
                    <KeyRound className="h-3.5 w-3.5" />
                    <span>Verify &amp; Resume</span>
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
          </div>
        )}

        {/* Skip Intro Button */}
        {showSkipIntro && !miniMode && (
          <button
            type="button"
            onClick={handleSkipIntro}
            className="btn-press absolute right-8 bottom-28 z-30 h-9.5 px-4 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] font-semibold text-[13px] inline-flex items-center gap-2 cursor-pointer shadow-lg"
          >
            <FastForward className="h-4 w-4" />
            <span>Skip intro</span>
            <kbd className="font-mono-num text-[10.5px] px-1.5 py-0.5 rounded bg-black/10 text-[#08080a]/80">
              S
            </kbd>
          </button>
        )}

        {/* Up Next Countdown Card */}
        {upNextCountdown !== null && target.nextEpisode && !miniMode && (
          <div className="animate-popover origin-bottom-right absolute right-8 bottom-28 z-30 w-[300px] rounded-xl surface-popover p-4 space-y-3">
            <div className="flex items-center justify-between">
              <span className="font-mono-num text-[11.5px] text-[#e5a93b]">
                Up next in {upNextCountdown}s
              </span>
              <button
                type="button"
                onClick={() => {
                  setUpNextCountdown(null);
                  upNextDismissedRef.current = true;
                }}
                className="text-[12px] text-[#8a8a98] hover:text-white cursor-pointer"
              >
                Cancel
              </button>
            </div>
            <p className="text-[13.5px] font-semibold text-[#f4f4f6] truncate">
              {target.nextEpisode.epLabel} · {target.nextEpisode.epTitle}
            </p>
            <button
              type="button"
              onClick={triggerPlayNext}
              className="btn-press w-full h-8.5 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12.5px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
            >
              <SkipForward className="h-3.5 w-3.5" />
              <span>Play next now</span>
            </button>
          </div>
        )}

        {/* Top OSD Bar (always mounted, GPU-pinned) */}
        <div
          data-tauri-drag-region={miniMode ? true : undefined}
          onMouseEnter={() => {
            controlsHoverRef.current = true;
            if (hideTimerRef.current) clearTimeout(hideTimerRef.current);
          }}
          onMouseLeave={() => {
            controlsHoverRef.current = false;
            if (playing) scheduleHideControls();
          }}
          className={`player-osd-layer absolute top-0 inset-x-0 z-20 px-6 pt-5 pb-12 bg-gradient-to-b from-black/80 via-black/35 to-transparent flex items-center justify-between gap-4 ${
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
                {(target.epLabel || target.epTitle || target.offlineDownloadId) && (
                  <p className="text-[12px] text-[#9b9ba8] truncate">
                    {target.epLabel}
                    {target.epTitle ? ` · ${target.epTitle}` : ""}
                    {target.offlineDownloadId ? " · Offline" : ""}
                  </p>
                )}
              </div>
            )}
          </div>

          <div className="flex items-center gap-2 shrink-0">
            {!miniMode && (
              <button
                type="button"
                onClick={() =>
                  setPopover((p) => (p === "shortcuts" ? null : "shortcuts"))
                }
                className={`btn-press h-8 w-8 rounded-lg border flex items-center justify-center cursor-pointer ${
                  popover === "shortcuts"
                    ? "bg-[#f4f4f6] border-[#f4f4f6] text-[#08080a]"
                    : "bg-[#14141a]/90 hover:bg-[#1f1f28] border-white/[0.1] text-[#d4d4dc]"
                }`}
                title="Keyboard shortcuts (?)"
              >
                <Keyboard className="h-3.5 w-3.5" />
              </button>
            )}
            {!miniMode && !isOffline && (
              <button
                type="button"
                onClick={() => {
                  videoRef.current?.pause();
                  onCastHandoff(target, currentTimeRef.current, buildLiveTrackOverride());
                }}
                className={`btn-press h-8 px-3 rounded-lg border text-[12px] inline-flex items-center gap-1.5 cursor-pointer ${
                  activeTv && tvReachable
                    ? "bg-[#e5a93b]/18 hover:bg-[#e5a93b]/28 border-[#e5a93b]/45 text-[#f4f4f6]"
                    : "bg-[#14141a]/90 hover:bg-[#1f1f28] border-white/[0.1] text-[#f4f4f6]"
                }`}
                title={
                  activeTv
                    ? `Hand off playback to ${activeTv.name}`
                    : "Cast to Mirror TV on LAN"
                }
              >
                <Cast
                  className={`h-3.5 w-3.5 ${
                    activeTv && tvReachable ? "text-[#e5a93b]" : ""
                  }`}
                />
                <span className="max-w-[110px] truncate">
                  {activeTv ? activeTv.name : "Cast"}
                </span>
              </button>
            )}
            {mpvAvailable && !target.offlineDownloadId && !miniMode && (
              <button
                type="button"
                onClick={() => onHandoffMpv(target, currentTimeRef.current)}
                className="btn-press h-8 px-3 rounded-lg bg-[#14141a]/90 hover:bg-[#1f1f28] border border-white/[0.1] text-[12px] text-[#f4f4f6] inline-flex items-center gap-1.5 cursor-pointer"
                title="Hand off to hardware-accelerated mpv"
              >
                <Tv className="h-3.5 w-3.5" />
                <span>mpv</span>
              </button>
            )}
            <button
              type="button"
              onClick={toggleMiniMode}
              className={`btn-press h-8 px-2.5 rounded-lg text-[12px] inline-flex items-center gap-1.5 cursor-pointer ${
                miniMode
                  ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                  : "bg-[#14141a]/90 hover:bg-[#1f1f28] border border-white/[0.1] text-[#f4f4f6]"
              }`}
              title="Always-on-top Mini-Player (P)"
            >
              <PictureInPicture2 className="h-3.5 w-3.5" />
              {miniMode && <span>Expand</span>}
            </button>
          </div>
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
          className={`player-osd-layer absolute bottom-0 inset-x-0 z-20 px-6 pb-5 pt-16 bg-gradient-to-t from-black/88 via-black/48 to-transparent space-y-2.5 ${
            showBottomBar ? "player-osd-visible" : "player-osd-hidden-bottom"
          }`}
        >
          {/* GPU-composited scrub bar — zero React re-renders on hover or drag */}
          <div
            ref={scrubRef}
            className="group/bar relative h-5 flex items-center cursor-pointer touch-none"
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
              className="pointer-events-none absolute -top-7 -translate-x-1/2 px-2 py-0.5 rounded bg-[#141419] border border-white/[0.14] font-mono-num text-[11px] text-[#f4f4f6] transition-opacity duration-100"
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

          {/* Control row */}
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                onClick={() => togglePlay(false)}
                className="btn-press h-8.5 w-8.5 rounded-lg bg-white/[0.12] hover:bg-white/[0.2] text-white flex items-center justify-center cursor-pointer"
                title="Play/Pause (Space)"
              >
                {playing ? (
                  <Pause className="h-4 w-4 fill-current" />
                ) : (
                  <Play className="h-4 w-4 fill-current translate-x-[1px]" />
                )}
              </button>

              {!miniMode && (
                <>
                  <button
                    type="button"
                    onClick={() => seekBy(-10, false)}
                    className="btn-press h-8.5 w-8.5 rounded-lg hover:bg-white/[0.1] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
                    title="Rewind 10s (←)"
                  >
                    <RotateCcw className="h-4 w-4" />
                  </button>
                  <button
                    type="button"
                    onClick={() => seekBy(10, false)}
                    className="btn-press h-8.5 w-8.5 rounded-lg hover:bg-white/[0.1] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
                    title="Forward 10s (→)"
                    aria-label="Forward 10 seconds"
                  >
                    <RotateCw className="h-4 w-4" />
                  </button>
                  {target.nextEpisode && (
                    <button
                      type="button"
                      onClick={triggerPlayNext}
                      className="btn-press h-8.5 w-8.5 rounded-lg hover:bg-white/[0.1] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
                      title={`Next: ${target.nextEpisode.epLabel} (Shift+N)`}
                      aria-label={`Play next episode ${target.nextEpisode.epLabel}`}
                    >
                      <SkipForward className="h-4 w-4" />
                    </button>
                  )}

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
                      className="player-range w-20"
                      aria-label="Volume"
                    />
                  </div>
                </>
              )}

              <button
                type="button"
                onClick={() => {
                  showRemainingRef.current = !showRemainingRef.current;
                  syncTimelineDom(currentTimeRef.current, durationRef.current);
                }}
                title="Click to toggle remaining time"
                className="font-mono-num text-[12px] text-[#e4e4ec] hover:text-white ml-2 px-1.5 py-0.5 rounded hover:bg-white/[0.08] cursor-pointer transition-colors"
              >
                <span ref={timeTextRef}>{formatTime(target.startSec || 0)}</span>
                <span ref={durTextRef} className="text-[#787886]">
                  {" "}
                  / 0:00
                </span>
              </button>
            </div>

            {!miniMode && (
              <div className="relative flex items-center gap-1">
                {audioTracks.length > 0 && (
                  <button
                    type="button"
                    onClick={() => setPopover(popover === "audio" ? null : "audio")}
                    className={`btn-press h-8 px-2.5 rounded-lg text-[12px] inline-flex items-center gap-1.5 cursor-pointer ${
                      popover === "audio"
                        ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                        : "hover:bg-white/[0.1] text-[#e4e4ec]"
                    }`}
                  >
                    <Languages className="h-3.5 w-3.5" />
                    <span>Audio</span>
                  </button>
                )}

                <button
                  type="button"
                  onClick={() => setPopover(popover === "subs" ? null : "subs")}
                  className={`btn-press h-8 px-2.5 rounded-lg text-[12px] inline-flex items-center gap-1.5 cursor-pointer ${
                    popover === "subs"
                      ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                      : activeSub >= 0 || externalSubUrl
                        ? "bg-white/[0.14] text-[#f4f4f6]"
                        : "hover:bg-white/[0.1] text-[#e4e4ec]"
                  }`}
                >
                  <Captions className="h-3.5 w-3.5" />
                  <span>Subs</span>
                </button>

                {levels.length > 0 && (
                  <button
                    type="button"
                    onClick={() =>
                      setPopover(popover === "quality" ? null : "quality")
                    }
                    className={`btn-press h-8 px-2.5 rounded-lg font-mono-num text-[11.5px] cursor-pointer ${
                      popover === "quality"
                        ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                        : "hover:bg-white/[0.1] text-[#e4e4ec]"
                    }`}
                  >
                    {qualityLabel}
                  </button>
                )}

                <button
                  type="button"
                  onClick={() => setPopover(popover === "speed" ? null : "speed")}
                  className={`btn-press h-8 px-2.5 rounded-lg font-mono-num text-[11.5px] inline-flex items-center gap-1 cursor-pointer ${
                    popover === "speed"
                      ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                      : speed !== 1
                        ? "bg-white/[0.14] text-[#f4f4f6]"
                        : "hover:bg-white/[0.1] text-[#e4e4ec]"
                  }`}
                >
                  <Gauge className="h-3.5 w-3.5" />
                  <span>{speed}×</span>
                </button>

                <button
                  type="button"
                  onClick={() => setPopover(popover === "timing" ? null : "timing")}
                  className={`btn-press h-8 w-8 rounded-lg flex items-center justify-center cursor-pointer ${
                    popover === "timing"
                      ? "bg-[#f4f4f6] text-[#08080a]"
                      : "hover:bg-white/[0.1] text-[#e4e4ec]"
                  }`}
                  title="Subtitle sync & Skip Intro"
                >
                  <SlidersHorizontal className="h-3.5 w-3.5" />
                </button>

                <button
                  type="button"
                  onClick={toggleFullscreen}
                  className="btn-press h-8 w-8 rounded-lg hover:bg-white/[0.1] text-[#e4e4ec] flex items-center justify-center cursor-pointer"
                  title="Fullscreen (F)"
                >
                  {fullscreen ? (
                    <Minimize className="h-3.5 w-3.5" />
                  ) : (
                    <Maximize className="h-3.5 w-3.5" />
                  )}
                </button>

                {popover && (
                  <div className="animate-popover origin-bottom-right absolute bottom-12 right-0 w-[276px] max-h-[380px] overflow-y-auto rounded-xl surface-popover p-1.5 space-y-0.5 z-50">
                    {popover === "audio" && (
                      <>
                        <div className="px-2.5 py-1.5 text-[11px] font-medium text-[#787886] border-b border-white/[0.06] mb-1">
                          Audio track
                        </div>
                        {audioTracks.map((t) => (
                          <button
                            key={t.id}
                            type="button"
                            onClick={() => selectAudioTrack(t.id)}
                            className={`w-full px-3 py-2 rounded-lg text-left text-[12.5px] flex items-center justify-between gap-2 cursor-pointer transition-colors ${
                              activeAudio === t.id
                                ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                : "text-[#c8c8d2] hover:bg-white/[0.05] hover:text-[#f4f4f6]"
                            }`}
                          >
                            <span className="truncate">{t.name}</span>
                            {activeAudio === t.id && (
                              <Check className="h-3.5 w-3.5 shrink-0 text-[#f4f4f6]" />
                            )}
                          </button>
                        ))}
                      </>
                    )}

                    {popover === "subs" && (
                      <>
                        <div className="px-2.5 py-1.5 text-[11px] font-medium text-[#787886] border-b border-white/[0.06] mb-1">
                          Subtitles
                        </div>
                        <button
                          type="button"
                          onClick={() => selectSubTrack(-1)}
                          className={`w-full px-3 py-2 rounded-lg text-left text-[12.5px] flex items-center justify-between cursor-pointer transition-colors ${
                            activeSub === -1 && !externalSubUrl
                              ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                              : "text-[#c8c8d2] hover:bg-white/[0.05] hover:text-[#f4f4f6]"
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
                            className={`w-full px-3 py-2 rounded-lg text-left text-[12.5px] flex items-center justify-between gap-2 cursor-pointer transition-colors ${
                              activeSub === t.id && !externalSubUrl
                                ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                : "text-[#c8c8d2] hover:bg-white/[0.05] hover:text-[#f4f4f6]"
                            }`}
                          >
                            <span className="truncate">{t.name}</span>
                            {activeSub === t.id && !externalSubUrl && (
                              <Check className="h-3.5 w-3.5 shrink-0 text-[#f4f4f6]" />
                            )}
                          </button>
                        ))}
                        <label className="mt-1 pt-2 border-t border-white/[0.08] px-3 py-2 rounded-lg text-[12px] text-[#9b9ba8] hover:text-white hover:bg-white/[0.05] flex items-center gap-2 cursor-pointer transition-colors">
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
                      </>
                    )}

                    {popover === "quality" && (
                      <>
                        <div className="px-2.5 py-1.5 text-[11px] font-medium text-[#787886] border-b border-white/[0.06] mb-1">
                          Video quality
                        </div>
                        <button
                          type="button"
                          onClick={() => selectQuality(-1)}
                          className={`w-full px-3 py-2 rounded-lg text-left text-[12.5px] flex items-center justify-between cursor-pointer transition-colors ${
                            activeLevel === -1
                              ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                              : "text-[#c8c8d2] hover:bg-white/[0.05] hover:text-[#f4f4f6]"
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
                            className={`w-full px-3 py-2 rounded-lg text-left text-[12.5px] flex items-center justify-between cursor-pointer transition-colors ${
                              activeLevel === l.id
                                ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                : "text-[#c8c8d2] hover:bg-white/[0.05] hover:text-[#f4f4f6]"
                            }`}
                          >
                            <span className="font-mono-num">{l.height}p</span>
                            <span className="font-mono-num text-[11px] text-[#858593]">
                              {Math.round(l.bitrate / 1000)} kbps
                            </span>
                          </button>
                        ))}
                      </>
                    )}

                    {popover === "speed" && (
                      <>
                        <div className="px-2.5 py-1.5 text-[11px] font-medium text-[#787886] border-b border-white/[0.06] mb-1">
                          Playback speed
                        </div>
                        {SPEEDS.map((s) => (
                          <button
                            key={s}
                            type="button"
                            onClick={() => changeSpeed(s)}
                            className={`w-full px-3 py-2 rounded-lg text-left font-mono-num text-[12.5px] flex items-center justify-between cursor-pointer transition-colors ${
                              speed === s
                                ? "bg-white/[0.1] text-[#f4f4f6] font-medium"
                                : "text-[#c8c8d2] hover:bg-white/[0.05] hover:text-[#f4f4f6]"
                            }`}
                          >
                            <span>{s}×</span>
                            {speed === s && (
                              <Check className="h-3.5 w-3.5 text-[#f4f4f6]" />
                            )}
                          </button>
                        ))}
                      </>
                    )}

                    {popover === "timing" && (
                      <div className="p-2 space-y-3">
                        <div className="pb-1.5 border-b border-white/[0.06] text-[11px] font-medium text-[#787886]">
                          Subtitles & Intro
                        </div>

                        <div className="space-y-1.5">
                          <div className="flex items-center justify-between text-[12px]">
                            <span className="text-[#9b9ba8]">Subtitle position</span>
                            <span className="font-mono-num text-[#f4f4f6]">
                              {settings.subtitleStyle.bottomOffset}px
                            </span>
                          </div>
                          <div className="flex items-center gap-1.5">
                            <button
                              type="button"
                              onClick={() =>
                                onUpdateSubtitleStyle({
                                  bottomOffset: Math.max(
                                    28,
                                    settings.subtitleStyle.bottomOffset - 12,
                                  ),
                                })
                              }
                              className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] font-mono-num text-[11px] cursor-pointer"
                            >
                              Lower
                            </button>
                            <button
                              type="button"
                              onClick={() =>
                                onUpdateSubtitleStyle({ bottomOffset: 76 })
                              }
                              className="btn-press h-7 px-2 rounded bg-white/[0.07] hover:bg-white/[0.12] font-mono-num text-[11px] cursor-pointer"
                            >
                              76px
                            </button>
                            <button
                              type="button"
                              onClick={() =>
                                onUpdateSubtitleStyle({
                                  bottomOffset: Math.min(
                                    180,
                                    settings.subtitleStyle.bottomOffset + 12,
                                  ),
                                })
                              }
                              className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] font-mono-num text-[11px] cursor-pointer"
                            >
                              Higher
                            </button>
                          </div>
                        </div>

                        <div className="space-y-1.5">
                          <div className="flex items-center justify-between text-[12px]">
                            <span className="text-[#9b9ba8]">Subtitle size</span>
                            <span className="font-mono-num text-[#f4f4f6]">
                              {settings.subtitleStyle.fontSize}px
                            </span>
                          </div>
                          <div className="flex items-center gap-1.5">
                            <button
                              type="button"
                              onClick={() =>
                                onUpdateSubtitleStyle({
                                  fontSize: Math.max(
                                    16,
                                    settings.subtitleStyle.fontSize - 2,
                                  ),
                                })
                              }
                              className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] font-mono-num text-[11px] cursor-pointer"
                            >
                              −2px
                            </button>
                            <button
                              type="button"
                              onClick={() => onUpdateSubtitleStyle({ fontSize: 24 })}
                              className="btn-press h-7 px-2 rounded bg-white/[0.07] hover:bg-white/[0.12] font-mono-num text-[11px] cursor-pointer"
                            >
                              24px
                            </button>
                            <button
                              type="button"
                              onClick={() =>
                                onUpdateSubtitleStyle({
                                  fontSize: Math.min(
                                    40,
                                    settings.subtitleStyle.fontSize + 2,
                                  ),
                                })
                              }
                              className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] font-mono-num text-[11px] cursor-pointer"
                            >
                              +2px
                            </button>
                          </div>
                        </div>

                        <div className="pt-2 border-t border-white/[0.08] space-y-1.5">
                          <div className="flex items-center justify-between text-[12px]">
                            <span className="text-[#9b9ba8]">Subtitle sync</span>
                            <span className="font-mono-num text-[#f4f4f6]">
                              {subOffsetMs > 0 ? `+${subOffsetMs}` : subOffsetMs} ms
                            </span>
                          </div>
                          <div className="flex items-center gap-1.5">
                            <button
                              type="button"
                              onClick={() =>
                                setSubOffsetMs((v) => Math.max(-5000, v - 200))
                              }
                              className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] font-mono-num text-[11px] cursor-pointer"
                            >
                              -200ms
                            </button>
                            <button
                              type="button"
                              onClick={() => setSubOffsetMs(0)}
                              className="btn-press h-7 px-2 rounded bg-white/[0.07] hover:bg-white/[0.12] font-mono-num text-[11px] cursor-pointer"
                            >
                              0
                            </button>
                            <button
                              type="button"
                              onClick={() =>
                                setSubOffsetMs((v) => Math.min(5000, v + 200))
                              }
                              className="btn-press flex-1 h-7 rounded bg-white/[0.07] hover:bg-white/[0.12] font-mono-num text-[11px] cursor-pointer"
                            >
                              +200ms
                            </button>
                          </div>
                        </div>

                        <div className="pt-2 border-t border-white/[0.08] space-y-1.5">
                          <div className="text-[12px] text-[#9b9ba8]">
                            Intro skip marker
                          </div>
                          <button
                            type="button"
                            onClick={handleMarkIntroEnd}
                            className="btn-press w-full h-8 rounded bg-white/[0.08] hover:bg-white/[0.14] text-[12px] text-[#f4f4f6] cursor-pointer"
                          >
                            Mark intro ends at {formatTime(currentTimeRef.current)}
                          </button>
                        </div>
                      </div>
                    )}

                    {popover === "shortcuts" && (
                      <div className="p-2 space-y-1">
                        <div className="px-1.5 pb-1.5 mb-1 border-b border-white/[0.06] text-[11px] font-medium text-[#787886]">
                          Player shortcuts
                        </div>
                        {PLAYER_SHORTCUTS.map(([keys, desc]) => (
                          <div
                            key={keys}
                            className="px-1.5 py-1 flex items-center justify-between gap-2 text-[12px]"
                          >
                            <span className="text-[#c8c8d2]">{desc}</span>
                            <kbd className="font-mono-num text-[10.5px] px-1.5 py-0.5 rounded bg-white/[0.07] text-[#f4f4f6] shrink-0">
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
