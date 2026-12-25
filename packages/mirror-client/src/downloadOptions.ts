import { formatBytes } from "./formatters.ts";
import { normalizeLangCode } from "./tracks.ts";
import { getAnimeAudioFromIds, switchAnimeEpisodeAudio } from "./anime.ts";
import type { DownloadProbe, DownloadProbeAudio, DownloadRecord } from "./types.ts";

export const MIN_CONCURRENT_DOWNLOADS = 1;
export const MAX_CONCURRENT_DOWNLOADS = 6;
export const DEFAULT_CONCURRENT_DOWNLOADS = 3;

export interface DownloadLanguage {
  /** Sent to the engine: a language code, or the track name when the code is unknown. */
  key: string;
  label: string;
  bytes: number;
}

export interface DownloadChoice {
  quality: string;
  /** Empty keeps every language. */
  audioLangs: string[];
  /** Also save the separate sub or dub version (anime). */
  includeOtherEdition: boolean;
}

/** Sources number their tracks ("9. Hindi", "[1] Hindi"); people don't need to see that. */
function trackLabel(track: DownloadProbeAudio): string {
  return track.name.replace(/^\s*(?:\[\d+\]|\d+\.)\s*/, "").trim() || track.lang || "Unknown";
}

/** One entry per language, merging regional variants the engine treats as the same language. */
export function groupDownloadLanguages(audio: DownloadProbeAudio[]): DownloadLanguage[] {
  const groups = new Map<string, DownloadLanguage>();
  for (const track of audio) {
    const code = normalizeLangCode(track.lang);
    const key = code && code !== "und" ? code : track.name || track.lang;
    if (!key) continue;
    const found = groups.get(key);
    if (found) {
      found.bytes += track.bytes;
      if (trackLabel(track).length < found.label.length) found.label = trackLabel(track);
    } else {
      groups.set(key, { key, label: trackLabel(track), bytes: track.bytes });
    }
  }
  return [...groups.values()];
}

/** Languages to preselect: the show's remembered choice, then the general default, then all. */
export function initialLanguageSelection(
  languages: DownloadLanguage[],
  remembered: string[] | null,
  general: string[] = [],
): string[] {
  const all = languages.map((l) => l.key);
  const preferred = remembered ?? general;
  if (preferred.length === 0) return all;
  const wanted = new Set(preferred.map((l) => normalizeLangCode(l) || l));
  const kept = all.filter((k) => wanted.has(k));
  return kept.length > 0 ? kept : all;
}

/** What the engine receives: an empty list when everything is selected. */
export function toAudioLangs(languages: DownloadLanguage[], selected: string[]): string[] {
  return selected.length >= languages.length ? [] : selected;
}

/** Real size of a selection in bytes, or 0 when the source couldn't be measured. */
export function estimateDownloadSize(
  probe: DownloadProbe,
  height: number,
  languages: DownloadLanguage[],
  selected: string[],
): number {
  const video = probe.qualities.find((q) => q.height === height)?.bytes ?? 0;
  if (video === 0) return 0;
  const keep = new Set(selected);
  return video + languages.reduce((sum, l) => sum + (keep.has(l.key) ? l.bytes : 0), 0);
}

/** Closest offered quality to the saved preference: exact, next lower, then lowest. */
export function pickProbeHeight(probe: DownloadProbe, preferred: string | null | undefined): number {
  const heights = probe.qualities.map((q) => q.height);
  const target = Number.parseInt(preferred ?? "", 10);
  if (!Number.isFinite(target)) return heights[0] ?? 0;
  return heights.find((h) => h <= target) ?? heights[heights.length - 1] ?? 0;
}

export function heightToQuality(height: number): string {
  return height > 0 ? `${height}p` : "best";
}

export function heightLabel(height: number): string {
  if (height >= 2160) return "4K";
  return height > 0 ? `${height}p` : "Best available";
}

const LANGS_KEY = "mirror.downloadLangsByShow";
const MAX_REMEMBERED_SHOWS = 200;

declare const localStorage: { getItem(key: string): string | null; setItem(key: string, value: string): void };

function readRemembered(): Record<string, string[]> {
  try {
    if (typeof localStorage === "undefined") return {};
    const parsed: unknown = JSON.parse(localStorage.getItem(LANGS_KEY) ?? "{}");
    return parsed && typeof parsed === "object" ? (parsed as Record<string, string[]>) : {};
  } catch {
    return {};
  }
}

