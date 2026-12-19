import { describe, expect, it } from "vitest";
import type { Episode, Season } from "@mirror/client";
import {
  cancelSeasonRequests,
  canStartNonSupersedingSeasonRequest,
  createSeasonRequestTracker,
  finishSeasonRequest,
  getSeasonRequestFlags,
  isCurrentSeasonRequest,
  mergeSeasonPage,
  remapEpisodesForAudio,
  resolveAnimeSeasonSelection,
  resolveInitialAnimeSeasonId,
  startSeasonRequest,
} from "../components/titleDetailSeasonState.ts";

function makeEp(id: string, num: number, title = `Episode ${num}`): Episode {
  return {
    id,
    num,
    title,
    desc: "",
    still: "",
    runtime: "24m",
  };
}

function makeSeason(id: string, number: number, episodes = 100): Season {
  const releaseId = id.split(":")[0];
  return {
    id,
    number,
    label: `Season ${number}`,
    episodes,
    editions: [
      { id: `${releaseId}:sub`, code: "sub", label: "Subtitled" },
      { id: `${releaseId}:dub`, code: "dub", label: "English dub" },
    ],
  };
}

describe("TitleDetailView season request tracker", () => {
  it("blocks Load more, Earlier, and Retry while an episode jump is active so jumpingEpisode is never stranded", () => {
    const tracker = createSeasonRequestTracker();
    const jumpReqId = startSeasonRequest(tracker, "jump");

    expect(getSeasonRequestFlags(tracker.active)).toEqual({
      loadingSeason: false,
      jumpingEpisode: true,
    });
    expect(canStartNonSupersedingSeasonRequest(tracker)).toBe(false);

    // Non-superseding handlers (Load more / Earlier / Retry / another Jump) bail out cleanly.
    expect(isCurrentSeasonRequest(tracker, jumpReqId)).toBe(true);
    expect(finishSeasonRequest(tracker, jumpReqId)).toBeNull();
    expect(getSeasonRequestFlags(tracker.active)).toEqual({
      loadingSeason: false,
      jumpingEpisode: false,
    });
    expect(canStartNonSupersedingSeasonRequest(tracker)).toBe(true);
  });

  it("blocks form-submitted episode jump while loadingSeason is active so loadingSeason is never stranded", () => {
    const tracker = createSeasonRequestTracker();
    const moreReqId = startSeasonRequest(tracker, "more");

    expect(getSeasonRequestFlags(tracker.active)).toEqual({
      loadingSeason: true,
      jumpingEpisode: false,
    });
    expect(canStartNonSupersedingSeasonRequest(tracker)).toBe(false);

    // Same applies for initial/season load and earlier-page load.
    const seasonTracker = createSeasonRequestTracker();
    startSeasonRequest(seasonTracker, "season");
    expect(canStartNonSupersedingSeasonRequest(seasonTracker)).toBe(false);

    const earlierTracker = createSeasonRequestTracker();
    startSeasonRequest(earlierTracker, "earlier");
    expect(canStartNonSupersedingSeasonRequest(earlierTracker)).toBe(false);

    expect(finishSeasonRequest(tracker, moreReqId)).toBeNull();
    expect(canStartNonSupersedingSeasonRequest(tracker)).toBe(true);
  });

  it("transitions atomically when switching seasons supersedes an in-flight jump without stranding either flag", () => {
    const tracker = createSeasonRequestTracker();
    const jumpReqId = startSeasonRequest(tracker, "jump");
    expect(getSeasonRequestFlags(tracker.active)).toEqual({
      loadingSeason: false,
      jumpingEpisode: true,
    });

    // Explicit season switch supersedes the jump and flips atomically to loadingSeason=true, jumpingEpisode=false.
    const seasonReqId = startSeasonRequest(tracker, "season");
    expect(isCurrentSeasonRequest(tracker, jumpReqId)).toBe(false);
    expect(isCurrentSeasonRequest(tracker, seasonReqId)).toBe(true);
    expect(getSeasonRequestFlags(tracker.active)).toEqual({
      loadingSeason: true,
      jumpingEpisode: false,
    });

    // Late completion of the superseded jump cannot clear the active season load.
    expect(finishSeasonRequest(tracker, jumpReqId)).toBe("season");
    expect(getSeasonRequestFlags(tracker.active)).toEqual({
      loadingSeason: true,
      jumpingEpisode: false,
    });

    // Season load completion resets both flags to false.
    expect(finishSeasonRequest(tracker, seasonReqId)).toBeNull();
    expect(getSeasonRequestFlags(tracker.active)).toEqual({
      loadingSeason: false,
      jumpingEpisode: false,
    });
  });

  it("invalidates in-flight requests and resets flags on cancellation/unmount", () => {
    const tracker = createSeasonRequestTracker();
    const reqId = startSeasonRequest(tracker, "jump");
    expect(cancelSeasonRequests(tracker)).toBeNull();
    expect(isCurrentSeasonRequest(tracker, reqId)).toBe(false);
    expect(tracker.active).toBeNull();
    expect(getSeasonRequestFlags(tracker.active)).toEqual({
      loadingSeason: false,
      jumpingEpisode: false,
    });
  });
});

