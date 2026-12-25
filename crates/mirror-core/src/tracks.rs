//! Track language normalization, label cleaning, quality tier normalization,
//! and watch completion threshold logic (ported from Android `TrackLogic.kt`).

use std::sync::OnceLock;

use regex::Regex;

fn numbering_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^\s*(\d+\.|\[\d+\])\s*").expect("valid numbering regex"))
}

/// Normalizes messy upstream language tags like `"en-us.[CC]"`, `"hi-in"`, `"eng"`, `"hin"`
/// into a canonical ISO-639-1 base code so preferences transfer cleanly across Netflix, Prime,
/// and Hotstar.
pub fn normalize_lang_code(raw: Option<&str>) -> String {
    let Some(raw) = raw else {
        return String::new();
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let lower = trimmed.to_ascii_lowercase();
    let first = lower
        .split('.')
        .next()
        .unwrap_or("")
        .split('-')
        .next()
        .unwrap_or("")
        .split('_')
        .next()
        .unwrap_or("");

    match first {
        "eng" | "english" => "en".to_string(),
        "hin" | "hindi" => "hi".to_string(),
        "tam" | "tamil" => "ta".to_string(),
        "tel" | "telugu" => "te".to_string(),
        "kan" | "kannada" => "kn".to_string(),
        "mal" | "malayalam" => "ml".to_string(),
        "ben" | "bengali" => "bn".to_string(),
        "mar" | "marathi" => "mr".to_string(),
        "guj" | "gujarati" => "gu".to_string(),
        "pan" | "punjabi" => "pa".to_string(),
        "urd" | "urdu" => "ur".to_string(),
        "kor" | "korean" => "ko".to_string(),
        "jpn" | "japanese" => "ja".to_string(),
        "spa" | "spanish" => "es".to_string(),
        "fra" | "fre" | "french" => "fr".to_string(),
        "deu" | "ger" | "german" => "de".to_string(),
        "ita" | "italian" => "it".to_string(),
        "por" | "portuguese" => "pt".to_string(),
        "rus" | "russian" => "ru".to_string(),
        "ara" | "arabic" => "ar".to_string(),
        "zho" | "chi" | "chinese" => "zh".to_string(),
        other => other.to_string(),
    }
}

/// Human-readable display name for common ISO-639-1 codes.
pub fn language_display_name(code: &str) -> Option<&'static str> {
    match code {
        "en" => Some("English"),
        "hi" => Some("Hindi"),
        "ta" => Some("Tamil"),
        "te" => Some("Telugu"),
        "kn" => Some("Kannada"),
        "ml" => Some("Malayalam"),
        "bn" => Some("Bengali"),
        "mr" => Some("Marathi"),
        "gu" => Some("Gujarati"),
        "pa" => Some("Punjabi"),
        "ur" => Some("Urdu"),
        "ko" => Some("Korean"),
        "ja" => Some("Japanese"),
        "es" => Some("Spanish"),
        "fr" => Some("French"),
        "de" => Some("German"),
        "it" => Some("Italian"),
        "pt" => Some("Portuguese"),
        "ru" => Some("Russian"),
        "ar" => Some("Arabic"),
        "zh" => Some("Chinese"),
        _ => None,
    }
}

