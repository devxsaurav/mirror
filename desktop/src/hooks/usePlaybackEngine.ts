import { useCallback, useEffect, useRef, useState } from "react";
import Hls from "hls.js";
import {
  attemptVideoAutoplay,
  cleanTrackLabel,
  hasMseH264Support,
  isAnimeOtt,
  isDirectVideoSession,
  StallTracker,
  matchesLanguage,
  type AutoplayOutcome,
} from "@mirror/client";
import { api } from "../api";
import type {
  ActivePlaybackTarget,
  AppSettings,
  DownloadedAudioTrack,
  PlaybackSession,
} from "../types";

const animeHeightKey = "mirror.anime.height";

export function readAnimeHeight(): number {
  try {
    return Number(localStorage.getItem(animeHeightKey)) || 0;
  } catch {
    return 0;
  }
}

function saveAnimeHeight(height: number): void {
  try {
    if (height > 0) localStorage.setItem(animeHeightKey, String(height));
    else localStorage.removeItem(animeHeightKey);
  } catch {
    // Playback still works without persistent preferences.
  }
}

export function preferredAnimeLevel(levels: readonly { height: number }[], height: number) {
  if (!height) return -1;
  return levels.findIndex((level) => level.height === height);
}

export interface TrackOption {
  id: number;
  name: string;
  lang: string;
}

export interface QualityLevelOption {
  id: number;
  height: number;
  bitrate: number;
}

export type PlaybackEngineKind = "hls.js" | "native-hls" | "direct" | "offline";

export interface NativeAudioTrack {
  id?: string;
  label?: string;
  language?: string;
  enabled: boolean;
}

export interface NativeTextTrackLike {
  kind: string;
  label?: string;
  language?: string;
  mode: TextTrackMode | string;
}

export interface NativeAudioMappingResult {
  tracks: TrackOption[];
  enabledIndex: number;
  selectedIndex: number;
  matchedPreferred: boolean;
}

export interface NativeTextMappingResult {
  tracks: TrackOption[];
  rawIndices: number[];
  currentVisibleIndex: number;
  selectedIndex: number;
  autoSelected: boolean;
  matchedPreferred: boolean;
}

export interface SubtitleSelectionOptions {
  /** Promote the default subtitle track for anime streams unless subtitles are explicitly off. */
  promoteAnimeDefault?: boolean;
  /** Optional 0-based index of the default track in `tracks`. */
  defaultTrackIndex?: number;
}

export interface SubtitleSelectionResult {
  selectedIndex: number;
  matchedPreferred: boolean;
  promotedDefault: boolean;
}

export interface NativeTextMappingOptions {
  /** Promote the default subtitle track for anime streams unless subtitles are explicitly off. */
  promoteAnimeDefault?: boolean;
  /** Exact native track instance marked as default (e.g. `<track data-mirror-default="true">` or browser `showing`). */
  defaultTrack?: NativeTextTrackLike | null;
  /** Optional 0-based logical index of the default track. */
  defaultTrackIndex?: number;
  /** Optional metadata hint (from `session.subtitles` default) used when native tracks carry no default flag. */
  defaultTrackHint?: { lang?: string; label?: string } | null;
}

export const EXTERNAL_SUBTITLE_TRACK_LABEL = "External subtitle";

/** Resolves effective subtitle preference from per-title override and global settings without coercing empty to `"off"`. */
export function resolvePreferredSubLang(
  trackPrefSubLang?: string | null,
  defaultSubLang?: string | null,
): string {
  const perTitle = (trackPrefSubLang ?? "").trim();
  if (perTitle) return perTitle;
  return (defaultSubLang ?? "").trim();
}

/** Resolves the initial playback seek position in seconds (`>= 0.5s` when preserving position, `> 5s` otherwise). */
export function resolveInitialStartSec(
  startSec: number,
  preservePosition?: boolean,
): number {
  if (!Number.isFinite(startSec) || startSec <= 0) return 0;
  if (preservePosition) {
    return startSec >= 0.5 ? startSec : 0;
  }
  return startSec > 5 ? startSec : 0;
}

/** Matches a default-track metadata hint (language/label) against normalized `TrackOption`s. */
export function findDefaultTrackIndexFromHint(
  tracks: readonly TrackOption[],
  hint: { lang?: string; label?: string } | null | undefined,
): number {
  if (!hint || tracks.length === 0) return -1;
  const hintLabel = cleanTrackLabel(hint.label, hint.lang).toLowerCase();
  const hintLang = (hint.lang ?? "").trim();
  if (hintLabel) {
    const exactLabel = tracks.findIndex(
      (t) => t.name.trim().toLowerCase() === hintLabel,
    );
    if (exactLabel >= 0) return exactLabel;
  }
  if (hintLang) {
    const byLang = tracks.findIndex((t) => matchesLanguage(t.lang, t.name, hintLang));
    if (byLang >= 0) return byLang;
  }
  if (hint.label?.trim()) {
    const byLabel = tracks.findIndex((t) =>
      matchesLanguage(t.lang, t.name, hint.label),
    );
    if (byLabel >= 0) return byLabel;
  }
  return -1;
}

/**
 * Shared automatic subtitle selection used across `hls.js`, `native-hls`, and `direct` video:
 * - Explicit `"off"` / `"none"` disables subtitles even for anime.
 * - Non-empty language preferences are honored (preferring the default track when multiple match).
 * - For anime (`promoteAnimeDefault: true`), when not explicitly off and no language match exists
 *   (or no preference is set), promotes `defaultTrackIndex` if valid, else track `0`.
 */
export function resolveAutoSubtitleTrack(
  tracks: readonly TrackOption[],
  preferredSub: string,
  options?: SubtitleSelectionOptions,
): SubtitleSelectionResult {
  if (tracks.length === 0) {
    return { selectedIndex: -1, matchedPreferred: false, promotedDefault: false };
  }

  const prefTrimmed = (preferredSub ?? "").trim();
  const prefLower = prefTrimmed.toLowerCase();
  if (prefLower === "off" || prefLower === "none") {
    return { selectedIndex: -1, matchedPreferred: false, promotedDefault: false };
  }

  const rawDefaultIdx = options?.defaultTrackIndex;
  const hasValidDefault =
    typeof rawDefaultIdx === "number" &&
    Number.isInteger(rawDefaultIdx) &&
    rawDefaultIdx >= 0 &&
    rawDefaultIdx < tracks.length;

  if (prefLower) {
    if (
      hasValidDefault &&
      matchesLanguage(
        tracks[rawDefaultIdx].lang,
        tracks[rawDefaultIdx].name,
        prefTrimmed,
      )
    ) {
      return {
        selectedIndex: tracks[rawDefaultIdx].id,
        matchedPreferred: true,
        promotedDefault: false,
      };
    }
    const match = tracks.find((s) => matchesLanguage(s.lang, s.name, prefTrimmed));
    if (match) {
      return {
        selectedIndex: match.id,
        matchedPreferred: true,
        promotedDefault: false,
      };
    }
  }

  if (options?.promoteAnimeDefault) {
    const fallbackTrack = hasValidDefault ? tracks[rawDefaultIdx] : tracks[0];
    return {
      selectedIndex: fallbackTrack.id,
      matchedPreferred: false,
      promotedDefault: true,
    };
  }

  return { selectedIndex: -1, matchedPreferred: false, promotedDefault: false };
}

