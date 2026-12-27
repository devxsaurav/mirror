import { describe, expect, it, vi } from "vitest";
import {
  isBufferHealthy,
  isDataSaverOn,
  preloadFirstSegment,
  selectPreloadVariant,
} from "../nextEpisodePreload";

const base = "http://127.0.0.1:4100";
const master = `${base}/s1/master.m3u8`;
const MASTER = `#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
${base}/s1/playlist?u=hi
#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360
/s1/playlist?u=lo
`;
const media = (extra = "", end = "#EXT-X-ENDLIST") => `#EXTM3U
${extra}#EXTINF:4,
/s1/segment?u=first
#EXTINF:4,
/s1/segment?u=second
${end}
`;

function fakeFetch(bodies: Record<string, string>) {
  return vi.fn(async (url: string, _init?: RequestInit) =>
    url in bodies ? new Response(bodies[url]) : new Response("", { status: 404 }),
  );
}

const run = (bodies: Record<string, string>, height = 0, signal = new AbortController().signal) => {
  const fetchImpl = fakeFetch(bodies);
  return preloadFirstSegment({ masterUrl: master, proxyBaseUrl: base, height, signal, fetchImpl }).then(
    (ok) => ({ ok, urls: fetchImpl.mock.calls.map((c) => c[0]), inits: fetchImpl.mock.calls.map((c) => c[1]) }),
  );
};

describe("preloadFirstSegment", () => {
  it("fetches only the first segment of the chosen quality with plain GETs", async () => {
    const res = await run(
      {
        [master]: MASTER,
        [`${base}/s1/playlist?u=hi`]: media(),
        [`${base}/s1/segment?u=first`]: "bytes",
      },
      1080,
    );
    expect(res.ok).toBe(true);
    expect(res.urls).toEqual([master, `${base}/s1/playlist?u=hi`, `${base}/s1/segment?u=first`]);
    for (const init of res.inits) {
      expect(init?.headers).toBeUndefined();
      expect(init?.method).toBeUndefined();
    }
  });

  it("includes the init segment and works on a media-only playlist", async () => {
    const res = await run({
      [master]: media('#EXT-X-MAP:URI="/s1/segment?u=init"\n'),
      [`${base}/s1/segment?u=init`]: "i",
      [`${base}/s1/segment?u=first`]: "f",
    });
    expect(res.ok).toBe(true);
    expect(res.urls).toEqual([master, `${base}/s1/segment?u=init`, `${base}/s1/segment?u=first`]);
  });

  it.each([
    ["live", media("", "")],
    ["byte range", media("#EXT-X-BYTERANGE:100@0\n")],
    ["remote segment", media().replace("/s1/segment?u=first", "https://cdn.example/a.ts")],
    ["not a playlist", "<html>"],
  ])("skips %s input", async (_name, body) => {
    const res = await run({ [master]: body });
    expect(res.ok).toBe(false);
    expect(res.urls).toEqual([master]);
  });

  it("skips a manual quality the next episode does not offer", async () => {
    const res = await run({ [master]: MASTER }, 720);
    expect(res.ok).toBe(false);
    expect(res.urls).toEqual([master]);
  });

  it("refuses non-local master urls and aborted signals", async () => {
    const fetchImpl = fakeFetch({});
    const signal = new AbortController().signal;
    await expect(
      preloadFirstSegment({
        masterUrl: "https://cdn.example/m.m3u8",
        proxyBaseUrl: base,
        height: 0,
        signal,
        fetchImpl,
      }),
    ).resolves.toBe(false);
    expect(fetchImpl).not.toHaveBeenCalled();
    const aborted = new AbortController();
    aborted.abort();
    expect((await run({ [master]: media() }, 0, aborted.signal)).urls).toEqual([]);
  });

  it("stops reading an oversized playlist", async () => {
    const res = await run({ [master]: `#EXTM3U\n${"#".repeat(2_000_000)}` });
    expect(res.ok).toBe(false);
  });
});

describe("preload gates", () => {
  it("picks the startup variant in auto mode", () => {
    expect(selectPreloadVariant(MASTER, 0)).toBe("/s1/playlist?u=lo");
  });

  it("requires enough buffer ahead, or buffer to the end", () => {
    const video = (ranges: [number, number][], currentTime: number, duration = 1400) => ({
      currentTime,
      duration,
      readyState: 4,
      buffered: {
        length: ranges.length,
        start: (i: number) => ranges[i][0],
        end: (i: number) => ranges[i][1],
      },
    });
    expect(isBufferHealthy(video([[0, 1370]], 1340))).toBe(true);
    expect(isBufferHealthy(video([[0, 1345]], 1340))).toBe(false);
    expect(isBufferHealthy(video([[0, 1400]], 1390))).toBe(true);
    expect(isBufferHealthy(video([[0, 10], [1360, 1400]], 1340))).toBe(false);
  });

  it("detects data saver", () => {
    expect(isDataSaverOn({ connection: { saveData: true } })).toBe(true);
    expect(isDataSaverOn({ connection: { effectiveType: "2g" } })).toBe(true);
    expect(isDataSaverOn({})).toBe(false);
  });
});