describe("TitleDetailView anime edition switch helpers", () => {
  it("uses the latest preferred audio when getTitle resolves after an edition switch", () => {
    const seasons = [makeSeason("21:sub", 1), makeSeason("22:sub", 2)];

    // No watch progress: resolves to latestAudio ("dub"), not stale audioAtStart ("sub").
    expect(
      resolveInitialAnimeSeasonId({
        seasons,
        detailSeasonId: "21:sub",
        pickedSeasonId: "21:sub",
        hasProgress: false,
        audioAtStart: "sub",
        latestAudio: "dub",
      }),
    ).toBe("21:dub");

    // With watch progress, preserves picked edition when preference did not change while loading.
    expect(
      resolveInitialAnimeSeasonId({
        seasons,
        detailSeasonId: "21:sub",
        pickedSeasonId: "21:dub",
        hasProgress: true,
        audioAtStart: "sub",
        latestAudio: "sub",
      }),
    ).toBe("21:dub");

    // With watch progress, switches picked edition if preference changed while getTitle was in flight.
    expect(
      resolveInitialAnimeSeasonId({
        seasons,
        detailSeasonId: "21:sub",
        pickedSeasonId: "21:sub",
        hasProgress: true,
        audioAtStart: "sub",
        latestAudio: "dub",
      }),
    ).toBe("21:dub");
  });

  it("remaps and deduplicates in-flight pages against the active edition after an edition switch", () => {
    const existingDub = [makeEp("21:dub:1", 1), makeEp("21:dub:2", 2)];
    const staleMoreSub = [makeEp("21:sub:2", 2), makeEp("21:sub:3", 3)];

    expect(mergeSeasonPage(existingDub, staleMoreSub, "more", true, "dub")).toEqual([
      makeEp("21:dub:1", 1),
      makeEp("21:dub:2", 2),
      makeEp("21:dub:3", 3),
    ]);

    const existingLaterDub = [makeEp("21:dub:51", 51), makeEp("21:dub:52", 52)];
    const staleEarlierSub = [makeEp("21:sub:50", 50), makeEp("21:sub:51", 51)];

    expect(mergeSeasonPage(existingLaterDub, staleEarlierSub, "earlier", true, "dub")).toEqual([
      makeEp("21:dub:50", 50),
      makeEp("21:dub:51", 51),
      makeEp("21:dub:52", 52),
    ]);

    expect(remapEpisodesForAudio(true, [makeEp("21:sub:60", 60)], "dub")).toEqual([
      makeEp("21:dub:60", 60),
    ]);
    expect(remapEpisodesForAudio(false, [makeEp("ep-1", 1)], "dub")).toEqual([
      makeEp("ep-1", 1),
    ]);
  });

  it("preserves active audio edition when selecting another anime season", () => {
    expect(resolveAnimeSeasonSelection("22:sub", true, "dub")).toEqual({
      resolvedSeasonId: "22:dub",
      nextAudio: "dub",
    });
    expect(resolveAnimeSeasonSelection("season-2", false, "dub")).toEqual({
      resolvedSeasonId: "season-2",
      nextAudio: "dub",
    });
  });
});
