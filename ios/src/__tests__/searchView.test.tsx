import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { Ott, SearchItem } from "@mirror/client";

const searchCatalogMock = vi.fn();
const useProviderSearchMock = vi.fn((..._args: unknown[]) => ({
  results: [] as SearchItem[],
  pending: [] as Ott[],
  failed: [] as Ott[],
  loading: false,
}));

vi.mock("@tauri-apps/api/core", () => ({
  invoke: vi.fn(),
}));

vi.mock("@tauri-apps/api/event", () => ({
  listen: vi.fn(async () => () => {}),
}));

vi.mock("../api", () => ({
  api: {
    searchCatalog: (...args: unknown[]) => searchCatalogMock(...args),
  },
}));

vi.mock("@mirror/ui", () => ({
  MediaImage: ({ fallbackLabel }: { fallbackLabel: string }) =>
    createElement("img", { alt: "", "data-fallback": fallbackLabel }),
  OttBadge: ({ ott }: { ott: Ott }) =>
    createElement("span", { "data-ott-badge": ott }, ott),
  useProviderSearch: (...args: unknown[]) => useProviderSearchMock(...args),
}));

import {
  buildSearchStatusMessage,
  formatProviderList,
  SearchResultsContent,
  SearchView,
} from "../components/SearchView.tsx";

const NF_ITEM: SearchItem = {
  ott: "nf",
  id: "80100172",
  title: "Dark",
  poster: "https://imgcdn.kim/poster/341/80100172.jpg",
};

const ANIME_ITEM: SearchItem = {
  ott: "anime",
  id: "21:sub",
  title: "One Piece",
  poster: "https://cdn.example/anime/21.jpg",
};

function renderResults(overrides: Partial<Parameters<typeof SearchResultsContent>[0]> = {}) {
  return renderToStaticMarkup(
    createElement(SearchResultsContent, {
      trimmed: "dark",
      ottFilter: "all",
      scopeLabel: "all platforms",
      results: [],
      pending: [],
      failed: [],
      loading: false,
      proxyBaseUrl: "http://127.0.0.1:41234",
      columns: 2,
      onOpenTitle: () => {},
      onRetry: () => {},
      onClearQuery: () => {},
      onSelectAllPlatforms: () => {},
      ...overrides,
    }),
  );
}

describe("SearchView provider search helpers", () => {
  beforeEach(() => {
    useProviderSearchMock.mockClear();
  });

  it("formats provider lists naturally", () => {
    expect(formatProviderList([])).toBe("");
    expect(formatProviderList(["nf"])).toBe("Netflix");
    expect(formatProviderList(["nf", "pv"])).toBe("Netflix and Prime Video");
    expect(formatProviderList(["nf", "pv", "hs"])).toBe("Netflix, Prime Video, and Hotstar");
    expect(formatProviderList(["nf", "pv", "hs", "anime"])).toBe(
      "Netflix, Prime Video, Hotstar, and Anime",
    );
  });

  it("builds accurate screen-reader status messages for every search state", () => {
    expect(
      buildSearchStatusMessage({
        trimmed: "",
        ottFilter: "all",
        scopeLabel: "all platforms",
        results: [],
        pending: [],
        failed: [],
        loading: false,
      }),
    ).toBe("");

    expect(
      buildSearchStatusMessage({
        trimmed: "dark",
        ottFilter: "all",
        scopeLabel: "all platforms",
        results: [],
        pending: [],
        failed: [],
        loading: true,
      }),
    ).toBe("Searching all platforms for dark");

    expect(
      buildSearchStatusMessage({
        trimmed: "dark",
        ottFilter: "all",
        scopeLabel: "all platforms",
        results: [NF_ITEM],
        pending: ["pv", "hs"],
        failed: [],
        loading: true,
      }),
    ).toBe("1 result so far for dark. Still searching Prime Video and Hotstar");

    expect(
      buildSearchStatusMessage({
        trimmed: "dark",
        ottFilter: "all",
        scopeLabel: "all platforms",
        results: [NF_ITEM],
        pending: ["hs"],
        failed: ["pv"],
        loading: true,
      }),
    ).toBe("1 result so far for dark. Still searching Hotstar. Couldn’t search Prime Video");

    expect(
      buildSearchStatusMessage({
        trimmed: "dark",
        ottFilter: "all",
        scopeLabel: "all platforms",
        results: [],
        pending: [],
        failed: ["nf", "pv", "hs", "anime", "vega"],
        loading: false,
      }),
    ).toBe("Couldn’t search all platforms for dark");

    expect(
      buildSearchStatusMessage({
        trimmed: "zzz",
        ottFilter: "pv",
        scopeLabel: "Prime Video",
        results: [],
        pending: [],
        failed: [],
        loading: false,
      }),
    ).toBe("No titles found for zzz in Prime Video");
  });

  it("wires SearchView to useProviderSearch with expected arguments and preserves header accessibility", () => {
    const html = renderToStaticMarkup(
      createElement(SearchView, {
        proxyBaseUrl: "http://127.0.0.1:41234",
        columns: 2,
        onOpenTitle: () => {},
      }),
    );

    expect(useProviderSearchMock).toHaveBeenCalledTimes(1);
    const [searchFn, ottFilter, query, delayMs, retryNonce] = useProviderSearchMock.mock.calls[0];
    expect(typeof searchFn).toBe("function");
    expect(ottFilter).toBe("all");
    expect(query).toBe("");
    expect(delayMs).toBe(320);
    expect(retryNonce).toBe(0);

    expect(html).toContain('role="search"');
    expect(html).toContain('aria-label="Search all platforms"');
    expect(html).toContain('role="group"');
    expect(html).toContain('aria-label="Filter by streaming platform"');
    expect(html).toContain('aria-pressed="true"');
    expect(html).toContain('role="status"');
    expect(html).toContain('aria-live="polite"');
  });
});

