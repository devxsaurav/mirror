import { useExitPresence } from "@mirror/ui";
import { useCallback, useEffect, useRef, useState } from "react";
import { OttBadge, useProviderSearch } from "@mirror/ui";
import { Clock, CornerDownLeft, Loader2, Play, Search, X } from "lucide-react";
import { api } from "../api";
import { usesPosterArt } from "@mirror/client";
import type { Ott, SearchItem } from "../types";
import { MediaImage } from "./MediaImage";

export const ALL_OTTS: Ott[] = ["nf", "pv", "hs", "anime", "vega"];
export const PALETTE_RESULT_LIMIT = 16;

const FILTERS: { id: "all" | Ott; label: string; short: string }[] = [
  { id: "all", label: "All", short: "All" },
  { id: "nf", label: "Netflix", short: "NF" },
  { id: "pv", label: "Prime Video", short: "PV" },
  { id: "hs", label: "Hotstar", short: "HS" },
  { id: "anime", label: "Anime", short: "ANI" },
  { id: "vega", label: "VegaPlay", short: "VP" },
];

export interface SearchViewState {
  mode: "idle" | "loading" | "error" | "empty" | "results";
  pendingProviders: Ott[];
  allPortrait: boolean;
  showCount: boolean;
}

export interface PendingSkeletonSlot {
  key: string;
  ott: Ott;
  showLabel: boolean;
}

export function formatProviderList(providers: readonly Ott[]): string {
  return providers
    .map((ott) => FILTERS.find((f) => f.id === ott)?.label ?? ott.toUpperCase())
    .join(", ");
}

export function deriveSearchViewState({
  query,
  filter,
  results,
  pending,
  failed,
  loading,
}: {
  query: string;
  filter: "all" | Ott;
  results: readonly SearchItem[];
  pending: readonly Ott[];
  failed: readonly Ott[];
  loading: boolean;
}): SearchViewState {
  if (!query.trim()) {
    return {
      mode: "idle",
      pendingProviders: [],
      allPortrait: usesPosterArt(filter),
      showCount: false,
    };
  }

  const pendingProviders =
    pending.length > 0
      ? [...pending]
      : loading && results.length === 0
        ? filter === "all"
          ? [...ALL_OTTS]
          : [filter]
        : [];

  const allPortrait =
    usesPosterArt(filter) ||
    (results.length > 0 &&
      results.every((r) => usesPosterArt(r.ott)) &&
      pendingProviders.every(usesPosterArt));

  const showCount =
    results.length > 0 ||
    (!loading && pendingProviders.length === 0 && failed.length === 0);

  let mode: SearchViewState["mode"];
  if (results.length > 0) {
    mode = "results";
  } else if (pendingProviders.length > 0 || loading) {
    mode = "loading";
  } else if (failed.length > 0) {
    mode = "error";
  } else {
    mode = "empty";
  }

  return { mode, pendingProviders, allPortrait, showCount };
}

export function buildPendingSkeletonSlots(
  pendingProviders: readonly Ott[],
  resultsCount: number,
  filter: "all" | Ott,
): PendingSkeletonSlot[] {
  const perProvider = resultsCount > 0 ? 1 : filter === "all" ? 2 : 10;
  const slots: PendingSkeletonSlot[] = [];
  for (const ott of pendingProviders) {
    for (let i = 0; i < perProvider; i++) {
      slots.push({
        key: `pending-${ott}-${i}`,
        ott,
        showLabel: i === 0,
      });
    }
  }
  return slots;
}

export function clampSelectedIndex(selectedIdx: number, count: number): number {
  if (count <= 0) return 0;
  return Math.max(0, Math.min(selectedIdx, count - 1));
}

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

const RECENT_STORAGE_KEY = "mirror.recentSearches";
const MAX_RECENT = 6;

function readRecentSearches(): string[] {
  try {
    const parsed = JSON.parse(localStorage.getItem(RECENT_STORAGE_KEY) || "[]");
    if (Array.isArray(parsed)) {
      return parsed.filter((s): s is string => typeof s === "string" && s.trim().length > 0).slice(0, MAX_RECENT);
    }
  } catch {
    // ignore
  }
  return [];
}

