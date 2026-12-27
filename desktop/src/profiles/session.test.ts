import { beforeEach, describe, expect, it, vi } from "vitest";
import {
  captureProgressWriter,
  endViewerSession,
  forgetStorage,
  guardInvoke,
  scopeStorage,
  startViewerSession,
} from "./session";

const settled = async (promise: Promise<unknown>) => {
  let done = false;
  void promise.then(
    () => (done = true),
    () => (done = true),
  );
  await new Promise((resolve) => setTimeout(resolve, 0));
  return done;
};

beforeEach(() => {
  const data = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (key: string) => data.get(key) ?? null,
    setItem: (key: string, value: string) => data.set(key, value),
    removeItem: (key: string) => data.delete(key),
  });
});

describe("guardInvoke", () => {
  it("drops answers that arrive after the viewer changed, keeps device work", async () => {
    startViewerSession("a", "play-a");
    const invoke = guardInvoke(<T,>() => Promise.resolve("ok" as T));
    const personal = invoke("get_watchlist");
    const device = invoke("install_mpv");
    endViewerSession();
    expect(await settled(personal)).toBe(false);
    expect(await device).toBe("ok");
  });

  it("saves a teardown flush against the playback that produced it", async () => {
    const seen: unknown[] = [];
    const invoke = guardInvoke(<T,>(_: string, args?: Record<string, unknown>) => {
      seen.push(args?.playbackId);
      return Promise.resolve(undefined as T);
    });
    startViewerSession("a", "play-a");
    endViewerSession();
    void invoke("save_progress", { progress: {} });
    expect(seen).toEqual(["play-a"]);
  });
});

describe("scopeStorage", () => {
  const recents = "mirror.recentSearches";

  it("keeps existing values for the first viewer and isolates the next", () => {
    localStorage.setItem(recents, "mine");
    scopeStorage("main");
    expect(localStorage.getItem(recents)).toBe("mine");
    scopeStorage("kid");
    expect(localStorage.getItem(recents)).toBeNull();
    scopeStorage("main");
    expect(localStorage.getItem(recents)).toBe("mine");
  });

  it("does not hand a deleted viewer's values to anyone", () => {
    scopeStorage("kid");
    localStorage.setItem(recents, "theirs");
    forgetStorage("kid");
    scopeStorage("main");
    expect(localStorage.getItem(recents)).toBeNull();
  });

  it("keeps legacy searches with Main when another viewer opens first", () => {
    localStorage.setItem(recents, "private");
    scopeStorage("kid", "main");
    expect(localStorage.getItem(recents)).toBeNull();
    scopeStorage("main");
    expect(localStorage.getItem(recents)).toBe("private");
  });

  it("recovers an interrupted switch without saving mixed data", () => {
    scopeStorage("main");
    localStorage.setItem(recents, "private");
    const remove = vi.spyOn(localStorage, "removeItem");
    remove.mockImplementationOnce(() => { throw new Error("interrupted"); });
    expect(() => scopeStorage("kid")).toThrow();
    remove.mockRestore();
    scopeStorage("kid");
    expect(localStorage.getItem(recents)).toBeNull();
    scopeStorage("main");
    expect(localStorage.getItem(recents)).toBe("private");
  });
});

it("keeps callbacks on the original playback and skips stale UI refreshes", async () => {
  startViewerSession("main", "first");
  const write = vi.fn(async (_progress: number, _id: string) => {});
  const save = captureProgressWriter(write);
  endViewerSession();
  startViewerSession("guest", "second");
  await expect(save(17)).rejects.toThrow("Profile session changed");
  expect(write).toHaveBeenCalledWith(17, "first");
});
