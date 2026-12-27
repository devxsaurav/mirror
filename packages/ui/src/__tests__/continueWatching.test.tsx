import { act, cleanup, renderHook } from "@testing-library/react";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { useLibraryStore, type WatchProgress } from "@mirror/client";
import { useContinueWatching } from "../useContinueWatching";

const item: WatchProgress = {
  ott: "nf", contentId: "e1", titleId: "show", seasonId: "s1", title: "Test",
  epLabel: "S1 E1", epTitle: "", poster: "", backdrop: "", positionSec: 12,
  durationSec: 90, completed: false, updatedAt: 1,
};
const remove = vi.fn(async () => {});
const original = useLibraryStore.getState().removeContinueWatching;

beforeEach(() => {
  vi.useFakeTimers();
  useLibraryStore.setState({ continueWatching: [item], removeContinueWatching: remove });
});
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  remove.mockClear();
  useLibraryStore.setState({ continueWatching: [], removeContinueWatching: original });
});

it("undo restores the visible title without deleting any episode progress", async () => {
  const { result } = renderHook(useContinueWatching);
  let undo: (() => void) | undefined;
  act(() => { undo = result.current.remove("nf", "show", vi.fn()); });
  expect(result.current.visible).toHaveLength(0);
  act(() => { vi.advanceTimersByTime(4999); undo?.(); });
  expect(result.current.visible).toEqual([item]);
  await act(() => vi.advanceTimersByTimeAsync(100).then(() => {}));
  expect(remove).not.toHaveBeenCalled();
});

it("commits after five seconds unless the viewer has resumed the title", async () => {
  const { result } = renderHook(useContinueWatching);
  act(() => { result.current.remove("nf", "show", vi.fn()); });
  await act(async () => { await vi.advanceTimersByTimeAsync(5000); });
  expect(remove).toHaveBeenCalledWith("nf", "show");
  act(() => {
    result.current.remove("nf", "show", vi.fn());
    useLibraryStore.setState({ continueWatching: [{ ...item, updatedAt: 2 }] });
  });
  await act(async () => { await vi.advanceTimersByTimeAsync(5000); });
  expect(remove).toHaveBeenCalledTimes(1);
});

it("flushes once before switching, even if the next viewer has identical progress", async () => {
  const { result, unmount } = renderHook(useContinueWatching);
  act(() => { result.current.remove("nf", "show", vi.fn()); });
  await act(async () => { await result.current.flush(); });
  expect(remove).toHaveBeenCalledTimes(1);
  unmount();
  useLibraryStore.setState({ continueWatching: [{ ...item }] });
  await vi.advanceTimersByTimeAsync(5000);
  expect(remove).toHaveBeenCalledTimes(1);
});
