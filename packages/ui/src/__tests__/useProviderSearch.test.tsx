import { act, cleanup, renderHook } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import type { Ott, SearchItem } from "@mirror/client";
import { useProviderSearch } from "../useProviderSearch.ts";

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

function item(ott: Ott, id: string): SearchItem {
  return { ott, id, title: id, poster: "" };
}

it("shows fast matches and retires each placeholder independently, including failures and misses", async () => {
  vi.useFakeTimers();
  let finish!: (items: SearchItem[]) => void;
  const slow = new Promise<SearchItem[]>(resolve => { finish = resolve; });
  const search = async (ott: Ott) => {
    if (ott === "anime") return slow;
    if (ott === "vega") return [];
    if (ott === "pv") throw new Error("offline");
    if (ott === "hs") return [];
    return [item(ott, "1"), item(ott, "2")];
  };
  const { result } = renderHook(() => useProviderSearch(search, "all", "test", 200));
  expect(result.current.pending).toEqual(["nf", "pv", "hs", "anime", "vega"]);
  await act(() => vi.advanceTimersByTimeAsync(200));
  expect(result.current.pending).toEqual(["anime"]);
  expect(result.current.failed).toEqual(["pv"]);
  expect(result.current.results.map(r => r.id)).toEqual(["1", "2"]);
  await act(async () => finish([item("anime", "3")]));
  expect(result.current.results.map(r => r.id)).toEqual(["1", "3", "2"]);
  expect(result.current.loading).toBe(false);
});

it("ignores stale responses, debounces typing and isolates retries and single-provider filters", async () => {
  vi.useFakeTimers();
  let finish!: (items: SearchItem[]) => void;
  const stale = new Promise<SearchItem[]>(resolve => { finish = resolve; });
  const search = vi.fn(async (_ott: Ott, term: string) => {
    if (term === "old") return stale;
    if (search.mock.calls.length === 2) throw new Error("offline");
    return [];
  });
  const { result, rerender } = renderHook(
    ({ term, attempt }) => useProviderSearch(search, "hs", term, 100, attempt),
    { initialProps: { term: "o", attempt: 0 } },
  );
  rerender({ term: "old", attempt: 0 });
  await act(() => vi.advanceTimersByTimeAsync(100));
  rerender({ term: " new ", attempt: 0 });
  await act(() => vi.advanceTimersByTimeAsync(100));
  expect(result.current.failed).toEqual(["hs"]);
  rerender({ term: "new", attempt: 1 });
  expect(result.current.pending).toEqual(["hs"]);
  await act(() => vi.advanceTimersByTimeAsync(100));
  await act(async () => finish([item("hs", "stale")]));
  expect(search.mock.calls).toEqual([["hs", "old"], ["hs", "new"], ["hs", "new"]]);
  expect(result.current).toEqual({ results: [], pending: [], failed: [], loading: false });
});

it("retries a transient native failure once without hiding other matches", async () => {
  vi.useFakeTimers();
  let attempts = 0;
  const search = vi.fn(async (ott: Ott) => {
    if (ott === "hs" && ++attempts === 1) throw "upstream HTTP 503 on search.php";
    return [item(ott, ott)];
  });
  const { result } = renderHook(() => useProviderSearch(search, "all", "film", 100));
  await act(() => vi.advanceTimersByTimeAsync(100));
  expect(result.current.pending).toEqual(["hs"]);
  expect(result.current.results).toHaveLength(4);
  await act(() => vi.advanceTimersByTimeAsync(200));
  expect(search).toHaveBeenCalledTimes(6);
  expect(result.current.results).toHaveLength(5);
  expect(result.current.failed).toEqual([]);
});