function saveRecentSearch(term: string): string[] {
  const clean = term.trim();
  if (clean.length < 2) return readRecentSearches();
  const prev = readRecentSearches().filter(
    (s) => s.toLowerCase() !== clean.toLowerCase(),
  );
  const next = [clean, ...prev].slice(0, MAX_RECENT);
  try {
    localStorage.setItem(RECENT_STORAGE_KEY, JSON.stringify(next));
  } catch {
    // ignore
  }
  return next;
}

function removeRecentSearch(term: string): string[] {
  const next = readRecentSearches().filter((s) => s !== term);
  try {
    localStorage.setItem(RECENT_STORAGE_KEY, JSON.stringify(next));
  } catch {
    // ignore
  }
  return next;
}

export function SearchView({
  proxyBaseUrl,
  isMac = IS_MAC,
  isWindowFullscreen = false,
  onOpenTitle,
}: {
  proxyBaseUrl: string;
  isMac?: boolean;
  isWindowFullscreen?: boolean;
  onOpenTitle: (ott: Ott, id: string) => void;
}) {
  const [query, setQuery] = useState("");
  const [filter, setFilter] = useState<"all" | Ott>("all");
  const [retryNonce, setRetryNonce] = useState(0);
  const [recent, setRecent] = useState<string[]>(readRecentSearches);
  const inputRef = useRef<HTMLInputElement | null>(null);

  const { results, pending, failed, loading } = useProviderSearch(
    api.searchCatalog,
    filter,
    query,
    220,
    retryNonce,
  );

  const { mode, pendingProviders, allPortrait, showCount } =
    deriveSearchViewState({ query, filter, results, pending, failed, loading });
  const skeletonSlots = buildPendingSkeletonSlots(
    pendingProviders,
    results.length,
    filter,
  );
  const failedLabel = failed.length > 0 ? formatProviderList(failed) : "";
  const trimmedQuery = query.trim();

  useEffect(() => {
    inputRef.current?.focus();
  }, []);

  const openResult = useCallback(
    (item: SearchItem) => {
      if (query.trim()) {
        setRecent(saveRecentSearch(query));
      }
      onOpenTitle(item.ott, item.id);
    },
    [query, onOpenTitle],
  );

  return (
    <div className="h-full overflow-y-auto">
      <div
        data-tauri-drag-region={isMac && !isWindowFullscreen ? true : undefined}
        className="sticky top-0 z-20 bg-[var(--canvas)]/92 backdrop-blur-md border-b border-[var(--hairline)] px-6 sm:px-8 pt-6 pb-4 space-y-4"
      >
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-baseline gap-2.5">
            <h1 className="font-display text-[22px] font-semibold text-[var(--ink-primary)]">
              Search
            </h1>
            {showCount && (
              <span className="tabular-nums text-[13px] text-[var(--ink-muted)]">
                {results.length}
              </span>
            )}
          </div>
          <div className="inline-flex items-center p-1 rounded-lg bg-[var(--surface-1)] border border-[var(--hairline)]">
            {FILTERS.map((f) => (
              <button
                key={f.id}
                type="button"
                onClick={() => setFilter(f.id)}
                className={`btn-press h-7 px-3 rounded-md text-[13px] font-medium cursor-pointer transition-colors ${
                  filter === f.id
                    ? "bg-[var(--ink-primary)] text-[var(--canvas)]"
                    : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                }`}
              >
                {f.label}
              </button>
            ))}
          </div>
        </div>

        <div className="search-field group relative flex items-center h-11.5 rounded-xl px-3.5 gap-3">
          <Search className="h-4 w-4 text-[var(--ink-muted)] group-focus-within:text-[var(--ink-primary)] transition-colors shrink-0" />
          <input
            ref={inputRef}
            type="search"
            name="search"
            autoComplete="off"
            aria-label="Search movies and series"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Escape" && query) {
                e.preventDefault();
                setQuery("");
              } else if (e.key === "Enter" && results[0]) {
                e.preventDefault();
                openResult(results[0]);
              }
            }}
            placeholder="Search movies, series, and anime…"
            className="flex-1 min-w-0 bg-transparent text-[14px] text-[var(--ink-primary)] placeholder-[var(--ink-muted)] outline-none"
          />
          {loading ? (
            <Loader2 className="h-4 w-4 text-[var(--accent)] animate-spin shrink-0" />
          ) : query ? (
            <button
              type="button"
              onClick={() => {
                setQuery("");
                inputRef.current?.focus();
              }}
              aria-label="Clear search"
              className="btn-press h-6.5 w-6.5 rounded-md bg-white/[0.06] hover:bg-white/[0.12] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] flex items-center justify-center cursor-pointer shrink-0"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          ) : (
            <kbd className="tabular-nums text-[11px] px-1.5 py-0.5 rounded bg-white/[0.05] text-[var(--ink-muted)] shrink-0">
              /
            </kbd>
          )}
        </div>
      </div>

      <div className="px-6 sm:px-8 pt-6 pb-10 space-y-6">
      {/* Empty query: show recent searches cleanly */}
      {mode === "idle" ? (
        recent.length > 0 ? (
          <section className="animate-view space-y-3 pt-1">
            <div className="flex items-center justify-between">
              <span className="text-[12px] font-medium text-[var(--ink-muted)]">
                Recent searches
              </span>
              <button
                type="button"
                onClick={() => {
                  try {
                    localStorage.removeItem(RECENT_STORAGE_KEY);
                  } catch {
                    // ignore
                  }
                  setRecent([]);
                }}
                className="text-[12px] text-[var(--ink-muted)] hover:text-[var(--ink-secondary)] cursor-pointer transition-colors"
              >
                Clear
              </button>
            </div>
            <div className="flex flex-wrap gap-2">
              {recent.map((term) => (
                <div
                  key={term}
                  className="inline-flex items-center rounded-lg bg-[var(--surface-1)] border border-[var(--hairline)] hover:border-white/[0.14] transition-colors overflow-hidden"
                >
                  <button
                    type="button"
                    onClick={() => {
                      setQuery(term);
                      inputRef.current?.focus();
                    }}
                    className="h-8 pl-2.5 pr-2 text-[13px] text-[#d4d4dc] hover:text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer"
                  >
                    <Clock className="h-3 w-3 text-[var(--ink-muted)]" />
                    <span>{term}</span>
                  </button>
                  <button
                    type="button"
                    aria-label={`Remove ${term}`}
                    onClick={() => setRecent(removeRecentSearch(term))}
                    className="h-8 w-7 text-[var(--ink-muted)] hover:text-[var(--ink-primary)] hover:bg-white/[0.06] flex items-center justify-center cursor-pointer transition-colors"
                  >
                    <X className="h-3 w-3" />
                  </button>
                </div>
              ))}
            </div>
          </section>
        ) : (
          <div className="py-24 flex flex-col items-center gap-2.5 text-center text-[var(--ink-muted)]">
            <Search className="h-5 w-5 text-[#454552]" />
            <p className="text-[13px]">Type a title to search across all platforms</p>
          </div>
        )
      ) : mode === "error" ? (
        <div
          role="alert"
          className="animate-view p-5 rounded-xl bg-rose-500/10 border border-rose-500/25 flex flex-wrap items-center justify-between gap-4"
        >
          <div className="space-y-0.5 min-w-0">
            <p className="text-[14px] font-medium text-rose-100">
              Search couldn&apos;t reach {failedLabel}
            </p>
            <p className="text-[13px] text-rose-200/85 break-words">
              Check your connection and try again.
            </p>
          </div>
          <button
            type="button"
            onClick={() => setRetryNonce((n) => n + 1)}
            className="btn-press h-8.5 px-4 rounded-lg bg-rose-500/20 hover:bg-rose-500/30 text-[13px] font-medium text-rose-100 cursor-pointer shrink-0"
          >
            Retry
          </button>
        </div>
      ) : mode === "empty" ? (
        <div className="animate-view py-24 text-center space-y-2">
          <p className="text-[14px] text-[var(--ink-secondary)]">
            No titles matched &quot;{trimmedQuery}&quot;.
          </p>
          {filter !== "all" && (
            <button
              type="button"
              onClick={() => setFilter("all")}
              className="btn-press h-8 px-3 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[12px] text-[var(--ink-primary)] cursor-pointer"
            >
              Search all platforms
            </button>
          )}
        </div>
      ) : (
        <div className="space-y-4">
          {failed.length > 0 && (
            <div
              role="alert"
              className="animate-view px-4 py-3 rounded-xl bg-rose-500/10 border border-rose-500/25 flex flex-wrap items-center justify-between gap-3"
            >
              <p className="text-[13px] text-rose-100 min-w-0 break-words">
                Couldn&apos;t load {failedLabel}.
              </p>
              <button
                type="button"
                onClick={() => setRetryNonce((n) => n + 1)}
                className="btn-press h-7.5 px-3 rounded-lg bg-rose-500/20 hover:bg-rose-500/30 text-[12px] font-medium text-rose-100 cursor-pointer shrink-0"
              >
                Retry
              </button>
            </div>
          )}

          <div
            aria-busy={pendingProviders.length > 0 ? true : undefined}
            className={`animate-view grid gap-3.5 ${
              allPortrait
                ? "grid-cols-2 sm:grid-cols-3 md:grid-cols-5 lg:grid-cols-6"
                : "grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5"
            }`}
          >
            {results.map((item) => (
              <button
                key={`${item.ott}:${item.id}`}
                type="button"
                onMouseEnter={() => api.prefetchTitle(item.ott, item.id)}
                onClick={() => openResult(item)}
                className="card-tile btn-press text-left rounded-xl overflow-hidden bg-[var(--surface-1)] border border-[var(--hairline)] cursor-pointer"
              >
                <div
                  className={`relative ${
                    allPortrait ? "aspect-[2/3]" : "aspect-video"
                  } overflow-hidden`}
                >
                  <MediaImage
                    proxyBaseUrl={proxyBaseUrl}
                    src={item.poster}
                    alt={item.title}
                    fallbackLabel={item.title}
                    className={usesPosterArt(item.ott) ? "object-top" : undefined}
                  />
                  <div className="card-overlay absolute inset-0 bg-black/35 flex items-end justify-end p-2.5">
                    <span className="card-overlay-pill h-7.5 w-7.5 rounded-full bg-[var(--ink-primary)] text-[var(--canvas)] flex items-center justify-center">
                      <Play className="h-3 w-3 fill-current translate-x-[0.5px]" />
                    </span>
                  </div>
                </div>
                <div className="px-3 py-2.5">
                  <p className="text-[13px] font-medium text-[var(--ink-primary)] truncate">
                    {item.title}
                  </p>
                  <OttBadge ott={item.ott} compact />
                </div>
              </button>
            ))}

            {skeletonSlots.map((slot) => (
              <div
                key={slot.key}
                data-pending-provider={slot.ott}
                aria-label={
                  slot.showLabel
                    ? `Loading ${formatProviderList([slot.ott])}`
                    : undefined
                }
                aria-hidden={slot.showLabel ? undefined : true}
                className="rounded-xl overflow-hidden bg-[var(--surface-1)] border border-white/[0.06]"
              >
                <div
                  className={`${
                    allPortrait ? "aspect-[2/3]" : "aspect-video"
                  } skeleton-shimmer`}
                />
                <div className="px-3 py-2.5 flex items-center justify-between gap-2">
                  <div className="h-3.5 w-3/4 rounded skeleton-shimmer" />
                  {slot.showLabel && <OttBadge ott={slot.ott} compact />}
                </div>
              </div>
            ))}
          </div>
        </div>
      )}
      </div>
    </div>
  );
}

