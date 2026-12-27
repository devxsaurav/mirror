import { useEffect, useMemo, useState } from "react";
import type { Ott, SearchItem } from "@mirror/client";

const providers: Ott[] = ["nf", "pv", "hs", "anime", "vega"];
type Search = (provider: Ott, query: string) => Promise<SearchItem[]>;
type Responses = Partial<Record<Ott, SearchItem[] | null>>;

export function useProviderSearch(
  search: Search,
  filter: Ott | "all",
  query: string,
  delayMs: number,
  retryNonce = 0,
) {
  const term = query.trim();
  // Identity also separates consecutive attempts for the same query.
  const request = useMemo(() => ({
    term, search, delayMs,
    targets: !term ? [] : filter === "all" ? providers : [filter],
  }), [term, search, filter, delayMs, retryNonce]);
  const [state, setState] = useState<{ request: typeof request; responses: Responses }>(
    () => ({ request, responses: {} }),
  );

  useEffect(() => {
    if (!request.term) return;
    let cancelled = false;
    const retries: ReturnType<typeof setTimeout>[] = [];
    function finish(provider: Ott, items: SearchItem[] | null) {
      if (cancelled) return;
      setState(previous => ({
        request,
        responses: {
          ...(previous.request === request ? previous.responses : {}),
          [provider]: items,
        },
      }));
    }
    async function run(provider: Ott, retry = true) {
      try {
        finish(provider, await request.search(provider, request.term));
      } catch (error) {
        // Native NetMirror errors include the route or HTTP status. Never retry
        // empty results, throttling or decode errors.
        if (cancelled) return;
        if (retry && /network error on search|upstream HTTP 5\d\d on search/i.test(String(error))) {
          retries.push(setTimeout(() => void run(provider, false), 200));
        } else {
          finish(provider, null);
        }
      }
    }
    const timer = setTimeout(() => {
      for (const provider of request.targets) void run(provider);
    }, request.delayMs);
    return () => {
      cancelled = true;
      clearTimeout(timer);
      retries.forEach(clearTimeout);
    };
  }, [request]);

  return useMemo(() => {
    const responses: Responses = state.request === request ? state.responses : {};
    const pending = request.targets.filter(p => responses[p] === undefined);
    const failed = request.targets.filter(p => responses[p] === null);
    const lists = request.targets.map(p => responses[p] ?? []);
    const results: SearchItem[] = [];
    // Round-robin so a large catalog cannot bury matches from another provider.
    const longest = Math.max(0, ...lists.map(list => list.length));
    for (let i = 0; i < longest; i++) {
      for (const list of lists) if (list[i]) results.push(list[i]);
    }
    return { results, pending, failed, loading: pending.length > 0 };
  }, [state, request]);
}