describe("SearchResultsContent states", () => {
  it("shows full loading skeleton during debounce before provider requests start", () => {
    const html = renderResults({ loading: true, pending: [], failed: [], results: [] });

    expect(html).toContain('aria-busy="true"');
    expect(html).toContain("skeleton-shimmer");
    expect(html).not.toContain("No titles found");
    expect(html).not.toContain('role="alert"');
  });

  it("shows labeled skeletons per pending provider when nothing has resolved yet", () => {
    const html = renderResults({
      loading: true,
      pending: ["nf", "pv", "hs", "anime", "vega"],
      failed: [],
      results: [],
    });

    expect(html).toContain('aria-busy="true"');
    expect(html).toContain('aria-label="Searching Netflix"');
    expect(html).toContain('aria-label="Searching Prime Video"');
    expect(html).toContain('aria-label="Searching Hotstar"');
    expect(html).toContain('aria-label="Searching Anime"');
    expect(html).toContain("aspect-[2/3]");
    expect(html).not.toContain("No titles found");
  });

  it("shows usable results immediately alongside skeletons for pending providers", () => {
    const html = renderResults({
      loading: true,
      results: [NF_ITEM],
      pending: ["pv", "hs"],
      failed: [],
    });

    expect(html).toContain('aria-label="Dark, Netflix"');
    expect(html).toContain("Still searching Prime Video and Hotstar");
    expect(html).toContain('aria-label="Searching Prime Video"');
    expect(html).toContain('aria-label="Searching Hotstar"');
    expect(html).toContain('aria-busy="true"');
    expect(html).not.toContain("No titles found");
    expect(html).not.toContain('role="alert"');
  });

  it("shows usable results, pending skeletons, and failed retry alert together", () => {
    const html = renderResults({
      loading: true,
      results: [NF_ITEM],
      pending: ["hs"],
      failed: ["pv"],
    });

    expect(html).toContain('aria-label="Dark, Netflix"');
    expect(html).toContain('role="alert"');
    expect(html).toContain("Couldn’t search Prime Video");
    expect(html).toContain("Showing available results from other platforms.");
    expect(html).toContain('aria-label="Retry Prime Video"');
    expect(html).toContain('aria-label="Searching Hotstar"');
    expect(html).not.toContain("No titles found");
  });

  it("keeps partial failure alert with retry visible when pending providers finish", () => {
    const html = renderResults({
      loading: false,
      results: [NF_ITEM, ANIME_ITEM],
      pending: [],
      failed: ["pv", "hs"],
    });

    expect(html).toContain('aria-label="Dark, Netflix"');
    expect(html).toContain('aria-label="One Piece, Anime"');
    expect(html).toContain('role="alert"');
    expect(html).toContain("Couldn’t search Prime Video and Hotstar");
    expect(html).toContain('aria-label="Retry failed platforms"');
    expect(html).not.toContain('aria-busy="true"');
    expect(html).not.toContain("No titles found");
  });

  it("keeps pending skeletons and error banner without showing empty state when early provider fails", () => {
    const html = renderResults({
      loading: true,
      results: [],
      pending: ["hs"],
      failed: ["nf", "pv"],
    });

    expect(html).toContain('role="alert"');
    expect(html).toContain("Couldn’t search Netflix and Prime Video");
    expect(html).toContain('aria-label="Retry failed platforms"');
    expect(html).toContain('aria-label="Searching Hotstar"');
    expect(html).not.toContain("No titles found");
  });

  it("renders full error state with retry distinct from genuine empty when all providers fail", () => {
    const html = renderResults({
      loading: false,
      results: [],
      pending: [],
      failed: ["nf", "pv", "hs", "anime", "vega"],
    });

    expect(html).toContain('role="alert"');
    expect(html).toContain("Couldn’t search all platforms");
    expect(html).toContain(">Retry<");
    expect(html).toContain("Clear search");
    expect(html).not.toContain("No titles found");
    expect(html).not.toContain('aria-busy="true"');
  });

  it("renders filtered single-provider error state with provider-specific retry label", () => {
    const html = renderResults({
      ottFilter: "pv",
      scopeLabel: "Prime Video",
      loading: false,
      results: [],
      pending: [],
      failed: ["pv"],
    });

    expect(html).toContain('role="alert"');
    expect(html).toContain("Couldn’t search Prime Video");
    expect(html).toContain('aria-label="Retry Prime Video"');
    expect(html).not.toContain("No titles found");
  });

  it("renders genuine empty state only when not loading, not pending, and no failures", () => {
    const allEmpty = renderResults({
      trimmed: "zzz",
      loading: false,
      results: [],
      pending: [],
      failed: [],
    });

    expect(allEmpty).toContain("No titles found for “zzz”");
    expect(allEmpty).toContain("Check the spelling or try a shorter title.");
    expect(allEmpty).not.toContain('role="alert"');
    expect(allEmpty).not.toContain('aria-busy="true"');

    const filteredEmpty = renderResults({
      trimmed: "zzz",
      ottFilter: "hs",
      scopeLabel: "Hotstar",
      loading: false,
      results: [],
      pending: [],
      failed: [],
    });

    expect(filteredEmpty).toContain("No titles found for “zzz”");
    expect(filteredEmpty).toContain("Search all platforms");
    expect(filteredEmpty).not.toContain('role="alert"');
  });
});
