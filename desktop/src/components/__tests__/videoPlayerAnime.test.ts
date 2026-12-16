import { describe, expect, it } from "vitest";
import type { ActivePlaybackTarget } from "../../types";
import {
  buildAnimeProviderSwitchTarget,
  buildNextEpisodeTarget,
  resolveAnimeProviderRequest,
  resolveNextAnimeProvider,
} from "../videoPlayerAnime";

const BASE_ANIME_TARGET: ActivePlaybackTarget = {
  ott: "anime",
  titleId: "21",
  contentId: "21:sub:1011",
  seasonId: "21:sub",
  title: "One Piece",
  epLabel: "S1 E1011",
  epTitle: "It's Not Okay!",
  poster: "poster.jpg",
  backdrop: "backdrop.jpg",
  startSec: 0,
  nextEpisode: {
    contentId: "21:sub:1012",
    seasonId: "21:sub",
    epLabel: "S1 E1012",
    epTitle: "A Turnaround Move!",
  },
};

describe("videoPlayerAnime helpers", () => {
  describe("buildAnimeProviderSwitchTarget", () => {
    it("sets preservePosition at >= 0.5s even within the first five seconds", () => {
      const atBoundary = buildAnimeProviderSwitchTarget({
        target: BASE_ANIME_TARGET,
        nextSession: { provider: "senshi", skipRanges: null },
        requestedProviderSlug: "senshi",
        isFallbackSwitch: false,
        positionSec: 0.5,
        excludeProviders: [],
        skipRange: null,
      });
      expect(atBoundary.startSec).toBe(0.5);
      expect(atBoundary.preservePosition).toBe(true);
      expect(atBoundary.animeProvider).toBe("senshi");

      const earlyPlayback = buildAnimeProviderSwitchTarget({
        target: BASE_ANIME_TARGET,
        nextSession: { provider: "senshi", skipRanges: null },
        requestedProviderSlug: "senshi",
        isFallbackSwitch: false,
        positionSec: 2.3,
        excludeProviders: [],
        skipRange: null,
      });
      expect(earlyPlayback.startSec).toBe(2.3);
      expect(earlyPlayback.preservePosition).toBe(true);

      const belowThreshold = buildAnimeProviderSwitchTarget({
        target: BASE_ANIME_TARGET,
        nextSession: { provider: "senshi", skipRanges: null },
        requestedProviderSlug: "senshi",
        isFallbackSwitch: false,
        positionSec: 0.4,
        excludeProviders: [],
        skipRange: null,
      });
      expect(belowThreshold.startSec).toBe(0.4);
      expect(belowThreshold.preservePosition).toBe(false);
    });

    it("records working fallback provider, honors explicit auto, and preserves manual skipRange", () => {
      const manualSkip = { ott: "anime" as const, titleId: "21", introStart: 5, introEnd: 92 };

      const fallback = buildAnimeProviderSwitchTarget({
        target: BASE_ANIME_TARGET,
        nextSession: { provider: "anikoto", skipRanges: null },
        requestedProviderSlug: null,
        isFallbackSwitch: true,
        positionSec: 3.2,
        excludeProviders: ["animegg"],
        skipRange: manualSkip,
      });
      expect(fallback.animeProvider).toBe("anikoto");
      expect(fallback.animeExcludeProviders).toEqual(["animegg"]);
      expect(fallback.preservePosition).toBe(true);
      expect(fallback.skipRange).toEqual(manualSkip);

      const explicitAuto = buildAnimeProviderSwitchTarget({
        target: { ...BASE_ANIME_TARGET, animeProvider: "senshi" },
        nextSession: { provider: "anineko", skipRanges: null },
        requestedProviderSlug: null,
        isFallbackSwitch: false,
        positionSec: 12,
        excludeProviders: [],
        skipRange: manualSkip,
      });
      expect(explicitAuto.animeProvider).toBe("auto");
      expect(explicitAuto.preservePosition).toBe(true);
    });
  });

  describe("buildNextEpisodeTarget & resolveNextAnimeProvider", () => {
    it("carries a chosen working provider into triggerPlayNext", () => {
      const switchedTarget = buildAnimeProviderSwitchTarget({
        target: BASE_ANIME_TARGET,
        nextSession: { provider: "senshi", skipRanges: null },
        requestedProviderSlug: "senshi",
        isFallbackSwitch: false,
        positionSec: 3,
        excludeProviders: [],
        skipRange: null,
      });

      const next = buildNextEpisodeTarget({
        target: switchedTarget,
        isAnime: true,
        sessionProvider: "senshi",
        failedProviders: [],
        hasStreamError: false,
        skipRange: null,
      });
      expect(next).not.toBeNull();
      expect(next?.contentId).toBe("21:sub:1012");
      expect(next?.startSec).toBe(0);
      expect(next?.preservePosition).toBeUndefined();
      expect(next?.animeProvider).toBe("senshi");
      expect(next?.animeExcludeProviders).toBeUndefined();
    });

    it("carries the working fallback provider into triggerPlayNext after a failed provider", () => {
      const fallbackTarget = buildAnimeProviderSwitchTarget({
        target: BASE_ANIME_TARGET,
        nextSession: { provider: "anikoto", skipRanges: null },
        requestedProviderSlug: null,
        isFallbackSwitch: true,
        positionSec: 4,
        excludeProviders: ["animegg"],
        skipRange: null,
      });

      const next = buildNextEpisodeTarget({
        target: fallbackTarget,
        isAnime: true,
        sessionProvider: "anikoto",
        failedProviders: ["animegg"],
        hasStreamError: false,
        skipRange: null,
      });
      expect(next?.animeProvider).toBe("anikoto");
    });

    it("does not carry a failed or errored provider into triggerPlayNext", () => {
      expect(
        resolveNextAnimeProvider({
          isAnime: true,
          targetProvider: "senshi",
          sessionProvider: null,
          failedProviders: ["senshi"],
          hasStreamError: true,
        }),
      ).toBeUndefined();

      expect(
        resolveNextAnimeProvider({
          isAnime: true,
          targetProvider: "senshi",
          sessionProvider: null,
          failedProviders: [],
          hasStreamError: true,
        }),
      ).toBeUndefined();
    });

    it("preserves explicit auto override and leaves untouched auto unpinned", () => {
      expect(
        resolveNextAnimeProvider({
          isAnime: true,
          targetProvider: "auto",
          sessionProvider: "anineko",
          hasStreamError: false,
        }),
      ).toBe("auto");

      expect(
        resolveNextAnimeProvider({
          isAnime: true,
          targetProvider: undefined,
          sessionProvider: "anineko",
          hasStreamError: false,
        }),
      ).toBeUndefined();

      expect(
        resolveNextAnimeProvider({
          isAnime: false,
          targetProvider: "senshi",
          sessionProvider: "senshi",
          hasStreamError: false,
        }),
      ).toBeUndefined();
    });

    it("resolves anime provider requests cleanly with explicit auto overriding settings", () => {
      expect(resolveAnimeProviderRequest("senshi", "auto")).toBe("senshi");
      expect(resolveAnimeProviderRequest("auto", "animegg")).toBeNull();
      expect(resolveAnimeProviderRequest(undefined, "animegg")).toBe("animegg");
      expect(resolveAnimeProviderRequest(null, "auto")).toBeNull();
    });
  });
});