export function SearchPalette({
  initialQuery = "",
  open,
  proxyBaseUrl,
  onClose,
  onOpenTitle,
}: {
  open: boolean;
  proxyBaseUrl: string;
  initialQuery?: string;
  onClose: () => void;
  onOpenTitle: (ott: Ott, id: string) => void;
}) {
  const present = useExitPresence(open);
  const [query, setQuery] = useState("");
  const [filter, setFilter] = useState<"all" | Ott>("all");
  const [retryNonce, setRetryNonce] = useState(0);
  const [selectedIdx, setSelectedIdx] = useState(0);
  const [recent, setRecent] = useState<string[]>(readRecentSearches);
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const resultsRef = useRef<HTMLDivElement | null>(null);
  const keyboardNavRef = useRef(false);

  const { results, pending, failed, loading } = useProviderSearch(
    api.searchCatalog,
    filter,
    present ? query : "",
    180,
    retryNonce,
  );

  const visibleResults = results.slice(0, PALETTE_RESULT_LIMIT);
  const clampedSelectedIdx = clampSelectedIndex(
    selectedIdx,
    visibleResults.length,
  );
  const { mode, pendingProviders } = deriveSearchViewState({
    query: present ? query : "",
    filter,
    results: visibleResults,
    pending,
    failed,
    loading,
  });
  const failedLabel = failed.length > 0 ? formatProviderList(failed) : "";

  useEffect(() => {
    if (!open) {
      if (present) return;
      setQuery("");
      setSelectedIdx(0);
      setRetryNonce(0);
      return;
    }
    const prevFocus =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
    setQuery(initialQuery);
    setRecent(readRecentSearches());
    const frame = requestAnimationFrame(() => inputRef.current?.focus());
    return () => {
      cancelAnimationFrame(frame);
      prevFocus?.focus?.();
    };
  }, [open, initialQuery, present]);

  useEffect(() => {
    keyboardNavRef.current = true;
    setSelectedIdx(0);
  }, [query, filter]);

  // Scroll only for keyboard moves; hovering a clipped row must not shift the list
  useEffect(() => {
    if (!open || !resultsRef.current || !keyboardNavRef.current) return;
    const el = resultsRef.current.children[clampedSelectedIdx] as HTMLElement | undefined;
    el?.scrollIntoView({ block: "nearest" });
  }, [open, clampedSelectedIdx]);

  if (!present) return null;

  const pickResult = (item: SearchItem) => {
    if (query.trim()) {
      setRecent(saveRecentSearch(query));
    }
    onOpenTitle(item.ott, item.id);
    onClose();
  };

  const handleKeyDown = (e: React.KeyboardEvent) => {
    const isInputFocused = document.activeElement === inputRef.current;

    if (e.key === "Escape") {
      if (query) {
        e.preventDefault();
        setQuery("");
        inputRef.current?.focus();
      } else {
        e.preventDefault();
        onClose();
      }
      return;
    }

    if (e.key === "Tab" && dialogRef.current) {
      const focusables = Array.from(
        dialogRef.current.querySelectorAll<HTMLElement>(
          'input:not(:disabled), button:not(:disabled), [href], [tabindex]:not([tabindex="-1"])',
        ),
      ).filter((el) => el.offsetParent !== null);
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
      return;
    }

    if (isInputFocused) {
      if (e.key === "ArrowDown" && visibleResults.length > 0) {
        e.preventDefault();
        keyboardNavRef.current = true;
        setSelectedIdx((i) =>
          Math.min(clampSelectedIndex(i, visibleResults.length) + 1, visibleResults.length - 1),
        );
      } else if (e.key === "ArrowUp" && visibleResults.length > 0) {
        e.preventDefault();
        keyboardNavRef.current = true;
        setSelectedIdx((i) =>
          Math.max(clampSelectedIndex(i, visibleResults.length) - 1, 0),
        );
      } else if (e.key === "Enter" && visibleResults[clampedSelectedIdx]) {
        e.preventDefault();
        pickResult(visibleResults[clampedSelectedIdx]);
      }
    }
  };

  return (
    <div
      data-closing={!open}
      inert={!open}
      className="animate-backdrop fixed inset-0 z-50 bg-black/72 flex items-start justify-center pt-[10vh] px-4"
      onClick={onClose}
    >
      <div
        ref={dialogRef}
        tabIndex={-1}
        role="dialog"
        aria-modal="true"
        aria-label="Quick search"
        className="search-palette animate-palette w-full max-w-[620px] rounded-2xl overflow-hidden outline-none"
        onClick={(e) => e.stopPropagation()}
        onKeyDown={handleKeyDown}
      >
        <div className="flex items-center gap-3 pl-4.5 pr-3 h-14 border-b border-[var(--hairline)]">
          <Search className="h-4 w-4 shrink-0 text-[var(--ink-muted)]" />
          <input
            ref={inputRef}
            type="search"
            name="quick-search"
            autoComplete="off"
            aria-label="Search movies and series"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Search movies, series & anime…"
            className="search-palette-input flex-1 min-w-0 bg-transparent text-[15px] text-[var(--ink-primary)] placeholder-[var(--ink-muted)] outline-none"
          />
          {loading ? (
            <Loader2 className="h-4 w-4 text-[var(--accent)] animate-spin shrink-0" />
          ) : query ? (
            <button
              type="button"
              onClick={() => {
                setQuery("");
                inputRef.current?.focus();
              }}
              aria-label="Clear search"
              className="btn-press h-6 w-6 rounded-full bg-white/[0.06] hover:bg-white/[0.12] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] flex items-center justify-center cursor-pointer shrink-0"
            >
              <X className="h-3 w-3" />
            </button>
          ) : null}
          <div className="inline-flex items-center gap-0.5 shrink-0">
            {FILTERS.map((f) => (
              <button
                key={f.id}
                type="button"
                aria-label={f.label}
                aria-pressed={filter === f.id}
                title={f.label}
                // Keep the caret in the field so arrow keys still drive the results
                onMouseDown={(e) => e.preventDefault()}
                onClick={() => setFilter(f.id)}
                className={`btn-press h-7 px-2 rounded-md text-[11.5px] font-medium cursor-pointer transition-colors ${
                  filter === f.id
                    ? "bg-white/[0.1] text-[var(--ink-primary)]"
                    : "text-[var(--ink-muted)] hover:text-[var(--ink-primary)]"
                }`}
              >
                {f.short}
              </button>
            ))}
          </div>
        </div>

        {/* Results / Recent / Skeleton */}
        <div
          aria-busy={pendingProviders.length > 0 ? true : undefined}
          className="max-h-[420px] overflow-y-auto overscroll-contain p-2 space-y-0.5"
        >
          {mode === "idle" ? (
            recent.length > 0 ? (
              <div className="p-2 space-y-2">
                <div className="px-1.5 text-[11px] font-medium text-[var(--ink-muted)]">
                  Recent
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {recent.map((term) => (
                    <button
                      key={term}
                      type="button"
                      onClick={() => {
                        setQuery(term);
                        inputRef.current?.focus();
                      }}
                      className="btn-press h-7.5 px-2.5 rounded-lg bg-white/[0.05] hover:bg-white/[0.1] text-[12px] text-[#d4d4dc] hover:text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer"
                    >
                      <Clock className="h-3 w-3 text-[var(--ink-muted)]" />
                      <span>{term}</span>
                    </button>
                  ))}
                </div>
              </div>
            ) : (
              <div className="py-10 text-center text-[13px] text-[var(--ink-muted)]">
                Start typing to jump straight to any title
              </div>
            )
          ) : mode === "error" ? (
            <div role="alert" className="py-10 px-4 text-center space-y-3">
              <div className="space-y-1">
                <p className="text-[13px] font-medium text-rose-200">
                  Couldn&apos;t load {failedLabel}
                </p>
                <p className="text-[12px] text-rose-200/75 break-words">
                  Check your connection and try again.
                </p>
              </div>
              <button
                type="button"
                onClick={() => setRetryNonce((n) => n + 1)}
                className="btn-press h-8 px-3.5 rounded-lg bg-rose-500/20 hover:bg-rose-500/30 text-[12px] font-medium text-rose-100 cursor-pointer"
              >
                Retry
              </button>
            </div>
          ) : mode === "empty" ? (
            <div className="py-12 text-center text-[13px] text-[var(--ink-muted)]">
              No matches for &quot;{query.trim()}&quot;
            </div>
          ) : (
            <>
              {visibleResults.length > 0 && (
                <div ref={resultsRef} className="space-y-0.5">
                  {visibleResults.map((item, idx) => {
                    const selected = idx === clampedSelectedIdx;
                    return (
                      <button
                        key={`${item.ott}:${item.id}`}
                        type="button"
                        onMouseEnter={() => {
                          keyboardNavRef.current = false;
                          setSelectedIdx(idx);
                          api.prefetchTitle(item.ott, item.id);
                        }}
                        onClick={() => pickResult(item)}
                        className={`w-full scroll-my-2 px-2.5 py-2 rounded-lg flex items-center gap-3.5 text-left cursor-pointer ${
                          selected
                            ? "bg-white/[0.07] text-[var(--ink-primary)]"
                            : "text-[var(--ink-secondary)]"
                        }`}
                      >
                        {/* One thumbnail size for every catalog keeps titles on a single edge */}
                        <div className="w-[72px] aspect-video rounded-md overflow-hidden shrink-0 bg-white/[0.04]">
                          <MediaImage
                            proxyBaseUrl={proxyBaseUrl}
                            src={item.poster}
                            eager
                            className={usesPosterArt(item.ott) ? "object-[50%_20%]" : undefined}
                          />
                        </div>
                        <span className="flex-1 text-[14px] font-medium truncate">
                          {item.title}
                        </span>
                        {selected && (
                          <CornerDownLeft className="h-3.5 w-3.5 text-[var(--ink-muted)] shrink-0" />
                        )}
                      </button>
                    );
                  })}
                </div>
              )}

              {pendingProviders.length > 0 && (
                <div className="space-y-0.5">
                  {pendingProviders.map((ott) => (
                    <div
                      key={`pending-${ott}`}
                      data-pending-provider={ott}
                      aria-label={`Loading ${formatProviderList([ott])}`}
                      className="flex items-center gap-3.5 px-2.5 py-2"
                    >
                      <div className="w-[72px] aspect-video rounded-md skeleton-shimmer shrink-0" />
                      <div className="flex-1 min-w-0">
                        <div className="h-3.5 w-44 max-w-full rounded skeleton-shimmer" />
                      </div>
                      <OttBadge ott={ott} compact />
                    </div>
                  ))}
                </div>
              )}
            </>
          )}
        </div>

        {mode !== "idle" && mode !== "error" && failed.length > 0 && (
          <div
            role="alert"
            className="px-4 py-2 bg-rose-500/10 border-t border-rose-500/20 flex items-center justify-between gap-3"
          >
            <span className="text-[12px] text-rose-100 truncate">
              Couldn&apos;t load {failedLabel}
            </span>
            <button
              type="button"
              onClick={() => setRetryNonce((n) => n + 1)}
              className="btn-press h-6.5 px-2.5 rounded-md bg-rose-500/20 hover:bg-rose-500/30 text-[12px] font-medium text-rose-100 cursor-pointer shrink-0"
            >
              Retry
            </button>
          </div>
        )}

        <div className="px-4.5 h-9 border-t border-[var(--hairline)] flex items-center gap-4 text-[11.5px] text-[var(--ink-muted)]">
          <span>↑↓ Navigate</span>
          <span>↵ Open</span>
          <span className="ml-auto">Esc {query ? "Clear" : "Close"}</span>
        </div>
      </div>
    </div>
  );
}