/** Determines whether native HLS track auto-selection should lock after a sync pass. */
export function shouldLockNativeAutoSelect(params: {
  matchedPreferred: boolean;
  metadataLoaded: boolean;
  trackCount: number;
}): boolean {
  return params.trackCount > 0 && (params.matchedPreferred || params.metadataLoaded);
}

/** Classifies a playback stall timeout into a loading timeout error vs a codec decode error. */
export function classifyStallTimeout(params: {
  engineKind: PlaybackEngineKind;
  manifestParsed: boolean;
  fragLoaded: boolean;
  lastHlsError: string;
  decodeErrorMessage: string;
  mpvSuffix: string;
}): string {
  const timedOutBeforeReady =
    (params.engineKind === "hls.js" && (!params.manifestParsed || !params.fragLoaded)) ||
    ((params.engineKind === "native-hls" || params.engineKind === "direct") && !params.manifestParsed);
  if (timedOutBeforeReady) {
    const detail = params.lastHlsError ? ` (${params.lastHlsError})` : "";
    return `Stream timed out while loading${detail}. Check your connection, retry, verify your session,${params.mpvSuffix}`;
  }
  return params.decodeErrorMessage;
}

export type NativeErrorProbeAction =
  | { kind: "otp" }
  | { kind: "recover-session" }
  | { kind: "fatal"; message: string };

/** Maps native `<video>.audioTracks` into clean `TrackOption`s and picks the active index. */
export function mapNativeAudioTracks(
  rawTracks: ArrayLike<NativeAudioTrack> | null | undefined,
  preferredAudio: string,
  shouldAutoSelect: boolean,
): NativeAudioMappingResult {
  if (!rawTracks || rawTracks.length === 0) {
    return {
      tracks: [],
      enabledIndex: -1,
      selectedIndex: -1,
      matchedPreferred: false,
    };
  }
  const tracks: TrackOption[] = [];
  let enabledIndex = -1;
  for (let i = 0; i < rawTracks.length; i++) {
    const t = rawTracks[i];
    if (t.enabled) enabledIndex = i;
    tracks.push({
      id: i,
      name: cleanTrackLabel(t.label, t.language) || `Audio ${i + 1}`,
      lang: (t.language || "").toLowerCase(),
    });
  }
  if (shouldAutoSelect && preferredAudio) {
    const match = tracks.find((a) => matchesLanguage(a.lang, a.name, preferredAudio));
    if (match) {
      return {
        tracks,
        enabledIndex,
        selectedIndex: match.id,
        matchedPreferred: true,
      };
    }
  }
  return {
    tracks,
    enabledIndex,
    selectedIndex: enabledIndex >= 0 ? enabledIndex : 0,
    matchedPreferred: false,
  };
}

function isGenericAudioLabel(raw: string | undefined): boolean {
  const s = (raw || "").trim().toLowerCase();
  if (!s) return true;
  return (
    s === "und" ||
    s === "unknown" ||
    s === "soundhandler" ||
    s === "audio" ||
    /^track\s*\d+$/.test(s) ||
    /^audio\s*\d+$/.test(s)
  );
}

/**
 * Maps native `<video>.audioTracks` for an offline container file, enriching generic/missing
 * track labels and languages from persisted `DownloadRecord.audioTracks` metadata.
 */
export function mergeOfflineAudioTracks(
  rawTracks: ArrayLike<NativeAudioTrack> | null | undefined,
  persistedTracks: DownloadedAudioTrack[] | null | undefined,
  preferredAudio: string,
  shouldAutoSelect: boolean,
): NativeAudioMappingResult {
  if (!rawTracks || rawTracks.length === 0) {
    return {
      tracks: [],
      enabledIndex: -1,
      selectedIndex: -1,
      matchedPreferred: false,
    };
  }
  const metaList = persistedTracks ?? [];
  const enriched: NativeAudioTrack[] = [];
  for (let i = 0; i < rawTracks.length; i++) {
    const raw = rawTracks[i];
    const meta = metaList.find((m) => m.streamIndex === i) ?? metaList[i];
    const rawLang = (raw.language || "").trim();
    const lang =
      rawLang && rawLang.toLowerCase() !== "und"
        ? rawLang
        : meta?.lang || rawLang;
    const label = !isGenericAudioLabel(raw.label)
      ? raw.label
      : meta?.name || raw.label;
    enriched.push({
      id: raw.id,
      label,
      language: lang,
      enabled: raw.enabled,
    });
  }
  return mapNativeAudioTracks(enriched, preferredAudio, shouldAutoSelect);
}

