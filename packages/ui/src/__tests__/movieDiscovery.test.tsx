import { afterEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import type { DiscoveryMode, DiscoveryMovie, Ott, SearchItem } from "@mirror/client";
import {
  filterDiscoveryMovies,
  MovieDiscoverySection,
  rankCatalogMatches,
} from "../MovieDiscoverySection.tsx";
import { diversifyShelfMovies } from "../discoveryShared.tsx";
import { MovieExploreView, type ExploreViewState } from "../MovieExploreView.tsx";
import {
  extractProviderImdbRating,
  filterNonImdbDetailFacts,
  formatImdbRating,
  parseImdbRating,
  parseStrictTitleStartYear,
  resolveTitleScoreBadge,
  shouldFetchMovieImdbRating,
  shouldFetchTitleImdbRating,
  useMovieImdbRating,
  useTitleImdbRating,
  type MovieImdbLookupTarget,
  type TitleImdbLookupTarget,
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

function TitleImdbProbe({
  detail,
  fetchRating,
  tmdbRating = null,
}: {
  detail: (TitleImdbLookupTarget & { rating?: string }) | null;
  fetchRating: (title: string, year: string, kind: "movie" | "series") => Promise<number | null>;
  tmdbRating?: number | null;
}) {
  const fetched = useTitleImdbRating(detail, fetchRating);
  const badge = detail
    ? resolveTitleScoreBadge({
        type: detail.type,
        ott: detail.ott,
        providerImdbRating: detail.imdbRating,
        providerMoreDetails: detail.moreDetails,
        fetchedTitleImdbRating: fetched,
        tmdbRating,
      })
    : null;
  return (
    <div>
      {detail?.year && <span data-testid="year">{detail.year}</span>}
      <span data-testid="score-badge">{badge ? badge.text : "NONE"}</span>
      {detail?.rating && <span data-testid="maturity">{detail.rating}</span>}
    </div>
  );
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

  it("supports keyless IMDb fallback for both movies and series, respects explicit provider facts, and keeps maturity separate", async () => {
    expect(parseStrictTitleStartYear("1999", "movie")).toBe(1999);
    expect(parseStrictTitleStartYear("2008–2013", "movie")).toBeNull();
    expect(parseStrictTitleStartYear("2008–2013", "series")).toBe(2008);
    expect(parseStrictTitleStartYear("2016–", "series")).toBe(2016);
    expect(parseStrictTitleStartYear("2016 - Present", "series")).toBe(2016);
    expect(parseStrictTitleStartYear("2013-2008", "series")).toBeNull();

    // Explicit provider metadata in moreDetails wins without calling Cinemeta; non-IMDb facts remain
    const providerFacts = [
      { key: "IMDb Score", value: "9.5/10" },
      { key: "Rating", value: "96%" },
      { key: "Director", value: "Vince Gilligan" },
    ];
    expect(extractProviderImdbRating({ imdbRating: "", moreDetails: providerFacts })).toBe(9.5);
    expect(filterNonImdbDetailFacts(providerFacts)).toEqual([
      { key: "Rating", value: "96%" },
      { key: "Director", value: "Vince Gilligan" },
    ]);

    expect(
      shouldFetchTitleImdbRating({
        id: "s1",
        ott: "nf",
        type: "series",
        title: "Breaking Bad",
        year: "2008–2013",
        imdbRating: "",
      }),
    ).toBe(true);
    expect(
      shouldFetchTitleImdbRating({
        id: "s2",
        ott: "nf",
        type: "series",
        title: "Breaking Bad",
        year: "",
        imdbRating: "",
      }),
    ).toBe(false);
    expect(
      shouldFetchTitleImdbRating({
        id: "s3",
        ott: "nf",
        type: "series",
        title: "Breaking Bad",
        year: "2008–2013",
        imdbRating: "",
        moreDetails: providerFacts,
      }),
    ).toBe(false);
    expect(
      shouldFetchTitleImdbRating({
        id: "a1",
        ott: "anime",
        type: "series",
        title: "Frieren",
        year: "2023",
        imdbRating: "",
      }),
    ).toBe(false);

    // Keyless series fallback beats TMDB when resolved and returns null on miss without fabricating
    expect(
      resolveTitleScoreBadge({
        type: "series",
        ott: "nf",
        providerImdbRating: "",
        fetchedTitleImdbRating: 9.5,
        tmdbRating: 8.9,
      }),
    ).toMatchObject({ source: "IMDb", text: "IMDb 9.5/10" });
    expect(
      resolveTitleScoreBadge({
        type: "series",
        ott: "nf",
        providerImdbRating: "TV-MA",
        fetchedTitleImdbRating: null,
        tmdbRating: null,
      }),
    ).toBeNull();

    const movieLookup = deferred<number | null>();
    const seriesLookup = deferred<number | null>();
    const fetchTitleRating = vi.fn(
      (_title: string, _year: string, kind: "movie" | "series") =>
        kind === "movie" ? movieLookup.promise : seriesLookup.promise,
    );

    const { rerender } = render(
      <TitleImdbProbe
        detail={{
          id: "shared-1",
          ott: "nf",
          type: "movie",
          title: "Fargo",
          year: "2014",
          imdbRating: "",
          rating: "R",
        }}
        fetchRating={fetchTitleRating}
      />,
    );

    // Nonblocking: year and maturity render immediately with no placeholder score
    expect(screen.getByTestId("year").textContent).toBe("2014");
    expect(screen.getByTestId("maturity").textContent).toBe("R");
    expect(screen.getByTestId("score-badge").textContent).toBe("NONE");
    expect(fetchTitleRating).toHaveBeenCalledWith("Fargo", "2014", "movie");

    // Switch to same-id/title series before movie resolves
    rerender(
      <TitleImdbProbe
        detail={{
          id: "shared-1",
          ott: "nf",
          type: "series",
          title: "Fargo",
          year: "2014–",
          imdbRating: "",
          rating: "TV-MA",
        }}
        fetchRating={fetchTitleRating}
      />,
    );

    expect(fetchTitleRating).toHaveBeenCalledWith("Fargo", "2014–", "series");
    // Late movie response must NOT leak onto the series view
    movieLookup.resolve(6.1);
    await Promise.resolve();
    expect(screen.getByTestId("score-badge").textContent).toBe("NONE");
    expect(screen.getByTestId("maturity").textContent).toBe("TV-MA");

    seriesLookup.resolve(8.9);
    await waitFor(() => {
      expect(screen.getByTestId("score-badge").textContent).toBe("IMDb 8.9/10");
    });
    expect(screen.getByTestId("maturity").textContent).toBe("TV-MA");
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

const COMEDY_HIT: DiscoveryMovie = {
  imdbId: "tt0093779",
  title: "The Princess Bride",
  year: "1987",
  poster: "https://images.metahub.space/poster/medium/tt0093779/img",
  genres: ["Adventure", "Comedy"],
  imdbRating: 8.0,
  overview: "A fairy tale adventure about true love and high adventure.",
};

const FRESH_ACTION: DiscoveryMovie = {
  imdbId: "tt1392190",
  title: "Mad Max: Fury Road",
  year: "2015",
  poster: "https://images.metahub.space/poster/medium/tt1392190/img",
  genres: ["Action", "Adventure", "Sci-Fi"],
  imdbRating: 8.1,
  overview: "In a post-apocalyptic wasteland, Furiosa rebels against a tyrannical ruler.",
};

const FRESH_DRAMA: DiscoveryMovie = {
  imdbId: "tt0111161",
  title: "The Shawshank Redemption",
  year: "1994",
  poster: "https://images.metahub.space/poster/medium/tt0111161/img",
  genres: ["Drama"],
  imdbRating: 9.3,
  overview: "Two imprisoned men bond over a number of years.",
};

const EXPLORE_GENRES = ["Action", "Comedy", "Drama", "Sci-Fi", "Thriller"] as const;

describe("MovieExploreView", () => {
  it("bypasses cached rankings only on a requested refresh", async () => {
    const loadMovies = vi.fn(async () => [MATRIX]);
    const view = (nonce: number) => (
      <MovieExploreView
        proxyBaseUrl=""
        loadMovies={loadMovies}
        searchCatalog={vi.fn(async () => [])}
        onOpenTitle={vi.fn()}
        genres={[]}
        refreshNonce={nonce}
      />
    );
    const { rerender } = render(view(0));
    await screen.findAllByText("The Matrix");
    expect(loadMovies).toHaveBeenCalledWith("trending", null);
    rerender(view(1));
    await waitFor(() => {
      expect(loadMovies).toHaveBeenCalledWith("trending", null, true);
      expect(loadMovies).toHaveBeenCalledWith("topRated", null, true);
    });
  });

  it("avoids repetitive posters across stacked shelves while never emptying sparse shelves", () => {
    const seen = new Set<string>([DUNE_2021.imdbId, MATRIX.imdbId]);

    // Promotes unseen movies first and backfills only up to minItems
    const mixed = diversifyShelfMovies([DUNE_2021, FRESH_ACTION, MATRIX, UNRATED_ACTION], seen, 3);
    expect(mixed.map((m) => m.imdbId)).toEqual([
      FRESH_ACTION.imdbId,
      UNRATED_ACTION.imdbId,
      DUNE_2021.imdbId,
    ]);

    // Drops repeats entirely once minItems fresh movies exist
    const plentyFresh = diversifyShelfMovies(
      [DUNE_2021, FRESH_ACTION, COMEDY_HIT, FRESH_DRAMA],
      seen,
      3,
    );
    expect(plentyFresh.map((m) => m.imdbId)).toEqual([
      FRESH_ACTION.imdbId,
      COMEDY_HIT.imdbId,
      FRESH_DRAMA.imdbId,
    ]);

    // Never empties a shelf when every returned movie was already shown above
    const allSeen = diversifyShelfMovies([DUNE_2021, MATRIX], seen, 8);
    expect(allSeen.map((m) => m.imdbId)).toEqual([DUNE_2021.imdbId, MATRIX.imdbId]);
  });

  it("loads Trending and Highly rated simultaneously and lazily loads genre shelves with bounded concurrency", async () => {
    const originalIO = globalThis.IntersectionObserver;
    const observed = new Map<string, Element>();
    let ioCallback: IntersectionObserverCallback | null = null;

    class MockIntersectionObserver implements IntersectionObserver {
      readonly root = null;
      readonly rootMargin = "200px 0px";
      readonly thresholds = [0.01];
      constructor(cb: IntersectionObserverCallback) {
        ioCallback = cb;
      }
      observe(target: Element) {
        const genre = target.getAttribute("data-genre");
        if (genre) observed.set(genre, target);
      }
      unobserve(target: Element) {
        const genre = target.getAttribute("data-genre");
        if (genre) observed.delete(genre);
      }
      disconnect() {
        observed.clear();
      }
      takeRecords() {
        return [];
      }
    }

    globalThis.IntersectionObserver = MockIntersectionObserver;

    try {
      const actionReq = deferred<DiscoveryMovie[]>();
      const comedyReq = deferred<DiscoveryMovie[]>();
      const dramaReq = deferred<DiscoveryMovie[]>();

      const loadMovies = vi.fn((mode: DiscoveryMode, genre: string | null) => {
        if (genre === null && mode === "trending") {
          return Promise.resolve([DUNE_2021, LOW_RATED_SCIFI, UNRATED_ACTION]);
        }
        if (genre === null && mode === "topRated") {
          return Promise.resolve([DUNE_2021, LOW_RATED_SCIFI, MATRIX]);
        }
        if (genre === "Action") return actionReq.promise;
        if (genre === "Comedy") return comedyReq.promise;
        if (genre === "Drama") return dramaReq.promise;
        return Promise.resolve([]);
      });

      const { container } = render(
        <MovieExploreView
          proxyBaseUrl="http://127.0.0.1:9000"
          loadMovies={loadMovies}
          searchCatalog={vi.fn(async () => [])}
          onOpenTitle={vi.fn()}
          genres={EXPLORE_GENRES}
          maxConcurrentGenreLoads={2}
        />,
      );

      // Default All selected; both ranking shelves visible simultaneously
      expect(screen.getByRole("button", { name: "All" }).getAttribute("aria-pressed")).toBe("true");
      expect(screen.getByRole("heading", { name: "Trending" })).toBeTruthy();
      expect(screen.getByRole("heading", { name: "Highly rated" })).toBeTruthy();
      expect(screen.getByText("Popular movies worldwide")).toBeTruthy();
      expect(screen.getByText("Popular and featured movies rated 7.0+ on IMDb")).toBeTruthy();

      // Only the 2 headline rankings fetch on mount — zero genre fanout
      expect(loadMovies).toHaveBeenCalledTimes(2);
      expect(loadMovies).toHaveBeenCalledWith("trending", null);
      expect(loadMovies).toHaveBeenCalledWith("topRated", null);

      const trendingShelf = container.querySelector('[data-shelf-id="trending"]') as HTMLElement;
      const topRatedShelf = container.querySelector('[data-shelf-id="topRated"]') as HTMLElement;

      await within(trendingShelf).findByText("Orbit Zero");
      await within(topRatedShelf).findByText("The Matrix");
      // Highly rated enforces IMDb >= 7.0
      expect(within(topRatedShelf).queryByText("Orbit Zero")).toBeNull();

      // Trigger intersection for 3 genre shelves simultaneously -> concurrency cap = 2
      const triggerIntersect = (genresToShow: string[]) => {
        const entries = genresToShow
          .map((g) => observed.get(g))
          .filter((el): el is Element => Boolean(el))
          .map(
            (target) =>
              ({
                isIntersecting: true,
                target,
              }) as IntersectionObserverEntry,
          );
        act(() => {
          ioCallback?.(entries, {} as IntersectionObserver);
        });
      };

      triggerIntersect(["Action", "Comedy", "Drama"]);

      expect(loadMovies).toHaveBeenCalledWith("trending", "Action");
      expect(loadMovies).toHaveBeenCalledWith("trending", "Comedy");
      expect(loadMovies).not.toHaveBeenCalledWith("trending", "Drama");

      // Resolving Action frees a slot and starts Drama automatically
      actionReq.resolve([MATRIX, FRESH_ACTION]);
      await waitFor(() => {
        expect(loadMovies).toHaveBeenCalledWith("trending", "Drama");
      });

      comedyReq.resolve([COMEDY_HIT]);
      dramaReq.resolve([FRESH_DRAMA]);

      const actionShelf = container.querySelector('[data-shelf-id="genre:Action"]') as HTMLElement;
      await within(actionShelf).findByText("Mad Max: Fury Road");
      // Fresh Action poster is promoted ahead of Matrix (already shown in Highly rated)
      const actionCards = within(actionShelf)
        .getAllByRole("button")
        .filter((b) => b.hasAttribute("data-card-key"));
      expect(actionCards[0]?.textContent).toContain("Mad Max: Fury Road");
    } finally {
      globalThis.IntersectionObserver = originalIO;
    }
  });

  it("caps eager genre loads when IntersectionObserver is unavailable and supports manual load + independent shelf Retry", async () => {
    let trendingAttempts = 0;
    let actionAttempts = 0;

    const loadMovies = vi.fn((mode: DiscoveryMode, genre: string | null) => {
      if (mode === "trending" && genre === null) {
        trendingAttempts += 1;
        if (trendingAttempts === 1) return Promise.reject(new Error("Trending feed down"));
        return Promise.resolve([DUNE_2021]);
      }
      if (mode === "topRated" && genre === null) {
        return Promise.resolve([MATRIX]);
      }
      if (genre === "Action") {
        actionAttempts += 1;
        if (actionAttempts === 1) return Promise.reject(new Error("Action timeout"));
        return Promise.resolve([FRESH_ACTION]);
      }
      if (genre === "Comedy") {
        return Promise.resolve([COMEDY_HIT]);
      }
      return Promise.resolve([]);
    });

    const { container } = render(
      <MovieExploreView
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={loadMovies}
        searchCatalog={vi.fn(async () => [])}
        onOpenTitle={vi.fn()}
        genres={EXPLORE_GENRES}
        initialEagerGenres={1}
      />,
    );

    // Only 2 rankings + 1 eager genre fetched; Comedy/Drama/Sci-Fi/Thriller remain idle
    expect(loadMovies).toHaveBeenCalledTimes(3);
    expect(loadMovies).not.toHaveBeenCalledWith("trending", "Comedy");

    const trendingShelf = container.querySelector('[data-shelf-id="trending"]') as HTMLElement;
    const topRatedShelf = container.querySelector('[data-shelf-id="topRated"]') as HTMLElement;
    const actionShelf = container.querySelector('[data-shelf-id="genre:Action"]') as HTMLElement;
    const comedyShelf = container.querySelector('[data-shelf-id="genre:Comedy"]') as HTMLElement;

    // Highly rated stays usable even while Trending and Action fail
    await within(topRatedShelf).findByText("The Matrix");
    const trendingAlert = await within(trendingShelf).findByRole("alert");
    expect(trendingAlert.textContent).toMatch(/Trending feed down/i);
    const actionAlert = await within(actionShelf).findByRole("alert");
    expect(actionAlert.textContent).toMatch(/Action timeout/i);

    // Retry Trending independently
    fireEvent.click(within(trendingAlert).getByRole("button", { name: /Retry/i }));
    await within(trendingShelf).findByText("Dune");

    // Retry Action independently
    fireEvent.click(within(actionAlert).getByRole("button", { name: /Retry/i }));
    await within(actionShelf).findByText("Mad Max: Fury Road");

    // Manual lazy load for idle Comedy shelf
    fireEvent.click(within(comedyShelf).getByRole("button", { name: /Load Comedy/i }));
    await within(comedyShelf).findByText("The Princess Bride");
  });

  it("narrows both rankings on genre selection, ignores stale responses, and resets cleanly to All", async () => {
    const actionTrending = deferred<DiscoveryMovie[]>();
    const actionTopRated = deferred<DiscoveryMovie[]>();
    const scifiTrending = deferred<DiscoveryMovie[]>();
    const scifiTopRated = deferred<DiscoveryMovie[]>();

    const loadMovies = vi.fn((mode: DiscoveryMode, genre: string | null) => {
      if (genre === null && mode === "trending") return Promise.resolve([DUNE_2021, COMEDY_HIT]);
      if (genre === null && mode === "topRated") return Promise.resolve([MATRIX, FRESH_DRAMA]);
      if (genre === "Action" && mode === "trending") return actionTrending.promise;
      if (genre === "Action" && mode === "topRated") return actionTopRated.promise;
      if (genre === "Sci-Fi" && mode === "trending") return scifiTrending.promise;
      if (genre === "Sci-Fi" && mode === "topRated") return scifiTopRated.promise;
      return Promise.resolve([]);
    });

    const { container } = render(
      <MovieExploreView
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={loadMovies}
        searchCatalog={vi.fn(async () => [])}
        onOpenTitle={vi.fn()}
        genres={TEST_GENRES}
        initialEagerGenres={0}
      />,
    );

    const trendingShelf = container.querySelector('[data-shelf-id="trending"]') as HTMLElement;
    const topRatedShelf = container.querySelector('[data-shelf-id="topRated"]') as HTMLElement;

    await within(trendingShelf).findByText("The Princess Bride");
    await within(topRatedShelf).findByText("The Shawshank Redemption");
    expect(screen.getByText("Browse by genre")).toBeTruthy();

    // Rapidly switch Action -> Sci-Fi while Action is still pending
    fireEvent.click(screen.getByRole("button", { name: "Action" }));
    fireEvent.click(screen.getByRole("button", { name: "Sci-Fi" }));

    expect(screen.getByRole("button", { name: "Sci-Fi" }).getAttribute("aria-pressed")).toBe("true");
    expect(screen.queryByText("Browse by genre")).toBeNull();

    scifiTrending.resolve([LOW_RATED_SCIFI, DUNE_2021]);
    scifiTopRated.resolve([LOW_RATED_SCIFI, MATRIX, DUNE_2021]);

    await within(trendingShelf).findByText("Orbit Zero");
    await within(topRatedShelf).findByText("The Matrix");
    expect(within(topRatedShelf).queryByText("Orbit Zero")).toBeNull();

    // Late Action responses must NOT overwrite Sci-Fi shelves
    actionTrending.resolve([UNRATED_ACTION]);
    actionTopRated.resolve([FRESH_ACTION]);
    await Promise.resolve();
    expect(within(trendingShelf).queryByText("Mystery Heist")).toBeNull();
    expect(within(topRatedShelf).queryByText("Mad Max: Fury Road")).toBeNull();

    // Pinned clear action explicitly says "Clear filter", names the selected genre in accessible name,
    // never renders "All genres ×" or "Reset", and brings back cached All rankings without refetching
    const callCountBeforeReset = loadMovies.mock.calls.length;
    const clearFilterBtn = screen.getByRole("button", { name: "Clear Sci-Fi filter" });
    expect(clearFilterBtn.textContent?.trim()).toBe("Clear filter");
    expect(screen.queryByText(/All genres/i)).toBeNull();
    fireEvent.click(clearFilterBtn);
    expect(screen.getByRole("button", { name: "All" }).getAttribute("aria-pressed")).toBe("true");
    await within(trendingShelf).findByText("The Princess Bride");
    await within(topRatedShelf).findByText("The Shawshank Redemption");
    expect(screen.getByText("Browse by genre")).toBeTruthy();
    expect(loadMovies).toHaveBeenCalledTimes(callCountBeforeReset);
  });

  it("preserves preview dialog keyboard/focus/exact-match warnings and restores genre + scroll state across detail views", async () => {
    const onOpenTitle = vi.fn();
    const onPreviewOpenChange = vi.fn();
    const stateRef: { current: ExploreViewState | null } = { current: null };
    const loadMovies = vi.fn(async (mode: DiscoveryMode, genre: string | null) => {
      if (genre === "Sci-Fi") {
        return mode === "topRated" ? [MATRIX, DUNE_2021] : [DUNE_2021, MATRIX];
      }
      return mode === "topRated" ? [MATRIX] : [DUNE_2021];
    });
    const searchCatalog = vi.fn(async (_ott: Ott | "all", query: string): Promise<SearchItem[]> => {
      if (query === "The Matrix") {
        return [{ ott: "pv", id: "mx-rev", title: "The Matrix Revolutions", poster: "" }];
      }
      return [{ ott: "nf", id: "dune-1", title: "Dune", poster: "" }];
    });

    const { container, rerender, unmount } = render(
      <MovieExploreView
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={loadMovies}
        searchCatalog={searchCatalog}
        onOpenTitle={onOpenTitle}
        onPreviewOpenChange={onPreviewOpenChange}
        genres={TEST_GENRES}
        initialEagerGenres={0}
        stateRef={stateRef}
        visible
      />,
    );

    // Filter to Sci-Fi
    fireEvent.click(screen.getByRole("button", { name: "Sci-Fi" }));
    const topRatedShelf = container.querySelector('[data-shelf-id="topRated"]') as HTMLElement;
    const matrixCard = await within(topRatedShelf).findByRole("button", {
      name: /The Matrix, 1999/i,
    });

    // Simulate user scrolling vertically and horizontally
    const verticalScroller = container.querySelector(".overflow-y-auto") as HTMLElement;
    const topRatedScroller = topRatedShelf.querySelector(".overflow-x-auto") as HTMLElement;
    verticalScroller.scrollTop = 240;
    fireEvent.scroll(verticalScroller);
    topRatedScroller.scrollLeft = 180;
    fireEvent.scroll(topRatedScroller);

    // Open preview -> check non-exact warning & Escape focus restore
    fireEvent.click(matrixCard);
    const dialog = await screen.findByRole("dialog", { name: "The Matrix" });
    expect(onPreviewOpenChange).toHaveBeenCalledWith(true);
    await within(dialog).findByText(/No exact title match/i);
    expect(onOpenTitle).not.toHaveBeenCalled();

    fireEvent.keyDown(window, { key: "Escape" });
    await waitFor(() => {
      expect(screen.queryByRole("dialog")).toBeNull();
    });
    expect(document.activeElement).toBe(matrixCard);
    expect(onPreviewOpenChange).toHaveBeenLastCalledWith(false);

    // Open Dune preview -> select Mirror match -> navigate to detail (visible=false) -> return (visible=true)
    const duneCard = within(topRatedShelf).getByRole("button", { name: /Dune, 2021/i });
    fireEvent.click(duneCard);
    const duneDialog = await screen.findByRole("dialog", { name: "Dune" });
    const matchBtn = await within(duneDialog).findByRole("button", { name: /Netflix/i });
    fireEvent.click(matchBtn);
    expect(onOpenTitle).toHaveBeenCalledWith("nf", "dune-1");

    // Simulate detail hiding Explore and browser wiping scroll offsets
    rerender(
      <MovieExploreView
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={loadMovies}
        searchCatalog={searchCatalog}
        onOpenTitle={onOpenTitle}
        onPreviewOpenChange={onPreviewOpenChange}
        genres={TEST_GENRES}
        initialEagerGenres={0}
        stateRef={stateRef}
        visible={false}
      />,
    );
    verticalScroller.scrollTop = 0;
    topRatedScroller.scrollLeft = 0;

    // Return from detail -> restores scroll positions and focus to the opened card
    rerender(
      <MovieExploreView
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={loadMovies}
        searchCatalog={searchCatalog}
        onOpenTitle={onOpenTitle}
        onPreviewOpenChange={onPreviewOpenChange}
        genres={TEST_GENRES}
        initialEagerGenres={0}
        stateRef={stateRef}
        visible
      />,
    );

    expect(verticalScroller.scrollTop).toBe(240);
    expect(topRatedScroller.scrollLeft).toBe(180);
    await waitFor(() => {
      expect(document.activeElement).toBe(duneCard);
    });

    // Unmount and remount with same stateRef -> keeps Sci-Fi filter and cache without refetching
    const callsBeforeRemount = loadMovies.mock.calls.length;
    unmount();

    render(
      <MovieExploreView
        proxyBaseUrl="http://127.0.0.1:9000"
        loadMovies={loadMovies}
        searchCatalog={searchCatalog}
        onOpenTitle={onOpenTitle}
        genres={TEST_GENRES}
        initialEagerGenres={0}
        stateRef={stateRef}
        visible
      />,
    );

    expect(screen.getByRole("button", { name: "Sci-Fi" }).getAttribute("aria-pressed")).toBe("true");
    expect(loadMovies).toHaveBeenCalledTimes(callsBeforeRemount);
  });
});
