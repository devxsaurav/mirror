import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import type { DiscoveryMode, DiscoveryMovie, Ott, SearchItem } from "@mirror/client";
import {
  filterDiscoveryMovies,
  MovieDiscoverySection,
  rankCatalogMatches,
} from "../MovieDiscoverySection.tsx";
import {
  formatImdbRating,
  parseImdbRating,
  resolveTitleScoreBadge,
  shouldFetchMovieImdbRating,
  useMovieImdbRating,
  type MovieImdbLookupTarget,
} from "../imdbRating.ts";

afterEach(() => {
  cleanup();
});

const TEST_GENRES = ["Action", "Drama", "Sci-Fi"] as const;

const MATRIX: DiscoveryMovie = {
  imdbId: "tt0133093",
  title: "The Matrix",
  year: "1999",
  poster: "https://images.metahub.space/poster/medium/tt0133093/img",
  genres: ["Action", "Sci-Fi"],
  imdbRating: 8.7,
  overview: "A computer hacker learns about the true nature of reality.",
};

const DUNE_2021: DiscoveryMovie = {
  imdbId: "tt1160419",
  title: "Dune",
  year: "2021",
  poster: "https://images.metahub.space/poster/medium/tt1160419/img",
  genres: ["Adventure", "Drama", "Sci-Fi"],
  imdbRating: 8.0,
  overview: "Paul Atreides leads nomadic tribes in a battle for Arrakis.",
};

const UNRATED_ACTION: DiscoveryMovie = {
  imdbId: "tt9999991",
  title: "Mystery Heist",
  year: "2026",
  poster: "",
  genres: ["Action"],
  imdbRating: null,
  overview: "An upcoming thriller without an IMDb score yet.",
};

const LOW_RATED_SCIFI: DiscoveryMovie = {
  imdbId: "tt9999992",
  title: "Orbit Zero",
  year: "2024",
  poster: "",
  genres: ["Sci-Fi"],
  imdbRating: 6.4,
  overview: "A sci-fi release below the 7.0 threshold.",
};

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function MovieImdbProbe({
  detail,
  fetchRating,
  tmdbRating = null,
}: {
  detail: MovieImdbLookupTarget | null;
  fetchRating: (title: string, year: string) => Promise<number | null>;
  tmdbRating?: number | null;
}) {
  const fetched = useMovieImdbRating(detail, fetchRating);
  const badge = detail
    ? resolveTitleScoreBadge({
        type: detail.type,
        ott: detail.ott,
        providerImdbRating: detail.imdbRating,
        fetchedMovieImdbRating: fetched,
        tmdbRating,
      })
    : null;
  return <div data-testid="score-badge">{badge ? badge.text : "NONE"}</div>;
}

