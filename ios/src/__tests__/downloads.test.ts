import { describe, expect, it } from "vitest";
import type { DownloadRecord } from "@mirror/client";
import {
  buildOfflineByContentKey,
  formatDownloadAccessibleName,
  formatDownloadMetaLabel,
  getDownloadRowPresentation,
  selectLatestDownloadsByContentId,
} from "../downloadState.ts";

function makeRecord(overrides: Partial<DownloadRecord> = {}): DownloadRecord {
  return {
    id: "dl-1",
    ott: "nf",
    titleId: "show-1",
    contentId: "ep-1",
    title: "Dark",
    epLabel: "S1 E1",
    poster: "https://cdn.example/poster.jpg",
    quality: "best",
    audioLang: "en",
    status: "completed",
    progress: 100,
    bytesWritten: 100_000,
    filePath: "/Documents/Downloads/Dark [dl-1]/master.m3u8",
    fileExists: true,
    error: "",
    createdAt: 200,
    updatedAt: 200,
    ...overrides,
  };
}

describe("iOS download state and recovery helpers", () => {
  it("never lets stale failed or cancelled rows overwrite newer active or completed rows", () => {
    const staleFailed = makeRecord({
      id: "dl-old-fail",
      status: "failed",
      fileExists: false,
      error: "Network timeout",
      createdAt: 100,
      updatedAt: 100,
    });
    const newerCompleted = makeRecord({
      id: "dl-new-ok",
      status: "completed",
      fileExists: true,
      createdAt: 250,
      updatedAt: 260,
    });
    const activeDownloading = makeRecord({
      id: "dl-ep2-active",
      contentId: "ep-2",
      epLabel: "S1 E2",
      status: "downloading",
      fileExists: false,
      progress: 48,
      createdAt: 300,
      updatedAt: 310,
    });
    const oldEp2Cancelled = makeRecord({
      id: "dl-ep2-cancel",
      contentId: "ep-2",
      epLabel: "S1 E2",
      status: "cancelled",
      fileExists: false,
      createdAt: 50,
      updatedAt: 50,
    });

    // SQLite returns rows newest-first (ORDER BY created_at DESC)
    const rows = [activeDownloading, newerCompleted, staleFailed, oldEp2Cancelled];
    const selected = selectLatestDownloadsByContentId(rows, "nf", "show-1");
    expect(selected.get("ep-1")?.id).toBe("dl-new-ok");
    expect(selected.get("ep-2")?.id).toBe("dl-ep2-active");

    // Equal timestamps still prefer completed/active over failed/cancelled
    const tied = selectLatestDownloadsByContentId(
      [
        makeRecord({ id: "tied-ok", status: "completed", fileExists: true, createdAt: 100, updatedAt: 100 }),
        makeRecord({ id: "tied-fail", status: "failed", fileExists: false, createdAt: 100, updatedAt: 100 }),
      ],
      "nf",
      "show-1",
    );
    expect(tied.get("ep-1")?.id).toBe("tied-ok");
  });

  it("keeps the newest completed valid offline download per content key", () => {
    const oldDone = makeRecord({ id: "dl-old", createdAt: 100, updatedAt: 100 });
    const newDone = makeRecord({ id: "dl-new", createdAt: 300, updatedAt: 320 });
    const missing = makeRecord({
      id: "dl-missing",
      contentId: "ep-2",
      status: "completed",
      fileExists: false,
      createdAt: 400,
      updatedAt: 400,
    });

    const map = buildOfflineByContentKey([newDone, oldDone, missing]);
    expect(map.get("nf:ep-1")).toBe("dl-new");
    expect(map.has("nf:ep-2")).toBe(false);
  });

  it("maps every download state to honest copy and an actionable recovery", () => {
    const missing = getDownloadRowPresentation(
      makeRecord({ status: "completed", fileExists: false }),
    );
    expect(missing.statusLabel).toBe("File missing on device");
    expect(missing.primaryAction).toBe("redownload");
    expect(missing.primaryActionLabel).toBe("Redownload");

    const otpPaused = getDownloadRowPresentation(
      makeRecord({
        status: "paused",
        fileExists: false,
        progress: 40,
        error: "Session expired · Verify to resume",
      }),
    );
    expect(otpPaused.needsOtp).toBe(true);
    expect(otpPaused.statusLabel).toBe("Verification needed");
    expect(otpPaused.primaryAction).toBe("verify");
    expect(otpPaused.shouldConfirmCancel).toBe(true);

    const earlyCancel = getDownloadRowPresentation(
      makeRecord({ status: "downloading", fileExists: false, progress: 10, bytesWritten: 50_000 }),
    );
    expect(earlyCancel.shouldConfirmCancel).toBe(false);

    const lateCancel = getDownloadRowPresentation(
      makeRecord({ status: "downloading", fileExists: false, progress: 11, bytesWritten: 50_000 }),
    );
    expect(lateCancel.shouldConfirmCancel).toBe(true);

    const saving = getDownloadRowPresentation(
      makeRecord({ status: "downloading", fileExists: false, progress: 96 }),
    );
    expect(saving.isSaving).toBe(true);
    expect(saving.statusLabel).toBe("Finishing download…");

    const queued = getDownloadRowPresentation(
      makeRecord({ status: "queued", fileExists: false, progress: 0, bytesWritten: 0 }),
    );
    expect(queued.statusLabel).toBe("Queued…");
    expect(queued.shouldConfirmCancel).toBe(false);

    const paused = getDownloadRowPresentation(
      makeRecord({ status: "paused", fileExists: false, progress: 32 }),
    );
    expect(paused.statusLabel).toBe("Paused · 32%");
    expect(paused.primaryAction).toBe("resume");
    expect(paused.tone).toBe("paused");

    const failed = getDownloadRowPresentation(
      makeRecord({
        status: "failed",
        fileExists: false,
        error: "This video uses encrypted or byte-range HLS streaming and can't be saved offline on this device.",
      }),
    );
    expect(failed.statusLabel).toBe("Failed");
    expect(failed.detailMessage).toContain("encrypted or byte-range HLS");
    expect(failed.primaryAction).toBe("retry");

    const cancelled = getDownloadRowPresentation(
      makeRecord({ status: "cancelled", fileExists: false, progress: 15 }),
    );
    expect(cancelled.statusLabel).toBe("Cancelled");
    expect(cancelled.primaryAction).toBe("retry");
  });

  it("includes anime edition labels in download metadata and accessible names", () => {
    const dub = makeRecord({
      ott: "anime",
      titleId: "21",
      contentId: "21:dub:101",
      title: "One Piece",
      epLabel: "S1 E101",
    });
    expect(formatDownloadMetaLabel(dub)).toBe("S1 E101 · Dub");
    expect(formatDownloadAccessibleName(dub)).toBe("One Piece S1 E101 · Dub");
  });
});
