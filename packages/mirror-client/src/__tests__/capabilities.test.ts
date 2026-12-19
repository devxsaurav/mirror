import { describe, expect, it } from "vitest";
import {
  buildOfflinePlaybackTarget,
  canStartDownloads,
  computeDownloadsSummary,
  createMirrorApi,
  DEFAULT_DESKTOP_CAPABILITIES,
  DEFAULT_IOS_CAPABILITIES,
  downloadNeedsOtp,
  getVisibleFeatureFlags,
  isAutoUpdateSupported,
  isCastSupported,
  isFfmpegInstallSupported,
  isMpvSupported,
  isNativePlayerSupported,
  parseEpisodeSortKey,
  pickInitialSeasonId,
  type DownloadRecord,
  type PlayNativeRequest,
  type Season,
  type WatchProgress,
} from "../index.ts";

function makeDownload(overrides: Partial<DownloadRecord> = {}): DownloadRecord {
  return {
    id: "dl-1",
    ott: "nf",
    titleId: "show-1",
    contentId: "ep-1",
    title: "Dark",
    epLabel: "S1 E1",
    poster: "https://cdn.example/poster.jpg",
    quality: "best",
    audioLang: "en",
    status: "completed",
    progress: 100,
    bytesWritten: 250_000_000,
    filePath: "/Documents/Downloads/Dark [dl-1]/master.m3u8",
    fileExists: true,
    error: "",
    createdAt: 100,
    updatedAt: 100,
    ...overrides,
  };
}

describe("platform capabilities and feature hiding", () => {
  it("hides cast, mpv, updater, and ffmpeg banner on iOS while keeping HLS downloads enabled", () => {
    expect(isCastSupported(DEFAULT_IOS_CAPABILITIES)).toBe(false);
    expect(isMpvSupported(DEFAULT_IOS_CAPABILITIES)).toBe(false);
    expect(isAutoUpdateSupported(DEFAULT_IOS_CAPABILITIES)).toBe(false);
    expect(isFfmpegInstallSupported(DEFAULT_IOS_CAPABILITIES)).toBe(false);
    expect(isNativePlayerSupported(DEFAULT_IOS_CAPABILITIES)).toBe(true);

    // iOS downloads work without ffmpeg because downloadMode === "hls-segments"
    expect(canStartDownloads(DEFAULT_IOS_CAPABILITIES, false)).toBe(true);

    const flags = getVisibleFeatureFlags(DEFAULT_IOS_CAPABILITIES, false);
    expect(flags).toEqual({
      showCast: false,
      showMpv: false,
      showUpdater: false,
      showFfmpegBanner: false,
      showNativePlayerControls: true,
    });
  });

  it("enables cast, mpv, updater, and ffmpeg-gated downloads on desktop", () => {
    expect(isCastSupported(DEFAULT_DESKTOP_CAPABILITIES)).toBe(true);
    expect(isMpvSupported(DEFAULT_DESKTOP_CAPABILITIES)).toBe(true);
    expect(isAutoUpdateSupported(DEFAULT_DESKTOP_CAPABILITIES)).toBe(true);
    expect(isFfmpegInstallSupported(DEFAULT_DESKTOP_CAPABILITIES)).toBe(true);
    expect(isNativePlayerSupported(DEFAULT_DESKTOP_CAPABILITIES)).toBe(false);

    expect(canStartDownloads(DEFAULT_DESKTOP_CAPABILITIES, false)).toBe(false);
    expect(canStartDownloads(DEFAULT_DESKTOP_CAPABILITIES, true)).toBe(true);

    expect(getVisibleFeatureFlags(DEFAULT_DESKTOP_CAPABILITIES, false).showFfmpegBanner).toBe(true);
    expect(getVisibleFeatureFlags(DEFAULT_DESKTOP_CAPABILITIES, true).showFfmpegBanner).toBe(false);
  });
});

