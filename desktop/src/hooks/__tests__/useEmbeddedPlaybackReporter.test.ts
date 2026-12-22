import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("../../discord", () => ({
  reportPlayback: vi.fn(),
}));

import {
  buildEmbeddedSourceKey,
  BUFFERING_GRACE_MS,
  createEmbeddedPlaybackReporter,
  DRIFT_SAMPLE_INTERVAL_MS,
  type EmbeddedPlaybackPayload,
  type VideoElementLike,
} from "../useEmbeddedPlaybackReporter";

class FakeVideoElement implements VideoElementLike {
  currentTime = 0;
  duration = 1200;
  playbackRate = 1;
  paused = true;
  ended = false;
  readyState = 4;

  private listeners = new Map<string, Set<EventListener>>();

  addEventListener(type: string, listener: EventListener) {
    let set = this.listeners.get(type);
    if (!set) {
      set = new Set();
      this.listeners.set(type, set);
    }
    set.add(listener);
  }

  removeEventListener(type: string, listener: EventListener) {
    this.listeners.get(type)?.delete(listener);
  }

  dispatch(type: string) {
    const set = this.listeners.get(type);
    if (!set) return;
    const ev = { type } as Event;
    for (const fn of Array.from(set)) {
      fn(ev);
    }
  }

  listenerCount(type: string): number {
    return this.listeners.get(type)?.size ?? 0;
  }
}

const BASE_META = {
  title: "Frieren",
  epLabel: "E1",
  epTitle: "The Journey's End",
  poster: "https://img.example/frieren.jpg",
  contentId: "154587:sub:1",
  animeAudio: "sub" as const,
};

