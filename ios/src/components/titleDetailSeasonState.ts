import {
  findSeasonForSelection,
  getAnimeAudioFromIds,
  remapAnimeEpisodesAudio,
  resolveSeasonEditionId,
  switchAnimeSeasonAudio,
  type AnimeAudioEdition,
  type Episode,
  type Season,
} from "@mirror/client";

export type SeasonRequestKind = "season" | "earlier" | "more" | "jump";

export interface SeasonErrorState {
  message: string;
  action: "season" | "earlier" | "more";
}

export interface SeasonRequestTracker {
  seq: number;
  active: SeasonRequestKind | null;
}

export function createSeasonRequestTracker(): SeasonRequestTracker {
  return { seq: 0, active: null };
}

export function canStartNonSupersedingSeasonRequest(tracker: SeasonRequestTracker): boolean {
  return tracker.active === null;
}

export function startSeasonRequest(
  tracker: SeasonRequestTracker,
  kind: SeasonRequestKind,
): number {
  const reqId = ++tracker.seq;
  tracker.active = kind;
  return reqId;
}

export function isCurrentSeasonRequest(
  tracker: SeasonRequestTracker,
  reqId: number,
): boolean {
  return tracker.seq === reqId;
}

export function finishSeasonRequest(
  tracker: SeasonRequestTracker,
  reqId: number,
): SeasonRequestKind | null {
  if (tracker.seq === reqId) {
    tracker.active = null;
  }
  return tracker.active;
}

export function cancelSeasonRequests(tracker: SeasonRequestTracker): null {
  tracker.seq += 1;
  tracker.active = null;
  return null;
}

export function getSeasonRequestFlags(active: SeasonRequestKind | null): {
  loadingSeason: boolean;
  jumpingEpisode: boolean;
} {
  return {
    loadingSeason: active !== null && active !== "jump",
    jumpingEpisode: active === "jump",
  };
}

export function resolveInitialAnimeSeasonId(params: {
  seasons: readonly Season[];
  detailSeasonId: string;
  pickedSeasonId: string;
  hasProgress: boolean;
  audioAtStart: AnimeAudioEdition;
  latestAudio: AnimeAudioEdition;
}): string {
  let initSeasonId = params.pickedSeasonId;
  if (!params.hasProgress) {
    const targetSeason =
      findSeasonForSelection(params.seasons, params.detailSeasonId) ??
      findSeasonForSelection(params.seasons, initSeasonId) ??
      params.seasons[0];
    if (targetSeason) {
      initSeasonId = resolveSeasonEditionId(targetSeason, params.latestAudio, "anime");
    } else if (initSeasonId) {
      initSeasonId = switchAnimeSeasonAudio(initSeasonId, params.latestAudio) ?? initSeasonId;
    }
  } else if (params.latestAudio !== params.audioAtStart && initSeasonId) {
    initSeasonId = switchAnimeSeasonAudio(initSeasonId, params.latestAudio) ?? initSeasonId;
  }
  return initSeasonId;
}

export function remapEpisodesForAudio(
  isAnime: boolean,
  items: readonly Episode[],
  audio: AnimeAudioEdition,
): Episode[] {
  return isAnime ? remapAnimeEpisodesAudio(items, audio) : [...items];
}

export function mergeSeasonPage(
  existing: readonly Episode[],
  incoming: readonly Episode[],
  direction: "earlier" | "more",
  isAnime: boolean,
  audio: AnimeAudioEdition,
): Episode[] {
  const normalizedIncoming = remapEpisodesForAudio(isAnime, incoming, audio);
  if (direction === "earlier") {
    const seen = new Set(normalizedIncoming.map((item) => item.id));
    return [...normalizedIncoming, ...existing.filter((item) => !seen.has(item.id))];
  }
  const seen = new Set(existing.map((item) => item.id));
  return [...existing, ...normalizedIncoming.filter((item) => !seen.has(item.id))];
}

export function resolveAnimeSeasonSelection(
  seasonId: string,
  isAnime: boolean,
  activeAudio: AnimeAudioEdition,
): { resolvedSeasonId: string; nextAudio: AnimeAudioEdition } {
  if (!isAnime) {
    return { resolvedSeasonId: seasonId, nextAudio: activeAudio };
  }
  const resolvedSeasonId = switchAnimeSeasonAudio(seasonId, activeAudio) ?? seasonId;
  const nextAudio = getAnimeAudioFromIds(undefined, resolvedSeasonId) ?? activeAudio;
  return { resolvedSeasonId, nextAudio };
}
