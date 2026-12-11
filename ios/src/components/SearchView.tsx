import { useEffect, useRef, useState } from "react";
import { Clock, Loader2, Search, X } from "lucide-react";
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
const FILTER_CHIPS: { id: Ott | "all"; label: string }[] = [
  { id: "all", label: "All" },
  { id: "nf", label: "Netflix" },
  { id: "pv", label: "Prime" },
  { id: "hs", label: "Hotstar" },
];

function readRecentSearches(): string[] {
  try {
    const raw = localStorage.getItem(RECENT_KEY);
    const parsed = raw ? (JSON.parse(raw) as unknown) : [];
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === "string").slice(0, 8) : [];
  } catch {
    return [];
  }
}

export function SearchView({ proxyBaseUrl, columns, onOpenTitle }: SearchViewProps) {
  const [query, setQuery] = useState("");
  const [ottFilter, setOttFilter] = useState<Ott | "all">("all");
  const [results, setResults] = useState<SearchItem[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [recent, setRecent] = useState<string[]>(readRecentSearches);
  const [retryNonce, setRetryNonce] = useState(0);
  const inputRef = useRef<HTMLInputElement | null>(null);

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
    const trimmed = query.trim();
    if (!trimmed) {
      setResults([]);
      setLoading(false);
      setError(null);
      return;
    }

    let cancelled = false;
    const timer = setTimeout(async () => {
      setLoading(true);
      setError(null);
      try {
        const list = await api.searchCatalog(ottFilter, trimmed);
        if (!cancelled) {
          setResults(list);
          if (list.length > 0) saveRecent(trimmed);
        }
      } catch (e) {
        if (!cancelled) {
          setError(String(e));
        }
      } finally {
        if (!cancelled) setLoading(false);
      }
    }, 320);

    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [query, ottFilter, retryNonce]);

  const allPortrait = results.length > 0 && results.every((r) => isPortraitPosterUrl(r.poster));

  return (
    <div className="h-full flex flex-col overflow-hidden">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] px-4 pb-3 space-y-2.5">
        <form
          onSubmit={(e) => {
            e.preventDefault();
            inputRef.current?.blur();
          }}
          className="pt-2"
        >
          <div className="input-shell flex items-center gap-2.5 rounded-xl px-3 min-h-[44px]">
            <Search className="h-4.5 w-4.5 text-[#838391] shrink-0" />
            <input
              ref={inputRef}
              type="search"
              enterKeyHint="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Search movies & series"
              aria-label="Search catalog"
              className="flex-1 bg-transparent text-[16px] text-[#f4f4f6] placeholder-[#838391] outline-none min-w-0"
            />
            {query && (
              <button
                type="button"
                onClick={() => setQuery("")}
                aria-label="Clear search"
                className="btn-press min-h-[44px] min-w-[44px] rounded-lg flex items-center justify-center text-[#9b9ba8] cursor-pointer"
              >
                <X className="h-4 w-4" />
              </button>
            )}
          </div>
        </form>

        <div className="flex items-center gap-2 overflow-x-auto no-scrollbar">
          {FILTER_CHIPS.map((chip) => {
            const active = ottFilter === chip.id;
            return (
              <button
                key={chip.id}
                type="button"
                aria-pressed={active}
                onClick={() => setOttFilter(chip.id)}
                className={`btn-press min-h-[44px] px-3.5 rounded-full text-[13px] font-medium shrink-0 cursor-pointer ${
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

      <div className="flex-1 overflow-y-auto scroll-touch px-4 py-4 pb-10">
        {!query.trim() ? (
          <div className="space-y-5">
            {recent.length > 0 ? (
              <section className="space-y-2.5">
                <div className="flex items-center justify-between">
                  <h2 className="text-[13px] font-medium text-[#9b9ba8]">Recent searches</h2>
                  <button
                    type="button"
                    onClick={() => {
                      setRecent([]);
                      try {
                        localStorage.removeItem(RECENT_KEY);
                      } catch {
                        // ignore
                      }
                    }}
                    className="min-h-[44px] px-2 text-[12.5px] text-[#838391] cursor-pointer"
                  >
                    Clear
                  </button>
                </div>
                <div className="flex flex-wrap gap-2">
                  {recent.map((q) => (
                    <button
                      key={q}
                      type="button"
                      onClick={() => setQuery(q)}
                      className="btn-press min-h-[44px] px-3.5 rounded-xl bg-[#111115] border border-white/[0.08] text-[13.5px] text-[#e4e4ec] inline-flex items-center gap-2 cursor-pointer"
                    >
                      <Clock className="h-3.5 w-3.5 text-[#838391]" />
                      <span>{q}</span>
                    </button>
                  ))}
                </div>
              </section>
            ) : (
              <div className="py-16 text-center text-[13.5px] text-[#838391]">
                Search across Netflix, Prime Video, and Hotstar.
              </div>
            )}
          </div>
        ) : loading ? (
          <div className="py-16 flex items-center justify-center gap-2 text-[13.5px] text-[#9b9ba8]">
            <Loader2 className="h-4.5 w-4.5 animate-spin" />
            <span>Searching…</span>
          </div>
        ) : error ? (
          <div className="py-12 flex flex-col items-center text-center gap-3">
            <p className="text-[13.5px] text-rose-300 max-w-[36ch] break-words">{error}</p>
            <button
              type="button"
              onClick={() => setRetryNonce((n) => n + 1)}
              className="btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13.5px] font-semibold cursor-pointer"
            >
              Retry
            </button>
          </div>
        ) : results.length === 0 ? (
          <div className="py-16 text-center text-[13.5px] text-[#838391]">
            No titles found for “{query.trim()}”.
          </div>
        ) : (
          <div
            className="grid gap-3"
            style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }}
          >
            {results.map((item) => {
              const portrait = isPortraitPosterUrl(item.poster);
              return (
                <button
                  key={`${item.ott}-${item.id}`}
                  type="button"
                  onClick={() => onOpenTitle(item.ott, item.id)}
                  className="btn-press text-left rounded-xl overflow-hidden bg-[#111115] border border-white/[0.075] cursor-pointer"
                >
                  <div
                    className={`relative ${allPortrait ? "aspect-[2/3]" : "aspect-video"} bg-[#17171d]`}
                  >
                    <MediaImage
                      proxyBaseUrl={proxyBaseUrl}
                      src={item.poster}
                      alt={item.title}
                      fallbackLabel={item.title}
                      className={portrait ? "object-top" : undefined}
                    />
                    <div className="absolute top-1.5 left-1.5">
                      <OttBadge ott={item.ott} compact />
                    </div>
                  </div>
                  <div className="p-2.5">
                    <div className="text-[13px] font-medium text-[#f4f4f6] line-clamp-2 leading-snug">
                      {item.title}
                    </div>
                  </div>
                </button>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}
