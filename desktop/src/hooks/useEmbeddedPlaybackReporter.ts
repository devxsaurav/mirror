import { useEffect, useRef } from "react";
import { reportPlayback, type Playback } from "../discord";
import type { ActivePlaybackTarget } from "../types";

export const BUFFERING_GRACE_MS = 5000;
export const DRIFT_SAMPLE_INTERVAL_MS = 15000;
const BUFFER_PROGRESS_EPSILON_SEC = 0.25;

export type EmbeddedAnimeAudio = "sub" | "dub";

export interface EmbeddedPlaybackMeta {
  title: string;
  epLabel: string;
  epTitle: string;
  poster: string;
  contentId: string;
  animeAudio?: EmbeddedAnimeAudio | null;
}

export type EmbeddedPlaybackPayload = Playback;

export type EmbeddedReportFn = (
  source: "embedded",
  payload: EmbeddedPlaybackPayload | null,
) => void;

export interface VideoElementLike {
  currentTime: number;
  duration: number;
  playbackRate: number;
  paused: boolean;
  ended: boolean;
  readyState: number;
  addEventListener: (type: string, listener: EventListener) => void;
  removeEventListener: (type: string, listener: EventListener) => void;
}

export interface EmbeddedPlaybackReporterOptions {
  report?: EmbeddedReportFn;
  bufferGraceMs?: number;
  driftIntervalMs?: number;
}

function safeNonNegative(value: number | undefined | null): number {
  if (typeof value !== "number" || !Number.isFinite(value) || value < 0) {
    return 0;
  }
  return value;
}

function safeSpeed(value: number | undefined | null): number {
  if (typeof value !== "number" || !Number.isFinite(value) || value <= 0) {
    return 1;
  }
  return value;
}

export function buildEmbeddedSourceKey(
  target: Pick<ActivePlaybackTarget, "ott" | "contentId" | "offlineDownloadId">,
  sessionId?: string | null,
  animeAudio?: EmbeddedAnimeAudio | null,
): string {
  return [
    target.ott,
    target.contentId,
    target.offlineDownloadId ?? "",
    sessionId ?? "",
    animeAudio ?? "",
  ].join("|");
}

function buildPayload(
  meta: EmbeddedPlaybackMeta,
  video: VideoElementLike,
  speed: number,
  paused: boolean,
  buffering: boolean,
): EmbeddedPlaybackPayload {
  const durationSec = safeNonNegative(video.duration);
  const rawPos = safeNonNegative(video.currentTime);
  const positionSec = durationSec > 0 ? Math.min(rawPos, durationSec) : rawPos;

  const payload: EmbeddedPlaybackPayload = {
    title: meta.title || "",
    epLabel: meta.epLabel || "",
    epTitle: meta.epTitle || "",
    poster: meta.poster || "",
    contentId: meta.contentId || "",
    positionSec,
    durationSec,
    speed: safeSpeed(speed),
    paused,
    buffering,
  };

  if (meta.animeAudio === "sub" || meta.animeAudio === "dub") {
    payload.animeAudio = meta.animeAudio;
  }

  return payload;
}

export interface EmbeddedPlaybackReporter {
  attach: (video: VideoElementLike | null) => void;
  setSource: (sourceKey: string, meta: EmbeddedPlaybackMeta) => void;
  setError: (hasError: boolean) => void;
  clear: () => void;
  destroy: () => void;
}

