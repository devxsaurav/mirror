import { afterEach, describe, expect, it, vi } from "vitest";
import { invoke } from "@tauri-apps/api/core";
import {
  buildActivity,
  mirrorIcon,
  defaults,
  reportPlayback,
  startDiscord,
  tvPlayback,
  useDiscord,
  type Playback,
} from "./discord";

import type { CastSnapshot } from "./types";

vi.mock("@tauri-apps/api/core", () => ({ invoke: vi.fn(async () => "connected") }));
vi.mock("@tauri-apps/api/event", () => ({ listen: vi.fn(async () => () => {}) }));

const playing: Playback = {
  contentId: "hidden-id",
  title: "A Series",
  epLabel: "S2 E3",
  epTitle: "Surprise",
  poster: "https://imgcdn.kim/poster/341/1.jpg",
  positionSec: 120,
  durationSec: 900,
  speed: 1,
  paused: false,
  buffering: false,
  animeAudio: "dub",
};
const full = { ...defaults, enabled: true };
const current = () => useDiscord.getState();
let stop: (() => void) | undefined;

afterEach(() => {
  stop?.();
  stop = undefined;
  vi.useRealTimers();
  vi.clearAllMocks();
  useDiscord.setState(useDiscord.getInitialState());
});

describe("Discord activity", () => {
  it("shares nothing by default and hides every title hint in minimal mode", () => {
    expect(buildActivity(playing, defaults, 1000)).toBeNull();
    expect(buildActivity(playing, { ...full, mode: "minimal" }, 1000)).toEqual({
      type: 3,
      assets: { large_image: mirrorIcon, large_text: "Mirror" },
    });
  });

  it("uses a safe subset of metadata, avoids spoilers and handles 1.5x resumes", () => {
    const activity = buildActivity(
      { ...playing, speed: 1.5 },
      { ...full, spoilerFree: true, animeAudio: true },
      1000,
    );
    expect(activity).toMatchObject({
      type: 3,
      details: playing.title,
      state: "S2 E3 · DUB",
      timestamps: { start: 920, end: 1520 },
      assets: {
        large_image: playing.poster,
        large_text: playing.title,
        small_image: mirrorIcon,
        small_text: "Mirror",
      },
    });
    expect(activity?.buttons).toHaveLength(2);
    expect(activity?.buttons?.[1]).toEqual({
      label: "Get Mirror",
      url: "https://devxsaurav.github.io/mirror/#downloads",
    });
    expect(JSON.stringify(activity)).not.toMatch(/hidden-id|Surprise/);
  });

  it("keeps the total duration stable on fractional clock ticks and changes of speed", () => {
    const stamps = buildActivity(
      { ...playing, durationSec: 30, positionSec: 10, speed: 2 },
      full,
      1000.9,
    )?.timestamps;
    expect(stamps).toEqual({ start: 995, end: 1010 });
  });

  it("keeps long international titles without sending oversized button URLs", () => {
    const activity = buildActivity({ ...playing, title: "映画".repeat(80) }, full, 1000);
    expect(activity?.details).toHaveLength(128);
    expect(activity?.buttons?.map((b) => b.label)).toEqual(["Get Mirror"]);
  });

  it.each([
    "file:///secret.jpg",
    "http://localhost/offline/1",
    "https://imgcdn.kim/poster/1.jpg?token=secret",
    "https://imgcdn.kim@evil.example/poster.jpg",
    "https://evil.example/1.jpg",
    "https://imgcdn.kim/newtv/a.m3u8",
  ])("rejects unsafe artwork %s", (poster) => {
    expect(buildActivity({ ...playing, poster }, full, 1000)?.assets.large_image).toBe(mirrorIcon);
  });

  it("honours individual visibility controls and omits unknown timers", () => {
    const movie = { ...playing, epLabel: "", epTitle: "", durationSec: Infinity };
    expect(buildActivity(movie, { ...full, buttons: false, artwork: false }, 1000)).toEqual({
      type: 3,
      details: playing.title,
      assets: { large_image: mirrorIcon, large_text: "Mirror" },
    });
    expect(
      buildActivity({ ...playing, paused: true }, { ...full, showPaused: false }, 1000),
    ).toBeNull();
    expect(buildActivity({ ...playing, buffering: true }, full, 1000)?.timestamps).toBeUndefined();
  });

  it("deduplicates steady playback, corrects seeks and clears on privacy, stop and pause expiry", () => {
    vi.useFakeTimers();
    vi.setSystemTime(1000000);
    stop = startDiscord();
    current().update(full);
    reportPlayback("embedded", playing);
    expect(current().preview?.timestamps?.start).toBe(880);
    vi.mocked(invoke).mockClear();
    vi.advanceTimersByTime(5000);
    reportPlayback("embedded", { ...playing, positionSec: 125 });
    expect(invoke).not.toHaveBeenCalled();
    reportPlayback("embedded", { ...playing, positionSec: 305 });
    expect(current().preview?.timestamps?.start).toBe(700);
    current().setPrivateSession(true);
    expect(invoke).toHaveBeenLastCalledWith("discord_sync", {
      enabled: true,
      clientId: null,
      activity: null,
    });
    current().setPrivateSession(false);
    reportPlayback("embedded", { ...playing, paused: true });
    expect(current().preview?.timestamps).toBeUndefined();
    vi.advanceTimersByTime(300000);
    expect(current().preview).toBeNull();
    reportPlayback("embedded", { ...playing, contentId: "next", epLabel: "S2 E4" });
    expect(current().preview?.state).toContain("S2 E4");
    reportPlayback("embedded", null);
    expect(current().preview).toBeNull();
  });

  it("expires a lost mpv connection and stops sending after shutdown", () => {
    vi.useFakeTimers();
    stop = startDiscord();
    current().update(full);
    reportPlayback("mpv", playing);
    expect(current().preview?.details).toBe(playing.title);
    vi.advanceTimersByTime(20000);
    expect(current().preview).toBeNull();
    stop();
    stop = undefined;
    expect(invoke).toHaveBeenLastCalledWith("discord_sync", {
      enabled: false,
      clientId: null,
      activity: null,
    });
    expect(vi.getTimerCount()).toBe(0);
  });

  it("shares the paired TV only when asked, after anything playing on this computer", () => {
    const snapshot = {
      activeTv: { deviceId: "tv" },
      reachable: true,
      status: {
        state: "playing",
        ott: "nf",
        contentId: "hidden-id",
        seasonId: "",
        title: "TV Show",
        episodeLabel: "S1 E2",
        episodeTitle: "Pilot",
        poster: playing.poster,
        positionMs: 60_000,
        durationMs: 600_000,
      },
    } as unknown as CastSnapshot;
    const tv = tvPlayback(snapshot);
    expect(tv).toMatchObject({ title: "TV Show", epLabel: "S1 E2", positionSec: 60 });
    expect(tvPlayback({ ...snapshot, reachable: false })).toBeNull();
    expect(tvPlayback({ ...snapshot, activeTv: null })).toBeNull();
    expect(
      tvPlayback({ ...snapshot, status: { ...snapshot.status, state: "idle" } }),
    ).toBeNull();

    stop = startDiscord();
    current().update(full);
    reportPlayback("tv", tv);
    expect(current().preview).toBeNull();
    current().update({ tv: true });
    expect(current().preview?.details).toBe("TV Show");
    reportPlayback("embedded", playing);
    expect(current().preview?.details).toBe(playing.title);
    reportPlayback("embedded", null);
    expect(current().preview?.details).toBe("TV Show");
    current().setPrivateSession(true);
    expect(current().preview).toBeNull();
  });
});
