import { describe, expect, it } from "vitest";
import {
  cleanTrackLabel,
  effectiveQualityHeight,
  isCompletedMs,
  languageDisplayName,
  matchesLanguage,
  normalizeLangCode,
} from "../tracks.ts";

describe("tracks", () => {
  it("normalizes ISO-639-2, ISO-639-1, BCP-47 subtags, and names", () => {
    expect(normalizeLangCode("eng")).toBe("en");
    expect(normalizeLangCode("en-US")).toBe("en");
    expect(normalizeLangCode("hin")).toBe("hi");
    expect(normalizeLangCode("jpn")).toBe("ja");
    expect(normalizeLangCode("fre")).toBe("fr");
    expect(normalizeLangCode("fra")).toBe("fr");
    expect(normalizeLangCode("Spanish")).toBe("es");
    expect(normalizeLangCode("und")).toBe("");
    expect(normalizeLangCode("")).toBe("");
  });

  it("strips numeric prefixes from track labels and falls back to language display name", () => {
    expect(cleanTrackLabel("1. English", "eng")).toBe("English");
    expect(cleanTrackLabel("02 - Hindi [CC]", "hin")).toBe("Hindi [CC]");
    expect(cleanTrackLabel("3) Japanese (5.1)", "jpn")).toBe("Japanese (5.1)");
    expect(cleanTrackLabel("", "tam")).toBe("Tamil");
    expect(languageDisplayName("kor")).toBe("Korean");
  });

  it("matches languages across ISO-639-2, ISO-639-1, and prefixed labels", () => {
    expect(matchesLanguage("hin", "2. Hindi", "hi")).toBe(true);
    expect(matchesLanguage("eng", "1. English", "en-GB")).toBe(true);
    expect(matchesLanguage("jpn", "3. Japanese", "ja")).toBe(true);
    expect(matchesLanguage("", "4. Spanish [CC]", "es")).toBe(true);
    expect(matchesLanguage("spa", "Español", "Spanish")).toBe(true);
    expect(matchesLanguage("eng", "1. English", "hi")).toBe(false);
    expect(matchesLanguage("eng", "1. English", "off")).toBe(false);
  });

  it("evaluates playback completion thresholds in milliseconds", () => {
    expect(isCompletedMs(30_000, 45_000)).toBe(false); // < 60s total
    expect(isCompletedMs(2_760_000, 3_000_000)).toBe(true); // 92%
    expect(isCompletedMs(2_500_000, 3_000_000)).toBe(false); // 83%, 500s left
    expect(isCompletedMs(5_300_000, 5_400_000)).toBe(true); // >=10m and <=120s remaining
  });

  it("normalizes ultrawide aspect ratios to standard quality tiers", () => {
    expect(effectiveQualityHeight(816, 1920)).toBe(1080);
    expect(effectiveQualityHeight(1600, 3840)).toBe(2160);
    expect(effectiveQualityHeight(540, 1280)).toBe(720);
    expect(effectiveQualityHeight(480, 0)).toBe(480);
  });
});
