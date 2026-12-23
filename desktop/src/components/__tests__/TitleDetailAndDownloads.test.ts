import { describe, expect, it } from "vitest";
import type { DownloadRecord } from "../../types";
import { formatDownloadStatusCopy, partitionDownloads } from "../DownloadsView";
import {
  getDetailSectionOrder,
  isHeaderScrolled,
  resolveTitleAudioEdition,
} from "../TitleDetailView";

function makeDownload(overrides: Partial<DownloadRecord>): DownloadRecord {
  return {
    id: overrides.id ?? "dl-1",
    ott: overrides.ott ?? "nf",
    titleId: overrides.titleId ?? "t1",
    contentId: overrides.contentId ?? "c1",
    title: overrides.title ?? "Test Title",
    epLabel: overrides.epLabel ?? "",
    poster: "",
    quality: overrides.quality ?? "720p",
    audioLang: overrides.audioLang ?? "en",
    status: overrides.status ?? "completed",
    progress: overrides.progress ?? 100,
    bytesWritten: overrides.bytesWritten ?? 1_000_000,
    filePath: overrides.filePath ?? "/tmp/file.mp4",
    fileExists: overrides.fileExists ?? true,
    error: overrides.error ?? "",
    createdAt: 1,
    updatedAt: 2,
  };
}

describe("TitleDetailView helpers", () => {
  it("orders series sections with Episodes before More like this and Cast (A3)", () => {
    expect(getDetailSectionOrder("series")).toEqual(["episodes", "similar", "cast"]);
    expect(getDetailSectionOrder("movie")).toEqual(["cast", "similar"]);
  });

  it("switches sticky header solid after 40px scroll (D11)", () => {
    expect(isHeaderScrolled(0)).toBe(false);
    expect(isHeaderScrolled(40)).toBe(false);
    expect(isHeaderScrolled(41)).toBe(true);
  });

  it("honors title-only anime Sub/Dub override before season ID and global default (A4)", () => {
    expect(
      resolveTitleAudioEdition({
        selectedSeasonId: "21:sub",
        titleAudioOverride: "dub",
        preferredAnimeAudio: "sub",
      }),
    ).toBe("dub");

    expect(
      resolveTitleAudioEdition({
        selectedSeasonId: "21:dub",
        titleAudioOverride: null,
        preferredAnimeAudio: "sub",
      }),
    ).toBe("dub");

    expect(
      resolveTitleAudioEdition({
        selectedSeasonId: "",
        titleAudioOverride: null,
        preferredAnimeAudio: "sub",
      }),
    ).toBe("sub");
  });
});

describe("DownloadsView helpers", () => {
  it("groups failed, cancelled, and missing-file downloads under Needs attention (D10)", () => {
    const active = makeDownload({ id: "a", status: "downloading", progress: 40, fileExists: false });
    const paused = makeDownload({ id: "p", status: "paused", progress: 25, fileExists: false });
    const failed = makeDownload({ id: "f", status: "failed", progress: 15, fileExists: false, error: "HTTP 500" });
    const cancelled = makeDownload({ id: "c", status: "cancelled", progress: 5, fileExists: false });
    const missing = makeDownload({ id: "m", status: "completed", progress: 100, fileExists: false });
    const ready = makeDownload({ id: "r", status: "completed", progress: 100, fileExists: true, bytesWritten: 5_000_000 });

    const parts = partitionDownloads([active, paused, failed, cancelled, missing, ready]);

    expect(parts.activeQueue.map((d) => d.id)).toEqual(["a", "p"]);
    expect(parts.needsAttention.map((d) => d.id)).toEqual(["f", "c", "m"]);
    expect(parts.offlineLibrary.map((d) => d.id)).toEqual(["r"]);
    expect(parts.totalBytes).toBe(5_000_000);
  });

  it("uses plain viewer copy and hides raw errors", () => {
    expect(
      formatDownloadStatusCopy(
        makeDownload({ status: "downloading", progress: 98, bytesWritten: 1024 }),
      ),
    ).toContain("Finishing download…");

    expect(
      formatDownloadStatusCopy(
        makeDownload({ status: "paused", progress: 30, error: "session expired" }),
      ),
    ).toBe("Verification needed · 30%");

    expect(
      formatDownloadStatusCopy(
        makeDownload({ status: "failed", progress: 40, error: "HTTP 403 Forbidden: https://cdn.example/stream" }),
      ),
    ).toBe("Verification needed");

    expect(
      formatDownloadStatusCopy(
        makeDownload({ status: "failed", progress: 0, error: "https://internal.example/raw-failure" }),
      ),
    ).toBe("Download stopped before finishing. Try again.");
  });
});
