import { useCallback, useEffect, useRef, useState } from "react";
import type { DetailFact, Ott, TitleDetail } from "@mirror/client";

const IMDB_TEXT_RE = /^(?:imdb\s*:?\s*)?(\d+(?:\.\d+)?)(?:\s*\/\s*10(?:\.0+)?)?$/i;
const STRICT_YEAR_RE = /^(\d{4})$/;
const ISO_DATE_RE = /^(\d{4})-(\d{2})-(\d{2})(?:$|T|\s)/;
const SERIES_RANGE_RE = /^(\d{4})\s*[-–—−]\s*(?:(\d{4})|present|ongoing|now)?$/i;

function isValidReleaseYear(year: number): boolean {
  return Number.isInteger(year) && year >= 1888 && year <= 2100;
}

/**
 * Parses an IMDb numeric score in the range [1, 10], rounded to 1 decimal place.
 * Rejects zero placeholders, age certificates (PG-13, U/A 16+, TV-MA), percentages,
 * non-IMDb labels (e.g. "TMDB 7.8"), and out-of-range values.
 */
export function parseImdbRating(raw: string | number | null | undefined): number | null {
  if (raw === null || raw === undefined) return null;

  let numeric: number;
  if (typeof raw === "number") {
    numeric = raw;
  } else {
    const trimmed = raw.trim();
    if (!trimmed) return null;
    const match = IMDB_TEXT_RE.exec(trimmed);
    if (!match) return null;
    numeric = Number(match[1]);
  }

  if (!Number.isFinite(numeric) || numeric < 1 || numeric > 10) return null;
  const rounded = Math.round(numeric * 10) / 10;
  return rounded > 0 && rounded <= 10 ? rounded : null;
}

/**
 * Parses a strict 4-digit start year (`1888..=2100`) matching Rust discovery rules:
 * - Movies accept `"YYYY"` or ISO `"YYYY-MM-DD..."`.
 * - Series additionally accept year ranges like `"2008–2013"`, `"2008-2013"`, `"2016–"`,
 *   and `"2016 - Present"` (requiring `endYear >= startYear` for closed ranges).
 */
export function parseStrictTitleStartYear(
  raw: string | null | undefined,
  type: "movie" | "series",
): number | null {
  if (typeof raw !== "string") return null;
  const trimmed = raw.trim();
  if (!trimmed) return null;

  const exactMatch = STRICT_YEAR_RE.exec(trimmed);
  if (exactMatch) {
    const year = Number(exactMatch[1]);
    return isValidReleaseYear(year) ? year : null;
  }

  const isoMatch = ISO_DATE_RE.exec(trimmed);
  if (isoMatch) {
    const year = Number(isoMatch[1]);
    const month = Number(isoMatch[2]);
    const day = Number(isoMatch[3]);
    if (!isValidReleaseYear(year) || month < 1 || month > 12 || day < 1 || day > 31) {
      return null;
    }
    const probe = new Date(Date.UTC(year, month - 1, day));
    if (
      probe.getUTCFullYear() === year &&
      probe.getUTCMonth() === month - 1 &&
      probe.getUTCDate() === day
    ) {
      return year;
    }
    return null;
  }

  if (type !== "series") return null;

  const rangeMatch = SERIES_RANGE_RE.exec(trimmed);
  if (!rangeMatch) return null;
  const startYear = Number(rangeMatch[1]);
  if (!isValidReleaseYear(startYear)) return null;
  if (rangeMatch[2] !== undefined) {
    const endYear = Number(rangeMatch[2]);
    if (!isValidReleaseYear(endYear) || endYear < startYear) return null;
  }
  return startYear;
}

/** Returns true when a provider detail-fact key explicitly identifies an IMDb rating/score. */
export function isExplicitImdbDetailFactKey(key: string): boolean {
  const normalized = key.trim().replace(/:+$/, "").trim().toLowerCase();
  return (
    normalized === "imdb" ||
    normalized.includes("imdb rating") ||
    normalized.includes("imdb score")
  );
}

