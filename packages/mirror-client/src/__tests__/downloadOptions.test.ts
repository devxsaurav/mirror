import { describe, expect, it } from "vitest";
import {
  applyDownloadChoice,
  describeMissingAudio,
  describeSaved,
  describeTransfer,
  downloadSecondsLeft,
  estimateDownloadSize,
  formatTimeLeft,
  groupDownloadLanguages,
  groupDownloadsByTitle,
  initialLanguageSelection,
  pickProbeHeight,
  toAudioLangs,
} from "../downloadOptions.ts";
import { parseEpisodeSortKey } from "../downloads.ts";
import type { DownloadProbe, DownloadRecord } from "../types.ts";

const track = (lang: string, name: string, bytes = 10) => ({ lang, name, bytes, isDefault: false });
const probe: DownloadProbe = {
  source: "",
  qualities: [
    { height: 1080, bytes: 1000 },
    { height: 480, bytes: 300 },
  ],
  audio: [
    track("hin", "9. Hindi"),
    track("spa", "4. Spanish"),
    track("es-419", "Spanish (Latin America)"),
    track("und", "8. Unknown"),
  ],
  subtitleCount: 2,
  durationSec: 60,
};

describe("download options", () => {
  const langs = groupDownloadLanguages(probe.audio);

  it("merges regional variants and hides track numbers", () => {
    expect(langs.map((l) => [l.key, l.label, l.bytes])).toEqual([
      ["hi", "Hindi", 10],
      ["es", "Spanish", 20],
      ["8. Unknown", "Unknown", 10],
    ]);
  });

  it("selects everything unless a choice was remembered", () => {
    const all = langs.map((l) => l.key);
    expect(initialLanguageSelection(langs, null)).toEqual(all);
    expect(initialLanguageSelection(langs, null, ["hin"])).toEqual(["hi"]);
    expect(initialLanguageSelection(langs, [], ["hi"])).toEqual(all);
    expect(initialLanguageSelection(langs, ["fr"])).toEqual(all);
    expect(toAudioLangs(langs, all)).toEqual([]);
    expect(toAudioLangs(langs, ["hi"])).toEqual(["hi"]);
  });

  it("adds only selected languages to the size", () => {
    expect(estimateDownloadSize(probe, 1080, langs, ["hi", "es"])).toBe(1030);
    expect(estimateDownloadSize(probe, 720, langs, ["hi"])).toBe(0);
  });

  it("maps a saved quality to one the source has", () => {
    expect(pickProbeHeight(probe, "best")).toBe(1080);
    expect(pickProbeHeight(probe, "720p")).toBe(480);
    expect(pickProbeHeight(probe, "360p")).toBe(480);
  });

  it("reports time left only when it is known", () => {
    const d = { status: "downloading", bytesWritten: 100_000, bytesTotal: 700_000, speedBps: 10_000 };
    expect(downloadSecondsLeft(d as DownloadRecord)).toBe(60);
    expect(downloadSecondsLeft({ ...d, speedBps: 0 } as DownloadRecord)).toBeNull();
    expect(formatTimeLeft(30)).toBe("less than a minute left");
    expect(formatTimeLeft(3900)).toBe("1 h 5 min left");
  });

  it("groups episodes by title in order", () => {
    const d = (titleId: string, epLabel: string) =>
      ({ ott: "nf", titleId, title: titleId, epLabel, contentId: epLabel, bytesWritten: 5 }) as DownloadRecord;
    const groups = groupDownloadsByTitle([d("a", "S1 E10"), d("b", ""), d("a", "S1 E2")], parseEpisodeSortKey);
    expect(groups.map((g) => [g.title, g.bytes, g.items.map((i) => i.epLabel)])).toEqual([
      ["a", 10, ["S1 E2", "S1 E10"]],
      ["b", 5, [""]],
    ]);
  });

  it("adds the other anime version only when asked", () => {
    const choice = { quality: "1080p", audioLangs: ["en"], includeOtherEdition: false };
    const items = [{ contentId: "21:sub:3" }];
    expect(applyDownloadChoice(items, choice)).toEqual([
      { contentId: "21:sub:3", quality: "1080p", audioLangs: ["en"] },
    ]);
    const both = applyDownloadChoice(items, { ...choice, includeOtherEdition: true });
    expect(both.map((i) => i.contentId)).toEqual(["21:sub:3", "21:dub:3"]);
    const movie = applyDownloadChoice([{ contentId: "8123" }], { ...choice, includeOtherEdition: true });
    expect(movie).toHaveLength(1);
  });

  it("describes live and finished downloads", () => {
    const live = { status: "downloading", progress: 42.4, bytesWritten: 1024 ** 2, bytesTotal: 0 };
    expect(describeTransfer(live as DownloadRecord)).toBe("42% · 1.00 MB");
    expect(describeTransfer({ ...live, progress: 97 } as DownloadRecord)).toBe("Finishing download…");
    const saved = { height: 1080, audioTracks: [{}, {}], source: "x", missingAudio: ["9. Hindi"] };
    expect(describeSaved(saved as unknown as DownloadRecord, () => "AniZone")).toBe(
      "1080p · 2 languages · AniZone",
    );
    expect(describeMissingAudio(saved as unknown as DownloadRecord)).toBe("Missing audio: Hindi");
  });
});
