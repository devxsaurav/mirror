import { describe, expect, it } from "vitest";
import type { SearchItem } from "../../types";
import {
  ALL_OTTS,
  buildPendingSkeletonSlots,
  clampSelectedIndex,
  deriveSearchViewState,
  formatProviderList,
} from "../SearchView";

const NF_ITEM: SearchItem = {
  ott: "nf",
  id: "nf-1",
  title: "Dark",
  poster: "https://cdn.example/dark.jpg",
};

const ANIME_ITEM: SearchItem = {
  ott: "anime",
  id: "ani-1",
  title: "Frieren",
  poster: "https://cdn.example/frieren.jpg",
};

describe("SearchView helpers", () => {
  describe("deriveSearchViewState", () => {
    it("returns idle when query is empty or whitespace", () => {
      expect(
        deriveSearchViewState({
          query: "   ",
          filter: "all",
          results: [NF_ITEM],
          pending: ["pv"],
          failed: ["hs"],
          loading: true,
        }),
      ).toEqual({
        mode: "idle",
        pendingProviders: [],
        allPortrait: false,
        showCount: false,
      });
    });

    it("falls back to filter providers during debounce loading before pending is populated", () => {
      expect(
        deriveSearchViewState({
          query: "dark",
          filter: "all",
          results: [],
          pending: [],
          failed: [],
          loading: true,
        }),
      ).toEqual({
        mode: "loading",
        pendingProviders: ALL_OTTS,
        allPortrait: false,
        showCount: false,
      });

      expect(
        deriveSearchViewState({
          query: "frieren",
          filter: "anime",
          results: [],
          pending: [],
          failed: [],
          loading: true,
        }),
      ).toEqual({
        mode: "loading",
        pendingProviders: ["anime"],
        allPortrait: true,
        showCount: false,
      });
    });

    it("shows usable results immediately alongside pending providers and keeps landscape layout while non-anime is pending", () => {
      expect(
        deriveSearchViewState({
          query: "f",
          filter: "all",
          results: [ANIME_ITEM],
          pending: ["nf", "pv"],
          failed: ["hs"],
          loading: true,
        }),
      ).toEqual({
        mode: "results",
        pendingProviders: ["nf", "pv"],
        allPortrait: false,
        showCount: true,
      });

      expect(
        deriveSearchViewState({
          query: "f",
          filter: "all",
          results: [ANIME_ITEM],
          pending: [],
          failed: [],
          loading: false,
        }),
      ).toEqual({
        mode: "results",
        pendingProviders: [],
        allPortrait: true,
        showCount: true,
      });
    });

    it("keeps error state distinct from genuine empty when providers fail", () => {
      expect(
        deriveSearchViewState({
          query: "dark",
          filter: "all",
          results: [],
          pending: ["pv"],
          failed: ["nf"],
          loading: true,
        }),
      ).toEqual({
        mode: "loading",
        pendingProviders: ["pv"],
        allPortrait: false,
        showCount: false,
      });

      expect(
        deriveSearchViewState({
          query: "dark",
          filter: "all",
          results: [],
          pending: [],
          failed: ["nf", "hs"],
          loading: false,
        }),
      ).toEqual({
        mode: "error",
        pendingProviders: [],
        allPortrait: false,
        showCount: false,
      });

      expect(
        deriveSearchViewState({
          query: "no-such-title",
          filter: "all",
          results: [],
          pending: [],
          failed: [],
          loading: false,
        }),
      ).toEqual({
        mode: "empty",
        pendingProviders: [],
        allPortrait: false,
        showCount: true,
      });
    });
  });

  describe("buildPendingSkeletonSlots", () => {
    it("renders one labeled skeleton per pending provider alongside existing results", () => {
      expect(buildPendingSkeletonSlots(["pv", "hs"], 3, "all")).toEqual([
        { key: "pending-pv-0", ott: "pv", showLabel: true },
        { key: "pending-hs-0", ott: "hs", showLabel: true },
      ]);
    });

    it("renders two skeletons per provider for initial all-platform search and ten for single provider", () => {
      const allSlots = buildPendingSkeletonSlots(["nf", "pv"], 0, "all");
      expect(allSlots).toEqual([
        { key: "pending-nf-0", ott: "nf", showLabel: true },
        { key: "pending-nf-1", ott: "nf", showLabel: false },
        { key: "pending-pv-0", ott: "pv", showLabel: true },
        { key: "pending-pv-1", ott: "pv", showLabel: false },
      ]);

      const singleSlots = buildPendingSkeletonSlots(["nf"], 0, "nf");
      expect(singleSlots).toHaveLength(10);
      expect(singleSlots.filter((s) => s.showLabel)).toHaveLength(1);
    });
  });

  describe("formatProviderList", () => {
    it("maps Ott ids to human-readable labels", () => {
      expect(formatProviderList(["nf", "pv", "hs", "anime"])).toBe(
        "Netflix, Prime Video, Hotstar, Anime",
      );
    });
  });

  describe("clampSelectedIndex", () => {
    it("clamps keyboard selection safely across shrinking or empty result lists", () => {
      expect(clampSelectedIndex(3, 0)).toBe(0);
      expect(clampSelectedIndex(-1, 5)).toBe(0);
      expect(clampSelectedIndex(2, 5)).toBe(2);
      expect(clampSelectedIndex(9, 4)).toBe(3);
    });
  });
});