describe("download helpers", () => {
  it("detects OTP-paused downloads and computes storage summary", () => {
    const completed = makeDownload({ id: "d1", bytesWritten: 100_000 });
    const pausedOtp = makeDownload({
      id: "d2",
      status: "paused",
      fileExists: false,
      bytesWritten: 50_000,
      error: "Session expired · Verify to resume",
    });
    const failedOther = makeDownload({
      id: "d3",
      status: "failed",
      fileExists: false,
      error: "Network timeout",
    });

    expect(downloadNeedsOtp(pausedOtp)).toBe(true);
    expect(downloadNeedsOtp(failedOther)).toBe(false);
    expect(downloadNeedsOtp(completed)).toBe(false);

    const summary = computeDownloadsSummary([completed, pausedOtp, failedOther]);
    expect(summary.otpPausedCount).toBe(1);
    expect(summary.activeQueue.map((d) => d.id)).toEqual(["d2"]);
    expect(summary.playableDownloads.map((d) => d.id)).toEqual(["d1"]);
    expect(summary.totalBytes).toBe(100_000);
  });

  it("chains sibling offline episodes and restores resume position", () => {
    const ep1 = makeDownload({ id: "d1", contentId: "ep-1", epLabel: "S1 E1" });
    const ep2 = makeDownload({ id: "d2", contentId: "ep-2", epLabel: "S1 E2" });
    const progress: WatchProgress[] = [
      {
        ott: "nf",
        contentId: "ep-1",
        titleId: "show-1",
        seasonId: "s1",
        title: "Dark",
        epLabel: "S1 E1",
        epTitle: "Secrets",
        poster: "",
        backdrop: "",
        positionSec: 420,
        durationSec: 3000,
        completed: false,
        updatedAt: 200,
      },
    ];

    expect(parseEpisodeSortKey("S2 · E10")).toEqual([2, 10]);
    const target = buildOfflinePlaybackTarget(ep1, [ep2, ep1], progress);
    expect(target.offlineDownloadId).toBe("d1");
    expect(target.startSec).toBe(420);
    expect(target.nextEpisode).toEqual({
      contentId: "ep-2",
      seasonId: "",
      epLabel: "S1 E2",
      epTitle: "",
    });
  });

  it("propagates offline audio, subtitle, and HLS metadata onto playback targets", () => {
    const mp4 = makeDownload({
      id: "d-mp4",
      filePath: "/Downloads/Dark [d-mp4].mp4",
      audioTracks: [
        { id: "audio_0", lang: "eng", name: "English", isDefault: true, filePath: "", streamIndex: 0 },
        { id: "audio_1", lang: "hin", name: "Hindi", isDefault: false, filePath: "", streamIndex: 1 },
      ],
      subtitleTracks: [
        { id: "sub_0", lang: "en", name: "English", isDefault: true, forced: false, filePath: "sub_0.vtt" },
      ],
    });
    const target = buildOfflinePlaybackTarget(mp4, [mp4], []);
    expect(target.offlineIsHls).toBe(false);
    expect(target.offlineAudioTracks).toHaveLength(2);
    expect(target.offlineSubtitleTracks).toHaveLength(1);

    const hls = makeDownload({ id: "d-hls", filePath: "/Downloads/Dark/master.m3u8" });
    expect(buildOfflinePlaybackTarget(hls, [hls], []).offlineIsHls).toBe(true);
  });

  it("never flags anime downloads for OTP verification and chains siblings per sub/dub edition", () => {
    const anime403 = makeDownload({
      id: "a-403",
      ott: "anime",
      titleId: "21",
      contentId: "21:sub:1",
      status: "failed",
      fileExists: false,
      error: "Source rejected download (HTTP 403)",
    });
    expect(downloadNeedsOtp(anime403)).toBe(false);
    expect(computeDownloadsSummary([anime403]).otpPausedCount).toBe(0);

    const sub1 = makeDownload({
      id: "a-sub-1",
      ott: "anime",
      titleId: "21",
      contentId: "21:sub:1",
      epLabel: "S1 E1",
      audioLang: "sub",
    });
    const dub1 = makeDownload({
      id: "a-dub-1",
      ott: "anime",
      titleId: "21",
      contentId: "21:dub:1",
      epLabel: "S1 E1",
      audioLang: "dub",
    });
    const sub2 = makeDownload({
      id: "a-sub-2",
      ott: "anime",
      titleId: "21",
      contentId: "21:sub:2",
      epLabel: "S1 E2",
      audioLang: "sub",
    });

    const target = buildOfflinePlaybackTarget(sub1, [sub1, dub1, sub2], []);
    expect(target.seasonId).toBe("21:sub");
    expect(target.offlineDownloadId).toBe("a-sub-1");
    expect(target.nextEpisode).toEqual({
      contentId: "21:sub:2",
      seasonId: "21:sub",
      epLabel: "S1 E2",
      epTitle: "",
    });
    expect(buildOfflinePlaybackTarget(dub1, [sub1, dub1, sub2], []).nextEpisode).toBeUndefined();
  });

  it("picks initial season using Up Next season when last episode completed", () => {
    const seasons: Season[] = [
      { id: "s1", number: 1, label: "Season 1", episodes: 8 },
      { id: "s2", number: 2, label: "Season 2", episodes: 8 },
    ];
    const progress: Record<string, WatchProgress> = {
      ep8: {
        ott: "nf",
        contentId: "ep8",
        titleId: "show-1",
        seasonId: "s1",
        title: "Dark",
        epLabel: "S1 E8",
        epTitle: "Finale",
        poster: "",
        backdrop: "",
        positionSec: 2950,
        durationSec: 3000,
        completed: true,
        updatedAt: 500,
        nextContentId: "ep9",
        nextSeasonId: "s2",
        nextSeasonNum: 2,
        nextEpisodeNum: 1,
      },
    };
    expect(pickInitialSeasonId(seasons, progress, "s1")).toBe("s2");
  });

  it("invokes play_native with PlayNativeRequest payload", async () => {
    const calls: Array<{ command: string; args?: Record<string, unknown> }> = [];
    const api = createMirrorApi({
      invoke: async <T,>(command: string, args?: Record<string, unknown>) => {
        calls.push({ command, args });
        return undefined as T;
      },
      listen: async () => () => {},
    });

    const req: PlayNativeRequest = {
      ott: "nf",
      titleId: "show-1",
      contentId: "ep-1",
      seasonId: "s1",
      title: "Dark",
      epLabel: "S1 E1",
      epTitle: "Secrets",
      startMs: 12000,
    };
    await api.playNative(req);
    expect(calls).toEqual([{ command: "play_native", args: { req } }]);
  });
});
