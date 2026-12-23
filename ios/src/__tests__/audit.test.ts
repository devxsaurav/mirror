import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  dismissCommunityCard,
  FINISHED_PLAYBACK_THRESHOLD,
  getFinishedPlaybackCount,
  isCommunityCardDismissed,
  recordFinishedPlayback,
  shouldShowCommunityCard,
} from "../community.ts";
import { estimateDownloadBytes } from "../components/DownloadSheet.tsx";
import { formatUserError } from "../errors.ts";
import { formatRemainingLabel } from "../layout.ts";

function installMemoryLocalStorage() {
  const store = new Map<string, string>();
  const mock = {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => {
      store.set(k, v);
    },
    removeItem: (k: string) => {
      store.delete(k);
    },
    clear: () => {
      store.clear();
    },
  };
  vi.stubGlobal("localStorage", mock);
  return store;
}

describe("iOS audit helpers", () => {
  beforeEach(() => {
    installMemoryLocalStorage();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("shows the Home community card persistently only after the third finished playback until dismissed", () => {
    expect(FINISHED_PLAYBACK_THRESHOLD).toBe(3);
    expect(getFinishedPlaybackCount()).toBe(0);
    expect(shouldShowCommunityCard()).toBe(false);

    recordFinishedPlayback();
    recordFinishedPlayback();
    expect(getFinishedPlaybackCount()).toBe(2);
    expect(shouldShowCommunityCard()).toBe(false);

    recordFinishedPlayback();
    expect(getFinishedPlaybackCount()).toBe(3);
    expect(shouldShowCommunityCard()).toBe(true);

    // Persists even after more finished playbacks until explicitly dismissed.
    recordFinishedPlayback();
    expect(shouldShowCommunityCard()).toBe(true);

    dismissCommunityCard();
    expect(isCommunityCardDismissed()).toBe(true);
    expect(shouldShowCommunityCard()).toBe(false);
  });

  it("maps raw HTTP/network errors to plain viewer copy while preserving details", () => {
    const http403 = formatUserError("HTTP 403 Forbidden: https://example.com/stream.m3u8");
    expect(http403.summary).toBe("This source isn't responding. Try again.");
    expect(http403.detail).toContain("403");

    const timeout = formatUserError(new Error("Request timed out after 10s"));
    expect(timeout.summary).toBe("This took too long to respond. Try again.");

    const offline = formatUserError("TypeError: Failed to fetch");
    expect(offline.summary).toBe("Check your connection and try again.");

    const token = formatUserError("NO_TOKEN");
    expect(token.summary).toBe("Verification needed before playback.");
  });

  it("formats Continue Watching time left labels", () => {
    expect(formatRemainingLabel(15 * 60_000, 57 * 60_000)).toBe("42 min left");
    expect(formatRemainingLabel(56 * 60_000 + 30_000, 57 * 60_000)).toBe("1 min left");
    expect(formatRemainingLabel(57 * 60_000, 57 * 60_000)).toBe("Almost done");
    expect(formatRemainingLabel(10 * 60_000, 0)).toBe("10 min watched");
  });

  it("estimates download sizes from duration and quality bitrate", () => {
    // 60 minutes at 1.6 Mbps ≈ 720 MB
    expect(estimateDownloadBytes(3600, 1.6)).toBe(720_000_000);
    // Fallback duration when unknown/zero
    expect(estimateDownloadBytes(0, 1.6)).toBe(480_000_000);
  });
});
