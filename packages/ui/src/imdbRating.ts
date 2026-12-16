import { useEffect, useRef, useState } from "react";
import type { Ott, TitleDetail } from "@mirror/client";

const IMDB_TEXT_RE = /^(?:imdb\s*:?\s*)?(\d+(?:\.\d+)?)(?:\s*\/\s*10(?:\.0+)?)?$/i;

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

export type MovieImdbLookupTarget = Pick<
  TitleDetail,
  "id" | "ott" | "type" | "title" | "year" | "imdbRating"
>;

/**
 * Returns true when a TitleDetail needs the asynchronous movie IMDb lookup:
 * only for non-anime movies that do not already carry a valid explicit provider score.
 */
export function shouldFetchMovieImdbRating(
  detail: MovieImdbLookupTarget | null | undefined,
): boolean {
  if (!detail) return false;
  if (detail.type !== "movie" || detail.ott === "anime") return false;
  if (!detail.title.trim()) return false;
  return parseImdbRating(detail.imdbRating) === null;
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
 * - Non-anime movies fall back only to the asynchronous movie IMDb lookup — never to TMDB,
 *   avoiding mislabelling or wrong-title TMDB ratings.
 * - Non-anime series without an explicit IMDb rating may show a validated TMDB score clearly
 *   labelled `"TMDB X.X/10"` when present.
 */
export function resolveTitleScoreBadge(params: {
  type: "movie" | "series";
  ott: Ott;
  providerImdbRating: string;
  fetchedMovieImdbRating?: number | null;
  tmdbRating?: number | null;
}): TitleScoreBadge | null {
  const providerScore = parseImdbRating(params.providerImdbRating);
  if (providerScore !== null) {
    const formatted = `${providerScore.toFixed(1)}/10`;
    return {
      source: "IMDb",
      value: providerScore,
      text: `IMDb ${formatted}`,
      ariaLabel: `IMDb rating ${providerScore.toFixed(1)} out of 10`,
    };
  }

  if (params.type === "movie") {
    if (params.ott === "anime") return null;
    const movieScore = parseImdbRating(params.fetchedMovieImdbRating);
    if (movieScore === null) return null;
    const formatted = `${movieScore.toFixed(1)}/10`;
    return {
      source: "IMDb",
      value: movieScore,
      text: `IMDb ${formatted}`,
      ariaLabel: `IMDb rating ${movieScore.toFixed(1)} out of 10`,
    };
  }

  if (params.ott === "anime") return null;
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
 * Asynchronously resolves a movie's IMDb rating via the dedicated backend lookup when
 * the provider did not supply a valid explicit IMDb rating.
 * Non-blocking, title-keyed, and stale-response safe.
 */
export function useMovieImdbRating(
  detail: MovieImdbLookupTarget | null,
  fetchMovieImdbRating: (title: string, year: string) => Promise<number | null>,
): number | null {
  const [resolved, setResolved] = useState<{ key: string; rating: number | null } | null>(null);
  const fetchRef = useRef(fetchMovieImdbRating);
  fetchRef.current = fetchMovieImdbRating;

  const detailKey = detail ? `${detail.ott}:${detail.id}` : "";
  const title = detail?.title.trim() ?? "";
  const year = detail?.year.trim() ?? "";
  const needsFetch = shouldFetchMovieImdbRating(detail);

  useEffect(() => {
    if (!needsFetch || !detailKey || !title) {
      return;
    }

    let active = true;
    fetchRef
      .current(title, year)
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
  }, [detailKey, needsFetch, title, year]);

  if (!needsFetch || !detailKey || !resolved || resolved.key !== detailKey) {
    return null;
  }
  return resolved.rating;
}
