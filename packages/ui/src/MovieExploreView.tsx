import {
  memo,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type MutableRefObject,
  type ReactNode,
  type TouchEvent,
} from "react";
import { Loader2, X } from "lucide-react";
import {
  DISCOVERY_GENRES,
  type DiscoveryMode,
  type DiscoveryMovie,
  type Ott,
  type SearchItem,
} from "@mirror/client";
import {
  DiscoveryPreviewDialog,
  DiscoveryShelfRail,
  diversifyShelfMovies,
  filterDiscoveryMovies,
  formatDiscoveryError,
  getDiscoveryCacheKey,
  getDiscoveryMovieKey,
  normalizeDiscoveryGenres,
  type DiscoveryShelfStatus,
} from "./discoveryShared.tsx";

export interface ExploreViewState {
  selectedGenre: string | null;
  scrollTop: number;
  shelfScrollLeft: Record<string, number>;
  cache: Map<string, DiscoveryMovie[]>;
  activatedGenres: string[];
  lastOpenedCardKey: string | null;
}

export interface MovieExploreViewProps {
  proxyBaseUrl: string;
  loadMovies: (mode: DiscoveryMode, genre: string | null, forceRefresh?: boolean) => Promise<DiscoveryMovie[]>;
  searchCatalog: (ott: Ott | "all", query: string) => Promise<SearchItem[]>;
  onOpenTitle: (ott: Ott, id: string) => void;
  onPrefetchTitle?: (ott: Ott, id: string) => void;
  onPreviewOpenChange?: (open: boolean) => void;
  variant?: "desktop" | "ios";
  genres?: readonly string[];
  /** Increment to invalidate cached results and reload visible shelves. */
  refreshNonce?: number;
  /** Flip from false -> true when returning from TitleDetailView to restore scroll & focus. */
  visible?: boolean;
  /** Optional host-owned ref preserving selected genre, scroll offsets, and shelf cache. */
  stateRef?: MutableRefObject<ExploreViewState | null>;
  /** Optional top bar rendered inside the sticky header above the genre filter strip. */
  headerContent?: ReactNode;
  /** Optional banner rendered at the top of the scrollable body (e.g. offline notice). */
  topBanner?: ReactNode;
  /** When true, avoids triggering new network fetches (e.g. offline mode). */
  paused?: boolean;
  /** Enable macOS Tauri window drag region on the sticky header. */
  headerDragRegion?: boolean;
  /** Optional pull-to-refresh callback for iOS. */
  onRefresh?: () => Promise<void> | void;
  /** Eagerly activated genre shelves when IntersectionObserver is unavailable (default 2). */
  initialEagerGenres?: number;
  /** Max concurrent genre shelf network fetches (default 2). */
  maxConcurrentGenreLoads?: number;
}

interface ShelfState {
  status: DiscoveryShelfStatus;
  movies: DiscoveryMovie[];
  error: string | null;
}

const IDLE_SHELF: ShelfState = { status: "idle", movies: [], error: null };
const LOADING_SHELF: ShelfState = { status: "loading", movies: [], error: null };

export function createEmptyExploreState(): ExploreViewState {
  return {
    selectedGenre: null,
    scrollTop: 0,
    shelfScrollLeft: {},
    cache: new Map(),
    activatedGenres: [],
    lastOpenedCardKey: null,
  };
}