/**
 * Extracts a validated explicit IMDb score supplied directly by the provider metadata
 * (`detail.imdbRating` or an explicit IMDb rating entry in `detail.moreDetails`).
 * Never reads maturity certificates (`detail.rating`) or generic non-IMDb ratings.
 */
export function extractProviderImdbRating(
  detail:
    | (Pick<TitleDetail, "imdbRating"> & { moreDetails?: readonly DetailFact[] })
    | null
    | undefined,
): number | null {
  if (!detail) return null;
  const direct = parseImdbRating(detail.imdbRating);
  if (direct !== null) return direct;

  if (Array.isArray(detail.moreDetails)) {
    for (const fact of detail.moreDetails) {
      if (!fact || typeof fact.key !== "string" || typeof fact.value !== "string") continue;
      if (!isExplicitImdbDetailFactKey(fact.key)) continue;
      const parsed = parseImdbRating(fact.value);
      if (parsed !== null) return parsed;
    }
  }
  return null;
}

/** Filters out explicit IMDb rating facts already surfaced beside the release year. */
export function filterNonImdbDetailFacts(
  facts: readonly DetailFact[] | null | undefined,
): DetailFact[] {
  if (!Array.isArray(facts) || facts.length === 0) return [];
  return facts.filter(
    (fact) => !(isExplicitImdbDetailFactKey(fact.key) && parseImdbRating(fact.value) !== null),
  );
}

/** Formats a valid IMDb rating as `"8.4/10"`, or returns `null` when absent/invalid. */
export function formatImdbRating(raw: string | number | null | undefined): string | null {
  const parsed = parseImdbRating(raw);
  return parsed === null ? null : `${parsed.toFixed(1)}/10`;
}

/** Formats a valid IMDb rating as `"8.4"` for compact card pills, or returns `null`. */
export function formatImdbScoreShort(raw: string | number | null | undefined): string | null {
  const parsed = parseImdbRating(raw);
  return parsed === null ? null : parsed.toFixed(1);
}

export type TitleImdbLookupTarget = Pick<
  TitleDetail,
  "id" | "ott" | "type" | "title" | "year" | "imdbRating"
> & {
  moreDetails?: readonly DetailFact[];
};

export type MovieImdbLookupTarget = TitleImdbLookupTarget;

/**
 * Returns true when a TitleDetail needs the asynchronous keyless IMDb fallback lookup:
 * only for non-anime movies and series with a valid title and start year that do not
 * already carry a valid explicit provider IMDb score.
 */
export function shouldFetchTitleImdbRating(
  detail: TitleImdbLookupTarget | null | undefined,
): boolean {
  if (!detail) return false;
  if (detail.ott === "anime") return false;
  if (detail.type !== "movie" && detail.type !== "series") return false;
  if (!detail.title.trim()) return false;
  if (parseStrictTitleStartYear(detail.year, detail.type) === null) return false;
  return extractProviderImdbRating(detail) === null;
}

/**
 * Returns true when a movie TitleDetail needs the asynchronous IMDb lookup.
 */
export function shouldFetchMovieImdbRating(
  detail: MovieImdbLookupTarget | null | undefined,
): boolean {
  if (!detail || detail.type !== "movie") return false;
  return shouldFetchTitleImdbRating(detail);
}

export interface TitleScoreBadge {
  source: "IMDb" | "TMDB";
  value: number;
  text: string;
  ariaLabel: string;
}

/**
 * Resolves the single score badge to show on TitleDetail:
 * - Explicit valid provider IMDb rating always wins first (no waiting, no duplicate).
 * - Non-anime movies and series next use the keyless Cinemeta IMDb fallback when resolved.
 * - Non-anime movies never fall back to TMDB, avoiding mislabelling or wrong-title TMDB ratings.
 * - Non-anime series without an explicit or fallback IMDb score may still show a validated
 *   TMDB score clearly labelled `"TMDB X.X/10"` when user-configured TMDB enrichment returned one.
 */