describe("useEmbeddedPlaybackReporter", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("does not emit before actual playing event", () => {
    const report = vi.fn<
      (source: "embedded", payload: EmbeddedPlaybackPayload | null) => void
    >();
    const video = new FakeVideoElement();
    const reporter = createEmbeddedPlaybackReporter({ report });

    reporter.setSource("anime|154587:sub:1||s1|sub", BASE_META);
    reporter.attach(video);

    video.playbackRate = 1.25;
    video.dispatch("ratechange");
    video.dispatch("waiting");
    video.dispatch("pause");
    video.dispatch("seeked");
    vi.advanceTimersByTime(DRIFT_SAMPLE_INTERVAL_MS * 2);

    expect(report).not.toHaveBeenCalled();

    video.paused = false;
    video.currentTime = 12.5;
    video.dispatch("playing");

    expect(report).toHaveBeenCalledTimes(1);
    expect(report).toHaveBeenLastCalledWith("embedded", {
      title: "Frieren",
      epLabel: "E1",
      epTitle: "The Journey's End",
      poster: "https://img.example/frieren.jpg",
      contentId: "154587:sub:1",
      positionSec: 12.5,
      durationSec: 1200,
      speed: 1.25,
      paused: false,
      buffering: false,
      animeAudio: "sub",
    });
  });

  it("omits animeAudio for non-anime playback", () => {
    const report = vi.fn();
    const video = new FakeVideoElement();
    const reporter = createEmbeddedPlaybackReporter({ report });

    reporter.setSource("nf|show-1||s1|", {
      title: "Dark",
      epLabel: "S1 E1",
      epTitle: "Secrets",
      poster: "https://img.example/dark.jpg",
      contentId: "show-1",
      animeAudio: null,
    });
    reporter.attach(video);
    video.paused = false;
    video.dispatch("playing");

    const payload = report.mock.calls[0][1] as EmbeddedPlaybackPayload;
    expect("animeAudio" in payload).toBe(false);
  });

  it("handles pause, seek, ratechange, and resume accurately", () => {
    const report = vi.fn();
    const video = new FakeVideoElement();
    const reporter = createEmbeddedPlaybackReporter({ report });

    reporter.setSource("anime|154587:dub:2||s1|dub", {
      ...BASE_META,
      contentId: "154587:dub:2",
      animeAudio: "dub",
    });
    reporter.attach(video);

    video.paused = false;
    video.currentTime = 30;
    video.dispatch("playing");

    video.paused = true;
    video.currentTime = 45;
    video.dispatch("pause");
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      positionSec: 45,
      paused: true,
      buffering: false,
      animeAudio: "dub",
    }));

    // No drift samples while paused
    vi.advanceTimersByTime(DRIFT_SAMPLE_INTERVAL_MS * 2);
    expect(report).toHaveBeenCalledTimes(2);

    // Seek while paused updates timestamp immediately
    video.currentTime = 120;
    video.dispatch("seeked");
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      positionSec: 120,
      paused: true,
      buffering: false,
    }));

    // Rate change updates speed immediately
    video.playbackRate = 1.5;
    video.dispatch("ratechange");
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      positionSec: 120,
      speed: 1.5,
      paused: true,
    }));

    // Resume emits playing with updated speed
    video.paused = false;
    video.dispatch("playing");
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      positionSec: 120,
      speed: 1.5,
      paused: false,
      buffering: false,
    }));

    // Seek while playing updates immediately
    video.currentTime = 300;
    video.dispatch("seeked");
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      positionSec: 300,
      speed: 1.5,
      paused: false,
      buffering: false,
    }));
  });

  it("suspends buffering only after grace and resumes on recovery", () => {
    const report = vi.fn();
    const video = new FakeVideoElement();
    const reporter = createEmbeddedPlaybackReporter({ report });

    reporter.setSource("anime|154587:sub:1||s1|sub", BASE_META);
    reporter.attach(video);

    video.paused = false;
    video.currentTime = 50;
    video.dispatch("playing");
    expect(report).toHaveBeenCalledTimes(1);

    // Short hiccup recovers before grace — no buffering emitted
    video.dispatch("waiting");
    vi.advanceTimersByTime(BUFFERING_GRACE_MS - 100);
    video.dispatch("canplay");
    vi.advanceTimersByTime(1000);
    expect(report).toHaveBeenCalledTimes(1);

    // Prolonged stall emits buffering: true after grace; duplicate waiting doesn't reset timer
    video.dispatch("waiting");
    vi.advanceTimersByTime(2500);
    video.dispatch("waiting");
    vi.advanceTimersByTime(2500);
    expect(report).toHaveBeenCalledTimes(2);
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      positionSec: 50,
      paused: false,
      buffering: true,
    }));

    // No drift samples while stalled-buffering
    vi.advanceTimersByTime(DRIFT_SAMPLE_INTERVAL_MS * 2);
    expect(report).toHaveBeenCalledTimes(2);

    // Recovery via timeupdate advance clears buffering even without playing event
    video.currentTime = 51;
    video.dispatch("timeupdate");
    expect(report).toHaveBeenCalledTimes(3);
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      positionSec: 51,
      paused: false,
      buffering: false,
    }));

    // Drift sampling resumes after recovery
    video.currentTime = 66;
    vi.advanceTimersByTime(DRIFT_SAMPLE_INTERVAL_MS);
    expect(report).toHaveBeenCalledTimes(4);
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      positionSec: 66,
      paused: false,
      buffering: false,
    }));
  });

  it("emits periodic drift samples while actively playing", () => {
    const report = vi.fn();
    const video = new FakeVideoElement();
    const reporter = createEmbeddedPlaybackReporter({ report });

    reporter.setSource("nf|1||s1|", { ...BASE_META, animeAudio: null });
    reporter.attach(video);

    video.paused = false;
    video.currentTime = 10;
    video.dispatch("playing");

    video.currentTime = 25;
    vi.advanceTimersByTime(DRIFT_SAMPLE_INTERVAL_MS);
    expect(report).toHaveBeenCalledTimes(2);
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      positionSec: 25,
      paused: false,
      buffering: false,
    }));
  });

  it("clears on ended without spurious paused flicker", () => {
    const report = vi.fn();
    const video = new FakeVideoElement();
    const reporter = createEmbeddedPlaybackReporter({ report });

    reporter.setSource("nf|1||s1|", { ...BASE_META, animeAudio: null });
    reporter.attach(video);

    video.paused = false;
    video.currentTime = 100;
    video.dispatch("playing");

    // Browsers fire pause -> ended with video.ended === true
    video.paused = true;
    video.ended = true;
    video.currentTime = 1200;
    video.dispatch("pause");
    video.dispatch("ended");

    expect(report).toHaveBeenCalledTimes(2);
    expect(report).toHaveBeenLastCalledWith("embedded", null);
  });

  it("clears on error and blocks playing while streamError is active", () => {
    const report = vi.fn();
    const video = new FakeVideoElement();
    const reporter = createEmbeddedPlaybackReporter({ report });

    reporter.setSource("nf|1||s1|", { ...BASE_META, animeAudio: null });
    reporter.attach(video);

    video.paused = false;
    video.dispatch("playing");
    expect(report).toHaveBeenCalledTimes(1);

    reporter.setError(true);
    expect(report).toHaveBeenLastCalledWith("embedded", null);

    video.dispatch("playing");
    expect(report).toHaveBeenCalledTimes(2);

    reporter.setError(false);
    video.dispatch("playing");
    expect(report).toHaveBeenCalledTimes(3);
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      paused: false,
      buffering: false,
    }));

    video.dispatch("error");
    expect(report).toHaveBeenLastCalledWith("embedded", null);
  });

  it("handles autoNext source transitions by clearing and waiting for next playing", () => {
    const report = vi.fn();
    const video = new FakeVideoElement();
    const reporter = createEmbeddedPlaybackReporter({ report });

    const ep1Key = buildEmbeddedSourceKey(
      { ott: "anime", contentId: "154587:sub:1" },
      "sess-1",
      "sub",
    );
    const ep2Key = buildEmbeddedSourceKey(
      { ott: "anime", contentId: "154587:sub:2" },
      "sess-2",
      "sub",
    );

    reporter.setSource(ep1Key, BASE_META);
    reporter.attach(video);

    video.paused = false;
    video.currentTime = 1190;
    video.dispatch("playing");
    expect(report).toHaveBeenCalledTimes(1);

    // autoNext advances target before or after ended
    reporter.setSource(ep2Key, {
      ...BASE_META,
      contentId: "154587:sub:2",
      epLabel: "E2",
      epTitle: "It Didn't Have to Be Magic",
    });
    expect(report).toHaveBeenLastCalledWith("embedded", null);

    // Drift timer stopped and waiting for new episode's playing
    vi.advanceTimersByTime(DRIFT_SAMPLE_INTERVAL_MS * 2);
    expect(report).toHaveBeenCalledTimes(2);

    video.currentTime = 1;
    video.dispatch("playing");
    expect(report).toHaveBeenLastCalledWith("embedded", expect.objectContaining({
      contentId: "154587:sub:2",
      epLabel: "E2",
      epTitle: "It Didn't Have to Be Magic",
      positionSec: 1,
      paused: false,
    }));
  });

  it("handles offline playback without a session and clears on offline error or unmount", () => {
    const report = vi.fn();
    const video = new FakeVideoElement();
    const reporter = createEmbeddedPlaybackReporter({ report });

    const offlineKey = buildEmbeddedSourceKey(
      { ott: "nf", contentId: "movie-9", offlineDownloadId: "dl-123" },
      null,
      null,
    );
    reporter.setSource(offlineKey, {
      title: "Offline Movie",
      epLabel: "",
      epTitle: "",
      poster: "",
      contentId: "movie-9",
      animeAudio: null,
    });
    reporter.attach(video);

    video.paused = false;
    video.duration = 5400;
    video.currentTime = 5500; // clamps to duration
    video.playbackRate = 0; // falls back to 1
    video.dispatch("playing");

    expect(report).toHaveBeenLastCalledWith("embedded", {
      title: "Offline Movie",
      epLabel: "",
      epTitle: "",
      poster: "",
      contentId: "movie-9",
      positionSec: 5400,
      durationSec: 5400,
      speed: 1,
      paused: false,
      buffering: false,
    });

    reporter.destroy();
    expect(report).toHaveBeenLastCalledWith("embedded", null);
    expect(video.listenerCount("playing")).toBe(0);
    expect(video.listenerCount("pause")).toBe(0);
  });
});
