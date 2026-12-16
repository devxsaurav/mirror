import { describe, expect, it, vi } from "vitest";
import {
  createMirrorApi,
  DISCOVERY_GENRES,
  type DiscoveryMode,
  type DiscoveryMovie,
  type MirrorTransport,
} from "../index.ts";

function makeMockTransport(handlers: Record<string, (args?: Record<string, unknown>) => unknown>) {
  const invoke = vi.fn(async (cmd: string, args?: Record<string, unknown>) => {
    const fn = handlers[cmd];
    if (!fn) throw new Error(`Unexpected command: ${cmd}`);
    return await fn(args);
  });
  const transport: MirrorTransport = {
    invoke: <T>(cmd: string, args?: Record<string, unknown>) => invoke(cmd, args) as Promise<T>,
    listen: vi.fn(async () => () => {}),
  };
  return { transport, invoke };
}

describe("movie discovery and IMDb rating client contract", () => {
  it("exposes DISCOVERY_GENRES without All or adult genres", () => {
    expect(DISCOVERY_GENRES.length).toBeGreaterThan(0);
    expect(DISCOVERY_GENRES.some((g) => g.toLowerCase() === "all")).toBe(false);
    expect(DISCOVERY_GENRES.some((g) => g.toLowerCase() === "adult")).toBe(false);
    expect(new Set(DISCOVERY_GENRES).size).toBe(DISCOVERY_GENRES.length);
    expect(DISCOVERY_GENRES).toContain("Action");
    expect(DISCOVERY_GENRES).toContain("Sci-Fi");
  });

  it("invokes get_discovery_movies with exact mode and nullable genre args", async () => {
    const movie: DiscoveryMovie = {
      imdbId: "tt0468569",
      title: "The Dark Knight",
      year: "2008",
      poster: "https://images.metahub.space/poster/medium/tt0468569/img",
      genres: ["Action", "Crime", "Drama"],
      imdbRating: 9.0,
      overview: "Batman raises the stakes in his war on crime.",
    };
    const { transport, invoke } = makeMockTransport({
      get_discovery_movies: () => [movie],
    });
    const api = createMirrorApi(transport);

    const trendingMode: DiscoveryMode = "trending";
    const topRatedMode: DiscoveryMode = "topRated";

    const trending = await api.getDiscoveryMovies(trendingMode, null);
    expect(trending).toEqual([movie]);
    expect(invoke).toHaveBeenCalledWith("get_discovery_movies", {
      mode: "trending",
      genre: null,
    });

    await api.getDiscoveryMovies(trendingMode, null, true);
    expect(invoke).toHaveBeenCalledWith("get_discovery_movies", {
      mode: "trending",
      genre: null,
      forceRefresh: true,
    });

    await api.getDiscoveryMovies(topRatedMode, "Action");
    expect(invoke).toHaveBeenCalledWith("get_discovery_movies", {
      mode: "topRated",
      genre: "Action",
    });
  });

  it("invokes get_movie_imdb_rating with title and year and preserves null", async () => {
    const { transport, invoke } = makeMockTransport({
      get_movie_imdb_rating: (args) => (args?.title === "Inception" ? 8.8 : null),
    });
    const api = createMirrorApi(transport);

    const hit = await api.getMovieImdbRating("Inception", "2010");
    expect(hit).toBe(8.8);
    expect(invoke).toHaveBeenCalledWith("get_movie_imdb_rating", {
      title: "Inception",
      year: "2010",
    });

    const miss = await api.getMovieImdbRating("Ambiguous", "2015");
    expect(miss).toBeNull();
  });

  it("invokes get_title_imdb_rating with title, year, and explicit kind for movies and series", async () => {
    const { transport, invoke } = makeMockTransport({
      get_title_imdb_rating: (args) => {
        if (args?.title === "Breaking Bad" && args?.kind === "series") return 9.5;
        if (args?.title === "The Matrix" && args?.kind === "movie") return 8.7;
        return null;
      },
    });
    const api = createMirrorApi(transport);

    const seriesHit = await api.getTitleImdbRating("Breaking Bad", "2008–2013", "series");
    expect(seriesHit).toBe(9.5);
    expect(invoke).toHaveBeenCalledWith("get_title_imdb_rating", {
      title: "Breaking Bad",
      year: "2008–2013",
      kind: "series",
    });

    const movieHit = await api.getTitleImdbRating("The Matrix", "1999", "movie");
    expect(movieHit).toBe(8.7);
    expect(invoke).toHaveBeenCalledWith("get_title_imdb_rating", {
      title: "The Matrix",
      year: "1999",
      kind: "movie",
    });

    const wrongKind = await api.getTitleImdbRating("Breaking Bad", "2008", "movie");
    expect(wrongKind).toBeNull();
  });
});
