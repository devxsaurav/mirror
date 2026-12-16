import { memo, useCallback, useEffect, useId, useMemo, useRef, useState } from "react";
import { AlertTriangle, ChevronLeft, ChevronRight, RefreshCw } from "lucide-react";
import {
  DISCOVERY_GENRES,
  type DiscoveryMode,
  type DiscoveryMovie,
  type Ott,
  type SearchItem,
} from "@mirror/client";
import {
  DiscoveryMovieCard,
  DiscoveryPreviewDialog,
  filterDiscoveryMovies,
  formatDiscoveryError,
  getDiscoveryCacheKey,
  getDiscoveryMovieKey,
  normalizeDiscoveryGenres,
  normalizeMovieTitle,
  rankCatalogMatches,
  type RankedCatalogMatch,
} from "./discoveryShared.tsx";

export {
  filterDiscoveryMovies,
  normalizeMovieTitle,
  rankCatalogMatches,
  type RankedCatalogMatch,
};

export interface MovieDiscoverySectionProps {
  proxyBaseUrl: string;
  loadMovies: (mode: DiscoveryMode, genre: string | null) => Promise<DiscoveryMovie[]>;
  searchCatalog: (ott: Ott | "all", query: string) => Promise<SearchItem[]>;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPrefetchTitle?: (ott: Ott, id: string) => void;
  onPreviewOpenChange?: (open: boolean) => void;
  variant?: "desktop" | "ios";
  genres?: readonly string[];
  /** Increment to invalidate cached discovery results (e.g. pull-to-refresh). */
  refreshNonce?: number;
}

const MODE_OPTIONS: { id: DiscoveryMode; label: string; subtitle: string }[] = [
  {
    id: "trending",
    label: "Trending",
    subtitle: "Popular movies worldwide",
  },
  {
    id: "topRated",
    label: "Highly rated",
    subtitle: "Popular and featured movies rated 7.0+ on IMDb",
  },
];