export function readShowLanguages(ott: string, titleId: string): string[] | null {
  const saved = readRemembered()[`${ott}:${titleId}`];
  return Array.isArray(saved) ? saved : null;
}

/** Remembers a show's language choice; an empty list means every language. */
export function writeShowLanguages(ott: string, titleId: string, langs: string[]): void {
  const key = `${ott}:${titleId}`;
  const all = readRemembered();
  delete all[key];
  const entries = [...Object.entries(all), [key, langs] as const].slice(-MAX_REMEMBERED_SHOWS);
  try {
    if (typeof localStorage === "undefined") return;
    localStorage.setItem(LANGS_KEY, JSON.stringify(Object.fromEntries(entries)));
  } catch {
    // Storage may be unavailable; the choice still applies to this download.
  }
}

/** Applies a picker choice to the requested items, adding the other sub/dub version if asked. */
export function applyDownloadChoice<T extends { contentId: string }>(
  items: T[],
  choice: DownloadChoice,
): (T & { quality: string; audioLangs: string[] })[] {
  return items.flatMap((item) => {
    const chosen = { ...item, quality: choice.quality, audioLangs: choice.audioLangs };
    const edition = choice.includeOtherEdition ? getAnimeAudioFromIds(item.contentId) : null;
    const other =
      edition && switchAnimeEpisodeAudio(item.contentId, edition === "sub" ? "dub" : "sub");
    return other ? [chosen, { ...chosen, contentId: other }] : [chosen];
  });
}

/** Seconds left at the current speed, or null when it can't be known yet. */
export function downloadSecondsLeft(d: DownloadRecord): number | null {
  const left = (d.bytesTotal ?? 0) - d.bytesWritten;
  if (d.status !== "downloading" || !d.speedBps || d.speedBps < 1024 || left <= 0) return null;
  return Math.ceil(left / d.speedBps);
}

export function formatTimeLeft(seconds: number): string {
  if (seconds < 60) return "less than a minute left";
  const minutes = Math.round(seconds / 60);
  if (minutes < 60) return `${minutes} min left`;
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  return m > 0 ? `${h} h ${m} min left` : `${h} h left`;
}

/** Live status line: "42% · 512 MB of 1.2 GB · 3.1 MB/s · 4 min left". */
export function describeTransfer(d: DownloadRecord): string {
  if (d.progress >= 96) return "Finishing download…";
  const total = d.bytesTotal ?? 0;
  const left = downloadSecondsLeft(d);
  return [
    `${Math.round(Math.max(0, d.progress))}%`,
    total > 0 ? `${formatBytes(d.bytesWritten)} of ${formatBytes(total)}` : formatBytes(d.bytesWritten),
    d.speedBps && d.speedBps >= 1024 ? `${formatBytes(d.speedBps)}/s` : "",
    left === null ? "" : formatTimeLeft(left),
  ]
    .filter(Boolean)
    .join(" · ");
}

/** What was saved: "1080p · 5 languages · AniZone". */
export function describeSaved(d: DownloadRecord, sourceName: (id: string) => string): string {
  const audio = d.audioTracks ?? [];
  return [
    d.height ? heightLabel(d.height) : "",
    audio.length > 1 ? `${audio.length} languages` : "",
    d.source ? sourceName(d.source) : "",
  ]
    .filter(Boolean)
    .join(" · ");
}

export function describeMissingAudio(d: DownloadRecord): string {
  const missing = (d.missingAudio ?? []).map((name) =>
    trackLabel({ name, lang: "", isDefault: false, bytes: 0 }),
  );
  return missing.length > 0 ? `Missing audio: ${missing.join(", ")}` : "";
}

export interface DownloadGroup {
  key: string;
  title: string;
  items: DownloadRecord[];
  bytes: number;
}

/** Groups finished downloads by title, episodes in order, most recent title first. */
export function groupDownloadsByTitle(
  items: DownloadRecord[],
  sortKey: (label: string) => [number, number],
): DownloadGroup[] {
  const groups = new Map<string, DownloadGroup>();
  for (const d of items) {
    const key = `${d.ott}:${d.titleId}`;
    const g = groups.get(key) ?? { key, title: d.title, items: [], bytes: 0 };
    g.items.push(d);
    g.bytes += d.bytesWritten;
    groups.set(key, g);
  }
  for (const g of groups.values()) {
    g.items.sort((a, b) => {
      const [as, ae] = sortKey(a.epLabel);
      const [bs, be] = sortKey(b.epLabel);
      return as - bs || ae - be || a.contentId.localeCompare(b.contentId);
    });
  }
  return [...groups.values()];
}
