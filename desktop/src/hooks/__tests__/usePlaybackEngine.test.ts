import { describe, expect, it } from "vitest";
import {
  preferredAnimeLevel,
  classifyNativeErrorProbe,
  classifyStallTimeout,
  EXTERNAL_SUBTITLE_TRACK_LABEL,
  findDefaultTrackIndexFromHint,
  isNoTokenError,
  mapNativeAudioTracks,
  mapNativeTextTracks,
  mergeOfflineAudioTracks,
  resolveAutoSubtitleTrack,
  resolveInitialStartSec,
  resolvePreferredSubLang,
  shouldLockNativeAutoSelect,
  type NativeAudioTrack,
  type NativeTextTrackLike,
  type TrackOption,
} from "../usePlaybackEngine";

describe("usePlaybackEngine pure helpers", () => {
  describe("mapNativeAudioTracks", () => {
    it("handles null or empty track lists cleanly", () => {
      expect(mapNativeAudioTracks(null, "en", true)).toEqual({
        tracks: [],
        enabledIndex: -1,
        selectedIndex: -1,
        matchedPreferred: false,
      });
      expect(mapNativeAudioTracks([], "hi", true)).toEqual({
        tracks: [],
        enabledIndex: -1,
        selectedIndex: -1,
        matchedPreferred: false,
      });
    });

    it("cleans numeric prefixes and auto-selects preferred ISO-639-2 / BCP-47 audio track", () => {
      const raw: NativeAudioTrack[] = [
        { label: "1. English", language: "eng", enabled: true },
        { label: "2. Hindi", language: "hi-IN", enabled: false },
        { label: "", language: "tam", enabled: false },
      ];

      const res = mapNativeAudioTracks(raw, "hin", true);
      expect(res.tracks).toEqual([
        { id: 0, name: "English", lang: "eng" },
        { id: 1, name: "Hindi", lang: "hi-in" },
        { id: 2, name: "Tamil", lang: "tam" },
      ]);
      expect(res.enabledIndex).toBe(0);
      expect(res.selectedIndex).toBe(1);
      expect(res.matchedPreferred).toBe(true);
    });

    it("respects currently enabled track when auto-select is false or no preference matches", () => {
      const raw: NativeAudioTrack[] = [
        { label: "1. English", language: "en", enabled: false },
        { label: "2. Japanese", language: "jpn", enabled: true },
      ];

      const noAuto = mapNativeAudioTracks(raw, "en", false);
      expect(noAuto.selectedIndex).toBe(1);
      expect(noAuto.matchedPreferred).toBe(false);

      const noMatch = mapNativeAudioTracks(raw, "es", true);
      expect(noMatch.selectedIndex).toBe(1);
      expect(noMatch.matchedPreferred).toBe(false);

      const noneEnabled = mapNativeAudioTracks(
        raw.map((t) => ({ ...t, enabled: false })),
        "es",
        true,
      );
      expect(noneEnabled.selectedIndex).toBe(0);
    });
  });

  describe("mapNativeTextTracks", () => {
    it("filters to subtitles/captions, preserves raw indices, and matches preferred language", () => {
      const raw: NativeTextTrackLike[] = [
        { kind: "metadata", label: "ID3", language: "", mode: "hidden" },
        { kind: "subtitles", label: "1. English [CC]", language: "eng", mode: "disabled" },
        { kind: "chapters", label: "Chapters", language: "", mode: "disabled" },
        { kind: "captions", label: "2. Hindi", language: "hin", mode: "showing" },
      ];

      const res = mapNativeTextTracks(raw, "en-US", true);
      expect(res.tracks).toEqual([
        { id: 0, name: "English [CC]", lang: "eng" },
        { id: 1, name: "Hindi", lang: "hin" },
      ]);
      expect(res.rawIndices).toEqual([1, 3]);
      expect(res.currentVisibleIndex).toBe(1);
      expect(res.selectedIndex).toBe(0);
      expect(res.autoSelected).toBe(true);
    });

    it("disables subtitles when preferredSub is off or empty during auto-select", () => {
      const raw: NativeTextTrackLike[] = [
        { kind: "subtitles", label: "1. English", language: "en", mode: "showing" },
      ];

      expect(mapNativeTextTracks(raw, "off", true).selectedIndex).toBe(-1);
      expect(mapNativeTextTracks(raw, "  ", true).selectedIndex).toBe(-1);
      expect(mapNativeTextTracks(raw, "fr", true).selectedIndex).toBe(-1);
    });

    it("retains currently visible subtitle index after initial auto-selection", () => {
      const raw: NativeTextTrackLike[] = [
        { kind: "subtitles", label: "English", language: "en", mode: "disabled" },
        { kind: "subtitles", label: "Spanish", language: "es", mode: "hidden" },
      ];

      const res = mapNativeTextTracks(raw, "en", false);
      expect(res.autoSelected).toBe(false);
      expect(res.matchedPreferred).toBe(false);
      expect(res.currentVisibleIndex).toBe(1);
      expect(res.selectedIndex).toBe(1);
    });

    it("ignores external subtitle tracks by reference or external label so preferredSub=off never disables them", () => {
      const externalByFile: NativeTextTrackLike = {
        kind: "subtitles",
        label: "movie.en.srt",
        language: "",
        mode: "hidden",
      };
      const externalByLabel: NativeTextTrackLike = {
        kind: "subtitles",
        label: EXTERNAL_SUBTITLE_TRACK_LABEL,
        language: "",
        mode: "hidden",
      };
      const raw: NativeTextTrackLike[] = [
        { kind: "subtitles", label: "1. English", language: "en", mode: "showing" },
        externalByFile,
        externalByLabel,
      ];

      const res = mapNativeTextTracks(raw, "off", true, externalByFile);
      expect(res.tracks).toEqual([{ id: 0, name: "English", lang: "en" }]);
      expect(res.rawIndices).toEqual([0]);
      expect(res.selectedIndex).toBe(-1);
      expect(res.matchedPreferred).toBe(false);
    });

    it("reports matchedPreferred=false until preferred language arrives on incremental addtrack", () => {
      const firstTrack: NativeTextTrackLike[] = [
        { kind: "subtitles", label: "1. Hindi", language: "hin", mode: "disabled" },
      ];
      const step1 = mapNativeTextTracks(firstTrack, "en", true);
      expect(step1.matchedPreferred).toBe(false);
      expect(step1.selectedIndex).toBe(-1);
      expect(
        shouldLockNativeAutoSelect({
          matchedPreferred: step1.matchedPreferred,
          metadataLoaded: false,
          trackCount: step1.tracks.length,
        }),
      ).toBe(false);

      const secondTrack: NativeTextTrackLike[] = [
        ...firstTrack,
        { kind: "subtitles", label: "2. English", language: "eng", mode: "disabled" },
      ];
      const step2 = mapNativeTextTracks(secondTrack, "en", true);
      expect(step2.matchedPreferred).toBe(true);
      expect(step2.selectedIndex).toBe(1);
      expect(
        shouldLockNativeAutoSelect({
          matchedPreferred: step2.matchedPreferred,
          metadataLoaded: false,
          trackCount: step2.tracks.length,
        }),
      ).toBe(true);
    });

    it("locks auto-select after metadata settles when tracks exist without a preferred match", () => {
      expect(
        shouldLockNativeAutoSelect({
          matchedPreferred: false,
          metadataLoaded: true,
          trackCount: 2,
        }),
      ).toBe(true);
      expect(
        shouldLockNativeAutoSelect({
          matchedPreferred: false,
          metadataLoaded: true,
          trackCount: 0,
        }),
      ).toBe(false);
    });

    it("deduplicates embedded tracks when includedTracks specifies offline sidecar tracks", () => {
      const embeddedEn: NativeTextTrackLike = {
        kind: "subtitles",
        label: "English",
        language: "eng",
        mode: "disabled",
      };
      const sidecarEn: NativeTextTrackLike = {
        kind: "subtitles",
        label: "English",
        language: "en",
        mode: "disabled",
      };
      const sidecarHi: NativeTextTrackLike = {
        kind: "subtitles",
        label: "Hindi",
        language: "hi",
        mode: "disabled",
      };
      const raw: NativeTextTrackLike[] = [embeddedEn, sidecarEn, sidecarHi];
      const included = new Set<NativeTextTrackLike>([sidecarEn, sidecarHi]);

      const res = mapNativeTextTracks(raw, "hi", true, null, included);
      expect(res.tracks).toEqual([
        { id: 0, name: "English", lang: "en" },
        { id: 1, name: "Hindi", lang: "hi" },
      ]);
      expect(res.rawIndices).toEqual([1, 2]);
      expect(res.selectedIndex).toBe(1);
      expect(res.matchedPreferred).toBe(true);
    });

    it("promotes anime default track unless pref is explicitly off, while honoring language", () => {
      const arTrack: NativeTextTrackLike = {
        kind: "subtitles",
        label: "Arabic",
        language: "ar",
        mode: "disabled",
      };
      const enTrack: NativeTextTrackLike = {
        kind: "subtitles",
        label: "English",
        language: "en",
        mode: "disabled",
      };
      const esTrack: NativeTextTrackLike = {
        kind: "subtitles",
        label: "Spanish",
        language: "es",
        mode: "disabled",
      };
      const raw: NativeTextTrackLike[] = [arTrack, enTrack, esTrack];

      // Empty pref promotes explicit defaultTrack (direct video <track data-mirror-default="true">)
      const promotedEmpty = mapNativeTextTracks(raw, "", true, null, null, {
        promoteAnimeDefault: true,
        defaultTrack: enTrack,
      });
      expect(promotedEmpty.selectedIndex).toBe(1);
      expect(promotedEmpty.matchedPreferred).toBe(false);

      // Explicit "off" or "none" disables subtitles even for anime
      expect(
        mapNativeTextTracks(raw, "off", true, null, null, {
          promoteAnimeDefault: true,
          defaultTrack: enTrack,
        }).selectedIndex,
      ).toBe(-1);
      expect(
        mapNativeTextTracks(raw, "none", true, null, null, {
          promoteAnimeDefault: true,
          defaultTrack: enTrack,
        }).selectedIndex,
      ).toBe(-1);

      // Preferred language overrides anime default track
      const honorsLang = mapNativeTextTracks(raw, "es", true, null, null, {
        promoteAnimeDefault: true,
        defaultTrack: enTrack,
      });
      expect(honorsLang.selectedIndex).toBe(2);
      expect(honorsLang.matchedPreferred).toBe(true);

      // Unmatched language falls back to anime default via defaultTrackHint (native HLS)
      const fallbackHint = mapNativeTextTracks(raw, "fr", true, null, null, {
        promoteAnimeDefault: true,
        defaultTrackHint: { lang: "en", label: "English" },
      });
      expect(fallbackHint.selectedIndex).toBe(1);
      expect(fallbackHint.matchedPreferred).toBe(false);
    });

    it("does not prematurely lock anime auto-select on incremental addtrack before preferred language arrives", () => {
      const enDefault: NativeTextTrackLike = {
        kind: "subtitles",
        label: "English",
        language: "en",
        mode: "showing",
      };
      const esTrack: NativeTextTrackLike = {
        kind: "subtitles",
        label: "Spanish",
        language: "es",
        mode: "disabled",
      };

      const step1 = mapNativeTextTracks([enDefault], "es", true, null, null, {
        promoteAnimeDefault: true,
        defaultTrack: enDefault,
      });
      expect(step1.selectedIndex).toBe(0);
      expect(step1.matchedPreferred).toBe(false);
      expect(
        shouldLockNativeAutoSelect({
          matchedPreferred: step1.matchedPreferred,
          metadataLoaded: false,
          trackCount: step1.tracks.length,
        }),
      ).toBe(false);

      const step2 = mapNativeTextTracks([enDefault, esTrack], "es", true, null, null, {
        promoteAnimeDefault: true,
        defaultTrack: enDefault,
      });
      expect(step2.selectedIndex).toBe(1);
      expect(step2.matchedPreferred).toBe(true);
      expect(
        shouldLockNativeAutoSelect({
          matchedPreferred: step2.matchedPreferred,
          metadataLoaded: false,
          trackCount: step2.tracks.length,
        }),
      ).toBe(true);
    });
  });

  describe("resolveAutoSubtitleTrack & resolvePreferredSubLang", () => {
    const tracks: TrackOption[] = [
      { id: 0, name: "English (Signs)", lang: "en" },
      { id: 1, name: "English", lang: "en" },
      { id: 2, name: "Spanish", lang: "es" },
    ];

    it("aligns anime default promotion, explicit off, and language matching across engines", () => {
      expect(
        resolveAutoSubtitleTrack(tracks, "off", {
          promoteAnimeDefault: true,
          defaultTrackIndex: 1,
        }),
      ).toEqual({ selectedIndex: -1, matchedPreferred: false, promotedDefault: false });

      expect(
        resolveAutoSubtitleTrack(tracks, "", {
          promoteAnimeDefault: true,
          defaultTrackIndex: 1,
        }),
      ).toEqual({ selectedIndex: 1, matchedPreferred: false, promotedDefault: true });

      expect(
        resolveAutoSubtitleTrack(tracks, "", {
          promoteAnimeDefault: false,
          defaultTrackIndex: 1,
        }),
      ).toEqual({ selectedIndex: -1, matchedPreferred: false, promotedDefault: false });

      // Honors requested language even when another track is marked default
      expect(
        resolveAutoSubtitleTrack(tracks, "es", {
          promoteAnimeDefault: true,
          defaultTrackIndex: 1,
        }),
      ).toEqual({ selectedIndex: 2, matchedPreferred: true, promotedDefault: false });

      // Prefers default track when multiple tracks match the requested language
      expect(
        resolveAutoSubtitleTrack(tracks, "en", {
          promoteAnimeDefault: true,
          defaultTrackIndex: 1,
        }),
      ).toEqual({ selectedIndex: 1, matchedPreferred: true, promotedDefault: false });

      // Promotes anime default when preferred language is unavailable, falling back to 0 if no default
      expect(
        resolveAutoSubtitleTrack(tracks, "fr", {
          promoteAnimeDefault: true,
          defaultTrackIndex: 1,
        }),
      ).toEqual({ selectedIndex: 1, matchedPreferred: false, promotedDefault: true });

      expect(
        resolveAutoSubtitleTrack(tracks, "fr", {
          promoteAnimeDefault: true,
          defaultTrackIndex: -1,
        }),
      ).toEqual({ selectedIndex: 0, matchedPreferred: false, promotedDefault: true });
    });

    it("resolves preferred subtitle language without coercing unset values to off", () => {
      expect(resolvePreferredSubLang("off", "en")).toBe("off");
      expect(resolvePreferredSubLang("es", "off")).toBe("es");
      expect(resolvePreferredSubLang(null, "en")).toBe("en");
      expect(resolvePreferredSubLang("  ", "en")).toBe("en");
      expect(resolvePreferredSubLang(null, "")).toBe("");
      expect(resolvePreferredSubLang(undefined, undefined)).toBe("");
    });

    it("matches default subtitle hints by exact label or language", () => {
      expect(findDefaultTrackIndexFromHint(tracks, { label: "English", lang: "en" })).toBe(1);
      expect(findDefaultTrackIndexFromHint(tracks, { lang: "spa" })).toBe(2);
      expect(findDefaultTrackIndexFromHint(tracks, { lang: "fr" })).toBe(-1);
    });
  });

  describe("resolveInitialStartSec", () => {
    it("preserves exact position at >= 0.5s even within the first five seconds when preservePosition is true", () => {
      expect(resolveInitialStartSec(0.5, true)).toBe(0.5);
      expect(resolveInitialStartSec(2.4, true)).toBe(2.4);
      expect(resolveInitialStartSec(4.9, true)).toBe(4.9);
      expect(resolveInitialStartSec(0.49, true)).toBe(0);
      expect(resolveInitialStartSec(0, true)).toBe(0);
    });

    it("keeps the > 5s resume threshold when preservePosition is false or omitted", () => {
      expect(resolveInitialStartSec(0.5, false)).toBe(0);
      expect(resolveInitialStartSec(5, false)).toBe(0);
      expect(resolveInitialStartSec(5.1, false)).toBe(5.1);
      expect(resolveInitialStartSec(42)).toBe(42);
    });
  });

  describe("mergeOfflineAudioTracks", () => {
    it("enriches generic MP4 audio track labels and languages from persisted metadata", () => {
      const raw: NativeAudioTrack[] = [
        { label: "SoundHandler", language: "und", enabled: true },
        { label: "Track 2", language: "", enabled: false },
        { label: "Tamil", language: "tam", enabled: false },
      ];
      const persisted = [
        {
          id: "audio_0",
          lang: "eng",
          name: "English",
          isDefault: true,
          filePath: "",
          streamIndex: 0,
        },
        {
          id: "audio_1",
          lang: "hin",
          name: "Hindi",
          isDefault: false,
          filePath: "",
          streamIndex: 1,
        },
        {
          id: "audio_2",
          lang: "tam",
          name: "Tamil",
          isDefault: false,
          filePath: "",
          streamIndex: 2,
        },
      ];

      const res = mergeOfflineAudioTracks(raw, persisted, "hi", true);
      expect(res.tracks).toEqual([
        { id: 0, name: "English", lang: "eng" },
        { id: 1, name: "Hindi", lang: "hin" },
        { id: 2, name: "Tamil", lang: "tam" },
      ]);
      expect(res.selectedIndex).toBe(1);
      expect(res.matchedPreferred).toBe(true);
    });
  });

  describe("classifyStallTimeout", () => {
    const decodeErrorMessage = "Codec decode failed";
    const mpvSuffix = " or open in mpv.";

    it("returns loading timeout error for native-hls before manifestParsed", () => {
      expect(
        classifyStallTimeout({
          engineKind: "native-hls",
          manifestParsed: false,
          fragLoaded: false,
          lastHlsError: "",
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toBe(
        "Stream timed out while loading. Check your connection, retry, verify your session, or open in mpv.",
      );
    });

    it("returns decode error for native-hls once manifestParsed is true", () => {
      expect(
        classifyStallTimeout({
          engineKind: "native-hls",
          manifestParsed: true,
          fragLoaded: true,
          lastHlsError: "",
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toBe(decodeErrorMessage);
    });

    it("includes hls.js error detail when hls.js times out before fragLoaded", () => {
      expect(
        classifyStallTimeout({
          engineKind: "hls.js",
          manifestParsed: true,
          fragLoaded: false,
          lastHlsError: "fragLoadTimeOut",
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toBe(
        "Stream timed out while loading (fragLoadTimeOut). Check your connection, retry, verify your session, or open in mpv.",
      );
    });
  });

  describe("classifyNativeErrorProbe & isNoTokenError", () => {
    const decodeErrorMessage = "Codec decode failed";
    const mpvSuffix = " or open in mpv.";

    it("routes HTTP 401 and NO_TOKEN bodies to OTP", () => {
      expect(
        classifyNativeErrorProbe({
          status: 401,
          body: "Unauthorized",
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toEqual({ kind: "otp" });

      expect(
        classifyNativeErrorProbe({
          status: 500,
          body: "upstream error: NO_TOKEN",
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toEqual({ kind: "otp" });

      expect(isNoTokenError(new Error("NO_TOKEN"))).toBe(true);
      expect(isNoTokenError("network timeout")).toBe(false);
    });

    it("routes HTTP 403 and 410 to session recovery", () => {
      expect(
        classifyNativeErrorProbe({
          status: 403,
          body: "Forbidden",
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toEqual({ kind: "recover-session" });

      expect(
        classifyNativeErrorProbe({
          status: 410,
          body: "Gone",
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toEqual({ kind: "recover-session" });
    });

    it("classifies media decode/source errors (codes 3 & 4) vs generic interruption", () => {
      expect(
        classifyNativeErrorProbe({
          status: 200,
          body: "",
          mediaErrorCode: 3,
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toEqual({ kind: "fatal", message: decodeErrorMessage });

      expect(
        classifyNativeErrorProbe({
          status: 0,
          body: "",
          mediaErrorCode: 4,
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toEqual({ kind: "fatal", message: decodeErrorMessage });

      expect(
        classifyNativeErrorProbe({
          status: 502,
          body: "Bad Gateway",
          mediaErrorCode: 2,
          decodeErrorMessage,
          mpvSuffix,
        }),
      ).toEqual({
        kind: "fatal",
        message: "Playback interrupted. Retry, verify your session, or open in mpv.",
      });
    });
  });
});

it("restores anime quality by height and falls back to Auto for unavailable levels", () => {
  const levels = [{ height: 480 }, { height: 1080 }, { height: 720 }];
  expect(preferredAnimeLevel(levels, 1080)).toBe(1);
  expect(preferredAnimeLevel(levels, 720)).toBe(2);
  expect(preferredAnimeLevel(levels, 0)).toBe(-1);
  expect(preferredAnimeLevel(levels, 2160)).toBe(-1);
});
