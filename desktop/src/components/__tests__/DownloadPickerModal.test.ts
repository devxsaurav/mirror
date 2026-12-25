import { viewerError as mapFriendlyError } from "../../viewerError";
import { describe, expect, it } from "vitest";
import {
  shouldConfirmBatchCancel,
  shouldConfirmDownloadCancel,
} from "../DownloadPickerModal";

describe("DownloadPickerModal helpers", () => {
  describe("cancel confirmation threshold (> 10%)", () => {
    it("does not confirm at or below 10%", () => {
      expect(shouldConfirmDownloadCancel(0)).toBe(false);
      expect(shouldConfirmDownloadCancel(5)).toBe(false);
      expect(shouldConfirmDownloadCancel(10)).toBe(false);
      expect(shouldConfirmDownloadCancel(Number.NaN)).toBe(false);
    });

    it("confirms strictly above 10%", () => {
      expect(shouldConfirmDownloadCancel(10.1)).toBe(true);
      expect(shouldConfirmDownloadCancel(42)).toBe(true);
      expect(shouldConfirmDownloadCancel(100)).toBe(true);
    });

    it("confirms batch cancel when any single item is over 10%", () => {
      expect(shouldConfirmBatchCancel([{ progress: 0 }, { progress: 10 }])).toBe(false);
      expect(shouldConfirmBatchCancel([{ progress: 0 }, { progress: 12 }])).toBe(true);
      expect(shouldConfirmBatchCancel([])).toBe(false);
    });
  });

  describe("mapFriendlyError", () => {
    it("maps auth/token errors without exposing internals", () => {
      expect(mapFriendlyError("NO_TOKEN")).toBe("Playback verification needed. Verify to continue.");
      expect(mapFriendlyError("HTTP 403 Forbidden: https://secret.example/foo")).toBe(
        "This source isn't responding right now. Try again.",
      );
    });

    it("maps network, rate-limit, 404, and 5xx errors", () => {
      expect(mapFriendlyError("request timed out")).toBe(
        "Couldn't connect. Check your internet and try again.",
      );
      expect(mapFriendlyError("HTTP 429 Too Many Requests")).toBe(
        "Too many requests right now. Wait a moment and try again.",
      );
      expect(mapFriendlyError("HTTP 404 Not Found")).toBe(
        "This title isn't available right now.",
      );
      expect(mapFriendlyError("HTTP 502 Bad Gateway")).toBe(
        "This source isn't responding right now. Try again.",
      );
    });

    it("strips raw request URLs and falls back cleanly", () => {
      expect(
        mapFriendlyError(
          "error sending request for url (https://api.example/post.php?id=123)",
          "Couldn't load this title right now. Try again.",
        ),
      ).toBe("Couldn't connect. Check your internet and try again.");

      expect(
        mapFriendlyError(
          "Unexpected parse failure at https://cdn.example/x",
          "Couldn't load this title right now. Try again.",
        ),
      ).toBe("Couldn't load this title right now. Try again.");
    });
  });
});
