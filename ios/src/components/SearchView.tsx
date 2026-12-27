import { useEffect, useRef, useState } from "react";
import { AlertCircle, Clock, Search, X } from "lucide-react";
import { usesPosterArt, type Ott, type SearchItem } from "@mirror/client";
import { MediaImage, OttBadge, useProviderSearch } from "@mirror/ui";
import { api } from "../api";
import { isPortraitPosterUrl } from "../layout";

interface SearchViewProps {
  proxyBaseUrl: string;
  columns: number;
  querySeed?: { query: string; nonce: number } | null;
  onOpenTitle: (ott: Ott, id: string) => void;
}

const RECENT_KEY = "mirror.ios.recentSearches";
const FILTER_CHIPS: { id: Ott | "all"; label: string; fullLabel: string }[] = [
  { id: "all", label: "All", fullLabel: "all platforms" },
  { id: "nf", label: "Netflix", fullLabel: "Netflix" },
  { id: "pv", label: "Prime", fullLabel: "Prime Video" },
  { id: "hs", label: "Hotstar", fullLabel: "Hotstar" },
  { id: "anime", label: "Anime", fullLabel: "Anime" },
  { id: "vega", label: "VegaPlay", fullLabel: "VegaPlay" },
];

const OTT_NAMES: Record<Ott, string> = {
  nf: "Netflix",
  pv: "Prime Video",
  hs: "Hotstar",
  anime: "Anime",
  vega: "VegaPlay",
};

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

function readRecentSearches(): string[] {
  try {
    const raw = localStorage.getItem(RECENT_KEY);
    const parsed = raw ? (JSON.parse(raw) as unknown) : [];
    return Array.isArray(parsed)
      ? parsed.filter((x): x is string => typeof x === "string").slice(0, 8)
      : [];
  } catch {
    return [];
  }
}

const ALL_OTTS_COUNT = 5;

export function formatProviderList(providers: readonly Ott[]): string {
  const names = providers.map((ott) => OTT_NAMES[ott] ?? ott.toUpperCase());
  if (names.length <= 1) return names[0] ?? "";
  if (names.length === 2) return `${names[0]} and ${names[1]}`;
  return `${names.slice(0, -1).join(", ")}, and ${names[names.length - 1]}`;
}

function getFailedLabel(failed: readonly Ott[], ottFilter: Ott | "all", scopeLabel: string): string {
  if (ottFilter !== "all") return scopeLabel;
  if (failed.length >= ALL_OTTS_COUNT) return "all platforms";
  return formatProviderList(failed);
}

export function buildSearchStatusMessage(params: {
  trimmed: string;
  ottFilter: Ott | "all";
  scopeLabel: string;
  results: readonly SearchItem[];
  pending: readonly Ott[];
  failed: readonly Ott[];
  loading: boolean;
}): string {
  const { trimmed, ottFilter, scopeLabel, results, pending, failed, loading } = params;
  if (!trimmed) return "";

  const failedLabel = failed.length > 0 ? getFailedLabel(failed, ottFilter, scopeLabel) : "";

  if (loading && pending.length === 0 && results.length === 0 && failed.length === 0) {
    return `Searching ${scopeLabel} for ${trimmed}`;
  }

  if (pending.length > 0) {
    const pendingLabel = formatProviderList(pending);
    if (results.length > 0) {
      const base = `${results.length} ${results.length === 1 ? "result" : "results"} so far for ${trimmed}. Still searching ${pendingLabel}`;
      return failedLabel ? `${base}. Couldn’t search ${failedLabel}` : base;
    }
    if (failedLabel) {
      return `Searching ${pendingLabel} for ${trimmed}. Couldn’t search ${failedLabel}`;
    }
    return `Searching ${pendingLabel} for ${trimmed}`;
  }

  if (results.length === 0 && failedLabel) {
    return `Couldn’t search ${failedLabel} for ${trimmed}`;
  }

  if (results.length === 0) {
    return `No titles found for ${trimmed} in ${scopeLabel}`;
  }

  if (failedLabel) {
    return `${results.length} ${results.length === 1 ? "result" : "results"} for ${trimmed}. Couldn’t search ${failedLabel}`;
  }

  return `${results.length} ${results.length === 1 ? "result" : "results"} for ${trimmed} in ${scopeLabel}`;
}

export interface SearchResultsContentProps {
  trimmed: string;
  ottFilter: Ott | "all";
  scopeLabel: string;
  results: readonly SearchItem[];
  pending: readonly Ott[];
  failed: readonly Ott[];
  loading: boolean;
  proxyBaseUrl: string;
  columns: number;
  onOpenTitle: (ott: Ott, id: string) => void;
  onRetry: () => void;
  onClearQuery: () => void;
  onSelectAllPlatforms: () => void;
}

