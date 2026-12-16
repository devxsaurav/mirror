import { memo, useCallback, useEffect, useId, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import {
  AlertTriangle,
  ChevronLeft,
  ChevronRight,
  Loader2,
  RefreshCw,
  Search,
  Star,
  X,
} from "lucide-react";
import {
  DISCOVERY_GENRES,
  type DiscoveryMode,
  type DiscoveryMovie,
  type Ott,
  type SearchItem,
} from "@mirror/client";
import { GenrePills } from "./DetailFacts.tsx";
import { formatImdbRating, formatImdbScoreShort, parseImdbRating } from "./imdbRating.ts";
import { MediaImage } from "./MediaImage.tsx";
import { OttBadge } from "./OttBadge.tsx";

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

export interface RankedCatalogMatch {
  item: SearchItem;
  exactTitle: boolean;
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

const TRAILING_YEAR_RE = /\s*\((\d{4})\)\s*$/;

export function normalizeMovieTitle(title: string): string {
  return title
    .normalize("NFKD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
}

function isExactTitleMatch(candidateTitle: string, movie: DiscoveryMovie): boolean {
  const movieNorm = normalizeMovieTitle(movie.title);
  if (!movieNorm) return false;

  const candidateNorm = normalizeMovieTitle(candidateTitle);
  if (candidateNorm === movieNorm) return true;

  const yearMatch = TRAILING_YEAR_RE.exec(candidateTitle);
  const movieYear = movie.year.trim().slice(0, 4);
  if (yearMatch && movieYear && yearMatch[1] === movieYear) {
    const stripped = normalizeMovieTitle(candidateTitle.replace(TRAILING_YEAR_RE, ""));
    if (stripped === movieNorm) return true;
  }

  return false;
}

/**
 * Verifies returned discovery movies against the active mode and genre:
 * - Deduplicates by IMDb ID while preserving order.
 * - Filters out unrelated genre entries when a genre is selected.
 * - Enforces IMDb >= 7.0 and descending IMDb score order in `topRated` mode.
 * - Preserves Cinemeta popular catalog order in `trending` mode.
 */
export function filterDiscoveryMovies(
  movies: readonly DiscoveryMovie[],
  mode: DiscoveryMode,
  genre: string | null,
): DiscoveryMovie[] {
  const normalizedGenre = genre ? genre.trim().toLowerCase() : null;
  const seen = new Set<string>();
  const out: DiscoveryMovie[] = [];

  for (const movie of movies) {
    const key = movie.imdbId.trim() || `${movie.title.trim().toLowerCase()}:${movie.year.trim()}`;
    if (!movie.title.trim() || seen.has(key)) continue;

    if (normalizedGenre) {
      const hasGenre =
        Array.isArray(movie.genres) &&
        movie.genres.some((g) => g.trim().toLowerCase() === normalizedGenre);
      if (!hasGenre) continue;
    }

    const score = parseImdbRating(movie.imdbRating);
    if (mode === "topRated" && (score === null || score < 7)) {
      continue;
    }

    seen.add(key);
    out.push(movie);
  }

  if (mode === "topRated") {
    return out.sort((a, b) => (parseImdbRating(b.imdbRating) ?? 0) - (parseImdbRating(a.imdbRating) ?? 0));
  }
  return out;
}

/**
 * Ranks actual Mirror catalog search results for a previewed movie without dropping
 * results or making automatic guesses. Exact title matches are surfaced first.
 */
export function rankCatalogMatches(
  movie: DiscoveryMovie,
  results: readonly SearchItem[],
): { matches: RankedCatalogMatch[]; hasExactTitleMatch: boolean } {
  const seen = new Set<string>();
  const deduped: RankedCatalogMatch[] = [];

  for (const item of results) {
    if (!item.id || !item.title.trim()) continue;
    const key = `${item.ott}:${item.id}`;
    if (seen.has(key)) continue;
    seen.add(key);
    deduped.push({
      item,
      exactTitle: isExactTitleMatch(item.title, movie),
    });
  }

  deduped.sort((a, b) => {
    if (a.exactTitle !== b.exactTitle) return a.exactTitle ? -1 : 1;
    const aAnime = a.item.ott === "anime" ? 1 : 0;
    const bAnime = b.item.ott === "anime" ? 1 : 0;
    return aAnime - bAnime;
  });

  return {
    matches: deduped,
    hasExactTitleMatch: deduped.some((m) => m.exactTitle),
  };
}

function getCacheKey(mode: DiscoveryMode, genre: string | null): string {
  return `${mode}:${genre ?? "__all__"}`;
}

function formatErrorMessage(err: unknown, fallback: string): string {
  if (err instanceof Error && err.message.trim()) return err.message.trim();
  const str = typeof err === "string" ? err.trim() : String(err ?? "").trim();
  if (!str || str === "[object Object]") return fallback;
  return str;
}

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
  const [catalogResults, setCatalogResults] = useState<SearchItem[]>([]);
  const [catalogLoading, setCatalogLoading] = useState(false);
  const [catalogError, setCatalogError] = useState<string | null>(null);
  const [catalogSearched, setCatalogSearched] = useState(false);
  const [catalogRetryNonce, setCatalogRetryNonce] = useState(0);

  const scrollerRef = useRef<HTMLDivElement | null>(null);
  const cacheRef = useRef<Map<string, DiscoveryMovie[]>>(new Map());
  const lastRefreshNonceRef = useRef(refreshNonce);
  const fetchSeqRef = useRef(0);
  const searchSeqRef = useRef(0);

  const triggerElRef = useRef<HTMLElement | null>(null);
  const restoreFocusOnCloseRef = useRef(true);
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const closeBtnRef = useRef<HTMLButtonElement | null>(null);

  const loadMoviesRef = useRef(loadMovies);
  loadMoviesRef.current = loadMovies;
  const searchCatalogRef = useRef(searchCatalog);
  searchCatalogRef.current = searchCatalog;
  const onPreviewOpenChangeRef = useRef(onPreviewOpenChange);
  onPreviewOpenChangeRef.current = onPreviewOpenChange;

  const headingId = useId();
  const dialogTitleId = useId();

  const genreOptions = useMemo(() => {
    const seen = new Set<string>(["all"]);
    const normalized: string[] = [];
    for (const raw of genres) {
      const clean = raw.trim();
      if (!clean) continue;
      const lower = clean.toLowerCase();
      if (seen.has(lower)) continue;
      seen.add(lower);
      normalized.push(clean);
    }
    return normalized;
  }, [genres]);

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
    const cacheKey = getCacheKey(mode, selectedGenre);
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
        setError(formatErrorMessage(err, "Couldn’t load movie discovery."));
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

  const closePreview = useCallback((restoreFocus: boolean) => {
    restoreFocusOnCloseRef.current = restoreFocus;
    searchSeqRef.current += 1;
    setPreviewMovie(null);
  }, []);

  // Notify host shell when preview opens/closes (e.g. to suppress global shortcuts on desktop)
  useEffect(() => {
    const open = previewMovie !== null;
    onPreviewOpenChangeRef.current?.(open);
    return () => {
      if (open) {
        onPreviewOpenChangeRef.current?.(false);
      }
    };
  }, [previewMovie]);

  // Move focus into preview dialog on open, and restore focus to triggering card on close
  useEffect(() => {
    if (!previewMovie) return;
    restoreFocusOnCloseRef.current = true;
    const frame = requestAnimationFrame(() => {
      if (closeBtnRef.current) {
        closeBtnRef.current.focus();
      } else {
        dialogRef.current?.focus();
      }
    });

    return () => {
      cancelAnimationFrame(frame);
      if (restoreFocusOnCloseRef.current) {
        const trigger = triggerElRef.current;
        if (trigger && trigger.isConnected) {
          trigger.focus({ preventScroll: true });
        }
      }
    };
  }, [previewMovie]);

  // Capture-phase Escape + Tab focus trap while preview dialog is open
  useEffect(() => {
    if (!previewMovie) return;

    const handleWindowKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        closePreview(true);
        return;
      }

      if (e.key === "Tab" && dialogRef.current) {
        const focusables = Array.from(
          dialogRef.current.querySelectorAll<HTMLElement>(
            'button:not(:disabled), [href], input:not(:disabled), select:not(:disabled), textarea:not(:disabled), [tabindex]:not([tabindex="-1"])',
          ),
        ).filter((el) => el.getAttribute("aria-hidden") !== "true");

        if (focusables.length === 0) {
          e.preventDefault();
          dialogRef.current.focus();
          return;
        }

        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        const active = document.activeElement as HTMLElement | null;

        if (e.shiftKey) {
          if (!active || !dialogRef.current.contains(active) || active === first) {
            e.preventDefault();
            last.focus();
          }
        } else if (!active || !dialogRef.current.contains(active) || active === last) {
          e.preventDefault();
          first.focus();
        }
      }
    };

    window.addEventListener("keydown", handleWindowKeyDown, true);
    return () => {
      window.removeEventListener("keydown", handleWindowKeyDown, true);
    };
  }, [previewMovie, closePreview]);

  // Search Mirror catalog for the previewed movie's title with stale-response protection
  useEffect(() => {
    if (!previewMovie) {
      setCatalogResults([]);
      setCatalogLoading(false);
      setCatalogError(null);
      setCatalogSearched(false);
      return;
    }

    const query = previewMovie.title.trim();
    const seq = ++searchSeqRef.current;

    if (!query) {
      setCatalogResults([]);
      setCatalogLoading(false);
      setCatalogError(null);
      setCatalogSearched(true);
      return;
    }

    setCatalogResults([]);
    setCatalogError(null);
    setCatalogLoading(true);
    setCatalogSearched(false);

    searchCatalogRef
      .current("all", query)
      .then((items) => {
        if (searchSeqRef.current !== seq) return;
        setCatalogResults(Array.isArray(items) ? items : []);
        setCatalogError(null);
        setCatalogSearched(true);
        setCatalogLoading(false);
      })
      .catch((err) => {
        if (searchSeqRef.current !== seq) return;
        setCatalogResults([]);
        setCatalogError(formatErrorMessage(err, "Couldn’t search Mirror catalog."));
        setCatalogSearched(true);
        setCatalogLoading(false);
      });

    return () => {
      searchSeqRef.current += 1;
    };
  }, [previewMovie, catalogRetryNonce]);

  const rankedMatches = useMemo(() => {
    if (!previewMovie) return { matches: [] as RankedCatalogMatch[], hasExactTitleMatch: false };
    return rankCatalogMatches(previewMovie, catalogResults);
  }, [previewMovie, catalogResults]);

  const scrollRail = (dir: number) => {
    const el = scrollerRef.current;
    if (!el) return;
    el.scrollBy({ left: dir * el.clientWidth * 0.82, behavior: "smooth" });
  };

  const handleRetryDiscovery = () => {
    cacheRef.current.delete(getCacheKey(mode, selectedGenre));
    setRetryNonce((n) => n + 1);
  };

  const handleOpenPreview = (movie: DiscoveryMovie, triggerEl: HTMLElement) => {
    triggerElRef.current = triggerEl;
    setPreviewMovie(movie);
  };

  const handleSelectCatalogResult = (item: SearchItem) => {
    closePreview(false);
    onOpenTitle(item.ott, item.id);
  };

  const modeBtnClass = isIos
    ? "min-h-[44px] px-3.5 rounded-lg text-[12.5px]"
    : "h-7 px-2.5 rounded-md text-[12px]";
  const genreBtnClass = isIos
    ? "min-h-[44px] px-3.5 rounded-full text-[12.5px]"
    : "h-7 px-2.5 rounded-full text-[12px]";

  const previewScoreText = previewMovie ? formatImdbRating(previewMovie.imdbRating) : null;
  const previewYear = previewMovie?.year.trim().slice(0, 4) ?? "";
  const allMatchesExact =
    rankedMatches.matches.length > 0 && rankedMatches.matches.every((m) => m.exactTitle);

  const previewModal =
    previewMovie && typeof document !== "undefined"
      ? createPortal(
          <div
            className="animate-backdrop fixed inset-0 z-50 bg-black/72 flex items-end sm:items-center justify-center sm:p-4"
            onClick={() => closePreview(true)}
            onTouchStart={(e) => e.stopPropagation()}
            onTouchMove={(e) => e.stopPropagation()}
          >
            <div
              ref={dialogRef}
              tabIndex={-1}
              role="dialog"
              aria-modal="true"
              aria-labelledby={dialogTitleId}
              className="animate-modal surface-popover w-full sm:max-w-[560px] max-h-[88vh] flex flex-col rounded-t-2xl sm:rounded-2xl overflow-hidden outline-none"
              onClick={(e) => e.stopPropagation()}
            >
              {/* Top drag-affordance hairline on mobile + header */}
              <div className="flex items-start gap-3.5 p-4 sm:p-5 pb-3.5">
                <div className="w-[84px] sm:w-[98px] aspect-[2/3] shrink-0 rounded-xl overflow-hidden bg-[#111115] border border-white/[0.08]">
                  <MediaImage
                    proxyBaseUrl={proxyBaseUrl}
                    src={previewMovie.poster}
                    alt={previewMovie.title}
                    fallbackLabel={previewMovie.title}
                    eager
                    className="object-top"
                  />
                </div>

                <div className="flex-1 min-w-0 space-y-2">
                  <div className="flex items-start justify-between gap-2">
                    <h3
                      id={dialogTitleId}
                      className="font-display text-[19px] sm:text-[21px] font-semibold leading-tight text-[#f4f4f6] break-words"
                    >
                      {previewMovie.title}
                    </h3>
                    <button
                      ref={closeBtnRef}
                      type="button"
                      onClick={() => closePreview(true)}
                      aria-label="Close movie preview"
                      className={`btn-press shrink-0 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] text-[#9b9ba8] hover:text-[#f4f4f6] flex items-center justify-center cursor-pointer ${
                        isIos ? "min-h-[44px] min-w-[44px] -mt-1 -mr-1" : "h-7.5 w-7.5"
                      }`}
                    >
                      <X className="h-4 w-4" aria-hidden="true" />
                    </button>
                  </div>

                  <div className="flex flex-wrap items-center gap-2 text-[12px]">
                    {previewYear && (
                      <span className="font-mono-num tabular-nums text-[#c8c8d2]">
                        {previewYear}
                      </span>
                    )}
                    {previewScoreText && (
                      <span
                        aria-label={`IMDb rating ${previewScoreText}`}
                        className="inline-flex items-center gap-1 px-1.5 py-0.5 rounded bg-[#e5a93b]/15 border border-[#e5a93b]/30 text-[#f3ca74] font-mono-num tabular-nums font-medium"
                      >
                        <Star className="h-3 w-3 fill-current" aria-hidden="true" />
                        <span>IMDb {previewScoreText}</span>
                      </span>
                    )}
                  </div>

                  {previewMovie.genres.length > 0 && <GenrePills genres={previewMovie.genres} />}
                </div>
              </div>

              {/* Scrollable body: Overview + Mirror Catalog Availability */}
              <div className="flex-1 overflow-y-auto px-4 sm:px-5 pb-[calc(16px+env(safe-area-inset-bottom,0px))] sm:pb-5 space-y-4">
                {previewMovie.overview.trim() && (
                  <p className="text-[13.5px] leading-[1.6] text-[#c8c8d2]">
                    {previewMovie.overview.trim()}
                  </p>
                )}

                <div className="border-t border-white/[0.08] pt-3.5 space-y-2.5">
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-1.5 text-[12.5px] font-semibold text-[#f4f4f6]">
                      <Search className="h-3.5 w-3.5 text-[#9b9ba8]" aria-hidden="true" />
                      <span>Mirror catalog</span>
                    </div>
                    <span className="font-mono-num text-[11.5px] text-[#858593]">
                      {catalogLoading
                        ? "Checking…"
                        : catalogError
                          ? "Unavailable"
                          : rankedMatches.matches.length === 0 && catalogSearched
                            ? "Not found"
                            : rankedMatches.hasExactTitleMatch
                              ? `${rankedMatches.matches.length} ${rankedMatches.matches.length === 1 ? "match" : "matches"}`
                              : `${rankedMatches.matches.length} possible ${rankedMatches.matches.length === 1 ? "match" : "matches"}`}
                    </span>
                  </div>

                  {catalogLoading ? (
                    <div aria-live="polite" className="space-y-2">
                      <div className="flex items-center gap-2 text-[12.5px] text-[#9b9ba8]">
                        <Loader2 className="h-3.5 w-3.5 animate-spin text-[#e5a93b]" aria-hidden="true" />
                        <span>Searching Mirror for “{previewMovie.title}”…</span>
                      </div>
                      <div className="space-y-1.5">
                        {[0, 1].map((i) => (
                          <div
                            key={i}
                            className="h-14 rounded-xl skeleton-shimmer border border-white/[0.05]"
                          />
                        ))}
                      </div>
                    </div>
                  ) : catalogError ? (
                    <div
                      role="alert"
                      className="rounded-xl bg-rose-500/10 border border-rose-500/25 p-3 flex flex-wrap items-center justify-between gap-3"
                    >
                      <div className="min-w-0 space-y-0.5">
                        <p className="text-[12.5px] font-medium text-rose-100">
                          Couldn’t check Mirror availability
                        </p>
                        <p className="text-[11.5px] text-rose-200/85 break-words">{catalogError}</p>
                      </div>
                      <button
                        type="button"
                        onClick={() => setCatalogRetryNonce((n) => n + 1)}
                        className={`btn-press shrink-0 rounded-lg bg-rose-500/20 hover:bg-rose-500/30 text-rose-100 font-medium inline-flex items-center gap-1.5 cursor-pointer ${
                          isIos ? "min-h-[44px] px-3.5 text-[12.5px]" : "h-8 px-3 text-[12px]"
                        }`}
                      >
                        <RefreshCw className="h-3 w-3" aria-hidden="true" />
                        <span>Retry</span>
                      </button>
                    </div>
                  ) : rankedMatches.matches.length === 0 ? (
                    <div className="rounded-xl bg-[#111115] border border-white/[0.07] p-3.5 space-y-2.5">
                      <div className="space-y-1">
                        <p className="text-[13px] font-medium text-[#f4f4f6]">
                          No matches found in Mirror
                        </p>
                        <p className="text-[12px] leading-relaxed text-[#9b9ba8]">
                          Try again later. Catalog availability can change.
                        </p>
                      </div>
                      <div className="flex flex-wrap items-center gap-2">
                        <button
                          type="button"
                          onClick={() => setCatalogRetryNonce((n) => n + 1)}
                          className={`btn-press rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[#e4e4ec] font-medium inline-flex items-center gap-1.5 cursor-pointer ${
                            isIos ? "min-h-[44px] px-3.5 text-[12.5px]" : "h-8 px-3 text-[12px]"
                          }`}
                        >
                          <RefreshCw className="h-3 w-3" aria-hidden="true" />
                          <span>Retry search</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => closePreview(true)}
                          className={`btn-press rounded-lg bg-white/[0.04] hover:bg-white/[0.09] text-[#c8c8d2] font-medium cursor-pointer ${
                            isIos ? "min-h-[44px] px-3.5 text-[12.5px]" : "h-8 px-3 text-[12px]"
                          }`}
                        >
                          Back to movies
                        </button>
                      </div>
                    </div>
                  ) : (
                    <div className="space-y-2">
                      <p className="text-[12px] text-[#9b9ba8]">
                        {rankedMatches.hasExactTitleMatch
                          ? "Check the release year on the title page before playing."
                          : "No exact title match. Check the title and year before playing."}
                      </p>
                      <div className="space-y-1.5 max-h-[248px] overflow-y-auto pr-0.5">
                        {rankedMatches.matches.map(({ item, exactTitle }) => (
                          <button
                            key={`${item.ott}:${item.id}`}
                            type="button"
                            onMouseEnter={() => onPrefetchTitle?.(item.ott, item.id)}
                            onClick={() => handleSelectCatalogResult(item)}
                            className={`btn-press w-full rounded-xl bg-[#111115] hover:bg-[#17171d] border border-white/[0.075] hover:border-white/[0.16] px-2.5 py-2 flex items-center gap-3 text-left cursor-pointer ${
                              isIos ? "min-h-[56px]" : ""
                            }`}
                          >
                            <div
                              className={`${
                                item.ott === "anime"
                                  ? "w-[36px] aspect-[2/3]"
                                  : "w-[64px] aspect-video"
                              } shrink-0 rounded-lg overflow-hidden bg-[#0c0c10] border border-white/[0.08]`}
                            >
                              <MediaImage
                                proxyBaseUrl={proxyBaseUrl}
                                src={item.poster}
                                alt=""
                                eager
                                className={item.ott === "anime" ? "object-top" : undefined}
                              />
                            </div>

                            <div className="flex-1 min-w-0 space-y-1">
                              <p className="text-[13px] font-medium text-[#f4f4f6] truncate">
                                {item.title}
                              </p>
                              <div className="flex flex-wrap items-center gap-1.5">
                                <OttBadge ott={item.ott} />
                                {exactTitle && !allMatchesExact && (
                                  <span className="px-1.5 py-0.5 rounded text-[10px] font-medium bg-emerald-500/15 text-emerald-300">
                                    Exact title
                                  </span>
                                )}
                              </div>
                            </div>

                            <ChevronRight
                              className="h-4 w-4 text-[#858593] shrink-0"
                              aria-hidden="true"
                            />
                          </button>
                        ))}
                      </div>
                    </div>
                  )}
                </div>
              </div>
            </div>
          </div>,
          document.body,
        )
      : null;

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
            const shortScore = formatImdbScoreShort(movie.imdbRating);
            const yearText = movie.year.trim().slice(0, 4);
            const cardAriaLabel = [
              movie.title,
              yearText || null,
              shortScore ? `IMDb ${shortScore} out of 10` : null,
            ]
              .filter(Boolean)
              .join(", ");

            return (
              <button
                key={movie.imdbId || `${movie.title}:${yearText}`}
                type="button"
                aria-label={cardAriaLabel}
                onClick={(e) => handleOpenPreview(movie, e.currentTarget)}
                className="card-tile btn-press group relative w-[132px] sm:w-[148px] shrink-0 text-left rounded-xl overflow-hidden bg-[#111115] border border-white/[0.07] cursor-pointer"
              >
                <div className="relative aspect-[2/3] overflow-hidden bg-[#0c0c10]">
                  <MediaImage
                    proxyBaseUrl={proxyBaseUrl}
                    src={movie.poster}
                    alt={movie.title}
                    fallbackLabel={movie.title}
                    className="object-top"
                  />
                  {shortScore && (
                    <span
                      aria-hidden="true"
                      className="absolute top-2 right-2 px-1.5 py-0.5 rounded-md bg-[#08080a]/85 border border-white/[0.12] font-mono-num tabular-nums text-[10.5px] font-medium text-[#f3ca74] inline-flex items-center gap-0.5"
                    >
                      <Star className="h-2.5 w-2.5 fill-current" />
                      <span>{shortScore}</span>
                    </span>
                  )}
                </div>

                <div className="px-2.5 py-2 space-y-0.5 min-w-0">
                  <p className="text-[12.5px] font-medium text-[#f4f4f6] leading-snug truncate">
                    {movie.title}
                  </p>
                  {yearText && (
                    <p className="font-mono-num tabular-nums text-[11px] text-[#858593] truncate">
                      {yearText}
                    </p>
                  )}
                </div>
              </button>
            );
          })}
        </div>
      )}

      {previewModal}
    </section>
  );
});
