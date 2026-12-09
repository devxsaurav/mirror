import { describe, expect, it, beforeEach } from "vitest";
import {
  buildCastPlayRequest,
  clearProxyImgCache,
  encodeBase64Url,
  formatBytes,
  formatTime,
  parseRuntimeSeconds,
  proxyImg,
} from "../formatters.ts";
import type { ActivePlaybackTarget } from "../types.ts";

describe("formatters", () => {
  beforeEach(() => {
    clearProxyImgCache();
  });

  it("formats playback durations into mm:ss and h:mm:ss", () => {
    expect(formatTime(-5)).toBe("0:00");
    expect(formatTime(Number.NaN)).toBe("0:00");
    expect(formatTime(0)).toBe("0:00");
    expect(formatTime(65)).toBe("1:05");
    expect(formatTime(3661)).toBe("1:01:01");
  });

  it("formats byte sizes cleanly", () => {
    expect(formatBytes(0)).toBe("0 B");
    expect(formatBytes(512)).toBe("512 B");
    expect(formatBytes(1024)).toBe("1.00 KB");
    expect(formatBytes(15 * 1024)).toBe("15.0 KB");
    expect(formatBytes(1.5 * 1024 * 1024)).toBe("1.50 MB");
    expect(formatBytes(2.25 * 1024 * 1024 * 1024)).toBe("2.25 GB");
  });

  it("parses runtime strings into seconds with 1h fallback", () => {
    expect(parseRuntimeSeconds("2h 28m")).toBe(2 * 3600 + 28 * 60);
    expect(parseRuntimeSeconds("45m")).toBe(45 * 60);
    expect(parseRuntimeSeconds("1h")).toBe(3600);
    expect(parseRuntimeSeconds("")).toBe(3600);
    expect(parseRuntimeSeconds("unknown")).toBe(3600);
  });

  it("encodes base64url and rewrites remote URLs via proxyImg", () => {
    expect(encodeBase64Url("https://img.example/a+b/c=1")).not.toContain("+");
    expect(encodeBase64Url("https://img.example/a+b/c=1")).not.toContain("/");
    expect(encodeBase64Url("https://img.example/a+b/c=1")).not.toContain("=");

    expect(proxyImg("http://127.0.0.1:9000", "")).toBe("");
    expect(proxyImg("http://127.0.0.1:9000", "http://127.0.0.1:9000/img?u=abc")).toBe(
      "http://127.0.0.1:9000/img?u=abc",
    );
    const proxied = proxyImg("http://127.0.0.1:9000", "https://cdn.example/poster.jpg");
    expect(proxied).toBe(
      `http://127.0.0.1:9000/img?u=${encodeBase64Url("https://cdn.example/poster.jpg")}`,
    );
    // Cache hit returns identical string
    expect(proxyImg("http://127.0.0.1:9000", "https://cdn.example/poster.jpg")).toBe(proxied);
  });

  it("builds a CastPlayRequest from an ActivePlaybackTarget", () => {
    const target: ActivePlaybackTarget = {
      ott: "nf",
      titleId: "show-1",
      contentId: "ep-5",
      seasonId: "s2",
      title: "Dark",
      epLabel: "S2 · E5",
      epTitle: "Lost and Found",
      poster: "poster.jpg",
      backdrop: "still.jpg",
      startSec: 120.4,
      trackPref: {
        ott: "nf",
        titleId: "show-1",
        audioLang: "de",
        subLang: "en",
        subOffsetMs: 0,
      },
    };
    const req = buildCastPlayRequest(target, 200.6, { subtitleLang: "off" });
    expect(req.isSeries).toBe(true);
    expect(req.seasonNum).toBe(2);
    expect(req.episodeNum).toBe(5);
    expect(req.positionMs).toBe(200_600);
    expect(req.audioLang).toBe("de");
    expect(req.subtitleLang).toBe("off");
    expect(req.stillUrl).toBe("still.jpg");
  });
});