export function resolveTitleScoreBadge(params: {
  type: "movie" | "series";
  ott: Ott;
  providerImdbRating: string;
  providerMoreDetails?: readonly DetailFact[];
  fetchedTitleImdbRating?: number | null;
  fetchedMovieImdbRating?: number | null;
  tmdbRating?: number | null;
}): TitleScoreBadge | null {
  const providerScore = extractProviderImdbRating({
    imdbRating: params.providerImdbRating,
    moreDetails: params.providerMoreDetails,
  });
  if (providerScore !== null) {
    const formatted = `${providerScore.toFixed(1)}/10`;
    return {
      source: "IMDb",
      value: providerScore,
      text: `IMDb ${formatted}`,
      ariaLabel: `IMDb rating ${providerScore.toFixed(1)} out of 10`,
    };
  }

  if (params.ott === "anime") return null;

  const fallbackImdb = parseImdbRating(
    params.fetchedTitleImdbRating ?? params.fetchedMovieImdbRating,
  );
  if (fallbackImdb !== null) {
    const formatted = `${fallbackImdb.toFixed(1)}/10`;
    return {
      source: "IMDb",
      value: fallbackImdb,
      text: `IMDb ${formatted}`,
      ariaLabel: `IMDb rating ${fallbackImdb.toFixed(1)} out of 10`,
    };
  }

  if (params.type === "movie") {
    return null;
  }

  const tmdbScore = parseImdbRating(params.tmdbRating);
  if (tmdbScore === null) return null;
  const formatted = `${tmdbScore.toFixed(1)}/10`;
  return {
    source: "TMDB",
    value: tmdbScore,
    text: `TMDB ${formatted}`,
    ariaLabel: `TMDB rating ${tmdbScore.toFixed(1)} out of 10`,
  };
}

/**
 * Asynchronously resolves a movie or series IMDb rating via the dedicated backend lookup
 * when the provider did not supply a valid explicit IMDb rating.
 * Non-blocking, type-and-title keyed, and stale-response safe.
 */
export function useTitleImdbRating(
  detail: TitleImdbLookupTarget | null,
  fetchTitleImdbRating: (
    title: string,
    year: string,
    kind: "movie" | "series",
  ) => Promise<number | null>,
): number | null {
  const [resolved, setResolved] = useState<{ key: string; rating: number | null } | null>(null);
  const fetchRef = useRef(fetchTitleImdbRating);
  fetchRef.current = fetchTitleImdbRating;

  const detailKey = detail ? `${detail.ott}:${detail.type}:${detail.id}` : "";
  const title = detail?.title.trim() ?? "";
  const year = detail?.year.trim() ?? "";
  const kind = detail?.type ?? null;
  const needsFetch = shouldFetchTitleImdbRating(detail);

  useEffect(() => {
    if (!needsFetch || !detailKey || !title || !kind) {
      return;
    }

    let active = true;
    fetchRef
      .current(title, year, kind)
      .then((score) => {
        if (!active) return;
        setResolved({ key: detailKey, rating: parseImdbRating(score) });
      })
      .catch(() => {
        if (!active) return;
        setResolved({ key: detailKey, rating: null });
      });

    return () => {
      active = false;
    };
  }, [detailKey, kind, needsFetch, title, year]);

  if (!needsFetch || !detailKey || !resolved || resolved.key !== detailKey) {
    return null;
  }
  return resolved.rating;
}

/**
 * Movie-only wrapper around `useTitleImdbRating` kept for backward compatibility.
 */
export function useMovieImdbRating(
  detail: MovieImdbLookupTarget | null,
  fetchMovieImdbRating: (title: string, year: string) => Promise<number | null>,
): number | null {
  const movieOnlyDetail = detail && detail.type === "movie" ? detail : null;
  const fetchRef = useRef(fetchMovieImdbRating);
  fetchRef.current = fetchMovieImdbRating;
  const wrappedFetch = useCallback(
    (title: string, year: string) => fetchRef.current(title, year),
    [],
  );
  return useTitleImdbRating(movieOnlyDetail, wrappedFetch);
}
