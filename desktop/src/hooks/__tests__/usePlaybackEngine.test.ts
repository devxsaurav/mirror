import { describe, expect, it } from "vitest";
import {
  classifyNativeErrorProbe,
  classifyStallTimeout,
  EXTERNAL_SUBTITLE_TRACK_LABEL,
  isNoTokenError,
  mapNativeAudioTracks,
  mapNativeTextTracks,
  mergeOfflineAudioTracks,
  shouldLockNativeAutoSelect,
  type NativeAudioTrack,
  type NativeTextTrackLike,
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
