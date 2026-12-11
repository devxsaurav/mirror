import { describe, expect, it, vi } from "vitest";
import {
  attemptVideoAutoplay,
  exitElementFullscreen,
  exitVideoPip,
  getFullscreenElement,
  hasMseH264Support,
  isAutoplayBlockedError,
  isVideoInPip,
  requestElementFullscreen,
  supportsVideoPip,
  toggleVideoPip,
  type WebKitDocumentLike,
  type WebKitVideoLike,
} from "../playback.ts";

function makeDomError(name: string): Error {
  const err = new Error(name);
  err.name = name;
  return err;
}

describe("playback helpers", () => {
  describe("hasMseH264Support", () => {
    it("supports standard MediaSource and WebKit ManagedMediaSource", () => {
      expect(
        hasMseH264Support({
          MediaSource: { isTypeSupported: (t) => t.includes("avc1") },
        }),
      ).toBe(true);

      expect(
        hasMseH264Support({
          ManagedMediaSource: { isTypeSupported: (t) => t.includes("avc1") },
        }),
      ).toBe(true);

      expect(hasMseH264Support({})).toBe(false);
    });
  });

  describe("attemptVideoAutoplay", () => {
    it("returns playing when initial unmuted play succeeds", async () => {
      const video = { muted: false, play: vi.fn().mockResolvedValue(undefined) };
      expect(await attemptVideoAutoplay(video)).toBe("playing");
      expect(video.muted).toBe(false);
      expect(video.play).toHaveBeenCalledTimes(1);
    });

    it("falls back to muted autoplay when WKWebView rejects with NotAllowedError", async () => {
      const video = {
        muted: false,
        play: vi
          .fn()
          .mockRejectedValueOnce(makeDomError("NotAllowedError"))
          .mockResolvedValueOnce(undefined),
      };
      expect(await attemptVideoAutoplay(video)).toBe("muted-fallback");
      expect(video.muted).toBe(true);
      expect(video.play).toHaveBeenCalledTimes(2);
    });

    it("restores muted=false and returns blocked when even muted autoplay is rejected", async () => {
      const video = {
        muted: false,
        play: vi.fn().mockRejectedValue(makeDomError("NotAllowedError")),
      };
      expect(await attemptVideoAutoplay(video)).toBe("blocked");
      expect(video.muted).toBe(false);
    });

    it("returns error for non-policy errors like AbortError without muting", async () => {
      const video = {
        muted: false,
        play: vi.fn().mockRejectedValue(makeDomError("AbortError")),
      };
      expect(isAutoplayBlockedError(makeDomError("AbortError"))).toBe(false);
      expect(await attemptVideoAutoplay(video)).toBe("error");
      expect(video.muted).toBe(false);
    });
  });

  describe("fullscreen helpers", () => {
    it("handles webkit-prefixed fullscreen APIs when standard APIs are absent", async () => {
      const webkitReq = vi.fn().mockResolvedValue(undefined);
      const webkitExit = vi.fn().mockResolvedValue(undefined);
      const fakeEl = { webkitRequestFullscreen: webkitReq };
      const fakeDoc: WebKitDocumentLike = {
        webkitFullscreenElement: fakeEl as unknown as Element,
        webkitExitFullscreen: webkitExit,
      };

      expect(await requestElementFullscreen(fakeEl)).toBe(true);
      expect(webkitReq).toHaveBeenCalledTimes(1);
      expect(getFullscreenElement(fakeDoc)).toBe(fakeEl);
      expect(await exitElementFullscreen(fakeDoc)).toBe(true);
      expect(webkitExit).toHaveBeenCalledTimes(1);
    });
  });

  describe("Picture-in-Picture helpers", () => {
    it("uses webkitSetPresentationMode when standard PiP is unavailable", async () => {
      let mode: "inline" | "picture-in-picture" = "inline";
      const setMode = vi.fn((next: "inline" | "fullscreen" | "picture-in-picture") => {
        if (next === "inline" || next === "picture-in-picture") {
          mode = next;
        }
      });
      const video: WebKitVideoLike = {
        webkitSupportsPresentationMode: (m) => m === "picture-in-picture",
        webkitSetPresentationMode: setMode,
        get webkitPresentationMode() {
          return mode;
        },
      };

      expect(supportsVideoPip(video, {})).toBe(true);
      expect(isVideoInPip(video, {})).toBe(false);

      const entered = await toggleVideoPip(video, {});
      expect(entered).toEqual({ supported: true, active: true });
      expect(isVideoInPip(video, {})).toBe(true);

      await exitVideoPip(video, {});
      expect(mode).toBe("inline");
      expect(isVideoInPip(video, {})).toBe(false);
    });

    it("prefers standard requestPictureInPicture when enabled", async () => {
      const reqPip = vi.fn().mockResolvedValue({});
      const exitPip = vi.fn().mockResolvedValue(undefined);
      const video: WebKitVideoLike = { requestPictureInPicture: reqPip };
      const doc: WebKitDocumentLike = {
        pictureInPictureEnabled: true,
        pictureInPictureElement: null,
        exitPictureInPicture: exitPip,
      };

      expect(supportsVideoPip(video, doc)).toBe(true);
      expect(await toggleVideoPip(video, doc)).toEqual({ supported: true, active: true });
      expect(reqPip).toHaveBeenCalledTimes(1);

      doc.pictureInPictureElement = video as unknown as Element;
      expect(isVideoInPip(video, doc)).toBe(true);
      expect(await toggleVideoPip(video, doc)).toEqual({ supported: true, active: false });
      expect(exitPip).toHaveBeenCalledTimes(1);
    });
  });
});