export function createEmbeddedPlaybackReporter(
  options: EmbeddedPlaybackReporterOptions = {},
): EmbeddedPlaybackReporter {
  const report = options.report ?? reportPlayback;
  const bufferGraceMs = options.bufferGraceMs ?? BUFFERING_GRACE_MS;
  const driftIntervalMs = options.driftIntervalMs ?? DRIFT_SAMPLE_INTERVAL_MS;

  let video: VideoElementLike | null = null;
  let sourceKey = "";
  let meta: EmbeddedPlaybackMeta | null = null;
  let hasError = false;

  let active = false;
  let paused = false;
  let bufferingRaw = false;
  let bufferingReported = false;
  let bufferingStartPos = 0;
  let speed = 1;
  let hasEmittedActive = false;

  let bufferGraceTimer: ReturnType<typeof setTimeout> | null = null;
  let driftTimer: ReturnType<typeof setInterval> | null = null;

  const clearBufferGraceTimer = () => {
    if (bufferGraceTimer !== null) {
      clearTimeout(bufferGraceTimer);
      bufferGraceTimer = null;
    }
  };

  const stopDriftTimer = () => {
    if (driftTimer !== null) {
      clearInterval(driftTimer);
      driftTimer = null;
    }
  };

  const emitSnapshot = () => {
    if (!video || !meta) return;
    hasEmittedActive = true;
    report(
      "embedded",
      buildPayload(meta, video, speed, paused, bufferingReported),
    );
  };

  const startDriftTimer = () => {
    stopDriftTimer();
    if (driftIntervalMs <= 0) return;
    driftTimer = setInterval(() => {
      if (!video || !active || paused || bufferingReported) {
        stopDriftTimer();
        return;
      }
      if (video.ended) {
        clear();
        return;
      }
      if (video.paused) {
        handlePause();
        return;
      }
      speed = safeSpeed(video.playbackRate);
      emitSnapshot();
    }, driftIntervalMs);
  };

  const resetState = (emitNullIfActive: boolean, forceNull = false) => {
    clearBufferGraceTimer();
    stopDriftTimer();
    active = false;
    paused = false;
    bufferingRaw = false;
    bufferingReported = false;
    bufferingStartPos = 0;
    if (forceNull || (emitNullIfActive && hasEmittedActive)) {
      hasEmittedActive = false;
      report("embedded", null);
    }
  };

  const clear = () => {
    resetState(true, false);
  };

  const resolveBufferingIfRecovered = (forceEmit: boolean) => {
    clearBufferGraceTimer();
    bufferingRaw = false;
    if (bufferingReported) {
      bufferingReported = false;
      if (active && !paused) {
        emitSnapshot();
        startDriftTimer();
      }
    } else if (forceEmit && active && !paused) {
      emitSnapshot();
      startDriftTimer();
    }
  };

  const handlePlaying = () => {
    if (!video || !meta || hasError || video.ended) return;
    clearBufferGraceTimer();
    active = true;
    paused = false;
    bufferingRaw = false;
    bufferingReported = false;
    speed = safeSpeed(video.playbackRate);
    emitSnapshot();
    startDriftTimer();
  };

  const handlePause = () => {
    if (!video) return;
    stopDriftTimer();
    clearBufferGraceTimer();
    if (!active) return;
    if (video.ended) {
      clear();
      return;
    }
    paused = true;
    bufferingRaw = false;
    bufferingReported = false;
    speed = safeSpeed(video.playbackRate);
    emitSnapshot();
  };

  const handleWaiting = () => {
    if (!video || !active || paused || video.paused || video.ended) return;
    if (bufferingRaw || bufferingReported) return;
    bufferingRaw = true;
    bufferingStartPos = safeNonNegative(video.currentTime);
    clearBufferGraceTimer();
    bufferGraceTimer = setTimeout(() => {
      bufferGraceTimer = null;
      if (!video || !active || paused || !bufferingRaw) return;
      if (video.ended) {
        clear();
        return;
      }
      if (video.paused) {
        handlePause();
        return;
      }
      bufferingReported = true;
      stopDriftTimer();
      speed = safeSpeed(video.playbackRate);
      emitSnapshot();
    }, bufferGraceMs);
  };

  const handleCanPlay = () => {
    if (!video || !active || paused || !bufferingRaw) return;
    resolveBufferingIfRecovered(false);
  };

  const handleTimeUpdate = () => {
    if (!video || !active || paused || !bufferingRaw || video.paused) return;
    const now = safeNonNegative(video.currentTime);
    if (now - bufferingStartPos > BUFFER_PROGRESS_EPSILON_SEC) {
      resolveBufferingIfRecovered(false);
    }
  };

  const handleSeeked = () => {
    if (!video || !active) return;
    if (video.ended) {
      clear();
      return;
    }
    speed = safeSpeed(video.playbackRate);
    if (video.paused) {
      clearBufferGraceTimer();
      stopDriftTimer();
      paused = true;
      bufferingRaw = false;
      bufferingReported = false;
      emitSnapshot();
      return;
    }
    if (bufferingRaw && video.readyState >= 3) {
      resolveBufferingIfRecovered(true);
      return;
    }
    emitSnapshot();
    if (!bufferingReported) {
      startDriftTimer();
    }
  };

  const handleRateChange = () => {
    if (!video) return;
    const nextSpeed = safeSpeed(video.playbackRate);
    if (!active) {
      speed = nextSpeed;
      return;
    }
    if (nextSpeed === speed) return;
    speed = nextSpeed;
    emitSnapshot();
    if (!paused && !bufferingReported) {
      startDriftTimer();
    }
  };

  const handleEnded = () => {
    clear();
  };

  const handleError = () => {
    clear();
  };

  const listeners: [string, EventListener][] = [
    ["playing", handlePlaying],
    ["pause", handlePause],
    ["waiting", handleWaiting],
    ["canplay", handleCanPlay],
    ["canplaythrough", handleCanPlay],
    ["timeupdate", handleTimeUpdate],
    ["seeked", handleSeeked],
    ["ratechange", handleRateChange],
    ["ended", handleEnded],
    ["error", handleError],
  ];

  const detachListeners = (el: VideoElementLike) => {
    for (const [event, fn] of listeners) {
      el.removeEventListener(event, fn);
    }
  };

  const attach = (nextVideo: VideoElementLike | null) => {
    if (video === nextVideo) return;
    if (video) {
      detachListeners(video);
      clear();
    }
    video = nextVideo;
    if (video) {
      speed = safeSpeed(video.playbackRate);
      for (const [event, fn] of listeners) {
        video.addEventListener(event, fn);
      }
    }
  };

  const setSource = (nextKey: string, nextMeta: EmbeddedPlaybackMeta) => {
    const keyChanged = sourceKey !== "" && sourceKey !== nextKey;
    sourceKey = nextKey;
    meta = nextMeta;
    if (keyChanged) {
      resetState(true, false);
    }
  };

  const setError = (nextError: boolean) => {
    hasError = nextError;
    if (nextError) {
      clear();
    }
  };

  const destroy = () => {
    if (video) {
      detachListeners(video);
      video = null;
    }
    resetState(true, true);
  };

  return { attach, setSource, setError, clear, destroy };
}