/// Converts a language tag (ISO-639-1, ISO-639-2, regional tag, or name) into a 3-letter
/// ISO-639-2 code suitable for MP4/MKV container metadata (`"und"` if unrecognized).
pub fn to_iso639_2(raw: Option<&str>) -> String {
    let norm = normalize_lang_code(raw);
    match norm.as_str() {
        "en" => "eng".to_string(),
        "hi" => "hin".to_string(),
        "ta" => "tam".to_string(),
        "te" => "tel".to_string(),
        "kn" => "kan".to_string(),
        "ml" => "mal".to_string(),
        "bn" => "ben".to_string(),
        "mr" => "mar".to_string(),
        "gu" => "guj".to_string(),
        "pa" => "pan".to_string(),
        "ur" => "urd".to_string(),
        "ko" => "kor".to_string(),
        "ja" => "jpn".to_string(),
        "es" => "spa".to_string(),
        "fr" => "fra".to_string(),
        "de" => "deu".to_string(),
        "it" => "ita".to_string(),
        "pt" => "por".to_string(),
        "ru" => "rus".to_string(),
        "ar" => "ara".to_string(),
        "zh" => "zho".to_string(),
        "tr" => "tur".to_string(),
        "th" => "tha".to_string(),
        "vi" => "vie".to_string(),
        "id" => "ind".to_string(),
        "ms" => "msa".to_string(),
        "nl" => "nld".to_string(),
        "pl" => "pol".to_string(),
        "sv" => "swe".to_string(),
        "no" => "nor".to_string(),
        "da" => "dan".to_string(),
        "fi" => "fin".to_string(),
        "cs" => "ces".to_string(),
        "el" => "ell".to_string(),
        "he" => "heb".to_string(),
        "fa" => "fas".to_string(),
        "uk" => "ukr".to_string(),
        "ro" => "ron".to_string(),
        "hu" => "hun".to_string(),
        "tl" | "fil" => "fil".to_string(),
        other if other.len() == 3 && other.chars().all(|c| c.is_ascii_alphabetic()) => {
            other.to_string()
        }
        _ => "und".to_string(),
    }
}

/// Strips NetMirror's numeric prefixes (`"1. Hindi"`, `"[2] English"`) for clean labels.
pub fn clean_track_label(label: Option<&str>, lang: Option<&str>) -> String {
    if let Some(raw_label) = label {
        let cleaned = numbering_regex().replace(raw_label, "").trim().to_string();
        if !cleaned.is_empty() {
            return cleaned;
        }
    }
    let Some(raw_lang) = lang.map(str::trim).filter(|s| !s.is_empty() && *s != "und") else {
        return "Unknown".to_string();
    };
    let base = normalize_lang_code(Some(raw_lang));
    if let Some(display) = language_display_name(&base) {
        display.to_string()
    } else {
        raw_lang.to_string()
    }
}

/// Matches a track's language code or display label against a user's preferred language
/// (supporting ISO-639-2 -> ISO-639-1 normalization, regional subtags, and label substrings).
pub fn matches_language(
    track_lang: Option<&str>,
    track_label: Option<&str>,
    preferred: &str,
) -> bool {
    let pref_trimmed = preferred.trim();
    if pref_trimmed.is_empty() {
        return false;
    }
    let pref_norm = normalize_lang_code(Some(pref_trimmed));
    let track_norm = normalize_lang_code(track_lang);
    if !pref_norm.is_empty() && !track_norm.is_empty() && pref_norm == track_norm {
        return true;
    }
    let pref_lower = pref_trimmed.to_ascii_lowercase();
    if let Some(lang) = track_lang {
        if lang.trim().to_ascii_lowercase() == pref_lower {
            return true;
        }
    }
    if !track_norm.is_empty() && track_norm != "und" && !pref_norm.is_empty() {
        return false;
    }
    if let Some(label) = track_label {
        let cleaned_lower = clean_track_label(Some(label), None).to_ascii_lowercase();
        let label_lower = label.to_ascii_lowercase();
        if let Some(display) = language_display_name(&pref_norm) {
            let display_lower = display.to_ascii_lowercase();
            if cleaned_lower.contains(&display_lower) || label_lower.contains(&display_lower) {
                return true;
            }
        }
        if pref_lower.len() > 3 {
            if cleaned_lower.contains(&pref_lower) || label_lower.contains(&pref_lower) {
                return true;
            }
        } else {
            let has_token = |text: &str| {
                text.split(|c: char| !c.is_alphanumeric())
                    .any(|tok| !tok.is_empty() && (tok == pref_lower || tok == pref_norm))
            };
            if has_token(&cleaned_lower) || has_token(&label_lower) {
                return true;
            }
        }
    }
    false
}

