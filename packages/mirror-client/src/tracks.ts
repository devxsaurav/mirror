/**
 * Track language normalization, numeric-prefix stripping, matching, and playback
 * completion helpers (TypeScript parity port of Android `TrackLogic.kt` and
 * Rust `mirror-core::tracks`).
 */

const ISO_639_2_TO_1: Record<string, string> = {
  eng: "en",
  hin: "hi",
  tam: "ta",
  tel: "te",
  mal: "ml",
  kan: "kn",
  ben: "bn",
  mar: "mr",
  guj: "gu",
  pan: "pa",
  urd: "ur",
  spa: "es",
  fra: "fr",
  fre: "fr",
  deu: "de",
  ger: "de",
  ita: "it",
  por: "pt",
  rus: "ru",
  jpn: "ja",
  kor: "ko",
  zho: "zh",
  chi: "zh",
  ara: "ar",
  tur: "tr",
  tha: "th",
  vie: "vi",
  ind: "id",
  msa: "ms",
  may: "ms",
  nld: "nl",
  dut: "nl",
  pol: "pl",
  swe: "sv",
  nor: "no",
  dan: "da",
  fin: "fi",
  ces: "cs",
  cze: "cs",
  ell: "el",
  gre: "el",
  heb: "he",
  fas: "fa",
  per: "fa",
  ukr: "uk",
  ron: "ro",
  rum: "ro",
  hun: "hu",
  fil: "tl",
  tgl: "tl",
};

const LANGUAGE_DISPLAY_NAMES: Record<string, string> = {
  en: "English",
  hi: "Hindi",
  ta: "Tamil",
  te: "Telugu",
  ml: "Malayalam",
  kn: "Kannada",
  bn: "Bengali",
  mr: "Marathi",
  gu: "Gujarati",
  pa: "Punjabi",
  ur: "Urdu",
  es: "Spanish",
  fr: "French",
  de: "German",
  it: "Italian",
  pt: "Portuguese",
  ru: "Russian",
  ja: "Japanese",
  ko: "Korean",
  zh: "Chinese",
  ar: "Arabic",
  tr: "Turkish",
  th: "Thai",
  vi: "Vietnamese",
  id: "Indonesian",
  ms: "Malay",
  nl: "Dutch",
  pl: "Polish",
  sv: "Swedish",
  no: "Norwegian",
  da: "Danish",
  fi: "Finnish",
  cs: "Czech",
  el: "Greek",
  he: "Hebrew",
  fa: "Persian",
  uk: "Ukrainian",
  ro: "Romanian",
  hu: "Hungarian",
  tl: "Filipino",
};

const NAME_TO_ISO1: Record<string, string> = Object.fromEntries(
  Object.entries(LANGUAGE_DISPLAY_NAMES).map(([code, name]) => [name.toLowerCase(), code]),
);

const NUMERIC_PREFIX_RE = /^\s*\d+\s*[.):\-\s]+\s*/;

/**
 * Normalizes an ISO-639-1, ISO-639-2/T/B, or BCP-47 language tag (or common English
 * language name) into a lowercase ISO-639-1 code where known.
 */
export function normalizeLangCode(raw: string | null | undefined): string {
  const trimmed = (raw ?? "").trim().toLowerCase();
  if (!trimmed || trimmed === "und" || trimmed === "unknown") return "";

  const base = trimmed.split(/[-_]/)[0].trim();
  if (!base || base === "und" || base === "unknown") return "";

  if (ISO_639_2_TO_1[base]) return ISO_639_2_TO_1[base];
  if (LANGUAGE_DISPLAY_NAMES[base]) return base;
  if (NAME_TO_ISO1[trimmed]) return NAME_TO_ISO1[trimmed];
  if (NAME_TO_ISO1[base]) return NAME_TO_ISO1[base];
  return base;
}

export function languageDisplayName(raw: string | null | undefined): string {
  const code = normalizeLangCode(raw);
  if (!code) return "";
  return LANGUAGE_DISPLAY_NAMES[code] ?? code.toUpperCase();
}

/**
 * Strips leading numeric prefixes emitted by NetMirror HLS manifests (e.g. `"1. English"`,
 * `"02 - Hindi [CC]"`) and falls back to the language display name when the label is blank.
 */
export function cleanTrackLabel(
  label: string | null | undefined,
  lang?: string | null,
): string {
  const cleaned = (label ?? "").trim().replace(NUMERIC_PREFIX_RE, "").trim();
  if (cleaned) return cleaned;
  const display = languageDisplayName(lang);
  if (display) return display;
  return (lang ?? "").trim() || "Track";
}

/**
 * Checks whether a media track matches a user's preferred language code or label.
 * Handles ISO-639-2 <-> ISO-639-1 equivalence (`"hin"` <-> `"hi"`), BCP-47 subtags
 * (`"en-US"` <-> `"eng"`), numeric-prefixed labels (`"2. Hindi"`), and full language names.
 */
export function matchesLanguage(
  trackLang: string | null | undefined,
  trackLabel: string | null | undefined,
  preferred: string | null | undefined,
): boolean {
  const prefRaw = (preferred ?? "").trim().toLowerCase();
  if (!prefRaw || prefRaw === "off" || prefRaw === "none") return false;

  const prefCode = normalizeLangCode(prefRaw);
  const langCode = normalizeLangCode(trackLang);

  if (prefCode && langCode && prefCode === langCode) return true;

  const cleanedLabel = cleanTrackLabel(trackLabel, trackLang).toLowerCase();
  if (cleanedLabel) {
    if (cleanedLabel === prefRaw) return true;
    const labelFirstWord = cleanedLabel.split(/[\s([\-/]/)[0] ?? "";
    const labelCode = normalizeLangCode(labelFirstWord);
    if (prefCode && labelCode && prefCode === labelCode) return true;

    const prefDisplay = languageDisplayName(prefCode).toLowerCase();
    if (prefDisplay && cleanedLabel.includes(prefDisplay)) return true;
    if (prefRaw.length >= 3 && cleanedLabel.includes(prefRaw)) return true;
  }

  return false;
}

/** Completion threshold constants matching Android `TrackLogic.isCompleted` & Rust `mirror-core::tracks`. */
export const COMPLETED_FRACTION_THRESHOLD = 0.94;
export const COMPLETED_LONG_VIDEO_MIN_MS = 180_000;
export const COMPLETED_FINAL_WINDOW_MS = 30_000;

/** Consider a title watched/completed once past 94% or within the final 30s of a video > 3 minutes. */
export function isCompletedMs(positionMs: number, durationMs: number): boolean {
  if (!Number.isFinite(positionMs) || !Number.isFinite(durationMs)) return false;
  if (durationMs <= 0) return false;
  const fraction = positionMs / durationMs;
  return (
    fraction >= COMPLETED_FRACTION_THRESHOLD ||
    (durationMs > COMPLETED_LONG_VIDEO_MIN_MS &&
      durationMs - positionMs <= COMPLETED_FINAL_WINDOW_MS)
  );
}

/** Maps anamorphic/ultrawide dimensions to their standard nominal quality tier (e.g. 1920x816 -> 1080). */
export function effectiveQualityHeight(height: number, width = 0): number {
  const h = Math.max(0, Math.round(height));
  const w = Math.max(0, Math.round(width));
  if (w >= 3600 || h >= 2000) return 2160;
  if (w >= 2400 || h >= 1300) return 1440;
  if (w >= 1700 || h >= 900) return 1080;
  if (w >= 1150 || h >= 600) return 720;
  if (w >= 760 || h >= 420) return 480;
  if (w >= 540 || h >= 300) return 360;
  return h;
}