export const MovieDiscoverySection = memo(function MovieDiscoverySection({
  proxyBaseUrl,
  loadMovies,
  searchCatalog,
  onOpenTitle,
  onPrefetchTitle,
  onPreviewOpenChange,
  variant = "desktop",
  genres = DISCOVERY_GENRES,
  refreshNonce = 0,
}: MovieDiscoverySectionProps) {
  const isIos = variant === "ios";

  const [mode, setMode] = useState<DiscoveryMode>("trending");
  const [selectedGenre, setSelectedGenre] = useState<string | null>(null);
  const [movies, setMovies] = useState<DiscoveryMovie[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [retryNonce, setRetryNonce] = useState(0);
  const [previewMovie, setPreviewMovie] = useState<DiscoveryMovie | null>(null);

  const scrollerRef = useRef<HTMLDivElement | null>(null);
  const cacheRef = useRef<Map<string, DiscoveryMovie[]>>(new Map());
  const lastRefreshNonceRef = useRef(refreshNonce);
  const fetchSeqRef = useRef(0);
  const triggerElRef = useRef<HTMLElement | null>(null);

  const loadMoviesRef = useRef(loadMovies);
  loadMoviesRef.current = loadMovies;

  const headingId = useId();

  const genreOptions = useMemo(() => normalizeDiscoveryGenres(genres), [genres]);
  const activeModeMeta = MODE_OPTIONS.find((m) => m.id === mode) ?? MODE_OPTIONS[0];

  // Clear cache when parent requests an explicit refresh
  useEffect(() => {
    if (lastRefreshNonceRef.current !== refreshNonce) {
      lastRefreshNonceRef.current = refreshNonce;
      cacheRef.current.clear();
    }
  }, [refreshNonce]);

  // Fetch discovery movies with stale-response protection
  useEffect(() => {
    const cacheKey = getDiscoveryCacheKey(mode, selectedGenre);
    const cached = cacheRef.current.get(cacheKey);
    const seq = ++fetchSeqRef.current;

    if (cached) {
      setMovies(cached);
      setError(null);
      setLoading(false);
      return () => {
        fetchSeqRef.current += 1;
      };
    }

    setMovies([]);
    setError(null);
    setLoading(true);

    loadMoviesRef
      .current(mode, selectedGenre)
      .then((raw) => {
        if (fetchSeqRef.current !== seq) return;
        const filtered = filterDiscoveryMovies(Array.isArray(raw) ? raw : [], mode, selectedGenre);
        if (filtered.length > 0) {
          cacheRef.current.set(cacheKey, filtered);
        }
        setMovies(filtered);
        setError(null);
        setLoading(false);
      })
      .catch((err) => {
        if (fetchSeqRef.current !== seq) return;
        setMovies([]);
        setError(formatDiscoveryError(err, "Couldn’t load movie discovery."));
        setLoading(false);
      });

    return () => {
      fetchSeqRef.current += 1;
    };
  }, [mode, selectedGenre, retryNonce, refreshNonce]);

  // Scroll rail back to start when switching mode or genre
  useEffect(() => {
    if (scrollerRef.current) {
      scrollerRef.current.scrollLeft = 0;
    }
  }, [mode, selectedGenre]);

  const scrollRail = (dir: number) => {
    const el = scrollerRef.current;
    if (!el) return;
    el.scrollBy({ left: dir * el.clientWidth * 0.82, behavior: "smooth" });
  };

  const handleRetryDiscovery = () => {
    cacheRef.current.delete(getDiscoveryCacheKey(mode, selectedGenre));
    setRetryNonce((n) => n + 1);
  };

  const handleOpenPreview = useCallback((movie: DiscoveryMovie, triggerEl: HTMLElement) => {
    triggerElRef.current = triggerEl;
    setPreviewMovie(movie);
  }, []);

  const handleClosePreview = useCallback(() => {
    setPreviewMovie(null);
  }, []);

  const modeBtnClass = isIos
    ? "min-h-[44px] px-3.5 rounded-lg text-[12.5px]"
    : "h-7 px-2.5 rounded-md text-[12px]";
  const genreBtnClass = isIos
    ? "min-h-[44px] px-3.5 rounded-full text-[12.5px]"
    : "h-7 px-2.5 rounded-full text-[12px]";

  return (
    <section aria-labelledby={headingId} className="space-y-2.5 group/discovery">
      {/* Compact Header: Title + Honest Subtitle + Mode Switcher + Desktop Scroll Controls */}
      <div className="flex flex-wrap items-center justify-between gap-2.5">
        <div className="min-w-0 flex flex-wrap items-baseline gap-x-2.5 gap-y-0.5">
          <h2
            id={headingId}
            className="font-display text-[17px] font-semibold text-[#f4f4f6] shrink-0"
          >
            Movies
          </h2>
          <p className="text-[12px] text-[#858593] truncate">{activeModeMeta.subtitle}</p>
        </div>

        <div className="flex items-center gap-2 shrink-0">
          <div
            role="group"
            aria-label="Movie ranking mode"
            className="inline-flex items-center p-0.5 rounded-lg bg-[#111115] border border-white/[0.075]"
          >
            {MODE_OPTIONS.map((opt) => {
              const active = mode === opt.id;
              return (
                <button
                  key={opt.id}
                  type="button"
                  aria-pressed={active}
                  onClick={() => setMode(opt.id)}
                  className={`btn-press ${modeBtnClass} font-medium whitespace-nowrap cursor-pointer ${
                    active
                      ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                      : "text-[#8e8e9c] hover:text-[#f4f4f6]"
                  }`}
                >
                  {opt.label}
                </button>
              );
            })}
          </div>

          <div className="hidden [@media(hover:hover)_and_(pointer:fine)]:flex items-center gap-1 opacity-0 group-hover/discovery:opacity-100 group-focus-within/discovery:opacity-100 transition-opacity duration-150">
            <button
              type="button"
              onClick={() => scrollRail(-1)}
              aria-label="Scroll movies left"
              className="btn-press h-7 w-7 rounded-md bg-white/[0.05] hover:bg-white/[0.11] text-[#d4d4dc] flex items-center justify-center cursor-pointer"
            >
              <ChevronLeft className="h-4 w-4" />
            </button>
            <button
              type="button"
              onClick={() => scrollRail(1)}
              aria-label="Scroll movies right"
              className="btn-press h-7 w-7 rounded-md bg-white/[0.05] hover:bg-white/[0.11] text-[#d4d4dc] flex items-center justify-center cursor-pointer"
            >
              <ChevronRight className="h-4 w-4" />
            </button>
          </div>
        </div>
      </div>

      {/* Scrollable Genre Filter Strip (All + DISCOVERY_GENRES) */}
      <div
        role="group"
        aria-label="Filter movies by genre"
        className="flex items-center gap-1.5 overflow-x-auto no-scrollbar pb-0.5"
      >
        <button
          type="button"
          aria-pressed={selectedGenre === null}
          onClick={() => setSelectedGenre(null)}
          className={`btn-press shrink-0 ${genreBtnClass} font-medium whitespace-nowrap cursor-pointer ${
            selectedGenre === null
              ? "bg-[#f4f4f6] text-[#08080a] font-semibold border border-transparent"
              : "bg-[#111115] border border-white/[0.075] text-[#9b9ba8] hover:text-[#f4f4f6]"
          }`}
        >
          All
        </button>
        {genreOptions.map((genre) => {
          const active = selectedGenre === genre;
          return (
            <button
              key={genre}
              type="button"
              aria-pressed={active}
              onClick={() => setSelectedGenre(genre)}
              className={`btn-press shrink-0 ${genreBtnClass} font-medium whitespace-nowrap cursor-pointer ${
                active
                  ? "bg-[#f4f4f6] text-[#08080a] font-semibold border border-transparent"
                  : "bg-[#111115] border border-white/[0.075] text-[#9b9ba8] hover:text-[#f4f4f6]"
              }`}
            >
              {genre}
            </button>
          );
        })}
      </div>

      {/* Movie Cards / Loading / Error / Empty */}
      {loading ? (
        <div
          aria-busy="true"
          aria-label="Loading movies"
          className="flex gap-3 overflow-hidden pb-1"
        >
          {[0, 1, 2, 3, 4, 5, 6].map((i) => (
            <div
              key={i}
              className="w-[132px] sm:w-[148px] shrink-0 rounded-xl overflow-hidden bg-[#111115] border border-white/[0.06]"
            >
              <div className="aspect-[2/3] skeleton-shimmer" />
              <div className="px-2.5 py-2 space-y-1.5">
                <div className="h-3 w-4/5 rounded skeleton-shimmer" />
                <div className="h-2.5 w-1/3 rounded skeleton-shimmer" />
              </div>
            </div>
          ))}
        </div>
      ) : error ? (
        <div
          role="alert"
          className="rounded-xl bg-[#111115] border border-rose-500/25 px-3.5 py-3 flex flex-wrap items-center justify-between gap-3"
        >
          <div className="flex items-center gap-2.5 min-w-0">
            <AlertTriangle className="h-4 w-4 text-rose-300 shrink-0" aria-hidden="true" />
            <div className="min-w-0">
              <p className="text-[13px] font-medium text-[#f4f4f6]">
                Couldn’t load {activeModeMeta.label.toLowerCase()} movies
              </p>
              <p className="text-[12px] text-[#9b9ba8] truncate">{error}</p>
            </div>
          </div>
          <button
            type="button"
            onClick={handleRetryDiscovery}
            className={`btn-press shrink-0 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[#f4f4f6] font-medium inline-flex items-center gap-1.5 cursor-pointer ${
              isIos ? "min-h-[44px] px-3.5 text-[12.5px]" : "h-8 px-3 text-[12px]"
            }`}
          >
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
            <span>Retry</span>
          </button>
        </div>
      ) : movies.length === 0 ? (
        <div className="rounded-xl bg-[#111115] border border-white/[0.07] px-4 py-5 flex flex-wrap items-center justify-between gap-3">
          <p className="text-[13px] text-[#9b9ba8]">
            {selectedGenre
              ? mode === "topRated"
                ? `No ${selectedGenre} movies rated 7.0+ in this selection.`
                : `No ${selectedGenre} movies returned right now.`
              : "No movies returned right now."}
          </p>
          <div className="flex items-center gap-2">
            {selectedGenre && (
              <button
                type="button"
                onClick={() => setSelectedGenre(null)}
                className={`btn-press rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[#f4f4f6] font-medium cursor-pointer ${
                  isIos ? "min-h-[44px] px-3.5 text-[12.5px]" : "h-8 px-3 text-[12px]"
                }`}
              >
                Show all genres
              </button>
            )}
            {mode === "topRated" && (
              <button
                type="button"
                onClick={() => setMode("trending")}
                className={`btn-press rounded-lg bg-white/[0.05] hover:bg-white/[0.1] text-[#d4d4dc] font-medium cursor-pointer ${
                  isIos ? "min-h-[44px] px-3.5 text-[12.5px]" : "h-8 px-3 text-[12px]"
                }`}
              >
                Switch to Trending
              </button>
            )}
          </div>
        </div>
      ) : (
        <div ref={scrollerRef} className="flex gap-3 overflow-x-auto no-scrollbar pb-1">
          {movies.map((movie) => {
            const key = getDiscoveryMovieKey(movie);
            return (
              <DiscoveryMovieCard
                key={key}
                movie={movie}
                proxyBaseUrl={proxyBaseUrl}
                cardKey={key}
                isIos={isIos}
                onSelect={handleOpenPreview}
              />
            );
          })}
        </div>
      )}

      <DiscoveryPreviewDialog
        movie={previewMovie}
        proxyBaseUrl={proxyBaseUrl}
        searchCatalog={searchCatalog}
        onOpenTitle={onOpenTitle}
        onPrefetchTitle={onPrefetchTitle}
        onClose={handleClosePreview}
        onPreviewOpenChange={onPreviewOpenChange}
        triggerElRef={triggerElRef}
        isIos={isIos}
      />
    </section>
  );
});
