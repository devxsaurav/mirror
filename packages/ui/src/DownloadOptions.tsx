import { useEffect, useId, useMemo, useRef, useState } from "react";
import { Check, ChevronDown } from "lucide-react";
import {
  estimateDownloadSize,
  formatBytes,
  getMirrorApi,
  groupDownloadLanguages,
  heightLabel,
  heightToQuality,
  initialLanguageSelection,
  pickProbeHeight,
  readShowLanguages,
  toAudioLangs,
  type DownloadChoice,
  type DownloadLanguage,
  type DownloadProbe,
} from "@mirror/client";

export interface DownloadOptionsTarget {
  ott: string;
  titleId: string;
  /** The movie or first episode, used to look up real qualities and languages. */
  contentId: string;
  episodeCount: number;
  /** Pinned anime source; omit to compare all of them. */
  provider?: string;
}

export interface DownloadOptionsState {
  loading: boolean;
  /** Real options, or null while loading and when the lookup failed. */
  probe: DownloadProbe | null;
  heights: number[];
  height: number;
  setHeight: (height: number) => void;
  languages: DownloadLanguage[];
  selected: string[];
  setSelected: (keys: string[]) => void;
  includeOtherEdition: boolean;
  setIncludeOtherEdition: (on: boolean) => void;
  /** Bytes for one episode; 0 when unknown. */
  sizeOf: (height: number) => number;
  /** Bytes for everything being downloaded; 0 when unknown. */
  totalBytes: number;
  choice: DownloadChoice;
}

/** Shown when the source can't be looked up; the engine still picks the closest match. */
const FALLBACK_HEIGHTS = [0, 1080, 720, 480];
const NO_LANGS: string[] = [];

function qualityToHeight(quality: string | null | undefined): number {
  const n = Number.parseInt(quality ?? "", 10);
  return Number.isFinite(n) ? n : 0;
}

/** Looks up what a title offers and tracks the user's choice. */
export function useDownloadOptions(
  target: DownloadOptionsTarget | null,
  preferredQuality: string | null | undefined,
  generalLanguages: string[] = NO_LANGS,
): DownloadOptionsState {
  const [probe, setProbe] = useState<DownloadProbe | null>(null);
  const [loading, setLoading] = useState(false);
  const [height, setHeightState] = useState(0);
  const [selected, setSelected] = useState<string[]>([]);
  const [includeOtherEdition, setIncludeOtherEdition] = useState(false);
  const touchedQuality = useRef(false);
  const latest = useRef({ preferredQuality, generalLanguages });
  latest.current = { preferredQuality, generalLanguages };

  const ott = target?.ott;
  const titleId = target?.titleId;
  const contentId = target?.contentId;
  const provider = target?.provider;
  useEffect(() => {
    if (!ott || !titleId || !contentId) return;
    let stale = false;
    touchedQuality.current = false;
    setProbe(null);
    setLoading(true);
    setSelected([]);
    setIncludeOtherEdition(false);
    setHeightState(qualityToHeight(latest.current.preferredQuality));
    getMirrorApi()
      .probeDownload(ott, contentId, provider)
      .then((found) => {
        if (stale) return;
        setProbe(found);
        setSelected(
          initialLanguageSelection(
            groupDownloadLanguages(found.audio),
            readShowLanguages(ott, titleId),
            latest.current.generalLanguages,
          ),
        );
        setHeightState((current) =>
          pickProbeHeight(
            found,
            touchedQuality.current ? heightToQuality(current) : latest.current.preferredQuality,
          ),
        );
      })
      .catch(() => {})
      .finally(() => {
        if (!stale) setLoading(false);
      });
    return () => {
      stale = true;
    };
  }, [ott, titleId, contentId, provider]);

  const languages = useMemo(() => groupDownloadLanguages(probe?.audio ?? []), [probe]);
  const sizeOf = (h: number) => (probe ? estimateDownloadSize(probe, h, languages, selected) : 0);
  const editions = includeOtherEdition ? 2 : 1;
  // Before the lookup finishes, fall back to the choice the user already made for this show.
  const audioLangs = probe
    ? toAudioLangs(languages, selected)
    : ((ott && titleId ? readShowLanguages(ott, titleId) : null) ?? generalLanguages);

  return {
    loading,
    probe,
    heights: probe ? probe.qualities.map((q) => q.height) : FALLBACK_HEIGHTS,
    height,
    setHeight: (h) => {
      touchedQuality.current = true;
      setHeightState(h);
    },
    languages,
    selected,
    setSelected,
    includeOtherEdition,
    setIncludeOtherEdition,
    sizeOf,
    totalBytes: sizeOf(height) * Math.max(1, target?.episodeCount ?? 1) * editions,
    choice: { quality: heightToQuality(height), audioLangs, includeOtherEdition },
  };
}