export function SearchResultsContent({
  trimmed,
  ottFilter,
  scopeLabel,
  results,
  pending,
  failed,
  loading,
  proxyBaseUrl,
  columns,
  onOpenTitle,
  onRetry,
  onClearQuery,
  onSelectAllPlatforms,
}: SearchResultsContentProps) {
  const allPortrait =
    usesPosterArt(ottFilter) ||
    (results.length > 0 && results.every((r) => usesPosterArt(r.ott) || isPortraitPosterUrl(r.poster)));
  const skeletonCount = Math.max(4, columns * 2);
  const isWaiting = loading || pending.length > 0;
  const failedLabel = failed.length > 0 ? getFailedLabel(failed, ottFilter, scopeLabel) : "";
  const retryAriaLabel =
    failed.length === 1 ? `Retry ${OTT_NAMES[failed[0]] ?? failed[0].toUpperCase()}` : "Retry failed platforms";

  if (results.length === 0 && failed.length === 0 && isWaiting && pending.length === 0) {
    return (
      <div className="space-y-3" aria-busy="true" aria-label={`Searching ${scopeLabel}`}>
        <div className="h-4 w-28 rounded skeleton-shimmer" />
        <div
          className="grid gap-3"
          style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
        >
          {Array.from({ length: skeletonCount }).map((_, idx) => (
            <div
              key={idx}
              aria-hidden="true"
              className="rounded-xl overflow-hidden bg-[#111115] border border-white/[0.075]"
            >
              <div
                className={`${allPortrait ? "aspect-[2/3]" : "aspect-video"} skeleton-shimmer`}
              />
              <div className="p-2.5 space-y-1.5">
                <div className="h-3.5 w-3/4 rounded skeleton-shimmer" />
              </div>
            </div>
          ))}
        </div>
      </div>
    );
  }

  if (results.length === 0 && failed.length > 0 && !isWaiting) {
    return (
      <div
        role="alert"
        className="py-12 px-4 flex flex-col items-center text-center gap-3"
      >
        <div className="h-11 w-11 rounded-2xl bg-rose-500/10 border border-rose-400/25 flex items-center justify-center text-rose-300">
          <AlertCircle className="h-5 w-5" aria-hidden="true" />
        </div>
        <div className="space-y-1 max-w-[38ch]">
          <p className="text-[14px] font-semibold text-[#f4f4f6]">
            Couldn’t search {failedLabel}
          </p>
          <p className="text-[13px] text-rose-300 leading-relaxed">
            {failed.length === 1
              ? "The platform didn’t respond. Check your connection and try again."
              : "Check your connection and try again."}
          </p>
        </div>
        <div className="flex flex-wrap items-center justify-center gap-2 pt-1">
          <button
            type="button"
            onClick={onRetry}
            aria-label={retryAriaLabel}
            className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold cursor-pointer ${FOCUS_RING}`}
          >
            Retry
          </button>
          <button
            type="button"
            onClick={onClearQuery}
            className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#111115] border border-white/[0.1] text-[#f4f4f6] text-[13.5px] font-medium cursor-pointer ${FOCUS_RING}`}
          >
            Clear search
          </button>
        </div>
      </div>
    );
  }

  if (results.length === 0 && failed.length === 0 && !isWaiting) {
    return (
      <div className="py-14 px-4 flex flex-col items-center text-center gap-3">
        <div className="space-y-1 max-w-[36ch]">
          <p className="text-[14px] font-medium text-[#f4f4f6]">
            No titles found for “{trimmed}”
          </p>
          <p className="text-[13px] text-[#838391] leading-relaxed">
            {ottFilter === "all"
              ? "Check the spelling or try a shorter title."
              : `No matches in ${scopeLabel}. Try searching all platforms or a different title.`}
          </p>
        </div>
        <div className="flex flex-wrap items-center justify-center gap-2 pt-1">
          {ottFilter !== "all" ? (
            <button
              type="button"
              onClick={onSelectAllPlatforms}
              className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold cursor-pointer ${FOCUS_RING}`}
            >
              Search all platforms
            </button>
          ) : null}
          <button
            type="button"
            onClick={onClearQuery}
            className={`btn-press min-h-[44px] px-4 rounded-xl text-[13.5px] cursor-pointer ${FOCUS_RING} ${
              ottFilter === "all"
                ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                : "bg-[#111115] border border-white/[0.1] text-[#f4f4f6] font-medium"
            }`}
          >
            Clear search
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="space-y-4">
      {results.length > 0 && (
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <p className="text-[12.5px] text-[#9b9ba8]">
            <span className="tabular-nums text-[#f4f4f6] font-medium">
              {results.length}
            </span>{" "}
            {results.length === 1 ? "result" : "results"}
            {ottFilter !== "all" ? ` in ${scopeLabel}` : ""}
          </p>
          {pending.length > 0 && (
            <p className="text-[12px] text-[#838391]">
              Still searching {formatProviderList(pending)}…
            </p>
          )}
        </div>
      )}

      {failed.length > 0 && (
        <div
          role="alert"
          className="flex flex-wrap items-center justify-between gap-3 rounded-xl bg-rose-500/10 border border-rose-400/25 px-3.5 py-2.5"
        >
          <div className="flex items-start gap-2.5 min-w-0 flex-1">
            <AlertCircle
              className="h-4 w-4 text-rose-300 shrink-0 mt-0.5"
              aria-hidden="true"
            />
            <div className="min-w-0 space-y-0.5">
              <p className="text-[13px] font-medium text-[#f4f4f6]">
                Couldn’t search {failedLabel}
              </p>
              {results.length > 0 && (
                <p className="text-[12px] text-rose-200/80">
                  Showing available results from other platforms.
                </p>
              )}
            </div>
          </div>
          <button
            type="button"
            onClick={onRetry}
            aria-label={retryAriaLabel}
            className={`btn-press min-h-[44px] px-3.5 rounded-lg bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold cursor-pointer shrink-0 ${FOCUS_RING}`}
          >
            Retry
          </button>
        </div>
      )}

      {results.length > 0 && (
        <div
          className="grid gap-3"
          style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
        >
          {results.map((item) => {
            const portrait = usesPosterArt(item.ott) || isPortraitPosterUrl(item.poster);
            return (
              <button
                key={`${item.ott}-${item.id}`}
                type="button"
                aria-label={`${item.title}, ${OTT_NAMES[item.ott] ?? item.ott.toUpperCase()}`}
                onClick={() => onOpenTitle(item.ott, item.id)}
                className={`btn-press flex flex-col h-full text-left rounded-xl overflow-hidden bg-[#111115] border border-white/[0.075] cursor-pointer ${FOCUS_RING}`}
              >
                <div
                  className={`relative w-full ${allPortrait ? "aspect-[2/3]" : "aspect-video"} bg-[#17171d]`}
                >
                  <MediaImage
                    proxyBaseUrl={proxyBaseUrl}
                    src={item.poster}
                    alt=""
                    fallbackLabel={item.title}
                    className={portrait ? "object-top" : undefined}
                  />
                  {ottFilter === "all" && (
                    <span className="absolute top-1.5 left-1.5 pointer-events-none" aria-hidden="true">
                      <OttBadge ott={item.ott} compact />
                    </span>
                  )}
                </div>
                <div className="p-2.5 flex-1">
                  <div className="text-[13px] font-medium text-[#f4f4f6] line-clamp-2 leading-snug">
                    {item.title}
                  </div>
                </div>
              </button>
            );
          })}
        </div>
      )}

      {pending.length > 0 && (
        <div className="space-y-4" aria-busy="true">
          {pending.map((ott) => {
            const cardCount = pending.length === 1 && results.length === 0 ? skeletonCount : columns;
            const providerName = OTT_NAMES[ott] ?? ott.toUpperCase();
            const providerPortrait = usesPosterArt(ott);
            return (
              <section
                key={ott}
                aria-label={`Searching ${providerName}`}
                className="space-y-2"
              >
                <div className="flex items-center gap-2 text-[12.5px] text-[#9b9ba8]">
                  <span aria-hidden="true">
                    <OttBadge ott={ott} compact />
                  </span>
                  <span>Searching {providerName}…</span>
                </div>
                <div
                  className="grid gap-3"
                  style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
                >
                  {Array.from({ length: cardCount }).map((_, idx) => (
                    <div
                      key={idx}
                      aria-hidden="true"
                      className="rounded-xl overflow-hidden bg-[#111115] border border-white/[0.075]"
                    >
                      <div
                        className={`${providerPortrait ? "aspect-[2/3]" : "aspect-video"} skeleton-shimmer`}
                      />
                      <div className="p-2.5 space-y-1.5">
                        <div className="h-3.5 w-3/4 rounded skeleton-shimmer" />
                      </div>
                    </div>
                  ))}
                </div>
              </section>
            );
          })}
        </div>
      )}
    </div>
  );
}