/** Maps native `<video>.textTracks` (filtering to subtitles/captions and ignoring external tracks) and resolves auto-selection. */
export function mapNativeTextTracks(
  rawTracks: ArrayLike<NativeTextTrackLike> | null | undefined,
  preferredSub: string,
  shouldAutoSelect: boolean,
  excludedTrack?: NativeTextTrackLike | null,
  includedTracks?: ReadonlySet<NativeTextTrackLike> | null,
  options?: NativeTextMappingOptions,
): NativeTextMappingResult {
  if (!rawTracks || rawTracks.length === 0) {
    return {
      tracks: [],
      rawIndices: [],
      currentVisibleIndex: -1,
      selectedIndex: -1,
      autoSelected: false,
      matchedPreferred: false,
    };
  }
  const tracks: TrackOption[] = [];
  const rawIndices: number[] = [];
  let currentVisibleIndex = -1;
  let showingIndex = -1;
  let explicitDefaultTrackIdx = -1;
  const filterByIncluded = Boolean(includedTracks && includedTracks.size > 0);

  for (let i = 0; i < rawTracks.length; i++) {
    const t = rawTracks[i];
    if (t.kind !== "subtitles" && t.kind !== "captions") continue;
    if (
      (excludedTrack && t === excludedTrack) ||
      t.label === EXTERNAL_SUBTITLE_TRACK_LABEL
    ) {
      continue;
    }
    if (filterByIncluded && !includedTracks!.has(t)) {
      continue;
    }
    const logicalId = tracks.length;
    rawIndices.push(i);
    tracks.push({
      id: logicalId,
      name: cleanTrackLabel(t.label, t.language) || `Subtitle ${logicalId + 1}`,
      lang: (t.language || "").toLowerCase(),
    });
    if (options?.defaultTrack && t === options.defaultTrack) {
      explicitDefaultTrackIdx = logicalId;
    }
    if (t.mode === "showing") {
      showingIndex = logicalId;
    }
    if (t.mode === "showing" || t.mode === "hidden") {
      currentVisibleIndex = logicalId;
    }
  }

  if (shouldAutoSelect && tracks.length > 0) {
    let defaultTrackIndex = -1;
    if (explicitDefaultTrackIdx >= 0) {
      defaultTrackIndex = explicitDefaultTrackIdx;
    } else if (
      typeof options?.defaultTrackIndex === "number" &&
      options.defaultTrackIndex >= 0 &&
      options.defaultTrackIndex < tracks.length
    ) {
      defaultTrackIndex = options.defaultTrackIndex;
    } else if (showingIndex >= 0) {
      defaultTrackIndex = showingIndex;
    } else if (options?.defaultTrackHint) {
      defaultTrackIndex = findDefaultTrackIndexFromHint(
        tracks,
        options.defaultTrackHint,
      );
    }

    const selection = resolveAutoSubtitleTrack(tracks, preferredSub, {
      promoteAnimeDefault: options?.promoteAnimeDefault,
      defaultTrackIndex,
    });
    return {
      tracks,
      rawIndices,
      currentVisibleIndex,
      selectedIndex: selection.selectedIndex,
      autoSelected: true,
      matchedPreferred: selection.matchedPreferred,
    };
  }

  return {
    tracks,
    rawIndices,
    currentVisibleIndex,
    selectedIndex: currentVisibleIndex,
    autoSelected: false,
    matchedPreferred: false,
  };
}

/** Returns true when a playback resolve error indicates missing/invalid session token. */
export function isNoTokenError(err: unknown): boolean {
  return String(err).includes("NO_TOKEN");
}

/** Classifies a native HLS master-URL probe response into OTP, session recovery, or fatal error. */
export function classifyNativeErrorProbe(params: {
  status: number;
  body: string;
  mediaErrorCode?: number | null;
  decodeErrorMessage: string;
  mpvSuffix: string;
}): NativeErrorProbeAction {
  if (params.status === 401 || params.body.includes("NO_TOKEN")) {
    return { kind: "otp" };
  }
  if (params.status === 403 || params.status === 410) {
    return { kind: "recover-session" };
  }
  const code = params.mediaErrorCode;
  return {
    kind: "fatal",
    message:
      code === 3 || code === 4
        ? params.decodeErrorMessage
        : `Playback interrupted. Retry, verify your session,${params.mpvSuffix}`,
  };
}

interface NativeAudioTrackList extends EventTarget {
  readonly length: number;
  [index: number]: NativeAudioTrack;
}

type VideoWithAudioTracks = HTMLVideoElement & {
  audioTracks?: NativeAudioTrackList;
};

export interface UsePlaybackEngineParams {
  videoRef: React.RefObject<HTMLVideoElement | null>;
  target: ActivePlaybackTarget;
  session: PlaybackSession | null;
  proxyBaseUrl: string;
  settings: AppSettings;
  mpvAvailable: boolean;
  embeddedCodecsReady: boolean;
  decodeErrorMessage: string;
  mpvSuffix: string;
  currentTimeRef: React.MutableRefObject<number>;
  durationRef: React.MutableRefObject<number>;
  lastSubTrackRef: React.MutableRefObject<number>;
  subOffsetMs: number;
  externalSubUrl: string | null;
  clearStallTimer: () => void;
  stallTimerRef: React.MutableRefObject<ReturnType<typeof setTimeout> | null>;
  clearBuffering: () => void;
  syncTimelineDom: (time: number, duration: number) => void;
  persistProgress: (pos: number, dur: number) => void;
  onResetForSource: () => void;
  onStreamError: (msg: string | null) => void;
  onClearExternalSub: () => void;
  onNeedOtp: (resumeSec?: number) => void;
  onAutoplayOutcome?: (outcome: AutoplayOutcome) => void;
  onAnimeSourceFallback?: (
    resumeSec: number,
    failedProvider: string | undefined,
    reason: string,
  ) => Promise<boolean>;
}