describe("IMDb rating helpers and hook", () => {
  it("parses valid IMDb values and rejects zero placeholders, age certificates, and other scores", () => {
    expect(parseImdbRating("8.7")).toBe(8.7);
    expect(parseImdbRating("8.7/10")).toBe(8.7);
    expect(parseImdbRating("IMDb 8.4 / 10")).toBe(8.4);
    expect(parseImdbRating(8)).toBe(8);
    expect(formatImdbRating("8")).toBe("8.0/10");

    expect(parseImdbRating("")).toBeNull();
    expect(parseImdbRating("0")).toBeNull();
    expect(parseImdbRating("0.0")).toBeNull();
    expect(parseImdbRating("N/A")).toBeNull();
    expect(parseImdbRating("PG-13")).toBeNull();
    expect(parseImdbRating("U/A 16+")).toBeNull();
    expect(parseImdbRating("TV-MA")).toBeNull();
    expect(parseImdbRating("85%")).toBeNull();
    expect(parseImdbRating("TMDB 7.9")).toBeNull();
    expect(parseImdbRating(0)).toBeNull();
    expect(parseImdbRating(10.5)).toBeNull();
  });

  it("prioritizes explicit provider IMDb, avoids TMDB fallback on movies, and labels series TMDB honestly", () => {
    expect(
      resolveTitleScoreBadge({
        type: "movie",
        ott: "nf",
        providerImdbRating: "8.7",
        fetchedMovieImdbRating: 7.5,
        tmdbRating: 8.1,
      }),
    ).toMatchObject({ source: "IMDb", text: "IMDb 8.7/10" });

    // Movies never mislabel or fall back to TMDB scores (avoids wrong-title TMDB ratings)
    expect(
      resolveTitleScoreBadge({
        type: "movie",
        ott: "nf",
        providerImdbRating: "",
        fetchedMovieImdbRating: null,
        tmdbRating: 8.3,
      }),
    ).toBeNull();

    // Non-anime series without provider IMDb labels TMDB clearly as TMDB
    expect(
      resolveTitleScoreBadge({
        type: "series",
        ott: "nf",
        providerImdbRating: "PG-13",
        tmdbRating: 8.3,
      }),
    ).toMatchObject({ source: "TMDB", text: "TMDB 8.3/10" });

    expect(
      shouldFetchMovieImdbRating({
        id: "1",
        ott: "nf",
        type: "movie",
        title: "The Matrix",
        year: "1999",
        imdbRating: "8.7",
      }),
    ).toBe(false);

    expect(
      shouldFetchMovieImdbRating({
        id: "2",
        ott: "nf",
        type: "movie",
        title: "Dune",
        year: "2021",
        imdbRating: "PG-13",
      }),
    ).toBe(true);

    expect(
      shouldFetchMovieImdbRating({
        id: "3",
        ott: "anime",
        type: "movie",
        title: "Your Name",
        year: "2016",
        imdbRating: "",
      }),
    ).toBe(false);
  });

  it("shows explicit provider IMDb immediately without calling lookup, fetches async otherwise, and drops stale responses", async () => {
    const firstLookup = deferred<number | null>();
    const secondLookup = deferred<number | null>();
    const fetchRating = vi.fn((title: string) =>
      title === "Dune" ? firstLookup.promise : secondLookup.promise,
    );

    const { rerender } = render(
      <MovieImdbProbe
        detail={{
          id: "m1",
          ott: "nf",
          type: "movie",
          title: "The Matrix",
          year: "1999",
          imdbRating: "8.7",
        }}
        fetchRating={fetchRating}
        tmdbRating={7.1}
      />,
    );

    expect(screen.getByTestId("score-badge").textContent).toBe("IMDb 8.7/10");
    expect(fetchRating).not.toHaveBeenCalled();

    // Switch to movie without explicit IMDb rating
    rerender(
      <MovieImdbProbe
        detail={{
          id: "m2",
          ott: "pv",
          type: "movie",
          title: "Dune",
          year: "2021",
          imdbRating: "",
        }}
        fetchRating={fetchRating}
        tmdbRating={7.9}
      />,
    );

    expect(screen.getByTestId("score-badge").textContent).toBe("NONE");
    expect(fetchRating).toHaveBeenCalledWith("Dune", "2021");

    // Navigate to another movie before Dune resolves
    rerender(
      <MovieImdbProbe
        detail={{
          id: "m3",
          ott: "hs",
          type: "movie",
          title: "Arrival",
          year: "2016",
          imdbRating: "0.0",
        }}
        fetchRating={fetchRating}
      />,
    );

    // Late Dune response must NOT overwrite Arrival
    firstLookup.resolve(8.0);
    await Promise.resolve();
    expect(screen.getByTestId("score-badge").textContent).toBe("NONE");

    secondLookup.resolve(7.9);
    await waitFor(() => {
      expect(screen.getByTestId("score-badge").textContent).toBe("IMDb 7.9/10");
    });
  });
});

