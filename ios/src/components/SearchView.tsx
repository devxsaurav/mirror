import { useEffect, useRef, useState } from "react";
import { AlertCircle, Clock, Search, X } from "lucide-react";
import type { Ott, SearchItem } from "@mirror/client";
import { MediaImage, OttBadge } from "@mirror/ui";
import { api } from "../api";
import { isPortraitPosterUrl } from "../layout";

interface SearchViewProps {
  proxyBaseUrl: string;
  columns: number;
  onOpenTitle: (ott: Ott, id: string) => void;
}

const RECENT_KEY = "mirror.ios.recentSearches";
const FILTER_CHIPS: { id: Ott | "all"; label: string; fullLabel: string }[] = [
  { id: "all", label: "All", fullLabel: "all platforms" },
  { id: "nf", label: "Netflix", fullLabel: "Netflix" },
  { id: "pv", label: "Prime", fullLabel: "Prime Video" },
  { id: "hs", label: "Hotstar", fullLabel: "Hotstar" },
  { id: "anime", label: "Anime", fullLabel: "Anime" },
];

const OTT_NAMES: Record<Ott, string> = {
  nf: "Netflix",
  pv: "Prime Video",
  hs: "Hotstar",
  anime: "Anime",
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

export function SearchView({ proxyBaseUrl, columns, onOpenTitle }: SearchViewProps) {
  const [query, setQuery] = useState("");
  const [ottFilter, setOttFilter] = useState<Ott | "all">("all");
  const [searchMode, setSearchMode] = useState<"debounced" | "immediate">("debounced");
  const [results, setResults] = useState<SearchItem[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<{ key: string; message: string } | null>(null);
  const [completedKey, setCompletedKey] = useState<string | null>(null);
  const [recent, setRecent] = useState<string[]>(readRecentSearches);
  const [retryNonce, setRetryNonce] = useState(0);
  const [statusMessage, setStatusMessage] = useState("");
  const inputRef = useRef<HTMLInputElement | null>(null);

  const trimmed = query.trim();
  const activeKey = trimmed ? `${ottFilter}::${trimmed}` : "";
  const activeChip = FILTER_CHIPS.find((c) => c.id === ottFilter) ?? FILTER_CHIPS[0];
  const activeError = error && error.key === activeKey ? error.message : null;
  const isPending = Boolean(trimmed) && (loading || (completedKey !== activeKey && !activeError));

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

  useEffect(() => {
    if (!trimmed) {
      setResults([]);
      setLoading(false);
      setError(null);
      setCompletedKey(null);
      return;
    }

    const requestKey = `${ottFilter}::${trimmed}`;
    const delayMs = searchMode === "immediate" ? 0 : 320;
    const scopeLabel = FILTER_CHIPS.find((c) => c.id === ottFilter)?.fullLabel ?? "all platforms";
    let cancelled = false;

    const timer = setTimeout(async () => {
      setLoading(true);
      setError(null);
      setStatusMessage(`Searching ${scopeLabel} for ${trimmed}`);
      try {
        const list = await api.searchCatalog(ottFilter, trimmed);
        if (!cancelled) {
          setResults(list);
          setCompletedKey(requestKey);
          setStatusMessage(
            list.length === 0
              ? `No titles found for ${trimmed} in ${scopeLabel}`
              : `${list.length} ${list.length === 1 ? "result" : "results"} for ${trimmed} in ${scopeLabel}`,
          );
        }
      } catch (e) {
        if (!cancelled) {
          const message = String(e);
          setResults([]);
          setError({ key: requestKey, message });
          setStatusMessage(`Search failed: ${message}`);
        }
      } finally {
        if (!cancelled) setLoading(false);
      }
    }, delayMs);

    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [trimmed, ottFilter, retryNonce, searchMode]);

  const handleClearQuery = () => {
    setQuery("");
    setStatusMessage("Search cleared");
    inputRef.current?.focus();
  };

  const allPortrait =
    ottFilter === "anime" ||
    (results.length > 0 && results.every((r) => r.ott === "anime" || isPortraitPosterUrl(r.poster)));
  const skeletonCount = Math.max(4, columns * 2);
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
            className={`input-shell flex items-center gap-2.5 rounded-xl pl-3 min-h-[44px] ${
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
                      setStatusMessage("Recent searches cleared");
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
                      onClick={() => {
                        setSearchMode("immediate");
                        setOttFilter("all");
                      }}
                      className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#111115] border border-white/[0.1] text-[#f4f4f6] text-[13px] font-medium cursor-pointer ${FOCUS_RING}`}
                    >
                      All platforms
                    </button>
                  )}
                </div>
              </div>
            )}
          </div>
        ) : isPending ? (
          <div className="space-y-3" aria-busy="true">
            <div className="h-4 w-28 rounded skeleton-shimmer" />
            <div
              className="grid gap-3"
              style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
            >
              {Array.from({ length: skeletonCount }).map((_, idx) => (
                <div
                  key={idx}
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
        ) : activeError ? (
          <div
            role="alert"
            className="py-12 px-4 flex flex-col items-center text-center gap-3"
          >
            <div className="h-11 w-11 rounded-2xl bg-rose-500/10 border border-rose-400/25 flex items-center justify-center text-rose-300">
              <AlertCircle className="h-5 w-5" aria-hidden="true" />
            </div>
            <div className="space-y-1 max-w-[38ch]">
              <p className="text-[14px] font-semibold text-[#f4f4f6]">
                Couldn’t search {activeChip.fullLabel}
              </p>
              <p className="text-[13px] text-rose-300 break-words leading-relaxed">
                {activeError}
              </p>
            </div>
            <div className="flex flex-wrap items-center justify-center gap-2 pt-1">
              <button
                type="button"
                onClick={() => {
                  setSearchMode("immediate");
                  setRetryNonce((n) => n + 1);
                }}
                className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold cursor-pointer ${FOCUS_RING}`}
              >
                Retry
              </button>
              <button
                type="button"
                onClick={handleClearQuery}
                className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#111115] border border-white/[0.1] text-[#f4f4f6] text-[13.5px] font-medium cursor-pointer ${FOCUS_RING}`}
              >
                Clear search
              </button>
            </div>
          </div>
        ) : results.length === 0 ? (
          <div className="py-14 px-4 flex flex-col items-center text-center gap-3">
            <div className="space-y-1 max-w-[36ch]">
              <p className="text-[14px] font-medium text-[#f4f4f6]">
                No titles found for “{trimmed}”
              </p>
              <p className="text-[13px] text-[#838391] leading-relaxed">
                {ottFilter === "all"
                  ? "Check the spelling or try a shorter title."
                  : `No matches in ${activeChip.fullLabel}. Try searching all platforms or a different title.`}
              </p>
            </div>
            <div className="flex flex-wrap items-center justify-center gap-2 pt-1">
              {ottFilter !== "all" ? (
                <button
                  type="button"
                  onClick={() => {
                    setSearchMode("immediate");
                    setOttFilter("all");
                  }}
                  className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold cursor-pointer ${FOCUS_RING}`}
                >
                  Search all platforms
                </button>
              ) : null}
              <button
                type="button"
                onClick={handleClearQuery}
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
        ) : (
          <div className="space-y-3">
            <div className="flex items-baseline justify-between gap-2">
              <p className="text-[12.5px] text-[#9b9ba8]">
                <span className="font-mono-num tabular-nums text-[#f4f4f6]">
                  {results.length}
                </span>{" "}
                {results.length === 1 ? "result" : "results"}
                {ottFilter !== "all" ? ` in ${activeChip.fullLabel}` : ""}
              </p>
            </div>
            <div
              className="grid gap-3"
              style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
            >
              {results.map((item) => {
                const portrait = item.ott === "anime" || isPortraitPosterUrl(item.poster);
                return (
                  <button
                    key={`${item.ott}-${item.id}`}
                    type="button"
                    aria-label={`${item.title}, ${OTT_NAMES[item.ott] ?? item.ott.toUpperCase()}`}
                    onClick={() => {
                      saveRecent(trimmed);
                      onOpenTitle(item.ott, item.id);
                    }}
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
          </div>
        )}
      </div>
    </div>
  );
}
