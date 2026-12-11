import { describe, expect, it } from "vitest";
import { DEFAULT_API_CONFIG, type ActivePlaybackTarget, type AppSettings, type WatchProgress } from "@mirror/client";
import {
  buildNativePlayerRequest,
  buildPlayNativeRequest,
  getOfflineHlsPlaybackUrl,
  getPosterGridColumns,
  isRegularWidth,
  isSplitDetailWidth,
  resolveNextEpisodeAfterEnd,
} from "../layout.ts";

const SAMPLE_SETTINGS: AppSettings = {
  playerEngine: "embedded",
  hwAccel: true,
  autoNext: true,
  skipIntro: true,
  defaultAudioLang: "hi",
  defaultSubLang: "en",
  subtitleStyle: { fontSize: 24, color: "#ffffff", bgOpacity: 0.72, bottomOffset: 76 },
  tmdbApiKey: "",
  downloadDir: "",
  smartRecommendations: false,
  personalizeRecommendations: true,
  autoUpdate: false,
  apiConfig: { ...DEFAULT_API_CONFIG },
};

const SAMPLE_TARGET: ActivePlaybackTarget = {
  ott: "nf",
  titleId: "show-1",
  contentId: "ep-1",
  seasonId: "s1",
  title: "Dark",
  epLabel: "S1 E1",
  epTitle: "Secrets",
  poster: "https://cdn.example/poster.jpg",
  backdrop: "https://cdn.example/backdrop.jpg",
  startSec: 123.4,
};

describe("iOS adaptive layout helpers", () => {
  it("switches between iPhone compact layout and iPad regular sidebar layout at 768px and gates on height", () => {
    expect(isRegularWidth(390)).toBe(false);
    expect(isRegularWidth(430)).toBe(false);
    expect(isRegularWidth(767)).toBe(false);
    expect(isRegularWidth(768)).toBe(true);
    expect(isRegularWidth(1024)).toBe(true);
    expect(isRegularWidth(1366)).toBe(true);
    // Landscape Face ID iPhones (812–932×375–430pt) stay compact so sidebar + split pane never clip
    expect(isRegularWidth(844, 390)).toBe(false);
    expect(isRegularWidth(932, 430)).toBe(false);
    // iPad Portrait (768×1024) uses regular sidebar but pushes detail full-screen instead of splitting
    expect(isRegularWidth(768, 1024)).toBe(true);
    expect(isSplitDetailWidth(768, 1024)).toBe(false);
    expect(isSplitDetailWidth(834, 1194)).toBe(false);
    // iPad Landscape (1024×768+) enables side-by-side split detail
    expect(isSplitDetailWidth(1024, 768)).toBe(true);
    expect(isSplitDetailWidth(1366, 1024)).toBe(true);
    expect(isSplitDetailWidth(932, 430)).toBe(false);
  });

  it("computes responsive 16:9 landscape poster grid columns for iPhone, iPad, and split-pane", () => {
    expect(getPosterGridColumns(375)).toBe(2);
    expect(getPosterGridColumns(390)).toBe(2);
    expect(getPosterGridColumns(430)).toBe(2);
    expect(getPosterGridColumns(600)).toBe(3);
    // iPad regular widths subtract the 224pt sidebar so landscape cards stay uncramped
    expect(getPosterGridColumns(768)).toBe(2);
    expect(getPosterGridColumns(834)).toBe(3);
    expect(getPosterGridColumns(1024)).toBe(3);
    expect(getPosterGridColumns(1194)).toBe(4);
    expect(getPosterGridColumns(1366)).toBe(5);
    // Split-pane keeps 2 comfortable columns on iPad landscape
    expect(getPosterGridColumns(1024, true)).toBe(2);
    expect(getPosterGridColumns(1366, true)).toBe(2);
  });

  it("builds offline HLS URL with .m3u8 suffix for AVPlayer", () => {
    expect(getOfflineHlsPlaybackUrl("http://127.0.0.1:41234/", "dl-abc")).toBe(
      "http://127.0.0.1:41234/offline/dl-abc/master.m3u8",
    );
  });

  it("builds native AVPlayer request with resume ms, track preferences, and progress context", () => {
    const req = buildNativePlayerRequest(
      {
        ...SAMPLE_TARGET,
        trackPref: { ott: "nf", titleId: "show-1", audioLang: "de", subLang: "off", subOffsetMs: 0 },
      },
      "http://127.0.0.1:41234/hls/sess-1/master.m3u8",
      "http://127.0.0.1:41234",
      SAMPLE_SETTINGS,
    );

    expect(req.startMs).toBe(123400);
    expect(req.title).toBe("Dark");
    expect(req.subtitle).toBe("S1 E1 — Secrets");
    expect(req.preferredAudioLang).toBe("de");
    expect(req.preferredSubLang).toBe("off");
    expect(req.artworkUrl).toContain("http://127.0.0.1:41234/img?u=");
    expect(req.context?.contentId).toBe("ep-1");
  });

  it("builds PlayNativeRequest for Rust play_native command with offline fallback and track prefs", () => {
    const req = buildPlayNativeRequest(
      {
        ...SAMPLE_TARGET,
        trackPref: { ott: "nf", titleId: "show-1", audioLang: "ja", subLang: "en", subOffsetMs: 0 },
      },
      SAMPLE_SETTINGS,
      "dl-offline-1",
    );
    expect(req).toMatchObject({
      ott: "nf",
      titleId: "show-1",
      contentId: "ep-1",
      seasonId: "s1",
      title: "Dark",
      epLabel: "S1 E1",
      epTitle: "Secrets",
      startMs: 123400,
      offlineDownloadId: "dl-offline-1",
      preferredAudioLang: "ja",
      preferredSubLang: "en",
    });
  });

  it("resolves Up Next episode from explicit queue or persisted continueWatching", () => {
    const withQueue = resolveNextEpisodeAfterEnd(
      {
        ...SAMPLE_TARGET,
        nextEpisode: { contentId: "ep-2", seasonId: "s1", epLabel: "S1 E2", epTitle: "Lies" },
      },
      [],
      new Map([["nf:ep-2", "dl-ep2"]]),
    );
    expect(withQueue?.contentId).toBe("ep-2");
    expect(withQueue?.offlineDownloadId).toBe("dl-ep2");

    const cw: WatchProgress[] = [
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
        positionSec: 2990,
        durationSec: 3000,
        completed: true,
        updatedAt: 999,
        nextContentId: "ep-2",
        nextSeasonId: "s1",
        nextSeasonNum: 1,
        nextEpisodeNum: 2,
        nextEpisodeTitle: "Lies",
        nextStillUrl: "https://cdn.example/ep2.jpg",
      },
    ];
    const fromDb = resolveNextEpisodeAfterEnd(SAMPLE_TARGET, cw);
    expect(fromDb?.contentId).toBe("ep-2");
    expect(fromDb?.epLabel).toBe("S1 E2");
    expect(fromDb?.epTitle).toBe("Lies");
  });
});