/// Formats milliseconds into `h:mm:ss` or `mm:ss`.
pub fn format_time_ms(ms: i64) -> String {
    let total_sec = ms.max(0) / 1000;
    let hours = total_sec / 3600;
    let mins = (total_sec % 3600) / 60;
    let secs = total_sec % 60;
    if hours > 0 {
        format!("{hours}:{mins:02}:{secs:02}")
    } else {
        format!("{mins:02}:{secs:02}")
    }
}

/// Progress fraction in `0.0..=1.0`.
pub fn progress_fraction_ms(position_ms: i64, duration_ms: i64) -> f64 {
    if duration_ms <= 0 {
        return 0.0;
    }
    ((position_ms as f64) / (duration_ms as f64)).clamp(0.0, 1.0)
}

/// Fraction threshold (94%) matching Android `TrackLogic.isCompleted`.
pub const COMPLETED_FRACTION_THRESHOLD: f64 = 0.94;
/// Minimum video duration (3 minutes) for the final-window completion rule.
pub const COMPLETED_LONG_VIDEO_MIN_MS: i64 = 180_000;
/// Final window (30 seconds) considered completed for videos longer than 3 minutes.
pub const COMPLETED_FINAL_WINDOW_MS: i64 = 30_000;

/// Consider a title watched/completed once past 94% or within the final 30s of a video > 3 minutes.
pub fn is_completed_ms(position_ms: i64, duration_ms: i64) -> bool {
    if duration_ms <= 0 {
        return false;
    }
    let frac = (position_ms as f64) / (duration_ms as f64);
    frac >= COMPLETED_FRACTION_THRESHOLD
        || (duration_ms > COMPLETED_LONG_VIDEO_MIN_MS
            && (duration_ms - position_ms) <= COMPLETED_FINAL_WINDOW_MS)
}

/// Normalizes letterboxed cinema aspect ratios (e.g. `1920x816 -> 1080`) and portrait streams
/// (`720x1280 -> 720`) into standard quality tiers.
pub fn effective_quality_height(width: u32, height: u32) -> u32 {
    if width > 0 && height > 0 {
        let long_edge = width.max(height);
        let short_edge = width.min(height);
        return if long_edge >= 3800 || short_edge >= 2160 {
            2160
        } else if long_edge >= 2500 || short_edge >= 1440 {
            1440
        } else if long_edge >= 1880 || short_edge >= 1000 {
            1080
        } else if long_edge >= 1240 || short_edge >= 700 {
            720
        } else if long_edge >= 820 || short_edge >= 460 {
            480
        } else if long_edge >= 600 || short_edge >= 340 {
            360
        } else {
            short_edge
        };
    }
    if height > 0 {
        return height;
    }
    if width > 0 {
        return if width >= 3800 {
            2160
        } else if width >= 2500 {
            1440
        } else if width >= 1880 {
            1080
        } else if width >= 1240 {
            720
        } else if width >= 820 {
            480
        } else if width >= 600 {
            360
        } else {
            0
        };
    }
    0
}

/// Normalizes a download/playback quality preference string (e.g. `"480p"`, `"720p"`,
/// `"1080p"`, `"4K"`, `"best"`) into a target height tier.
/// Returns `None` for `"best"`, `"auto"`, empty strings, or unrecognized legacy values
/// so callers preserve highest-available selection.
/// Bitrate a fixed-quality file needs to play without pausing, in bits per second.
fn comfortable_bitrate(height: u32) -> u64 {
    let typical = match height {
        h if h > 1080 => 12_000_000,
        h if h > 720 => 2_600_000,
        h if h > 480 => 1_500_000,
        h if h > 360 => 900_000,
        _ => 500_000,
    };
    typical * 3 / 2
}

/// Quality to start a source that can't adapt by itself. `speed` is recent bits per second.
/// With no measurement yet it starts at 720p or below, which most connections can carry.
pub fn starting_height(heights: &[u32], speed: Option<u64>) -> Option<u32> {
    let fits = |h: &u32| match speed {
        Some(bps) => comfortable_bitrate(*h) <= bps,
        None => *h <= 720,
    };
    let known = || heights.iter().copied().filter(|h| *h > 0);
    known().filter(|h| fits(h)).max().or(known().min())
}