export const MovieExploreView = memo(function MovieExploreView({
  proxyBaseUrl,
  loadMovies,
  searchCatalog,
  onOpenTitle,
  onPrefetchTitle,
  onPreviewOpenChange,
  variant = "desktop",
  genres = DISCOVERY_GENRES,
  refreshNonce = 0,
  visible = true,
  stateRef,
  headerContent,
  topBanner,
  paused = false,
  headerDragRegion = false,
  onRefresh,
  initialEagerGenres = 2,
  maxConcurrentGenreLoads = 2,
}: MovieExploreViewProps) {
  const isIos = variant === "ios";
  const genreOptions = useMemo(() => normalizeDiscoveryGenres(genres), [genres]);
  const hasIntersectionObserver = typeof IntersectionObserver !== "undefined";

  const initialSaved = stateRef?.current ?? null;

  const [selectedGenre, setSelectedGenre] = useState<string | null>(
    () => initialSaved?.selectedGenre ?? null,
  );
  const [internalRefreshNonce, setInternalRefreshNonce] = useState(0);
  const effectiveRefreshNonce = refreshNonce + internalRefreshNonce;

  const cacheRef = useRef<Map<string, DiscoveryMovie[]>>(
    initialSaved?.cache ?? new Map<string, DiscoveryMovie[]>(),
  );
  const scrollTopRef = useRef<number>(initialSaved?.scrollTop ?? 0);
  const shelfScrollLeftRef = useRef<Record<string, number>>({
    ...(initialSaved?.shelfScrollLeft ?? {}),
  });
  const activatedGenresRef = useRef<Set<string>>(new Set(initialSaved?.activatedGenres ?? []));
  const lastOpenedCardKeyRef = useRef<string | null>(initialSaved?.lastOpenedCardKey ?? null);

  const [trending, setTrending] = useState<ShelfState>(() => {
    const cached = cacheRef.current.get(getDiscoveryCacheKey("trending", initialSaved?.selectedGenre ?? null));
    if (cached) return { status: "ready", movies: cached, error: null };
    return paused ? IDLE_SHELF : LOADING_SHELF;
  });
  const [topRated, setTopRated] = useState<ShelfState>(() => {
    const cached = cacheRef.current.get(getDiscoveryCacheKey("topRated", initialSaved?.selectedGenre ?? null));
    if (cached) return { status: "ready", movies: cached, error: null };
    return paused ? IDLE_SHELF : LOADING_SHELF;
  });
  const [genreShelves, setGenreShelves] = useState<Record<string, ShelfState>>(() => {
    const next: Record<string, ShelfState> = {};
    for (const genre of activatedGenresRef.current) {
      const cached = cacheRef.current.get(getDiscoveryCacheKey("trending", genre));
      if (cached) {
        next[genre] = { status: "ready", movies: cached, error: null };
      }
    }
    return next;
  });

  const [trendingRetryNonce, setTrendingRetryNonce] = useState(0);
  const [topRatedRetryNonce, setTopRatedRetryNonce] = useState(0);
  const [previewMovie, setPreviewMovie] = useState<DiscoveryMovie | null>(null);
  const [scrolled, setScrolled] = useState(() => (initialSaved?.scrollTop ?? 0) > 12);

  // Pull-to-refresh state (iOS)
  const [pullOffset, setPullOffset] = useState(0);
  const [pullRefreshing, setPullRefreshing] = useState(false);
  const touchStartYRef = useRef<number | null>(null);
  const touchStartXRef = useRef<number | null>(null);
  const touchIgnoredRef = useRef<boolean>(false);

  const scrollContainerRef = useRef<HTMLDivElement | null>(null);
  const shelfScrollerElsRef = useRef<Map<string, HTMLDivElement>>(new Map());
  const cardElsRef = useRef<Map<string, HTMLButtonElement>>(new Map());
  const genreSectionElsRef = useRef<Map<string, HTMLElement>>(new Map());
  const genreSectionCallbacksRef = useRef<Map<string, (el: HTMLElement | null) => void>>(
    new Map(),
  );
  const observerRef = useRef<IntersectionObserver | null>(null);
  const triggerElRef = useRef<HTMLElement | null>(null);

  const mountedRef = useRef(true);
  const lastRefreshNonceRef = useRef(effectiveRefreshNonce);
  const prevGenreRef = useRef<string | null>(selectedGenre);
  const prevVisibleRef = useRef<boolean>(visible);

  const trendingSeqRef = useRef(0);
  const topRatedSeqRef = useRef(0);
  const genreEpochRef = useRef(0);
  const genreSeqRef = useRef<Record<string, number>>({});
  const genreQueueRef = useRef<string[]>([]);
  const inFlightGenresRef = useRef<Set<string>>(new Set());
  const genreStatusRef = useRef<Record<string, DiscoveryShelfStatus>>({});

  // Initialize sync genre status map from pre-hydrated cache
  if (Object.keys(genreStatusRef.current).length === 0 && Object.keys(genreShelves).length > 0) {
    for (const [g, st] of Object.entries(genreShelves)) {
      genreStatusRef.current[g] = st.status;
    }
  }

  const loadMoviesRef = useRef(loadMovies);
  loadMoviesRef.current = loadMovies;
  const refreshKeys = useRef(new Set<string>());
  const fetchShelf = useCallback((mode: DiscoveryMode, genre: string | null) => {
    const force = refreshKeys.current.delete(getDiscoveryCacheKey(mode, genre));
    return force ? loadMoviesRef.current(mode, genre, true) : loadMoviesRef.current(mode, genre);
  }, []);
  const pausedRef = useRef(paused);
  pausedRef.current = paused;
  const selectedGenreRef = useRef(selectedGenre);
  selectedGenreRef.current = selectedGenre;
  const maxConcurrentRef = useRef(Math.max(1, maxConcurrentGenreLoads));
  maxConcurrentRef.current = Math.max(1, maxConcurrentGenreLoads);
  const onRefreshRef = useRef(onRefresh);
  onRefreshRef.current = onRefresh;

  const syncHostState = useCallback(() => {
    if (!stateRef) return;
    stateRef.current = {
      selectedGenre: selectedGenreRef.current,
      scrollTop: scrollTopRef.current,
      shelfScrollLeft: { ...shelfScrollLeftRef.current },
      cache: cacheRef.current,
      activatedGenres: Array.from(activatedGenresRef.current),
      lastOpenedCardKey: lastOpenedCardKeyRef.current,
    };
  }, [stateRef]);

  useEffect(() => {
    mountedRef.current = true;
    syncHostState();
    return () => {
      mountedRef.current = false;
      syncHostState();
    };
  }, [syncHostState]);

  const pumpGenreQueue = useCallback(() => {
    if (!mountedRef.current || pausedRef.current || selectedGenreRef.current !== null) return;

    while (
      inFlightGenresRef.current.size < maxConcurrentRef.current &&
      genreQueueRef.current.length > 0
    ) {
      const genre = genreQueueRef.current.shift()!;
      const currentStatus = genreStatusRef.current[genre] ?? "idle";
      if (currentStatus === "loading" || currentStatus === "ready") continue;

      const cacheKey = getDiscoveryCacheKey("trending", genre);
      const cached = cacheRef.current.get(cacheKey);
      if (cached) {
        genreStatusRef.current[genre] = "ready";
        setGenreShelves((prev) => ({
          ...prev,
          [genre]: { status: "ready", movies: cached, error: null },
        }));
        continue;
      }

      const epoch = genreEpochRef.current;
      const seq = (genreSeqRef.current[genre] ?? 0) + 1;
      genreSeqRef.current[genre] = seq;
      inFlightGenresRef.current.add(genre);
      genreStatusRef.current[genre] = "loading";
      setGenreShelves((prev) => ({
        ...prev,
        [genre]: { status: "loading", movies: [], error: null },
      }));

      fetchShelf("trending", genre)
        .then((raw) => {
          if (
            !mountedRef.current ||
            genreEpochRef.current !== epoch ||
            genreSeqRef.current[genre] !== seq
          ) {
            return;
          }
          inFlightGenresRef.current.delete(genre);
          const filtered = filterDiscoveryMovies(Array.isArray(raw) ? raw : [], "trending", genre);
          if (filtered.length > 0) {
            cacheRef.current.set(cacheKey, filtered);
          }
          genreStatusRef.current[genre] = "ready";
          setGenreShelves((prev) => ({
            ...prev,
            [genre]: { status: "ready", movies: filtered, error: null },
          }));
          syncHostState();
          pumpGenreQueue();
        })
        .catch((err) => {
          if (
            !mountedRef.current ||
            genreEpochRef.current !== epoch ||
            genreSeqRef.current[genre] !== seq
          ) {
            return;
          }
          inFlightGenresRef.current.delete(genre);
          genreStatusRef.current[genre] = "error";
          setGenreShelves((prev) => ({
            ...prev,
            [genre]: {
              status: "error",
              movies: [],
              error: formatDiscoveryError(err, `Couldn’t load ${genre} movies.`),
            },
          }));
          pumpGenreQueue();
        });
    }
  }, [syncHostState]);

  const activateGenre = useCallback(
    (genre: string, prioritize = false) => {
      activatedGenresRef.current.add(genre);
      syncHostState();
      const st = genreStatusRef.current[genre] ?? "idle";
      if (st === "loading" || st === "ready") return;
      if (!genreQueueRef.current.includes(genre)) {
        if (prioritize) {
          genreQueueRef.current.unshift(genre);
        } else {
          genreQueueRef.current.push(genre);
        }
      }
      pumpGenreQueue();
    },
    [pumpGenreQueue, syncHostState],
  );

  // Invalidate cache & reload active shelves when refreshNonce increments
  useEffect(() => {
    if (lastRefreshNonceRef.current === effectiveRefreshNonce) return;
    lastRefreshNonceRef.current = effectiveRefreshNonce;

    const genreFilter = selectedGenreRef.current;
    refreshKeys.current = new Set([
      getDiscoveryCacheKey("trending", genreFilter),
      getDiscoveryCacheKey("topRated", genreFilter),
    ]);
    cacheRef.current.clear();
    genreEpochRef.current += 1;
    genreStatusRef.current = {};
    genreQueueRef.current = [];
    inFlightGenresRef.current.clear();
    setGenreShelves({});

    if (!pausedRef.current && selectedGenreRef.current === null) {
      for (const genre of genreOptions) {
        if (activatedGenresRef.current.has(genre)) {
          refreshKeys.current.add(getDiscoveryCacheKey("trending", genre));
          genreQueueRef.current.push(genre);
        }
      }
      pumpGenreQueue();
    }
    syncHostState();
  }, [effectiveRefreshNonce, genreOptions, pumpGenreQueue, syncHostState]);

  // Independent Trending ranking shelf fetch (with stale-response protection)
  useEffect(() => {
    const cacheKey = getDiscoveryCacheKey("trending", selectedGenre);
    const cached = cacheRef.current.get(cacheKey);
    const seq = ++trendingSeqRef.current;

    if (cached) {
      setTrending({ status: "ready", movies: cached, error: null });
      return () => {
        trendingSeqRef.current += 1;
      };
    }

    if (paused) {
      setTrending(IDLE_SHELF);
      return () => {
        trendingSeqRef.current += 1;
      };
    }

    setTrending(LOADING_SHELF);

    fetchShelf("trending", selectedGenre)
      .then((raw) => {
        if (trendingSeqRef.current !== seq || !mountedRef.current) return;
        const filtered = filterDiscoveryMovies(
          Array.isArray(raw) ? raw : [],
          "trending",
          selectedGenre,
        );
        if (filtered.length > 0) {
          cacheRef.current.set(cacheKey, filtered);
        }
        setTrending({ status: "ready", movies: filtered, error: null });
        syncHostState();
      })
      .catch((err) => {
        if (trendingSeqRef.current !== seq || !mountedRef.current) return;
        setTrending({
          status: "error",
          movies: [],
          error: formatDiscoveryError(err, "Couldn’t load trending movies."),
        });
      });

    return () => {
      trendingSeqRef.current += 1;
    };
  }, [selectedGenre, trendingRetryNonce, effectiveRefreshNonce, paused, syncHostState]);

  // Independent Highly rated (7.0+ IMDb) ranking shelf fetch (with stale-response protection)
  useEffect(() => {
    const cacheKey = getDiscoveryCacheKey("topRated", selectedGenre);
    const cached = cacheRef.current.get(cacheKey);
    const seq = ++topRatedSeqRef.current;

    if (cached) {
      setTopRated({ status: "ready", movies: cached, error: null });
      return () => {
        topRatedSeqRef.current += 1;
      };
    }

    if (paused) {
      setTopRated(IDLE_SHELF);
      return () => {
        topRatedSeqRef.current += 1;
      };
    }

    setTopRated(LOADING_SHELF);

    fetchShelf("topRated", selectedGenre)
      .then((raw) => {
        if (topRatedSeqRef.current !== seq || !mountedRef.current) return;
        const filtered = filterDiscoveryMovies(
          Array.isArray(raw) ? raw : [],
          "topRated",
          selectedGenre,
        );
        if (filtered.length > 0) {
          cacheRef.current.set(cacheKey, filtered);
        }
        setTopRated({ status: "ready", movies: filtered, error: null });
        syncHostState();
      })
      .catch((err) => {
        if (topRatedSeqRef.current !== seq || !mountedRef.current) return;
        setTopRated({
          status: "error",
          movies: [],
          error: formatDiscoveryError(err, "Couldn’t load highly rated movies."),
        });
      });

    return () => {
      topRatedSeqRef.current += 1;
    };
  }, [selectedGenre, topRatedRetryNonce, effectiveRefreshNonce, paused, syncHostState]);

  // Lazy-load vertically stacked genre shelves without network fanout
  useEffect(() => {
    if (selectedGenre !== null || paused) {
      observerRef.current?.disconnect();
      observerRef.current = null;
      return;
    }

    // Re-hydrate or re-queue any previously activated genres when returning to All
    for (const genre of genreOptions) {
      if (activatedGenresRef.current.has(genre)) {
        const st = genreStatusRef.current[genre] ?? "idle";
        if (st === "idle") {
          activateGenre(genre);
        }
      }
    }

    if (!hasIntersectionObserver) {
      const eagerCount = Math.max(0, Math.min(initialEagerGenres, genreOptions.length));
      for (let i = 0; i < eagerCount; i += 1) {
        activateGenre(genreOptions[i]);
      }
      pumpGenreQueue();
      return;
    }

    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (!entry.isIntersecting) continue;
          const genre = entry.target.getAttribute("data-genre");
          if (genre) {
            activateGenre(genre);
            observer.unobserve(entry.target);
          }
        }
      },
      {
        root: scrollContainerRef.current,
        rootMargin: "200px 0px",
        threshold: 0.01,
      },
    );

    observerRef.current = observer;
    genreSectionElsRef.current.forEach((el, genre) => {
      const st = genreStatusRef.current[genre] ?? "idle";
      if (st === "idle" && !activatedGenresRef.current.has(genre)) {
        observer.observe(el);
      }
    });
    pumpGenreQueue();

    return () => {
      observer.disconnect();
      if (observerRef.current === observer) {
        observerRef.current = null;
      }
    };
  }, [
    selectedGenre,
    paused,
    genreOptions,
    hasIntersectionObserver,
    initialEagerGenres,
    activateGenre,
    pumpGenreQueue,
  ]);

  // Reset scroll offsets when user explicitly switches genre filter
  useEffect(() => {
    if (prevGenreRef.current === selectedGenre) return;
    prevGenreRef.current = selectedGenre;
    scrollTopRef.current = 0;
    shelfScrollLeftRef.current["trending"] = 0;
    shelfScrollLeftRef.current["topRated"] = 0;
    if (scrollContainerRef.current) {
      scrollContainerRef.current.scrollTop = 0;
    }
    const trendingEl = shelfScrollerElsRef.current.get("trending");
    if (trendingEl) trendingEl.scrollLeft = 0;
    const topRatedEl = shelfScrollerElsRef.current.get("topRated");
    if (topRatedEl) topRatedEl.scrollLeft = 0;
    setScrolled(false);
    syncHostState();
  }, [selectedGenre, syncHostState]);

  const restoreScrollOffsets = useCallback(() => {
    const container = scrollContainerRef.current;
    if (container && scrollTopRef.current > 0) {
      container.scrollTop = scrollTopRef.current;
    }
    shelfScrollerElsRef.current.forEach((el, shelfId) => {
      const savedLeft = shelfScrollLeftRef.current[shelfId];
      if (typeof savedLeft === "number" && savedLeft > 0) {
        el.scrollLeft = savedLeft;
      }
    });
  }, []);

  // Restore scroll offsets on initial remount from stateRef
  useEffect(() => {
    restoreScrollOffsets();
    const frame = requestAnimationFrame(restoreScrollOffsets);
    return () => cancelAnimationFrame(frame);
  }, [restoreScrollOffsets]);

  // Restore scroll offsets & card focus when returning from TitleDetailView (visible: false -> true)
  useEffect(() => {
    const wasVisible = prevVisibleRef.current;
    prevVisibleRef.current = visible;
    if (!wasVisible && visible) {
      restoreScrollOffsets();
      const frame = requestAnimationFrame(() => {
        restoreScrollOffsets();
        const key = lastOpenedCardKeyRef.current;
        if (key) {
          const el = cardElsRef.current.get(key);
          if (el && el.isConnected) {
            el.focus({ preventScroll: true });
          }
        }
      });
      return () => cancelAnimationFrame(frame);
    }
  }, [visible, restoreScrollOffsets]);

  const registerScrollerRef = useCallback((shelfId: string, el: HTMLDivElement | null) => {
    if (el) {
      shelfScrollerElsRef.current.set(shelfId, el);
      const savedLeft = shelfScrollLeftRef.current[shelfId];
      if (typeof savedLeft === "number" && savedLeft > 0) {
        el.scrollLeft = savedLeft;
      }
    } else {
      shelfScrollerElsRef.current.delete(shelfId);
    }
  }, []);

  const registerCardRef = useCallback((cardKey: string, el: HTMLButtonElement | null) => {
    if (el) {
      cardElsRef.current.set(cardKey, el);
    } else {
      cardElsRef.current.delete(cardKey);
    }
  }, []);

  const getGenreSectionRef = useCallback((genre: string) => {
    let cb = genreSectionCallbacksRef.current.get(genre);
    if (!cb) {
      cb = (el: HTMLElement | null) => {
        const prev = genreSectionElsRef.current.get(genre);
        if (prev && prev !== el) {
          observerRef.current?.unobserve(prev);
        }
        if (el) {
          el.setAttribute("data-genre", genre);
          genreSectionElsRef.current.set(genre, el);
          const st = genreStatusRef.current[genre] ?? "idle";
          if (st === "idle" && !activatedGenresRef.current.has(genre)) {
            observerRef.current?.observe(el);
          }
        } else {
          genreSectionElsRef.current.delete(genre);
        }
      };
      genreSectionCallbacksRef.current.set(genre, cb);
    }
    return cb;
  }, []);

  const handleShelfScrollLeftChange = useCallback(
    (shelfId: string, scrollLeft: number) => {
      shelfScrollLeftRef.current[shelfId] = scrollLeft;
      syncHostState();
    },
    [syncHostState],
  );

  const handleOpenPreview = useCallback(
    (movie: DiscoveryMovie, triggerEl: HTMLElement, cardKey: string) => {
      triggerElRef.current = triggerEl;
      lastOpenedCardKeyRef.current = cardKey;
      syncHostState();
      setPreviewMovie(movie);
    },
    [syncHostState],
  );

  const handleClosePreview = useCallback(
    (restoreFocus: boolean) => {
      if (restoreFocus) {
        lastOpenedCardKeyRef.current = null;
        syncHostState();
      }
      setPreviewMovie(null);
    },
    [syncHostState],
  );

  const handleRetryTrending = useCallback(() => {
    cacheRef.current.delete(getDiscoveryCacheKey("trending", selectedGenreRef.current));
    setTrendingRetryNonce((n) => n + 1);
  }, []);

  const handleRetryTopRated = useCallback(() => {
    cacheRef.current.delete(getDiscoveryCacheKey("topRated", selectedGenreRef.current));
    setTopRatedRetryNonce((n) => n + 1);
  }, []);

  const handleRetryGenre = useCallback(
    (genre: string) => {
      cacheRef.current.delete(getDiscoveryCacheKey("trending", genre));
      genreStatusRef.current[genre] = "idle";
      setGenreShelves((prev) => ({
        ...prev,
        [genre]: IDLE_SHELF,
      }));
      activateGenre(genre, true);
    },
    [activateGenre],
  );

  const handleResetGenre = useCallback(() => {
    setSelectedGenre(null);
  }, []);

  const handleSelectGenre = useCallback((genre: string) => {
    setSelectedGenre((curr) => (curr === genre ? null : genre));
  }, []);

  // Avoid repetitive posters across stacked genre shelves while keeping Trending & Highly rated exact
  const diversifiedGenreMovies = useMemo(() => {
    if (selectedGenre !== null) return {} as Record<string, DiscoveryMovie[]>;

    const seen = new Set<string>();
    for (const movie of trending.movies.slice(0, 12)) {
      seen.add(getDiscoveryMovieKey(movie));
    }
    for (const movie of topRated.movies.slice(0, 12)) {
      seen.add(getDiscoveryMovieKey(movie));
    }

    const result: Record<string, DiscoveryMovie[]> = {};
    for (const genre of genreOptions) {
      const raw = genreShelves[genre]?.movies ?? [];
      if (raw.length === 0) {
        result[genre] = [];
        continue;
      }
      const diversified = diversifyShelfMovies(raw, seen, 8);
      result[genre] = diversified;
      for (const movie of diversified.slice(0, 12)) {
        seen.add(getDiscoveryMovieKey(movie));
      }
    }
    return result;
  }, [selectedGenre, trending.movies, topRated.movies, genreOptions, genreShelves]);

  // iOS pull-to-refresh handlers
  const triggerPullRefresh = async () => {
    if (pullRefreshing) return;
    setPullRefreshing(true);
    setInternalRefreshNonce((n) => n + 1);
    try {
      await onRefreshRef.current?.();
    } finally {
      setPullRefreshing(false);
      setPullOffset(0);
    }
  };

  const handleTouchStart = (e: TouchEvent) => {
    if (!isIos) return;
    const target = e.target as HTMLElement | null;
    const insideHorizontalCarousel = Boolean(target?.closest(".overflow-x-auto"));
    if (
      !insideHorizontalCarousel &&
      (scrollContainerRef.current?.scrollTop ?? 0) <= 0 &&
      e.touches.length === 1
    ) {
      touchStartYRef.current = e.touches[0].clientY;
      touchStartXRef.current = e.touches[0].clientX;
      touchIgnoredRef.current = false;
    } else {
      touchStartYRef.current = null;
      touchStartXRef.current = null;
      touchIgnoredRef.current = true;
    }
  };

  const handleTouchMove = (e: TouchEvent) => {
    if (
      !isIos ||
      touchIgnoredRef.current ||
      touchStartYRef.current === null ||
      touchStartXRef.current === null ||
      pullRefreshing ||
      e.touches.length !== 1
    ) {
      return;
    }
    const deltaY = e.touches[0].clientY - touchStartYRef.current;
    const deltaX = e.touches[0].clientX - touchStartXRef.current;
    if (Math.abs(deltaX) > Math.abs(deltaY)) {
      touchIgnoredRef.current = true;
      setPullOffset(0);
      return;
    }
    if (deltaY > 0 && (scrollContainerRef.current?.scrollTop ?? 0) <= 0) {
      setPullOffset(Math.min(72, deltaY * 0.45));
    } else {
      setPullOffset(0);
    }
  };

  const handleTouchEnd = () => {
    if (!isIos) return;
    if (!touchIgnoredRef.current && pullOffset >= 52 && !pullRefreshing) {
      void triggerPullRefresh();
    } else {
      setPullOffset(0);
    }
    touchStartYRef.current = null;
    touchStartXRef.current = null;
    touchIgnoredRef.current = false;
  };

  const handleTouchCancel = () => {
    if (!isIos) return;
    setPullOffset(0);
    touchStartYRef.current = null;
    touchStartXRef.current = null;
    touchIgnoredRef.current = false;
  };

  const genreBtnClass = isIos
    ? "min-h-[44px] px-3.5 rounded-full text-[13px]"
    : "h-7.5 px-3 rounded-full text-[12px]";

  const trendingSubtitle = selectedGenre
    ? `Popular ${selectedGenre} movies worldwide`
    : "Popular movies worldwide";
  const topRatedSubtitle = selectedGenre
    ? `Popular and featured ${selectedGenre} movies rated 7.0+ on IMDb`
    : "Popular and featured movies rated 7.0+ on IMDb";

  const showGenreShelves = selectedGenre === null && !paused;

  return (
    <div className="h-full flex flex-col overflow-hidden bg-[#08080a] text-[#f4f4f6]">
      {/* Sticky Header + Accessible Genre Filter Bar */}
      <header
        data-tauri-drag-region={headerDragRegion ? true : undefined}
        className={`shrink-0 z-20 border-b transition-colors duration-150 ${
          isIos
            ? "ios-header-bar border-white/[0.065] pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] pb-2.5 space-y-2.5"
            : `${
                scrolled ? "surface-bar border-white/[0.065]" : "bg-[#08080a]/94 border-white/[0.055]"
              } px-5 sm:px-8 pt-4 pb-3 space-y-3`
        }`}
      >
        {headerContent ?? (
          <div className="flex items-baseline justify-between gap-3 pt-1">
            <div className="flex items-baseline gap-2.5 min-w-0">
              <h1 className="font-display text-[20px] sm:text-[22px] font-semibold tracking-tight text-[#f4f4f6]">
                Explore
              </h1>
              <span className="text-[12.5px] text-[#838391] truncate">
                {selectedGenre ? `${selectedGenre} movies` : "Worldwide movies"}
              </span>
            </div>
          </div>
        )}

        {/* Genre filter strip + pinned Clear filter button when filtered */}
        <div className="flex items-center gap-2 min-w-0">
          <div
            role="group"
            aria-label="Filter movies by genre"
            className="flex-1 min-w-0 flex items-center gap-1.5 overflow-x-auto no-scrollbar py-0.5"
          >
            <button
              type="button"
              aria-pressed={selectedGenre === null}
              onClick={handleResetGenre}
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
                  onClick={() => handleSelectGenre(genre)}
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

          {selectedGenre !== null && (
            <button
              type="button"
              onClick={handleResetGenre}
              aria-label={`Clear ${selectedGenre} filter`}
              className={`btn-press shrink-0 inline-flex items-center gap-1 rounded-full bg-white/[0.08] hover:bg-white/[0.14] border border-white/[0.12] text-[#f4f4f6] font-medium whitespace-nowrap cursor-pointer ${
                isIos ? "min-h-[44px] px-3 text-[12.5px]" : "h-7.5 px-2.5 text-[12px]"
              }`}
            >
              <X className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Clear filter</span>
            </button>
          )}
        </div>
      </header>

      {/* Main Vertical Scroll Surface */}
      <div
        ref={scrollContainerRef}
        onScroll={(e) => {
          const top = e.currentTarget.scrollTop;
          scrollTopRef.current = top;
          syncHostState();
          const next = top > 12;
          setScrolled((prev) => (prev === next ? prev : next));
        }}
        onTouchStart={handleTouchStart}
        onTouchMove={handleTouchMove}
        onTouchEnd={handleTouchEnd}
        onTouchCancel={handleTouchCancel}
        className={`flex-1 min-h-0 overflow-y-auto ${isIos ? "scroll-touch pl-safe pr-safe" : ""}`}
      >
        {isIos && (pullOffset > 6 || pullRefreshing) && (
          <div
            className="flex items-center justify-center text-[12px] text-[#9b9ba8] gap-2 transition-[height] duration-150 overflow-hidden"
            style={{ height: pullRefreshing ? 40 : pullOffset }}
          >
            <Loader2 className={`h-4 w-4 ${pullRefreshing ? "animate-spin" : ""}`} />
            <span>
              {pullRefreshing
                ? "Refreshing…"
                : pullOffset >= 52
                  ? "Release to refresh"
                  : "Pull to refresh"}
            </span>
          </div>
        )}

        <div
          className={`${
            isIos ? "px-4 sm:px-6 py-5 pb-12 space-y-8" : "px-5 sm:px-8 py-6 pb-16 space-y-9"
          }`}
        >
          {topBanner}

          {!paused && (
            <>
              {/* Separate Trending & Highly rated (7+ IMDb) shelves — both visible */}
              <DiscoveryShelfRail
                shelfId="trending"
                title="Trending"
                subtitle={trendingSubtitle}
                movies={trending.movies}
                status={trending.status}
                error={trending.error}
                errorHeading={
                  selectedGenre
                    ? `Couldn’t load trending ${selectedGenre.toLowerCase()} movies`
                    : "Couldn’t load trending movies"
                }
                emptyMessage={
                  selectedGenre
                    ? `No trending ${selectedGenre} movies returned right now.`
                    : "No trending movies returned right now."
                }
                emptyActionLabel={selectedGenre ? "Clear filter" : undefined}
                emptyActionAriaLabel={selectedGenre ? `Clear ${selectedGenre} filter` : undefined}
                onEmptyAction={selectedGenre ? handleResetGenre : undefined}
                onRetry={handleRetryTrending}
                proxyBaseUrl={proxyBaseUrl}
                isIos={isIos}
                onOpenPreview={handleOpenPreview}
                registerCardRef={registerCardRef}
                registerScrollerRef={registerScrollerRef}
                onScrollLeftChange={handleShelfScrollLeftChange}
              />

              <DiscoveryShelfRail
                shelfId="topRated"
                title="Highly rated"
                subtitle={topRatedSubtitle}
                movies={topRated.movies}
                status={topRated.status}
                error={topRated.error}
                errorHeading={
                  selectedGenre
                    ? `Couldn’t load highly rated ${selectedGenre.toLowerCase()} movies`
                    : "Couldn’t load highly rated movies"
                }
                emptyMessage={
                  selectedGenre
                    ? `No ${selectedGenre} movies rated 7.0+ in this selection.`
                    : "No movies rated 7.0+ in this selection right now."
                }
                emptyActionLabel={selectedGenre ? "Clear filter" : undefined}
                emptyActionAriaLabel={selectedGenre ? `Clear ${selectedGenre} filter` : undefined}
                onEmptyAction={selectedGenre ? handleResetGenre : undefined}
                onRetry={handleRetryTopRated}
                proxyBaseUrl={proxyBaseUrl}
                isIos={isIos}
                onOpenPreview={handleOpenPreview}
                registerCardRef={registerCardRef}
                registerScrollerRef={registerScrollerRef}
                onScrollLeftChange={handleShelfScrollLeftChange}
              />
            </>
          )}

          {/* Vertically stacked genre shelves in All-genres mode */}
          {showGenreShelves && genreOptions.length > 0 && (
            <div className="pt-2 border-t border-white/[0.06] space-y-8">
              <div className="flex items-baseline justify-between gap-2">
                <p className="text-[11.5px] font-semibold uppercase tracking-[0.07em] text-[#838391]">
                  Browse by genre
                </p>
              </div>

              {genreOptions.map((genre) => {
                const shelf = genreShelves[genre] ?? IDLE_SHELF;
                const movies = diversifiedGenreMovies[genre] ?? [];
                return (
                  <DiscoveryShelfRail
                    key={genre}
                    shelfId={`genre:${genre}`}
                    title={genre}
                    movies={movies}
                    status={shelf.status}
                    error={shelf.error}
                    errorHeading={`Couldn’t load ${genre} movies`}
                    emptyMessage={`No ${genre} movies returned right now.`}
                    headerActionLabel="Compare top"
                    headerActionAriaLabel={`Filter Explore by ${genre}`}
                    onHeaderAction={() => setSelectedGenre(genre)}
                    onRetry={() => handleRetryGenre(genre)}
                    onLoadNow={
                      !hasIntersectionObserver && shelf.status === "idle"
                        ? () => activateGenre(genre, true)
                        : undefined
                    }
                    proxyBaseUrl={proxyBaseUrl}
                    isIos={isIos}
                    onOpenPreview={handleOpenPreview}
                    registerCardRef={registerCardRef}
                    registerScrollerRef={registerScrollerRef}
                    onScrollLeftChange={handleShelfScrollLeftChange}
                    sectionRef={getGenreSectionRef(genre)}
                    reserveLazyHeight
                  />
                );
              })}
            </div>
          )}
        </div>
      </div>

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
    </div>
  );
});
