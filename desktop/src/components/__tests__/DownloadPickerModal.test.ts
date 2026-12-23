import { viewerError as mapFriendlyError } from "../../viewerError";
import { describe, expect, it } from "vitest";
import {
  DOWNLOAD_QUALITY_TIERS,
  estimateDownloadBytes,
  formatEstimatedSizeLabel,
  pickDefaultAudioLang,
  pickDefaultQuality,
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

  describe("quality and size estimation", () => {
    it("offers 1080p, 720p, and 480p in descending bitrate order", () => {
      expect(DOWNLOAD_QUALITY_TIERS.map((t) => t.value)).toEqual(["1080p", "720p", "480p"]);
      const oneHour = 3600;
      const hd = estimateDownloadBytes(oneHour, "1080p");
      const mid = estimateDownloadBytes(oneHour, "720p");
      const sd = estimateDownloadBytes(oneHour, "480p");
      expect(hd).toBeGreaterThan(mid);
      expect(mid).toBeGreaterThan(sd);
    });

    it("falls back to 1 hour when duration is missing or zero", () => {
      expect(estimateDownloadBytes(0, "720p")).toBe(estimateDownloadBytes(3600, "720p"));
    });

    it("formats single and batch estimated size labels", () => {
      expect(formatEstimatedSizeLabel(1_073_741_824, 1)).toBe("~1.00 GB");
      expect(formatEstimatedSizeLabel(1_073_741_824, 4)).toBe("~1.00 GB total (~256.0 MB/ep)");
      expect(formatEstimatedSizeLabel(0, 1)).toBe("");
    });
  });

  describe("default pickers", () => {
    it("prefers saved quality, then title hint, then 1080p", () => {
      expect(pickDefaultQuality("HD", "480p")).toBe("480p");
      expect(pickDefaultQuality("720p", null)).toBe("720p");
      expect(pickDefaultQuality("SD", null)).toBe("480p");
      expect(pickDefaultQuality("4K", null)).toBe("1080p");
    });

    it("matches preferred audio lang by code or label and falls back to first track", () => {
      const langs = [
        { code: "hi", label: "Hindi" },
        { code: "en", label: "English" },
      ];
      expect(pickDefaultAudioLang(langs, "en")).toBe("en");
      expect(pickDefaultAudioLang(langs, "english")).toBe("en");
      expect(pickDefaultAudioLang(langs, "ja")).toBe("hi");
      expect(pickDefaultAudioLang([], "ta")).toBe("ta");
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
