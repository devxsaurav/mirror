import { describe, expect, it, vi } from "vitest";
import { createMirrorApi, type MirrorTransport } from "../bridge.ts";
import {
  buildContinueWatchingTarget,
  formatUpNextEpLabel,
  hasUpNextEpisode,
  isWatchProgressCompleted,
  parseEpisodeLabelNumbers,
} from "../resume.ts";
import type { WatchProgress } from "../types.ts";

function sampleEpisodeProgress(overrides: Partial<WatchProgress> = {}): WatchProgress {
  return {
    ott: "nf",
    contentId: "s1_e8",
    titleId: "show1",
    seasonId: "s1",
    title: "Dark",
    epLabel: "S1 E8",
    epTitle: "Finale",
    poster: "poster.jpg",
    backdrop: "backdrop.jpg",
    positionSec: 2650,
    durationSec: 2700,
    positionMs: 2_650_000,
    durationMs: 2_700_000,
    completed: true,
    updatedAt: 1000,
    ...overrides,
  };
}

describe("resume helpers & bridge commands", () => {
  it("parses season and episode numbers from episode labels", () => {
    expect(parseEpisodeLabelNumbers("S2 E1")).toEqual({ seasonNum: 2, episodeNum: 1 });
    expect(parseEpisodeLabelNumbers("S2 · E6")).toEqual({ seasonNum: 2, episodeNum: 6 });
    expect(parseEpisodeLabelNumbers("S01E03")).toEqual({ seasonNum: 1, episodeNum: 3 });
    expect(parseEpisodeLabelNumbers("")).toEqual({ seasonNum: 0, episodeNum: 0 });
  });

  it("detects Up Next episodes and builds the next-episode playback target", () => {
    const upNextItem = sampleEpisodeProgress({
      nextContentId: "s2_e1",
      nextSeasonId: "s2",
      nextSeasonNum: 2,
      nextEpisodeNum: 1,
      nextEpisodeTitle: "Beginnings",
      nextStillUrl: "s2_e1.jpg",
      seriesFinished: false,
    });

    expect(isWatchProgressCompleted(upNextItem)).toBe(true);
    expect(hasUpNextEpisode(upNextItem)).toBe(true);
    expect(formatUpNextEpLabel(upNextItem)).toBe("S2 E1");

    const target = buildContinueWatchingTarget(upNextItem);
    expect(target.contentId).toBe("s2_e1");
    expect(target.seasonId).toBe("s2");
    expect(target.epLabel).toBe("S2 E1");
    expect(target.epTitle).toBe("Beginnings");
    expect(target.backdrop).toBe("s2_e1.jpg");
    expect(target.startSec).toBe(0);
  });

  it("resumes in-progress episodes at saved position and hides Up Next when seriesFinished", () => {
    const mid = sampleEpisodeProgress({
      positionSec: 600,
      positionMs: 600_000,
      completed: false,
    });
    expect(isWatchProgressCompleted(mid)).toBe(false);
    expect(hasUpNextEpisode(mid)).toBe(false);
    const midTarget = buildContinueWatchingTarget(mid);
    expect(midTarget.contentId).toBe("s1_e8");
    expect(midTarget.startSec).toBe(600);

    const finished = sampleEpisodeProgress({
      nextContentId: "s2_e1",
      seriesFinished: true,
    });
    expect(hasUpNextEpisode(finished)).toBe(false);
  });

  it("invokes resolve_resume_target and resolve_series_primary_cta through MirrorApi", async () => {
    const invoke = vi.fn(async (cmd: string, _args?: Record<string, unknown>) => {
      if (cmd === "resolve_resume_target") {
        return {
          contentId: "s1_e1",
          seasonId: "s1",
          seasonNum: 1,
          episodeNum: 1,
          episodeTitle: "Secrets",
          stillUrl: "s1_e1.jpg",
          startPositionMs: 900_000,
        };
      }
      if (cmd === "resolve_series_primary_cta") {
        return {
          label: "Play S2 · E1",
          contentId: "s2_e1",
          seasonId: "s2",
          seasonNum: 2,
          episodeNum: 1,
          episodeTitle: "Beginnings",
          stillUrl: "s2_e1.jpg",
          startPositionMs: 0,
        };
      }
      throw new Error(`Unexpected: ${cmd}`);
    });
    const transport: MirrorTransport = {
      invoke: <T>(cmd: string, args?: Record<string, unknown>) =>
        invoke(cmd, args) as Promise<T>,
      listen: async () => () => {},
    };
    const api = createMirrorApi(transport);

    const resolved = await api.resolveResumeTarget({
      ott: "nf",
      titleId: "show1",
      intentTarget: {
        contentId: "s1_e1",
        seasonId: "s1",
        seasonNum: 1,
        episodeNum: 1,
        episodeTitle: "Secrets",
        stillUrl: "",
        startPositionMs: 300_000,
        isSeries: true,
      },
    });
    expect(resolved.startPositionMs).toBe(900_000);
    expect(invoke).toHaveBeenCalledWith("resolve_resume_target", expect.any(Object));

    const cta = await api.resolveSeriesPrimaryCta({
      ott: "nf",
      titleId: "show1",
      selectedSeason: null,
      episodes: [],
      defaultStillUrl: "",
    });
    expect(cta?.label).toBe("Play S2 · E1");
    expect(invoke).toHaveBeenCalledWith("resolve_series_primary_cta", expect.any(Object));
  });
});