export interface UseEmbeddedPlaybackReporterParams {
  videoRef: React.RefObject<HTMLVideoElement | null>;
  target: ActivePlaybackTarget;
  sessionId?: string | null;
  animeAudio?: EmbeddedAnimeAudio | null;
  streamError: string | null;
}

export function useEmbeddedPlaybackReporter({
  videoRef,
  target,
  sessionId = null,
  animeAudio = null,
  streamError,
}: UseEmbeddedPlaybackReporterParams): void {
  const reporterRef = useRef<EmbeddedPlaybackReporter | null>(null);
  if (!reporterRef.current) {
    reporterRef.current = createEmbeddedPlaybackReporter();
  }

  const sourceKey = buildEmbeddedSourceKey(target, sessionId, animeAudio);

  useEffect(() => {
    const reporter = reporterRef.current!;
    reporter.attach(videoRef.current);
    return () => {
      reporter.destroy();
    };
  }, [videoRef]);

  useEffect(() => {
    reporterRef.current?.setSource(sourceKey, {
      title: target.title,
      epLabel: target.epLabel,
      epTitle: target.epTitle,
      poster: target.poster,
      contentId: target.contentId,
      animeAudio,
    });
  }, [
    sourceKey,
    target.title,
    target.epLabel,
    target.epTitle,
    target.poster,
    target.contentId,
    animeAudio,
  ]);

  useEffect(() => {
    reporterRef.current?.setError(Boolean(streamError));
  }, [streamError]);
}