export function usePlaybackEngine({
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
  onResetForSource,
  onStreamError,
  onClearExternalSub,
  onNeedOtp,
  onAutoplayOutcome,
  onAnimeSourceFallback,
}: UsePlaybackEngineParams) {
  const hlsRef = useRef<Hls | null>(null);
  const engineKindRef = useRef<PlaybackEngineKind>("hls.js");
  const recoveredOnceRef = useRef(false);
  const lastRecoveryAtRef = useRef(0);
  const nativeSubTrackIndicesRef = useRef<number[]>([]);
  const preferredAudioRef = useRef<string>("");
  const preferredSubRef = useRef<string>("off");
  const audioLockedByUserRef = useRef(false);
  const subLockedByUserRef = useRef(false);
  const externalSubUrlRef = useRef<string | null>(externalSubUrl);
  externalSubUrlRef.current = externalSubUrl;

  const [audioTracks, setAudioTracks] = useState<TrackOption[]>([]);
  const [activeAudio, setActiveAudio] = useState<number>(-1);
  const [subTracks, setSubTracks] = useState<TrackOption[]>([]);
  const [activeSub, setActiveSub] = useState<number>(-1);
  const [levels, setLevels] = useState<QualityLevelOption[]>([]);
  /** Switches between separate quality files; null for streams that adapt by themselves. */
  const selectFileRef = useRef<((id: number) => void) | null>(null);
  const [activeLevel, setActiveLevel] = useState<number>(-1);
  const [autoLevelHeight, setAutoLevelHeight] = useState<number>(0);

  useEffect(() => {
    const video = videoRef.current as VideoWithAudioTracks | null;
    if (!video) return;

    onResetForSource();
    setAudioTracks([]);
    setActiveAudio(-1);
    setSubTracks([]);
    setActiveSub(-1);
    setLevels([]);
    setActiveLevel(-1);
    setAutoLevelHeight(0);
    nativeSubTrackIndicesRef.current = [];
    recoveredOnceRef.current = false;
    preferredAudioRef.current =
      target.trackPref?.audioLang?.trim() || settings.defaultAudioLang?.trim() || "";
    preferredSubRef.current = resolvePreferredSubLang(
      target.trackPref?.subLang,
      settings.defaultSubLang,
    );
    audioLockedByUserRef.current = false;
    subLockedByUserRef.current = false;
    clearStallTimer();

    let manifestParsed = false;
    let fragLoaded = false;
    let fatalErrorShown = false;
    let mediaRecoveryAttempts = 0;
    let lastHlsError = "";
    let disposed = false;
    const cleanups: (() => void)[] = [];

    const showFatalError = (msg: string) => {
      if (disposed) return;
      fatalErrorShown = true;
      clearStallTimer();
      onStreamError(msg);
      clearBuffering();
    };

    const isAnime = isAnimeOtt(target.ott);
    const initialStartSec = resolveInitialStartSec(
      target.startSec,
      target.preservePosition,
    );
    const defaultSessionSub = (session?.subtitles ?? []).find((s) => s.default);
    const sessionDefaultSubHint = defaultSessionSub
      ? {
          lang: defaultSessionSub.language || defaultSessionSub.lang,
          label: defaultSessionSub.label,
        }
      : null;
    let animeFallbackRequested = false;

    const tryAnimeFallbackOrError = async (
      resumeSec: number,
      fallbackErrorMessage: string,
    ): Promise<boolean> => {
      if (!isAnime || !onAnimeSourceFallback || animeFallbackRequested) {
        showFatalError(fallbackErrorMessage);
        return false;
      }
      animeFallbackRequested = true;
      clearStallTimer();
      try {
        const switched = await onAnimeSourceFallback(
          resumeSec,
          session?.provider,
          fallbackErrorMessage,
        );
        if (disposed) return true;
        if (switched) {
          return true;
        }
      } catch {
        // fall through to fatal error display
      }
      if (!disposed) {
        showFatalError(fallbackErrorMessage);
      }
      return false;
    };

    const armStallTimer = (timeoutMs: number) => {
      clearStallTimer();
      stallTimerRef.current = setTimeout(() => {
        stallTimerRef.current = null;
        if (disposed || fatalErrorShown || video.readyState >= 2) return;
        const msg = classifyStallTimeout({
          engineKind: engineKindRef.current,
          manifestParsed,
          fragLoaded,
          lastHlsError,
          decodeErrorMessage,
          mpvSuffix,
        });
        if (hlsRef.current) {
          hlsRef.current.stopLoad();
        } else if (
          engineKindRef.current === "native-hls" ||
          engineKindRef.current === "direct"
        ) {
          video.removeAttribute("src");
          video.load();
        }
        if (isAnime && onAnimeSourceFallback) {
          void tryAnimeFallbackOrError(
            video.currentTime || currentTimeRef.current,
            msg,
          );
          return;
        }
        showFatalError(msg);
      }, timeoutMs);
    };

    const startAutoplay = () => {
      attemptVideoAutoplay(video)
        .then((outcome) => {
          if (!disposed) {
            onAutoplayOutcome?.(outcome);
          }
        })
        .catch(() => {});
    };

    const mountOffline = () => {
      const offlineUrl = `${proxyBaseUrl}/offline/${target.offlineDownloadId}`;
      if (target.offlineIsHls) {
        const mseOk = Hls.isSupported() && hasMseH264Support();
        if (mseOk) {
          mountHlsJs(offlineUrl, true);
          return;
        }
        if (video.canPlayType("application/vnd.apple.mpegurl")) {
          mountNativeHls(offlineUrl, true);
          return;
        }
      }

      engineKindRef.current = "offline";
      let metadataLoaded = false;
      let audioAutoSelected = false;
      let subAutoSelected = false;
      const persistedAudio = target.offlineAudioTracks ?? [];

      const syncOfflineAudioTracks = () => {
        const listObj = video.audioTracks;
        if (!listObj || listObj.length === 0) return;
        const canAutoSelect = !audioAutoSelected && !audioLockedByUserRef.current;
        const prefAudio = preferredAudioRef.current;
        const mapped = mergeOfflineAudioTracks(
          listObj,
          persistedAudio,
          prefAudio,
          canAutoSelect,
        );
        setAudioTracks(mapped.tracks);

        if (canAutoSelect && mapped.tracks.length > 0) {
          if (
            shouldLockNativeAutoSelect({
              matchedPreferred: mapped.matchedPreferred,
              metadataLoaded,
              trackCount: mapped.tracks.length,
            })
          ) {
            audioAutoSelected = true;
          }
          if (mapped.matchedPreferred) {
            for (let i = 0; i < listObj.length; i++) {
              listObj[i].enabled = i === mapped.selectedIndex;
            }
            setActiveAudio(mapped.selectedIndex);
            return;
          }
        }
        setActiveAudio(mapped.selectedIndex);
      };

      const syncOfflineTextTracks = () => {
        const listObj = video.textTracks;
        const externalTrackEl = video.querySelector(
          'track[data-mirror-external="true"]',
        ) as HTMLTrackElement | null;
        const excludedTrack = externalTrackEl?.track ?? null;

        const offlineTrackEls = video.querySelectorAll(
          'track[data-mirror-offline-sub="true"]',
        );
        const includedSet = new Set<NativeTextTrackLike>();
        offlineTrackEls.forEach((el) => {
          const track = (el as HTMLTrackElement).track;
          if (track) includedSet.add(track);
        });

        // If sidecar offline <track> elements are present, disable any embedded container
        // text tracks so captions never duplicate or double-paint.
        if (includedSet.size > 0) {
          for (let i = 0; i < listObj.length; i++) {
            const tr = listObj[i];
            if (tr !== excludedTrack && !includedSet.has(tr) && tr.mode !== "disabled") {
              tr.mode = "disabled";
            }
          }
        }

        const canAutoSelect =
          !subAutoSelected &&
          !subLockedByUserRef.current &&
          !externalSubUrlRef.current;
        const prefSub = preferredSubRef.current;
        const mapped = mapNativeTextTracks(
          listObj,
          prefSub,
          canAutoSelect,
          excludedTrack,
          includedSet.size > 0 ? includedSet : null,
        );

        for (const rawIdx of mapped.rawIndices) {
          if (listObj[rawIdx].mode === "showing") {
            listObj[rawIdx].mode = "hidden";
          }
        }
        nativeSubTrackIndicesRef.current = mapped.rawIndices;
        setSubTracks(mapped.tracks);

        if (externalSubUrlRef.current) {
          for (const rawIdx of mapped.rawIndices) {
            if (listObj[rawIdx].mode !== "disabled") {
              listObj[rawIdx].mode = "disabled";
            }
          }
          setActiveSub(-1);
          return;
        }

        if (mapped.autoSelected) {
          if (
            shouldLockNativeAutoSelect({
              matchedPreferred: mapped.matchedPreferred,
              metadataLoaded,
              trackCount: mapped.tracks.length,
            })
          ) {
            subAutoSelected = true;
          }
          for (let k = 0; k < mapped.rawIndices.length; k++) {
            listObj[mapped.rawIndices[k]].mode =
              k === mapped.selectedIndex ? "hidden" : "disabled";
          }
          setActiveSub(mapped.selectedIndex);
          if (mapped.selectedIndex >= 0) {
            lastSubTrackRef.current = mapped.selectedIndex;
          }
          return;
        }
        if (mapped.tracks.length > 0) {
          setActiveSub(mapped.currentVisibleIndex);
        }
      };

      const onMeta = () => {
        metadataLoaded = true;
        const dur =
          Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 0;
        if (dur > 0) durationRef.current = dur;
        if (initialStartSec > 0 && (dur === 0 || initialStartSec < dur - 2)) {
          video.currentTime = initialStartSec;
          currentTimeRef.current = initialStartSec;
        }
        syncTimelineDom(video.currentTime, dur);
        syncOfflineAudioTracks();
        syncOfflineTextTracks();
      };

      video.addEventListener("loadedmetadata", onMeta);
      video.textTracks.addEventListener("addtrack", syncOfflineTextTracks);
      video.textTracks.addEventListener("change", syncOfflineTextTracks);
      cleanups.push(() => {
        video.removeEventListener("loadedmetadata", onMeta);
        video.textTracks.removeEventListener("addtrack", syncOfflineTextTracks);
        video.textTracks.removeEventListener("change", syncOfflineTextTracks);
      });

      const nativeAudio = video.audioTracks;
      if (nativeAudio?.addEventListener) {
        nativeAudio.addEventListener("addtrack", syncOfflineAudioTracks);
        nativeAudio.addEventListener("change", syncOfflineAudioTracks);
        cleanups.push(() => {
          nativeAudio.removeEventListener("addtrack", syncOfflineAudioTracks);
          nativeAudio.removeEventListener("change", syncOfflineAudioTracks);
        });
      }

      video.src = offlineUrl;
      video.load();
      syncOfflineTextTracks();
      startAutoplay();
    };

    const mountHlsJs = (hlsUrl: string, isOfflineSource = false) => {
      engineKindRef.current = "hls.js";
      const hls = new Hls({
        enableWorker: true,
        lowLatencyMode: false,
        startFragPrefetch: false,
        abrEwmaDefaultEstimate: 1_500_000,
        maxBufferLength: 45,
        maxMaxBufferLength: 90,
        backBufferLength: 60,
        maxBufferHole: 0.5,
        highBufferWatchdogPeriod: 1,
        nudgeMaxRetry: 5,
        fragLoadingMaxRetry: 4,
        manifestLoadingMaxRetry: 3,
        startPosition: initialStartSec > 0 ? initialStartSec : -1,
      });
      hls.subtitleDisplay = false;
      hlsRef.current = hls;
      hls.loadSource(hlsUrl);
      hls.attachMedia(video);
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
        let preferred = -1;
        if (isAnime) {
          try {
            preferred = preferredAnimeLevel(data.levels, Number(localStorage.getItem(animeHeightKey)));
          } catch {
            // Storage may be unavailable in a restricted webview.
          }
        }
        if (preferred >= 0) hls.startLevel = preferred;
        if (preferred >= 0) hls.loadLevel = preferred;
        setActiveLevel(preferred);
        startAutoplay();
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
        const list: TrackOption[] = hls.audioTracks.map((t, idx) => ({
          id: idx,
          name: cleanTrackLabel(t.name, t.lang) || `Audio ${idx + 1}`,
          lang: (t.lang || "").toLowerCase(),
        }));
        setAudioTracks(list);

        const prefAudio = preferredAudioRef.current;
        if (prefAudio && list.length > 0) {
          const match = list.find((a) => matchesLanguage(a.lang, a.name, prefAudio));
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
        const list: TrackOption[] = hls.subtitleTracks.map((t, idx) => ({
          id: idx,
          name: cleanTrackLabel(t.name, t.lang) || `Subtitle ${idx + 1}`,
          lang: (t.lang || "").toLowerCase(),
        }));
        setSubTracks(list);

        if (externalSubUrlRef.current) {
          hls.subtitleTrack = -1;
          setActiveSub(-1);
          return;
        }

        if (subLockedByUserRef.current) {
          setActiveSub(
            hls.subtitleTrack >= 0 && hls.subtitleTrack < list.length
              ? hls.subtitleTrack
              : -1,
          );
          return;
        }

        const manifestDefaultIdx = hls.subtitleTracks.findIndex((t) => Boolean(t.default));
        const defaultTrackIndex =
          manifestDefaultIdx >= 0
            ? manifestDefaultIdx
            : findDefaultTrackIndexFromHint(list, sessionDefaultSubHint);
        const selection = resolveAutoSubtitleTrack(list, preferredSubRef.current, {
          promoteAnimeDefault: isAnime,
          defaultTrackIndex,
        });
        hls.subtitleTrack = selection.selectedIndex;
        setActiveSub(selection.selectedIndex);
        if (selection.selectedIndex >= 0) {
          lastSubTrackRef.current = selection.selectedIndex;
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
          if (isAnime && onAnimeSourceFallback) {
            await tryAnimeFallbackOrError(
              video.currentTime || currentTimeRef.current,
              decodeErrorMessage,
            );
            return;
          }
          showFatalError(decodeErrorMessage);
          return;
        }
        if (isOfflineSource) {
          hls.stopLoad();
          showFatalError(
            "Could not play the downloaded file. It may have been moved or deleted from disk.",
          );
          return;
        }
        const resumeAt = video.currentTime || currentTimeRef.current;

        // Anime is 100% keyless: never trigger NetMirror OTP on upstream 401/403; switch provider instead.
        if (isAnime) {
          hls.stopLoad();
          await tryAnimeFallbackOrError(
            resumeAt,
            `Anime source failed (${lastHlsError || data.details}).`,
          );
          return;
        }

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
            if (disposed) return;
            hls.loadSource(fresh.proxyMasterUrl);
            video.currentTime = resumeAt;
            startAutoplay();
            if (video.readyState < 2 && !fatalErrorShown) {
              armStallTimer(18_000);
            }
            return;
          } catch (e) {
            if (isNoTokenError(e)) {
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
    };

    const mountNativeHls = (initialUrl: string, isOfflineSource = false) => {
      engineKindRef.current = "native-hls";
      let activeMasterUrl = initialUrl;
      let metadataLoaded = false;
      let audioAutoSelected = false;
      let subAutoSelected = false;
      let browserDefaultTrack: NativeTextTrackLike | null = null;

      const syncNativeAudioTracks = () => {
        const listObj = video.audioTracks;
        if (!listObj || listObj.length === 0) return;
        const canAutoSelect = !audioAutoSelected && !audioLockedByUserRef.current;
        const prefAudio = preferredAudioRef.current;
        const mapped = mapNativeAudioTracks(listObj, prefAudio, canAutoSelect);
        setAudioTracks(mapped.tracks);

        if (canAutoSelect && mapped.tracks.length > 0) {
          if (
            shouldLockNativeAutoSelect({
              matchedPreferred: mapped.matchedPreferred,
              metadataLoaded,
              trackCount: mapped.tracks.length,
            })
          ) {
            audioAutoSelected = true;
          }
          if (mapped.matchedPreferred) {
            for (let i = 0; i < listObj.length; i++) {
              listObj[i].enabled = i === mapped.selectedIndex;
            }
            setActiveAudio(mapped.selectedIndex);
            return;
          }
        }
        setActiveAudio(mapped.selectedIndex);
      };

      const syncNativeTextTracks = () => {
        const listObj = video.textTracks;
        const externalTrackEl = video.querySelector(
          'track[data-mirror-external="true"]',
        ) as HTMLTrackElement | null;
        const excludedTrack = externalTrackEl?.track ?? null;

        for (let i = 0; i < listObj.length; i++) {
          const tr = listObj[i];
          if (
            (tr.kind === "subtitles" || tr.kind === "captions") &&
            tr !== excludedTrack &&
            tr.label !== EXTERNAL_SUBTITLE_TRACK_LABEL &&
            tr.mode === "showing"
          ) {
            browserDefaultTrack = tr;
          }
        }

        const canAutoSelect =
          !subAutoSelected &&
          !subLockedByUserRef.current &&
          !externalSubUrlRef.current;
        const prefSub = preferredSubRef.current;
        const mapped = mapNativeTextTracks(
          listObj,
          prefSub,
          canAutoSelect,
          excludedTrack,
          null,
          {
            promoteAnimeDefault: isAnime,
            defaultTrack: browserDefaultTrack,
            defaultTrackHint: sessionDefaultSubHint,
          },
        );
        for (const rawIdx of mapped.rawIndices) {
          if (listObj[rawIdx].mode === "showing") {
            listObj[rawIdx].mode = "hidden";
          }
        }
        nativeSubTrackIndicesRef.current = mapped.rawIndices;
        setSubTracks(mapped.tracks);

        if (externalSubUrlRef.current) {
          for (const rawIdx of mapped.rawIndices) {
            if (listObj[rawIdx].mode !== "disabled") {
              listObj[rawIdx].mode = "disabled";
            }
          }
          setActiveSub(-1);
          return;
        }

        if (mapped.autoSelected) {
          if (
            shouldLockNativeAutoSelect({
              matchedPreferred: mapped.matchedPreferred,
              metadataLoaded,
              trackCount: mapped.tracks.length,
            })
          ) {
            subAutoSelected = true;
          }
          for (let k = 0; k < mapped.rawIndices.length; k++) {
            listObj[mapped.rawIndices[k]].mode =
              k === mapped.selectedIndex ? "hidden" : "disabled";
          }
          setActiveSub(mapped.selectedIndex);
          if (mapped.selectedIndex >= 0) {
            lastSubTrackRef.current = mapped.selectedIndex;
          }
          return;
        }
        if (mapped.tracks.length > 0) {
          setActiveSub(mapped.currentVisibleIndex);
        }
      };

      let pendingSeekSec = initialStartSec;

      // Never set video.currentTime before loadedmetadata on native HLS (WebKit/AVFoundation)
      const onLoadedMetadata = () => {
        manifestParsed = true;
        fragLoaded = true;
        metadataLoaded = true;
        const dur =
          Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 0;
        if (dur > 0) durationRef.current = dur;
        if (pendingSeekSec > 0 && (dur === 0 || pendingSeekSec < dur - 2)) {
          video.currentTime = pendingSeekSec;
          currentTimeRef.current = pendingSeekSec;
          pendingSeekSec = 0;
        }
        syncTimelineDom(video.currentTime, dur);
        syncNativeAudioTracks();
        syncNativeTextTracks();
      };

      const onNativeError = async () => {
        if (disposed || fatalErrorShown) return;
        if (isOfflineSource) {
          showFatalError(
            "Could not play the downloaded file. It may have been moved or deleted from disk.",
          );
          return;
        }
        const resumeAt = video.currentTime || currentTimeRef.current;

        if (isAnime) {
          await tryAnimeFallbackOrError(
            resumeAt,
            video.error?.code === 3 || video.error?.code === 4
              ? decodeErrorMessage
              : "Anime stream interrupted while loading.",
          );
          return;
        }

        // Probe proxy master URL so HTTP 401 (NO_TOKEN) triggers OTP just like the hls.js path
        try {
          const probe = await fetch(activeMasterUrl, { cache: "no-store" });
          if (disposed) return;
          const body = probe.ok ? "" : await probe.text().catch(() => "");
          const action = classifyNativeErrorProbe({
            status: probe.status,
            body,
            mediaErrorCode: video.error?.code,
            decodeErrorMessage,
            mpvSuffix,
          });
          if (action.kind === "otp") {
            fatalErrorShown = true;
            clearStallTimer();
            onNeedOtp(resumeAt);
            return;
          }
          if (action.kind === "recover-session") {
            const now = Date.now();
            if (!recoveredOnceRef.current || now - lastRecoveryAtRef.current > 20_000) {
              recoveredOnceRef.current = true;
              lastRecoveryAtRef.current = now;
              try {
                const fresh = await api.resolvePlayback(target.ott, target.contentId);
                if (disposed) return;
                activeMasterUrl = fresh.proxyMasterUrl;
                pendingSeekSec = resolveInitialStartSec(resumeAt, true);
                manifestParsed = false;
                fragLoaded = false;
                metadataLoaded = false;
                audioAutoSelected = false;
                subAutoSelected = false;
                browserDefaultTrack = null;
                audioLockedByUserRef.current = false;
                subLockedByUserRef.current = false;
                video.src = activeMasterUrl;
                video.load();
                startAutoplay();
                armStallTimer(18_000);
                return;
              } catch (e) {
                if (isNoTokenError(e)) {
                  fatalErrorShown = true;
                  clearStallTimer();
                  onNeedOtp(resumeAt);
                  return;
                }
              }
            }
            showFatalError(
              "Your playback session expired. Verify once to resume where you left off.",
            );
            return;
          }
        } catch {
          // Network probe failed; fall through to fatal error
        }

        const fallbackAction = classifyNativeErrorProbe({
          status: 0,
          body: "",
          mediaErrorCode: video.error?.code,
          decodeErrorMessage,
          mpvSuffix,
        });
        showFatalError(
          fallbackAction.kind === "fatal" ? fallbackAction.message : decodeErrorMessage,
        );
      };

      video.addEventListener("loadedmetadata", onLoadedMetadata);
      video.addEventListener("error", onNativeError);
      video.textTracks.addEventListener("addtrack", syncNativeTextTracks);
      video.textTracks.addEventListener("change", syncNativeTextTracks);
      cleanups.push(() => {
        video.removeEventListener("loadedmetadata", onLoadedMetadata);
        video.removeEventListener("error", onNativeError);
        video.textTracks.removeEventListener("addtrack", syncNativeTextTracks);
        video.textTracks.removeEventListener("change", syncNativeTextTracks);
      });

      const nativeAudio = video.audioTracks;
      if (nativeAudio?.addEventListener) {
        nativeAudio.addEventListener("addtrack", syncNativeAudioTracks);
        nativeAudio.addEventListener("change", syncNativeAudioTracks);
        cleanups.push(() => {
          nativeAudio.removeEventListener("addtrack", syncNativeAudioTracks);
          nativeAudio.removeEventListener("change", syncNativeAudioTracks);
        });
      }

      video.src = activeMasterUrl;
      video.load();
      armStallTimer(18_000);
      startAutoplay();
    };

    const mountDirectVideo = (directUrl: string) => {
      engineKindRef.current = "direct";
      let metadataLoaded = false;
      let subAutoSelected = false;
      let pendingSeekSec = initialStartSec;

      const syncDirectTextTracks = () => {
        const listObj = video.textTracks;
        const externalTrackEl = video.querySelector(
          'track[data-mirror-external="true"]',
        ) as HTMLTrackElement | null;
        const excludedTrack = externalTrackEl?.track ?? null;

        const sessionTrackEls = video.querySelectorAll(
          'track[data-mirror-session-sub="true"]',
        );
        const includedSet = new Set<NativeTextTrackLike>();
        let defaultTrack: NativeTextTrackLike | null = null;
        sessionTrackEls.forEach((el) => {
          const trackEl = el as HTMLTrackElement;
          const track = trackEl.track;
          if (track) {
            includedSet.add(track);
            if (!defaultTrack && trackEl.dataset.mirrorDefault === "true") {
              defaultTrack = track;
            }
          }
        });

        // If sidecar session <track> elements are present, disable any embedded container
        // text tracks so captions never duplicate or double-paint.
        if (includedSet.size > 0) {
          for (let i = 0; i < listObj.length; i++) {
            const tr = listObj[i];
            if (tr !== excludedTrack && !includedSet.has(tr) && tr.mode !== "disabled") {
              tr.mode = "disabled";
            }
          }
        }

        const canAutoSelect =
          !subAutoSelected &&
          !subLockedByUserRef.current &&
          !externalSubUrlRef.current;
        const prefSub = preferredSubRef.current;
        const mapped = mapNativeTextTracks(
          listObj,
          prefSub,
          canAutoSelect,
          excludedTrack,
          includedSet.size > 0 ? includedSet : null,
          {
            promoteAnimeDefault: isAnime,
            defaultTrack,
            defaultTrackHint: defaultTrack ? null : sessionDefaultSubHint,
          },
        );

        for (const rawIdx of mapped.rawIndices) {
          if (listObj[rawIdx].mode === "showing") {
            listObj[rawIdx].mode = "hidden";
          }
        }
        nativeSubTrackIndicesRef.current = mapped.rawIndices;
        setSubTracks(mapped.tracks);

        if (externalSubUrlRef.current) {
          for (const rawIdx of mapped.rawIndices) {
            if (listObj[rawIdx].mode !== "disabled") {
              listObj[rawIdx].mode = "disabled";
            }
          }
          setActiveSub(-1);
          return;
        }

        if (mapped.autoSelected) {
          if (
            shouldLockNativeAutoSelect({
              matchedPreferred: mapped.matchedPreferred,
              metadataLoaded,
              trackCount: mapped.tracks.length,
            })
          ) {
            subAutoSelected = true;
          }
          for (let k = 0; k < mapped.rawIndices.length; k++) {
            listObj[mapped.rawIndices[k]].mode =
              k === mapped.selectedIndex ? "hidden" : "disabled";
          }
          setActiveSub(mapped.selectedIndex);
          if (mapped.selectedIndex >= 0) {
            lastSubTrackRef.current = mapped.selectedIndex;
          }
          return;
        }
        if (mapped.tracks.length > 0) {
          setActiveSub(mapped.currentVisibleIndex);
        }
      };

      const onMeta = () => {
        manifestParsed = true;
        fragLoaded = true;
        metadataLoaded = true;
        const dur =
          Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 0;
        if (dur > 0) durationRef.current = dur;
        if (pendingSeekSec > 0 && (dur === 0 || pendingSeekSec < dur - 2)) {
          video.currentTime = pendingSeekSec;
          currentTimeRef.current = pendingSeekSec;
          pendingSeekSec = 0;
        }
        if (keepRate !== null) {
          video.playbackRate = keepRate;
          keepRate = null;
        }
        syncTimelineDom(video.currentTime, dur);
        syncDirectTextTracks();
      };

      // Sources with one file per quality: play one, and move between them when needed.
      const files = session?.variants ?? [];
      const tracker = new StallTracker();
      let keepRate: number | null = null;
      let file = files.findIndex((f) => f.height === session?.height);
      let auto = true;
      const openFile = (index: number) => {
        const next = files[index];
        if (!next || index === file) return;
        const paused = video.paused;
        file = index;
        pendingSeekSec = video.currentTime || currentTimeRef.current;
        keepRate = video.playbackRate;
        tracker.reset();
        setAutoLevelHeight(next.height);
        video.src = next.url;
        video.load();
        armStallTimer(18_000);
        if (!paused) startAutoplay();
      };
      if (files.length > 1) {
        const saved = preferredAnimeLevel(files, readAnimeHeight());
        if (saved >= 0) {
          auto = false;
          file = saved;
          directUrl = files[saved].url;
        }
        setLevels(files.map((f, id) => ({ id, height: f.height, bitrate: 0 })));
        setActiveLevel(auto ? -1 : file);
        setAutoLevelHeight(files[file]?.height ?? 0);
        selectFileRef.current = (id) => {
          auto = id === -1;
          if (!auto) openFile(id);
        };
        const onSeeking = () => {
          if (pendingSeekSec === 0) tracker.onSeek();
        };
        const watch = setInterval(() => {
          if (video.paused || video.ended) return;
          const buffering = video.readyState < HTMLMediaElement.HAVE_FUTURE_DATA;
          const steps = tracker.tick(buffering, performance.now());
          if (steps > 0 && auto) openFile(Math.min(file + steps, files.length - 1));
        }, 1_000);
        video.addEventListener("seeking", onSeeking);
        cleanups.push(() => {
          clearInterval(watch);
          video.removeEventListener("seeking", onSeeking);
          selectFileRef.current = null;
        });
      }

      const onDirectError = async () => {
        if (disposed || fatalErrorShown) return;
        const resumeAt = video.currentTime || currentTimeRef.current;
        const code = video.error?.code;
        const msg =
          code === 3 || code === 4
            ? decodeErrorMessage
            : `Stream interrupted while playing direct video${code ? ` (error ${code})` : ""}.`;
        if (isAnime && onAnimeSourceFallback) {
          await tryAnimeFallbackOrError(resumeAt, msg);
          return;
        }
        showFatalError(msg);
      };

      video.addEventListener("loadedmetadata", onMeta);
      video.addEventListener("error", onDirectError);
      video.textTracks.addEventListener("addtrack", syncDirectTextTracks);
      video.textTracks.addEventListener("change", syncDirectTextTracks);
      cleanups.push(() => {
        video.removeEventListener("loadedmetadata", onMeta);
        video.removeEventListener("error", onDirectError);
        video.textTracks.removeEventListener("addtrack", syncDirectTextTracks);
        video.textTracks.removeEventListener("change", syncDirectTextTracks);
      });

      video.src = directUrl;
      video.load();
      syncDirectTextTracks();
      armStallTimer(18_000);
      startAutoplay();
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
        mountOffline();
        return;
      }

      if (isDirectVideoSession(session)) {
        mountDirectVideo(hlsUrl);
        return;
      }

      const mseOk = Hls.isSupported() && hasMseH264Support();

      if (mseOk) {
        mountHlsJs(hlsUrl);
      } else if (video.canPlayType("application/vnd.apple.mpegurl")) {
        mountNativeHls(hlsUrl);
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
      disposed = true;
      clearStallTimer();
      for (const fn of cleanups) fn();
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

  const selectAudioTrack = useCallback(
    (id: number) => {
      const hls = hlsRef.current;
      if (hls) {
        hls.audioTrack = id;
      } else {
        const video = videoRef.current as VideoWithAudioTracks | null;
        const listObj = video?.audioTracks;
        if (listObj) {
          for (let i = 0; i < listObj.length; i++) {
            listObj[i].enabled = i === id;
          }
        }
      }
      audioLockedByUserRef.current = true;
      setActiveAudio(id);
      const chosen = audioTracks.find((a) => a.id === id);
      if (chosen) {
        preferredAudioRef.current = chosen.lang || chosen.name;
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
    },
    [audioTracks, target.ott, target.titleId, subOffsetMs, videoRef],
  );

  const selectSubTrack = useCallback(
    (id: number) => {
      onClearExternalSub();
      const hls = hlsRef.current;
      if (hls) {
        hls.subtitleDisplay = false;
        hls.subtitleTrack = id;
      } else {
        const video = videoRef.current;
        if (video) {
          const rawIndices = nativeSubTrackIndicesRef.current;
          for (let k = 0; k < rawIndices.length; k++) {
            const track = video.textTracks[rawIndices[k]];
            if (track) {
              track.mode = k === id ? "hidden" : "disabled";
            }
          }
        }
      }
      subLockedByUserRef.current = true;
      setActiveSub(id);
      if (id >= 0) lastSubTrackRef.current = id;
      const chosen = id === -1 ? null : subTracks.find((s) => s.id === id);
      preferredSubRef.current = chosen ? chosen.lang || chosen.name : "off";
      api
        .saveTrackPref({
          ott: target.ott,
          titleId: target.titleId,
          audioLang: null,
          subLang: chosen ? chosen.lang || chosen.name : "off",
          subOffsetMs,
        })
        .catch(() => {});
    },
    [
      subTracks,
      target.ott,
      target.titleId,
      subOffsetMs,
      onClearExternalSub,
      lastSubTrackRef,
      videoRef,
    ],
  );

  const selectQuality = useCallback((id: number) => {
    const hls = hlsRef.current;
    if (hls) hls.currentLevel = id;
    else selectFileRef.current?.(id);
    if (isAnimeOtt(target.ott)) saveAnimeHeight(id === -1 ? 0 : (levels[id]?.height ?? 0));
    setActiveLevel(id);
  }, [target.ott, levels]);

  const disableEmbeddedSubtitles = useCallback(() => {
    if (hlsRef.current) {
      hlsRef.current.subtitleTrack = -1;
    } else {
      const video = videoRef.current;
      if (video) {
        for (const rawIdx of nativeSubTrackIndicesRef.current) {
          const track = video.textTracks[rawIdx];
          if (track) track.mode = "disabled";
        }
      }
    }
    setActiveSub(-1);
  }, [videoRef]);

  // Ensure native text tracks stay in 'hidden' when an external subtitle is cleared
  useEffect(() => {
    if (externalSubUrl || hlsRef.current) return;
    const video = videoRef.current;
    if (!video) return;
    const rawIndices = nativeSubTrackIndicesRef.current;
    for (let k = 0; k < rawIndices.length; k++) {
      const track = video.textTracks[rawIndices[k]];
      if (track) {
        track.mode = k === activeSub ? "hidden" : "disabled";
      }
    }
  }, [activeSub, externalSubUrl, videoRef]);

  return {
    hlsRef,
    engineKindRef,
    audioTracks,
    activeAudio,
    subTracks,
    activeSub,
    levels,
    activeLevel,
    autoLevelHeight,
    selectAudioTrack,
    selectSubTrack,
    selectQuality,
    disableEmbeddedSubtitles,
  };
}
