import { describe, expect, it, vi } from "vitest";
import type { ActivePlaybackTarget, WatchProgress } from "@mirror/client";
import {
  createWidgetActionDeduper,
  executeWidgetAction,
  parseWidgetActionEnvelope,
  type WidgetActionHandlers,
} from "../widgetActions.ts";
import type { MobileTab } from "../layout.ts";

function makeProgress(overrides: Partial<WatchProgress> = {}): WatchProgress {
  return {
    ott: "nf",
    contentId: "ep-1",
    titleId: "show-1",
    seasonId: "s1",
    title: "Dark",
    epLabel: "S1 E1",
    epTitle: "Secrets",
    poster: "https://cdn.example/poster.jpg",
    backdrop: "https://cdn.example/backdrop.jpg",
    positionSec: 600,
    durationSec: 3000,
    completed: false,
    updatedAt: 1000,
    ...overrides,
  };
}

function makeHandlers(overrides: Partial<WidgetActionHandlers> = {}) {
  let activeTab: MobileTab = "home";
  const launched: ActivePlaybackTarget[] = [];
  const handlers: WidgetActionHandlers = {
    isRegular: () => false,
    getActiveTab: () => activeTab,
    setActiveTab: vi.fn((tab: MobileTab) => {
      activeTab = tab;
    }),
    openDetail: vi.fn(),
    closeDetail: vi.fn(),
    getContinueWatching: () => [],
    refreshLibrary: vi.fn(async () => {}),
    launchNativePlayback: vi.fn(async (target) => {
      launched.push(target);
    }),
    playHeroNow: vi.fn(async () => {}),
    ...overrides,
  };
  return { handlers, launched, getTab: () => activeTab };
}