/// Orders heights by how well they satisfy `target`: the exact tier first, then the next lower
/// one, then anything higher. Unknown heights rank last. `None` prefers the highest.
/// Mirrors variant selection in `hls::parse_hls_master_with_options`.
pub fn quality_rank(height: u32, target: Option<u32>) -> (u8, i64) {
    let h = i64::from(height);
    match target {
        _ if height == 0 => (0, 0),
        None => (2, h),
        Some(t) if height <= t => (2, h),
        Some(_) => (1, -h),
    }
}

pub fn parse_quality_height(raw: &str) -> Option<u32> {
    let lower = raw.trim().to_ascii_lowercase();
    if lower.is_empty()
        || matches!(
            lower.as_str(),
            "best" | "auto" | "highest" | "original" | "source"
        )
    {
        return None;
    }
    match lower.as_str() {
        "4k" | "uhd" => return Some(2160),
        "2k" | "qhd" => return Some(1440),
        "fhd" | "full hd" | "fullhd" => return Some(1080),
        "sd" => return Some(480),
        _ => {}
    }
    let digits_str = lower.strip_suffix('p').unwrap_or(&lower).trim();
    let parsed: u32 = digits_str.parse().ok()?;
    if parsed == 0 || parsed >= 9999 {
        None
    } else {
        Some(parsed)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fixed_quality_starts_at_what_the_connection_can_carry() {
        let all = [1080, 720, 480, 360];
        assert_eq!(starting_height(&all, None), Some(720));
        assert_eq!(starting_height(&all, Some(8_000_000)), Some(1080));
        assert_eq!(starting_height(&all, Some(3_000_000)), Some(720));
        assert_eq!(starting_height(&all, Some(1_000_000)), Some(360));
        assert_eq!(starting_height(&all, Some(100_000)), Some(360));
        assert_eq!(starting_height(&[1080], None), Some(1080));
        assert_eq!(starting_height(&[0], None), None);
    }

    #[test]
    fn test_normalize_lang_code_iso_639_2_and_subtags() {
        assert_eq!(normalize_lang_code(Some("eng")), "en");
        assert_eq!(normalize_lang_code(Some("en-US.[CC]")), "en");
        assert_eq!(normalize_lang_code(Some("hi_IN")), "hi");
        assert_eq!(normalize_lang_code(Some("hin")), "hi");
        assert_eq!(normalize_lang_code(Some("tam")), "ta");
        assert_eq!(normalize_lang_code(Some("tel")), "te");
        assert_eq!(normalize_lang_code(Some("fra")), "fr");
        assert_eq!(normalize_lang_code(Some("fre")), "fr");
        assert_eq!(normalize_lang_code(Some("deu")), "de");
        assert_eq!(normalize_lang_code(Some("ger")), "de");
        assert_eq!(normalize_lang_code(None), "");
        assert_eq!(normalize_lang_code(Some("   ")), "");
    }

    #[test]
    fn test_clean_track_label_strips_numeric_prefixes() {
        assert_eq!(clean_track_label(Some("1. Hindi"), Some("hin")), "Hindi");
        assert_eq!(
            clean_track_label(Some("[2] English [CC]"), Some("eng")),
            "English [CC]"
        );
        assert_eq!(clean_track_label(Some("  "), Some("tam")), "Tamil");
        assert_eq!(clean_track_label(None, Some("und")), "Unknown");
        assert_eq!(clean_track_label(None, None), "Unknown");
    }

    #[test]
    fn test_matches_language_handles_iso2_iso1_and_labels() {
        assert!(matches_language(Some("hin"), Some("2. Hindi"), "hi"));
        assert!(matches_language(
            Some("en-US.[CC]"),
            Some("1. English"),
            "eng"
        ));
        assert!(matches_language(None, Some("[3] Tamil"), "ta"));
        assert!(matches_language(Some("fre"), Some("French"), "fr"));
        assert!(!matches_language(Some("eng"), Some("English"), "hi"));
        assert!(!matches_language(Some("eng"), Some("English"), "   "));
    }

    #[test]
    fn test_matches_language_prevents_short_code_false_positives() {
        // Explicit mismatched language tags must not fall back to label substrings
        assert!(!matches_language(Some("ben"), Some("Bengali"), "en"));
        assert!(!matches_language(Some("fre"), Some("French"), "en"));
        assert!(!matches_language(Some("mar"), Some("Marathi"), "hi"));
        assert!(!matches_language(Some("zho"), Some("Chinese"), "hi"));
        assert!(!matches_language(Some("jpn"), Some("Japanese"), "es"));
        assert!(!matches_language(Some("por"), Some("Portuguese"), "es"));

        // Absent or undetermined language tags must not match short codes inside unrelated words
        assert!(!matches_language(None, Some("Bengali"), "en"));
        assert!(!matches_language(Some("und"), Some("French"), "en"));
        assert!(!matches_language(None, Some("Marathi"), "hi"));
        assert!(!matches_language(Some("und"), Some("Chinese"), "hi"));
        assert!(!matches_language(None, Some("Japanese"), "es"));
        assert!(!matches_language(Some("und"), Some("Portuguese"), "es"));

        // Legitimate matches still pass
        assert!(matches_language(Some("eng"), Some("1. English"), "en"));
        assert!(matches_language(Some("en-US"), Some("1. English"), "en"));
        assert!(matches_language(Some("en"), Some("1. English"), "en-US"));
        assert!(matches_language(None, Some("1. English"), "en"));
        assert!(matches_language(Some("und"), Some("[EN] Audio"), "en"));
        assert!(matches_language(Some("hin"), Some("2. Hindi"), "Hindi"));
        assert!(matches_language(None, Some("2. Hindi"), "Hindi"));
        assert!(matches_language(Some("spa"), Some("3. Spanish"), "Spanish"));
    }

    #[test]
    fn test_is_completed_ms_thresholds() {
        assert!(!is_completed_ms(939_000, 1_000_000));
        assert!(is_completed_ms(940_000, 1_000_000));
        assert!(is_completed_ms(170_000, 200_000)); // final 30s of >3m video
        assert!(!is_completed_ms(120_000, 150_000)); // <= 3m video uses 94% rule
        assert!(!is_completed_ms(10_000, 0));
    }

    #[test]
    fn test_effective_quality_height() {
        assert_eq!(effective_quality_height(1920, 816), 1080);
        assert_eq!(effective_quality_height(1280, 544), 720);
        assert_eq!(effective_quality_height(720, 1280), 720);
        assert_eq!(effective_quality_height(3840, 1600), 2160);
    }

    #[test]
    fn test_parse_quality_height() {
        assert_eq!(parse_quality_height("480p"), Some(480));
        assert_eq!(parse_quality_height("720p"), Some(720));
        assert_eq!(parse_quality_height(" 1080P "), Some(1080));
        assert_eq!(parse_quality_height("720"), Some(720));
        assert_eq!(parse_quality_height("4K"), Some(2160));
        assert_eq!(parse_quality_height("qhd"), Some(1440));
        assert_eq!(parse_quality_height("fhd"), Some(1080));
        assert_eq!(parse_quality_height("sd"), Some(480));
        assert_eq!(parse_quality_height("best"), None);
        assert_eq!(parse_quality_height("auto"), None);
        assert_eq!(parse_quality_height(""), None);
        assert_eq!(parse_quality_height("HD"), None);
        assert_eq!(parse_quality_height("0p"), None);
        assert_eq!(parse_quality_height("9999p"), None);
    }

    #[test]
    fn test_to_iso639_2() {
        assert_eq!(to_iso639_2(Some("en")), "eng");
        assert_eq!(to_iso639_2(Some("en-US.[CC]")), "eng");
        assert_eq!(to_iso639_2(Some("hin")), "hin");
        assert_eq!(to_iso639_2(Some("Japanese")), "jpn");
        assert_eq!(to_iso639_2(Some("tam")), "tam");
        assert_eq!(to_iso639_2(Some("")), "und");
        assert_eq!(to_iso639_2(None), "und");
    }
}