describe("MovieDiscoverySection", () => {
  it("filters genre mismatches and enforces IMDb >= 7.0 in topRated while preserving trending order", () => {
    const trendingSciFi = filterDiscoveryMovies(
      [DUNE_2021, UNRATED_ACTION, MATRIX, LOW_RATED_SCIFI],
      "trending",
      "Sci-Fi",
    );
    expect(trendingSciFi.map((m) => m.imdbId)).toEqual(["tt1160419", "tt0133093", "tt9999992"]);

    const topRatedSciFi = filterDiscoveryMovies(
      [DUNE_2021, UNRATED_ACTION, MATRIX, LOW_RATED_SCIFI],
      "topRated",
      "Sci-Fi",
    );
    expect(topRatedSciFi.map((m) => m.imdbId)).toEqual(["tt0133093", "tt1160419"]);
  });

  it("renders Trending/Highly rated controls, genre pills including All, portrait cards without OTT labels, and ignores stale responses", async () => {
    const reqAll = deferred<DiscoveryMovie[]>();
    const reqAction = deferred<DiscoveryMovie[]>();
    const reqSciFi = deferred<DiscoveryMovie[]>();
    const reqTopRated = deferred<DiscoveryMovie[]>();

    const loadMovies = vi.fn((mode: DiscoveryMode, genre: string | null) => {
      if (mode === "topRated") return reqTopRated.promise;
      if (genre === "Action") return reqAction.promise;
      if (genre === "Sci-Fi") return reqSciFi.promise;
      return reqAll.promise;
    });

    render(
      <MovieDiscoverySection
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={loadMovies}
        searchCatalog={vi.fn(async () => [])}
        onOpenTitle={vi.fn()}
        genres={TEST_GENRES}
      />,
    );

    expect(screen.getByText("Popular movies worldwide")).toBeTruthy();
    expect(screen.getByRole("button", { name: "All" }).getAttribute("aria-pressed")).toBe("true");
    expect(screen.getByRole("button", { name: "Action" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "Sci-Fi" })).toBeTruthy();

    reqAll.resolve([DUNE_2021, MATRIX, UNRATED_ACTION]);
    await screen.findByText("Dune");

    const duneCard = screen.getByRole("button", { name: /Dune, 2021, IMDb 8\.0 out of 10/i });
    expect(duneCard.textContent).not.toMatch(/Netflix|Prime Video|Hotstar|\bNF\b|\bPV\b|\bHS\b/i);

    // Rapidly switch Action -> Sci-Fi while Action is still pending
    fireEvent.click(screen.getByRole("button", { name: "Action" }));
    fireEvent.click(screen.getByRole("button", { name: "Sci-Fi" }));

    reqSciFi.resolve([MATRIX]);
    await screen.findByText("The Matrix");

    // Late Action response must NOT overwrite Sci-Fi results
    reqAction.resolve([UNRATED_ACTION]);
    await Promise.resolve();
    expect(screen.getByText("The Matrix")).toBeTruthy();
    expect(screen.queryByText("Mystery Heist")).toBeNull();

    // Switch to Highly rated and verify honest sample label
    fireEvent.click(screen.getByRole("button", { name: "Highly rated" }));
    expect(screen.getByText("Popular and featured movies rated 7.0+ on IMDb")).toBeTruthy();
    reqTopRated.resolve([DUNE_2021, LOW_RATED_SCIFI, MATRIX]);

    await screen.findByText("Dune");
    expect(screen.queryByText("Orbit Zero")).toBeNull();
  });

  it("recovers from discovery load errors via Retry", async () => {
    const loadMovies = vi
      .fn<(_mode: DiscoveryMode, _genre: string | null) => Promise<DiscoveryMovie[]>>()
      .mockRejectedValueOnce(new Error("Cinemeta unreachable"))
      .mockResolvedValueOnce([MATRIX]);

    render(
      <MovieDiscoverySection
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={loadMovies}
        searchCatalog={vi.fn(async () => [])}
        onOpenTitle={vi.fn()}
        genres={TEST_GENRES}
      />,
    );

    const alert = await screen.findByRole("alert");
    expect(alert.textContent).toMatch(/Cinemeta unreachable/i);

    fireEvent.click(within(alert).getByRole("button", { name: /Retry/i }));
    await screen.findByText("The Matrix");
    expect(loadMovies).toHaveBeenCalledTimes(2);
  });

  it("opens preview with overview/genres/IMDb, searches Mirror catalog without auto-opening, handles choice and focus restore", async () => {
    const onOpenTitle = vi.fn();
    const onPreviewOpenChange = vi.fn();
    const searchCatalog = vi.fn(async (_ott: Ott | "all", query: string): Promise<SearchItem[]> => {
      if (query === "Dune") {
        return [
          { ott: "pv", id: "pv-2", title: "Dune: Part Two", poster: "" },
          { ott: "nf", id: "nf-1", title: "Dune", poster: "" },
        ];
      }
      return [];
    });

    render(
      <MovieDiscoverySection
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={vi.fn(async () => [DUNE_2021, UNRATED_ACTION])}
        searchCatalog={searchCatalog}
        onOpenTitle={onOpenTitle}
        onPreviewOpenChange={onPreviewOpenChange}
        genres={TEST_GENRES}
      />,
    );

    const duneCard = await screen.findByRole("button", { name: /Dune, 2021/i });
    fireEvent.click(duneCard);

    const dialog = await screen.findByRole("dialog", { name: "Dune" });
    expect(onPreviewOpenChange).toHaveBeenCalledWith(true);
    expect(within(dialog).getByText(/Paul Atreides/i)).toBeTruthy();
    expect(within(dialog).getByText("IMDb 8.0/10")).toBeTruthy();
    expect(within(dialog).getByText("Sci-Fi")).toBeTruthy();

    await waitFor(() => {
      expect(searchCatalog).toHaveBeenCalledWith("all", "Dune");
    });

    // Wait for catalog results to render and verify no automatic open occurred
    await within(dialog).findByText("Exact title");
    expect(onOpenTitle).not.toHaveBeenCalled();

    // Exact title match is surfaced first and user explicitly chooses it
    const matchButtons = within(dialog)
      .getAllByRole("button")
      .filter((btn) => /Dune/i.test(btn.textContent ?? ""));
    expect(matchButtons[0].textContent).toContain("Netflix");
    expect(matchButtons[0].textContent).toContain("Exact title");

    // Pressing Escape closes preview and restores focus to triggering card
    fireEvent.keyDown(window, { key: "Escape" });
    await waitFor(() => {
      expect(screen.queryByRole("dialog")).toBeNull();
    });
    expect(document.activeElement).toBe(duneCard);
    expect(onPreviewOpenChange).toHaveBeenLastCalledWith(false);

    // Reopen and choose a catalog match explicitly
    fireEvent.click(duneCard);
    const reopened = await screen.findByRole("dialog", { name: "Dune" });
    const exactMatchBtn = await within(reopened).findByRole("button", { name: /Netflix/i });
    fireEvent.click(exactMatchBtn);
    expect(onOpenTitle).toHaveBeenCalledWith("nf", "nf-1");
    expect(screen.queryByRole("dialog")).toBeNull();

    // No-match preview stays accessible and allows returning to the same row
    const noMatchCard = screen.getByRole("button", { name: /Mystery Heist, 2026/i });
    fireEvent.click(noMatchCard);
    const noMatchDialog = await screen.findByRole("dialog", { name: "Mystery Heist" });
    await within(noMatchDialog).findByText(/No matches found in Mirror/i);
    expect(within(noMatchDialog).queryByLabelText(/IMDb rating/i)).toBeNull();

    fireEvent.click(within(noMatchDialog).getByRole("button", { name: /Back to movies/i }));
    await waitFor(() => {
      expect(screen.queryByRole("dialog")).toBeNull();
    });
    expect(document.activeElement).toBe(noMatchCard);
  });

  it("handles preview catalog search error + retry, warns on non-exact matches, and ignores stale catalog responses", async () => {
    const firstSearch = deferred<SearchItem[]>();
    const secondSearch = deferred<SearchItem[]>();
    let matrixCalls = 0;

    const searchCatalog = vi.fn((_ott: Ott | "all", query: string) => {
      if (query === "Dune") return firstSearch.promise;
      matrixCalls += 1;
      if (matrixCalls === 1) return Promise.reject(new Error("Search timeout"));
      return secondSearch.promise;
    });

    render(
      <MovieDiscoverySection
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={vi.fn(async () => [DUNE_2021, MATRIX])}
        searchCatalog={searchCatalog}
        onOpenTitle={vi.fn()}
        genres={TEST_GENRES}
      />,
    );

    // Open Dune preview while search stays pending, then close and open The Matrix
    fireEvent.click(await screen.findByRole("button", { name: /Dune, 2021/i }));
    await screen.findByRole("dialog", { name: "Dune" });
    fireEvent.keyDown(window, { key: "Escape" });

    fireEvent.click(screen.getByRole("button", { name: /The Matrix, 1999/i }));
    const matrixDialog = await screen.findByRole("dialog", { name: "The Matrix" });

    // Error state appears with Retry button
    const alert = await within(matrixDialog).findByRole("alert");
    expect(alert.textContent).toMatch(/Search timeout/i);

    // Retry triggers second search; stale Dune response resolving mid-flight must be ignored
    fireEvent.click(within(alert).getByRole("button", { name: /Retry/i }));
    firstSearch.resolve([{ ott: "nf", id: "dune-stale", title: "Dune", poster: "" }]);
    await Promise.resolve();
    expect(within(matrixDialog).queryByText("Dune")).toBeNull();

    // Resolve with non-exact title only -> honest possible-match warning shown
    secondSearch.resolve([
      { ott: "pv", id: "mx-rev", title: "The Matrix Revolutions", poster: "" },
    ]);
    await within(matrixDialog).findByText(/No exact title match/i);
    expect(within(matrixDialog).getByRole("button", { name: /The Matrix Revolutions/i })).toBeTruthy();
    expect(within(matrixDialog).queryByText("Dune")).toBeNull();
  });

  it("ranks exact title matches ahead of partial matches while keeping all unique catalog choices", () => {
    const ranked = rankCatalogMatches(DUNE_2021, [
      { ott: "pv", id: "1", title: "Dune Drifter", poster: "" },
      { ott: "nf", id: "2", title: "Dune (2021)", poster: "" },
      { ott: "nf", id: "2", title: "Dune (2021)", poster: "" },
      { ott: "hs", id: "3", title: "Dune (1984)", poster: "" },
    ]);

    expect(ranked.hasExactTitleMatch).toBe(true);
    expect(ranked.matches.map((m) => `${m.item.ott}:${m.item.id}:${m.exactTitle}`)).toEqual([
      "nf:2:true",
      "pv:1:false",
      "hs:3:false",
    ]);
  });
});