describe("iOS widget deep-link actions", () => {
  it("parses valid widget action envelopes and rejects malformed payloads", () => {
    expect(
      parseWidgetActionEnvelope({ id: 1, action: { kind: "openTab", tab: "DOWNLOADS" } }),
    ).toEqual({
      id: 1,
      action: { kind: "openTab", tab: "downloads" },
    });

    expect(
      parseWidgetActionEnvelope({ id: 5, action: { kind: "openTab", tab: "EXPLORE" } }),
    ).toEqual({
      id: 5,
      action: { kind: "openTab", tab: "explore" },
    });

    expect(
      parseWidgetActionEnvelope({
        id: 2,
        action: { kind: "openDetail", ott: "NF", titleId: " 80100172 " },
      }),
    ).toEqual({
      id: 2,
      action: { kind: "openDetail", ott: "nf", titleId: "80100172" },
    });

    expect(
      parseWidgetActionEnvelope({
        id: 3,
        action: { kind: "resumeItem", ott: "pv", titleId: "show-2" },
      }),
    ).toEqual({
      id: 3,
      action: { kind: "resumeItem", ott: "pv", titleId: "show-2" },
    });

    expect(parseWidgetActionEnvelope({ id: 4, action: { kind: "resumeLatest" } })).toEqual({
      id: 4,
      action: { kind: "resumeLatest" },
    });

    for (const invalid of [
      null,
      undefined,
      {},
      { id: 0, action: { kind: "resumeLatest" } },
      { id: -5, action: { kind: "resumeLatest" } },
      { id: 1, action: { kind: "openTab", tab: "invalid" } },
      { id: 1, action: { kind: "openDetail", ott: "hbo", titleId: "1" } },
      { id: 1, action: { kind: "openDetail", ott: "nf", titleId: "   " } },
      { id: 1, action: { kind: "resumeItem", ott: "hs", titleId: "" } },
      { id: 1, action: { kind: "unknown" } },
    ]) {
      expect(parseWidgetActionEnvelope(invalid)).toBeNull();
    }
  });

  it("deduplicates cold-start and warm-start widget actions by envelope ID", () => {
    const deduper = createWidgetActionDeduper(3);
    expect(deduper.claim(10)).toBe(true);
    expect(deduper.claim(10)).toBe(false);
    expect(deduper.hasSeen(10)).toBe(true);
    expect(deduper.claim(11)).toBe(true);
    expect(deduper.claim(0)).toBe(false);
    expect(deduper.claim(-1)).toBe(false);
  });

  it("handles openTab by switching tab and closing detail only on compact width", async () => {
    const compact = makeHandlers({ isRegular: () => false });
    await executeWidgetAction({ kind: "openTab", tab: "search" }, compact.handlers);
    expect(compact.handlers.setActiveTab).toHaveBeenCalledWith("search");
    expect(compact.handlers.closeDetail).toHaveBeenCalledTimes(1);

    const regular = makeHandlers({ isRegular: () => true });
    await executeWidgetAction({ kind: "openTab", tab: "downloads" }, regular.handlers);
    expect(regular.handlers.setActiveTab).toHaveBeenCalledWith("downloads");
    expect(regular.handlers.closeDetail).not.toHaveBeenCalled();

    await executeWidgetAction({ kind: "openTab", tab: "explore" }, compact.handlers);
    expect(compact.handlers.setActiveTab).toHaveBeenCalledWith("explore");
    expect(compact.handlers.closeDetail).toHaveBeenCalledTimes(2);
  });

  it("handles openDetail by returning to home tab when needed and opening detail", async () => {
    const { handlers } = makeHandlers({ getActiveTab: () => "settings" });
    await executeWidgetAction(
      { kind: "openDetail", ott: "hs", titleId: "9988" },
      handlers,
    );
    expect(handlers.setActiveTab).toHaveBeenCalledWith("home");
    expect(handlers.openDetail).toHaveBeenCalledWith("hs", "9988");
  });

  it("handles resumeItem from memory, after library refresh, and via hero playback fallback", async () => {
    // 1. Direct match in continueWatching
    const item = makeProgress({ ott: "nf", titleId: "show-1", contentId: "ep-1" });
    const direct = makeHandlers({ getContinueWatching: () => [item] });
    await executeWidgetAction(
      { kind: "resumeItem", ott: "nf", titleId: "show-1" },
      direct.handlers,
    );
    expect(direct.handlers.refreshLibrary).not.toHaveBeenCalled();
    expect(direct.launched).toHaveLength(1);
    expect(direct.launched[0]?.contentId).toBe("ep-1");

    // 2. Missing initially -> refreshes library -> matches and launches Up Next target
    let refreshedList: WatchProgress[] = [];
    const upNext = makeProgress({
      ott: "pv",
      titleId: "show-2",
      contentId: "ep-1",
      completed: true,
      positionSec: 2990,
      durationSec: 3000,
      nextContentId: "ep-2",
      nextSeasonId: "s1",
      nextSeasonNum: 1,
      nextEpisodeNum: 2,
      nextEpisodeTitle: "Lies",
    });
    const afterRefresh = makeHandlers({
      getContinueWatching: () => refreshedList,
      refreshLibrary: vi.fn(async () => {
        refreshedList = [upNext];
      }),
    });
    await executeWidgetAction(
      { kind: "resumeItem", ott: "pv", titleId: "show-2" },
      afterRefresh.handlers,
    );
    expect(afterRefresh.handlers.refreshLibrary).toHaveBeenCalledTimes(1);
    expect(afterRefresh.launched).toHaveLength(1);
    expect(afterRefresh.launched[0]?.contentId).toBe("ep-2");
    expect(afterRefresh.handlers.playHeroNow).not.toHaveBeenCalled();

    // 3. Not in continueWatching even after refresh -> falls back to playHeroNow
    const fallback = makeHandlers();
    await executeWidgetAction(
      { kind: "resumeItem", ott: "nf", titleId: "movie-42" },
      fallback.handlers,
    );
    expect(fallback.handlers.refreshLibrary).toHaveBeenCalledTimes(1);
    expect(fallback.handlers.launchNativePlayback).not.toHaveBeenCalled();
    expect(fallback.handlers.playHeroNow).toHaveBeenCalledWith("nf", "movie-42");
  });

  it("handles resumeLatest by playing top Continue Watching item or falling back to home tab", async () => {
    const top = makeProgress({ ott: "nf", titleId: "latest-1", contentId: "ep-5" });
    const withItem = makeHandlers({ getContinueWatching: () => [top] });
    await executeWidgetAction({ kind: "resumeLatest" }, withItem.handlers);
    expect(withItem.launched).toHaveLength(1);
    expect(withItem.launched[0]?.contentId).toBe("ep-5");

    const empty = makeHandlers({ isRegular: () => false });
    await executeWidgetAction({ kind: "resumeLatest" }, empty.handlers);
    expect(empty.handlers.refreshLibrary).toHaveBeenCalledTimes(1);
    expect(empty.handlers.setActiveTab).toHaveBeenCalledWith("home");
    expect(empty.handlers.closeDetail).toHaveBeenCalledTimes(1);
  });
});
