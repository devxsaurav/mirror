import type { ActivePlaybackTarget, PlaybackSession, SkipRange } from "../types";

function cleanProviderSlug(raw: string | null | undefined): string | null {
  const s = (raw ?? "").trim().toLowerCase();
  return s || null;
}

export interface BuildAnimeProviderSwitchTargetParams {
  target: ActivePlaybackTarget;
  nextSession: Pick<PlaybackSession, "provider" | "skipRanges">;
  /** Requested provider slug (`null` / `"auto"` for Auto or fallback switches). */
  requestedProviderSlug: string | null;
  /** True when switching via automatic fallback or "Try another source" rather than explicit Auto selection. */
  isFallbackSwitch: boolean;
  /** Effective playback position in seconds at the time of the switch. */
  positionSec: number;
  /** Providers excluded during this switch. */
  excludeProviders: readonly string[];
  /** Current manual skip range state (may have been updated mid-playback). */
  skipRange: SkipRange | null;
}

/**
 * Builds the next `ActivePlaybackTarget` for `VideoPlayer.handleSwitchAnimeProvider`:
 * - Sets `preservePosition: true` whenever `positionSec >= 0.5` (including within the first 5 seconds).
 * - Records the chosen or fallback working provider so it carries into subsequent episodes,
 *   while honoring explicit `"auto"` selection without reverting to a pinned Settings provider.
 */
export function buildAnimeProviderSwitchTarget({
  target,
  nextSession,
  requestedProviderSlug,
  isFallbackSwitch,
  positionSec,
  excludeProviders,
  skipRange,
}: BuildAnimeProviderSwitchTargetParams): ActivePlaybackTarget {
  const safePos = Number.isFinite(positionSec) ? Math.max(0, positionSec) : 0;
  const requested = cleanProviderSlug(requestedProviderSlug);
  const explicitRequested = requested && requested !== "auto" ? requested : null;
  const resolvedWorking = cleanProviderSlug(nextSession.provider);
  const workingProvider =
    resolvedWorking && resolvedWorking !== "auto" ? resolvedWorking : null;

  let animeProvider: string | null;
  if (explicitRequested) {
    animeProvider = workingProvider ?? explicitRequested;
  } else if (isFallbackSwitch) {
    animeProvider = workingProvider;
  } else {
    animeProvider = "auto";
  }

  return {
    ...target,
    startSec: safePos,
    preservePosition: safePos >= 0.5,
    skipRange,
    animeProvider,
    animeExcludeProviders: excludeProviders.length > 0 ? [...excludeProviders] : undefined,
    animeSkipRanges: nextSession.skipRanges ?? null,
  };
}

export interface ResolveNextAnimeProviderParams {
  isAnime: boolean;
  targetProvider?: string | null;
  sessionProvider?: string | null;
  excludeProviders?: readonly string[];
  failedProviders?: readonly string[];
  hasStreamError?: boolean;
}

/**
 * Resolves which `animeProvider` value should carry into the next episode (`triggerPlayNext`):
 * - Carries a chosen working provider (explicitly picked or resolved via fallback).
 * - Never carries a provider that failed or is currently errored out.
 * - Preserves explicit `"auto"` overrides without unexpectedly pinning untouched Auto playback.
 */
export function resolveNextAnimeProvider({
  isAnime,
  targetProvider,
  sessionProvider,
  excludeProviders = [],
  failedProviders = [],
  hasStreamError = false,
}: ResolveNextAnimeProviderParams): string | undefined {
  if (!isAnime) return undefined;

  const failed = new Set(
    failedProviders.map((p) => p.trim().toLowerCase()).filter(Boolean),
  );
  const pinned = cleanProviderSlug(targetProvider);
  const rawSession = cleanProviderSlug(sessionProvider);
  const workingSession =
    !hasStreamError && rawSession && rawSession !== "auto" && !failed.has(rawSession)
      ? rawSession
      : null;

  if (pinned === "auto") {
    return "auto";
  }

  if (pinned) {
    if (failed.has(pinned)) {
      return workingSession ?? undefined;
    }
    if (hasStreamError && workingSession !== pinned) {
      return undefined;
    }
    return workingSession ?? pinned;
  }

  if (excludeProviders.length > 0 && workingSession) {
    return workingSession;
  }

  return undefined;
}

/**
 * Resolves the concrete provider slug sent to `api.resolveAnimePlayback`, honoring an
 * explicit `"auto"` override on the playback target over a pinned Settings provider.
 */
export function resolveAnimeProviderRequest(
  targetProvider: string | null | undefined,
  settingsProvider: string | null | undefined,
): string | null {
  const targetClean = cleanProviderSlug(targetProvider);
  if (targetClean === "auto") return null;
  if (targetClean) return targetClean;
  const settingsClean = cleanProviderSlug(settingsProvider);
  return settingsClean && settingsClean !== "auto" ? settingsClean : null;
}

export interface BuildNextEpisodeTargetParams {
  target: ActivePlaybackTarget;
  isAnime: boolean;
  sessionProvider?: string | null;
  failedProviders?: readonly string[];
  hasStreamError?: boolean;
  skipRange: SkipRange | null;
}

/** Builds the `ActivePlaybackTarget` for `VideoPlayer.triggerPlayNext`, carrying the chosen working anime provider. */
export function buildNextEpisodeTarget({
  target,
  isAnime,
  sessionProvider,
  failedProviders = [],
  hasStreamError = false,
  skipRange,
}: BuildNextEpisodeTargetParams): ActivePlaybackTarget | null {
  if (!target.nextEpisode) return null;
  const animeProvider = resolveNextAnimeProvider({
    isAnime,
    targetProvider: target.animeProvider,
    sessionProvider,
    excludeProviders: target.animeExcludeProviders,
    failedProviders,
    hasStreamError,
  });

  return {
    ott: target.ott,
    titleId: target.titleId,
    contentId: target.nextEpisode.contentId,
    seasonId: target.nextEpisode.seasonId,
    title: target.title,
    epLabel: target.nextEpisode.epLabel,
    epTitle: target.nextEpisode.epTitle,
    poster: target.poster,
    backdrop: target.backdrop,
    startSec: 0,
    trackPref: target.trackPref,
    skipRange,
    ...(animeProvider !== undefined ? { animeProvider } : {}),
  };
}