export interface DownloadOptionsProps {
  options: DownloadOptionsState;
  episodeCount: number;
  /** The separate version of an anime episode that can be saved alongside this one. */
  otherEdition?: "sub" | "dub" | null;
  /** Larger touch targets for phones and tablets. */
  touch?: boolean;
}

const FOCUS =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--accent)]/60";

export function DownloadOptions({
  options,
  episodeCount,
  otherEdition,
  touch = false,
}: DownloadOptionsProps) {
  const {
    loading,
    probe,
    heights,
    height,
    setHeight,
    languages,
    selected,
    setSelected,
    includeOtherEdition,
    setIncludeOtherEdition,
    sizeOf,
  } = options;
  const [advanced, setAdvanced] = useState(false);
  const panelId = useId();
  const row = touch ? "min-h-[48px]" : "min-h-[42px]";
  const perEpisode = episodeCount > 1 ? " each" : "";
  const allSelected = selected.length === languages.length;
  const separateEdition = otherEdition && languages.length <= 1 ? otherEdition : null;
  const hasAdvanced = languages.length > 1 || Boolean(separateEdition);
  const audioBytes = languages
    .filter((l) => selected.includes(l.key))
    .reduce((sum, l) => sum + l.bytes, 0);

  const audioSummary = !probe
    ? loading
      ? "Checking…"
      : "All available"
    : languages.length === 0
      ? "Included in the video"
      : allSelected
        ? languages.length <= 3
          ? languages.map((l) => l.label).join(", ")
          : `All ${languages.length} languages`
        : languages
            .filter((l) => selected.includes(l.key))
            .map((l) => l.label)
            .join(", ");

  const toggle = (key: string) => {
    const next = selected.includes(key) ? selected.filter((k) => k !== key) : [...selected, key];
    // A download needs at least one language.
    if (next.length > 0) setSelected(languages.map((l) => l.key).filter((k) => next.includes(k)));
  };

  return (
    <div className="space-y-4">
      <div className="space-y-2">
        <h3 className="text-[13px] font-medium text-[var(--ink-secondary)]">Quality</h3>
        <div
          role="radiogroup"
          aria-label="Download quality"
          aria-busy={loading}
          className="divide-y divide-white/[0.06] rounded-xl bg-[var(--surface-1)] border border-white/[0.08] overflow-hidden"
        >
          {heights.map((h) => {
            const active = h === height;
            const bytes = sizeOf(h);
            return (
              <button
                key={h}
                type="button"
                role="radio"
                aria-checked={active}
                onClick={() => setHeight(h)}
                className={`w-full ${row} px-3.5 flex items-center justify-between gap-3 text-left cursor-pointer transition-colors duration-120 ${FOCUS} ${
                  active ? "bg-white/[0.1] text-[var(--ink-primary)]" : "text-[#d4d4dc] hover:bg-white/[0.04]"
                }`}
              >
                <span className="text-[14px] font-medium tabular-nums">{heightLabel(h)}</span>
                <span className="flex items-center gap-2.5 text-[12.5px] text-[var(--ink-secondary)] tabular-nums">
                  {bytes > 0 ? `${formatBytes(bytes)}${perEpisode}` : loading ? "…" : ""}
                  <Check
                    aria-hidden="true"
                    className={`h-4 w-4 text-[var(--ink-primary)] ${active ? "" : "invisible"}`}
                  />
                </span>
              </button>
            );
          })}
        </div>
      </div>

      <dl className="space-y-1.5 text-[13px]">
        <div className="flex items-baseline justify-between gap-4">
          <dt className="text-[var(--ink-secondary)] shrink-0">Audio</dt>
          <dd className="text-right text-[var(--ink-primary)] line-clamp-2">
            {audioSummary}
            {languages.length > 1 && audioBytes > 0 && (
              <span className="text-[var(--ink-muted)] tabular-nums"> · {formatBytes(audioBytes)}</span>
            )}
          </dd>
        </div>
        <div className="flex items-baseline justify-between gap-4">
          <dt className="text-[var(--ink-secondary)] shrink-0">Subtitles</dt>
          <dd className="text-right text-[var(--ink-primary)]">
            {probe ? (probe.subtitleCount > 0 ? `All ${probe.subtitleCount}` : "None") : loading ? "Checking…" : "All available"}
          </dd>
        </div>
      </dl>

      {hasAdvanced && (
        <div>
          <button
            type="button"
            aria-expanded={advanced}
            aria-controls={panelId}
            onClick={() => setAdvanced((v) => !v)}
            className={`${touch ? "min-h-[44px]" : "h-8"} -mx-1 px-1 rounded-lg inline-flex items-center gap-1.5 text-[13px] font-medium text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer ${FOCUS}`}
          >
            <span>Advanced options</span>
            <ChevronDown
              aria-hidden="true"
              className={`h-3.5 w-3.5 transition-transform duration-150 ${advanced ? "rotate-180" : ""}`}
            />
          </button>
          <div id={panelId} hidden={!advanced} className="mt-2 space-y-3">
            {languages.length > 1 && (
              <fieldset className="space-y-2">
                <legend className="sr-only">Audio languages</legend>
                <div className="flex items-center justify-between gap-3 text-[13px]">
                  <span aria-hidden="true" className="text-[var(--ink-secondary)]">
                    Audio languages
                  </span>
                  <button
                    type="button"
                    disabled={allSelected}
                    onClick={() => setSelected(languages.map((l) => l.key))}
                    className={`${touch ? "min-h-[44px]" : "h-7"} px-1.5 rounded-md text-[var(--ink-primary)] font-medium cursor-pointer disabled:opacity-40 disabled:cursor-default ${FOCUS}`}
                  >
                    Select all
                  </button>
                </div>
                <div className="max-h-[232px] overflow-y-auto divide-y divide-white/[0.06] rounded-xl bg-[var(--surface-1)] border border-white/[0.08]">
                  {languages.map((l) => {
                    const on = selected.includes(l.key);
                    const last = on && selected.length === 1;
                    return (
                      <label
                        key={l.key}
                        className={`${touch ? "min-h-[46px]" : "min-h-[38px]"} px-3.5 flex items-center gap-3 text-[13.5px] ${
                          last ? "cursor-default" : "cursor-pointer hover:bg-white/[0.04]"
                        }`}
                      >
                        <input
                          type="checkbox"
                          checked={on}
                          disabled={last}
                          onChange={() => toggle(l.key)}
                          className={`h-4 w-4 accent-[var(--ink-primary)] ${FOCUS}`}
                        />
                        <span className="flex-1 min-w-0 truncate text-[var(--ink-primary)]">{l.label}</span>
                        {l.bytes > 0 && (
                          <span className="text-[12.5px] text-[var(--ink-muted)] tabular-nums">
                            {formatBytes(l.bytes)}
                          </span>
                        )}
                      </label>
                    );
                  })}
                </div>
              </fieldset>
            )}
            {separateEdition && (
              <label
                className={`${row} px-3.5 flex items-center gap-3 rounded-xl bg-[var(--surface-1)] border border-white/[0.08] text-[13.5px] text-[var(--ink-primary)] cursor-pointer`}
              >
                <input
                  type="checkbox"
                  checked={includeOtherEdition}
                  onChange={(e) => setIncludeOtherEdition(e.target.checked)}
                  className={`h-4 w-4 accent-[var(--ink-primary)] ${FOCUS}`}
                />
                <span className="flex-1">
                  Also save the {separateEdition === "dub" ? "dubbed" : "subtitled"} version
                </span>
                <span className="text-[12.5px] text-[var(--ink-muted)]">About twice the space</span>
              </label>
            )}
          </div>
        </div>
      )}
    </div>
  );
}