export function SearchView({ proxyBaseUrl, columns, querySeed, onOpenTitle }: SearchViewProps) {
  const [query, setQuery] = useState("");
  const [ottFilter, setOttFilter] = useState<Ott | "all">("all");
  const [searchMode, setSearchMode] = useState<"debounced" | "immediate">("debounced");
  const [recent, setRecent] = useState<string[]>(readRecentSearches);
  const [retryNonce, setRetryNonce] = useState(0);
  const [actionStatus, setActionStatus] = useState("");
  const inputRef = useRef<HTMLInputElement | null>(null);
  const lastSeedNonceRef = useRef<number | null>(null);

  useEffect(() => {
    if (!querySeed || lastSeedNonceRef.current === querySeed.nonce) return;
    lastSeedNonceRef.current = querySeed.nonce;
    setOttFilter("all");
    setSearchMode("immediate");
    setQuery(querySeed.query);
    setRetryNonce((n) => n + 1);
  }, [querySeed]);

  const trimmed = query.trim();
  const delayMs = searchMode === "immediate" ? 0 : 320;
  const activeChip = FILTER_CHIPS.find((c) => c.id === ottFilter) ?? FILTER_CHIPS[0];

  const { results, pending, failed, loading } = useProviderSearch(
    api.searchCatalog,
    ottFilter,
    query,
    delayMs,
    retryNonce,
  );

  const statusMessage = trimmed
    ? buildSearchStatusMessage({
        trimmed,
        ottFilter,
        scopeLabel: activeChip.fullLabel,
        results,
        pending,
        failed,
        loading,
      })
    : actionStatus;

  const saveRecent = (q: string) => {
    const cleaned = q.trim();
    if (cleaned.length < 2) return;
    setRecent((prev) => {
      const next = [cleaned, ...prev.filter((item) => item.toLowerCase() !== cleaned.toLowerCase())].slice(0, 8);
      try {
        localStorage.setItem(RECENT_KEY, JSON.stringify(next));
      } catch {
        // ignore storage quota errors
      }
      return next;
    });
  };

  const handleClearQuery = () => {
    setQuery("");
    setActionStatus("Search cleared");
    inputRef.current?.focus();
  };

  const handleRetry = () => {
    setSearchMode("immediate");
    setRetryNonce((n) => n + 1);
  };

  const handleSelectAllPlatforms = () => {
    setSearchMode("immediate");
    setOttFilter("all");
  };

  const placeholder =
    ottFilter === "all" ? "Search movies, series & anime" : `Search ${activeChip.fullLabel}`;

  return (
    <div className="h-full flex flex-col overflow-hidden">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] pb-3 space-y-2.5">
        <form
          onSubmit={(e) => {
            e.preventDefault();
            if (!trimmed) {
              inputRef.current?.focus();
              return;
            }
            saveRecent(trimmed);
            setSearchMode("immediate");
            setRetryNonce((n) => n + 1);
            inputRef.current?.blur();
          }}
          role="search"
          className="pt-2"
        >
          <div
            className={`search-field flex items-center gap-2.5 rounded-xl pl-3 min-h-[44px] ${
              query ? "pr-1" : "pr-3"
            }`}
          >
            <Search className="h-4.5 w-4.5 text-[#838391] shrink-0" aria-hidden="true" />
            <input
              ref={inputRef}
              type="search"
              enterKeyHint="search"
              value={query}
              onChange={(e) => {
                setSearchMode("debounced");
                setActionStatus("");
                setQuery(e.target.value);
              }}
              placeholder={placeholder}
              aria-label={`Search ${activeChip.fullLabel}`}
              className="flex-1 bg-transparent text-[16px] text-[#f4f4f6] placeholder-[#838391] outline-none min-w-0 min-h-[44px]"
            />
            {query && (
              <button
                type="button"
                onClick={handleClearQuery}
                aria-label="Clear search"
                className={`btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-[#9b9ba8] cursor-pointer shrink-0 ${FOCUS_RING}`}
              >
                <X className="h-4 w-4" aria-hidden="true" />
              </button>
            )}
          </div>
        </form>

        <div
          role="group"
          aria-label="Filter by streaming platform"
          className="flex items-center gap-2 overflow-x-auto no-scrollbar -mx-4 px-4"
        >
          {FILTER_CHIPS.map((chip) => {
            const active = ottFilter === chip.id;
            return (
              <button
                key={chip.id}
                type="button"
                aria-pressed={active}
                onClick={() => {
                  setSearchMode("immediate");
                  setOttFilter(chip.id);
                }}
                className={`btn-press min-h-[44px] px-3.5 rounded-full text-[13px] font-medium shrink-0 cursor-pointer ${FOCUS_RING} ${
                  active
                    ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                    : "bg-[#111115] border border-white/[0.08] text-[#9b9ba8]"
                }`}
              >
                {chip.label}
              </button>
            );
          })}
        </div>
      </header>

      <div className="flex-1 overflow-y-auto scroll-touch pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] py-4 pb-10">
        <span className="sr-only" role="status" aria-live="polite">
          {statusMessage}
        </span>

        {!trimmed ? (
          <div className="space-y-5">
            {recent.length > 0 ? (
              <section className="space-y-2.5">
                <div className="flex items-center justify-between gap-2">
                  <h2 className="text-[13px] font-medium text-[#9b9ba8]">Recent searches</h2>
                  <button
                    type="button"
                    aria-label="Clear recent searches"
                    onClick={() => {
                      setRecent([]);
                      try {
                        localStorage.removeItem(RECENT_KEY);
                      } catch {
                        // ignore
                      }
                      setActionStatus("Recent searches cleared");
                    }}
                    className={`btn-press min-h-[44px] px-2.5 rounded-lg text-[12.5px] text-[#9b9ba8] cursor-pointer ${FOCUS_RING}`}
                  >
                    Clear
                  </button>
                </div>
                <div className="flex flex-wrap gap-2">
                  {recent.map((q) => (
                    <button
                      key={q}
                      type="button"
                      aria-label={`Search for ${q}`}
                      onClick={() => {
                        setSearchMode("immediate");
                        setQuery(q);
                        saveRecent(q);
                        setRetryNonce((n) => n + 1);
                        inputRef.current?.blur();
                      }}
                      className={`btn-press min-h-[44px] max-w-full px-3.5 rounded-xl bg-[#111115] border border-white/[0.08] text-[13.5px] text-[#e4e4ec] inline-flex items-center gap-2 cursor-pointer ${FOCUS_RING}`}
                    >
                      <Clock className="h-3.5 w-3.5 text-[#838391] shrink-0" aria-hidden="true" />
                      <span className="truncate">{q}</span>
                    </button>
                  ))}
                </div>
              </section>
            ) : (
              <div className="py-16 px-4 flex flex-col items-center text-center gap-3">
                <div className="h-11 w-11 rounded-2xl bg-[#111115] border border-white/[0.08] flex items-center justify-center text-[#838391]">
                  <Search className="h-5 w-5" aria-hidden="true" />
                </div>
                <div className="space-y-1">
                  <p className="text-[14px] font-medium text-[#f4f4f6]">
                    {ottFilter === "all"
                      ? "Search the catalog"
                      : `Search ${activeChip.fullLabel}`}
                  </p>
                  <p className="text-[13px] text-[#838391] max-w-[34ch] leading-relaxed">
                    {ottFilter === "all"
                      ? "Find movies, series, and anime across Netflix, Prime Video, Hotstar, and Anime."
                      : `Type a title to search ${activeChip.fullLabel}, or switch back to All platforms.`}
                  </p>
                </div>
                <div className="flex flex-wrap items-center justify-center gap-2 pt-1">
                  <button
                    type="button"
                    onClick={() => inputRef.current?.focus()}
                    className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold cursor-pointer ${FOCUS_RING}`}
                  >
                    Start typing
                  </button>
                  {ottFilter !== "all" && (
                    <button
                      type="button"
                      onClick={handleSelectAllPlatforms}
                      className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#111115] border border-white/[0.1] text-[#f4f4f6] text-[13px] font-medium cursor-pointer ${FOCUS_RING}`}
                    >
                      All platforms
                    </button>
                  )}
                </div>
              </div>
            )}
          </div>
        ) : (
          <SearchResultsContent
            trimmed={trimmed}
            ottFilter={ottFilter}
            scopeLabel={activeChip.fullLabel}
            results={results}
            pending={pending}
            failed={failed}
            loading={loading}
            proxyBaseUrl={proxyBaseUrl}
            columns={columns}
            onOpenTitle={(ott, id) => {
              saveRecent(trimmed);
              onOpenTitle(ott, id);
            }}
            onRetry={handleRetry}
            onClearQuery={handleClearQuery}
            onSelectAllPlatforms={handleSelectAllPlatforms}
          />
        )}
      </div>
    </div>
  );
}
