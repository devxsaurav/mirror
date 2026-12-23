import { viewerError as mapFriendlyError } from "../viewerError";
import { useEffect, useMemo, useRef, useState } from "react";
import {
  ChevronDown,
  ChevronUp,
  Loader2,
  Play,
  RotateCcw,
  Star,
  X,
} from "lucide-react";
import { api } from "../api";
import type {
  AspectDef,
  AspectRating,
  Ott,
  RecommendFilterOptions,
  RecommendedTitle,
  TitleDetail,
  TitleRecommendationsResponse,
} from "../types";
import { useExitPresence } from "./DownloadPickerModal";
import { MediaImage } from "./MediaImage";
import { Select, SelectOption } from "./Select";

interface MoreLikeThisSectionProps {
  detail: TitleDetail;
  proxyBaseUrl: string;
  smartEnabled: boolean;
  defaultPersonalize: boolean;
  onOpenTitle: (ott: Ott, id: string) => void;
  onToast: (msg: string) => void;
}

const RATING_OPTIONS: {
  value: AspectRating;
  label: string;
  activeClass: string;
}[] = [
  {
    value: -1,
    label: "Didn't like",
    activeClass: "bg-rose-500/20 text-rose-200 border border-rose-500/35",
  },
  {
    value: 0,
    label: "Okayish",
    activeClass: "bg-white/[0.1] text-[var(--ink-primary)] border border-white/[0.14]",
  },
  {
    value: 1,
    label: "Liked",
    activeClass: "bg-amber-400/18 text-amber-200 border border-amber-400/35",
  },
  {
    value: 2,
    label: "Liked a lot",
    activeClass: "bg-[var(--ink-primary)] text-[var(--canvas)] border border-[var(--ink-primary)] font-semibold",
  },
];

const MOOD_OPTIONS: SelectOption[] = [
  { value: "any", label: "Any mood" },
  { value: "dark", label: "Dark & eerie" },
  { value: "mindbending", label: "Mind-bending" },
  { value: "emotional", label: "Emotional" },
  { value: "gritty", label: "Gritty & raw" },
  { value: "fastfun", label: "Fast & fun" },
  { value: "feelgood", label: "Feel-good" },
];

const LANGUAGE_OPTIONS: SelectOption[] = [
  { value: "any", label: "Any language" },
  { value: "en", label: "English" },
  { value: "hi", label: "Hindi" },
  { value: "south_indian", label: "Tamil / Telugu / Malayalam" },
  { value: "ko", label: "Korean" },
  { value: "ja", label: "Japanese" },
  { value: "es", label: "Spanish" },
  { value: "fr", label: "French" },
];

const COUNTRY_OPTIONS: SelectOption[] = [
  { value: "any", label: "Any industry" },
  { value: "us", label: "Hollywood (US)" },
  { value: "in", label: "Indian" },
  { value: "kr", label: "Korean" },
  { value: "jp", label: "Japanese" },
  { value: "gb", label: "British" },
  { value: "au", label: "Australian" },
  { value: "eu", label: "European" },
];

const ERA_OPTIONS: SelectOption[] = [
  { value: "any", label: "Any era" },
  { value: "2020s", label: "2020s (Recent)" },
  { value: "2010s", label: "2010s" },
  { value: "2000s", label: "2000s" },
  { value: "classic", label: "Classic (pre-2000)" },
];

const ALL_EXTRA_ASPECTS: AspectDef[] = [
  { id: "pacing", label: "Pacing" },
  { id: "atmosphere", label: "Atmosphere & Score" },
  { id: "visuals", label: "Visuals & FX" },
  { id: "director", label: "Director & Style" },
  { id: "suspense", label: "Suspense" },
  { id: "emotion", label: "Emotion" },
  { id: "twist", label: "Ending & Twist" },
  { id: "humor", label: "Humor" },
];

function normalizeGenreName(raw: string): string | null {
  const l = raw.toLowerCase();
  if (l.includes("horror")) return "Horror";
  if (l.includes("thriller") || l.includes("suspense")) return "Thriller";
  if (l.includes("sci-fi") || l.includes("science fiction")) return "Sci-Fi";
  if (l.includes("action")) return "Action";
  if (l.includes("adventure")) return "Adventure";
  if (l.includes("comedy")) return "Comedy";
  if (l.includes("crime")) return "Crime";
  if (l.includes("mystery")) return "Mystery";
  if (l.includes("drama")) return "Drama";
  if (l.includes("romance")) return "Romance";
  if (l.includes("fantasy")) return "Fantasy";
  if (l.includes("animation") || l.includes("anime")) return "Animation";
  if (l.includes("documentary")) return "Documentary";
  if (l.includes("family")) return "Family";
  if (l.includes("biography")) return "Biography";
  if (l.includes("war")) return "War";
  return null;
}

function deriveAnchorGenres(genres: string[]): string[] {
  const out: string[] = [];
  for (const g of genres) {
    const n = normalizeGenreName(g);
    if (n && !out.includes(n)) out.push(n);
  }
  return out;
}

function adjacentGenresFor(anchorGenres: string[]): string[] {
  const low = anchorGenres.join(" ").toLowerCase();
  let pool: string[];
  if (low.includes("horror") || low.includes("thriller") || low.includes("mystery")) {
    pool = ["Horror", "Thriller", "Mystery", "Crime", "Sci-Fi", "Drama"];
  } else if (low.includes("sci-fi") || low.includes("action") || low.includes("fantasy")) {
    pool = ["Sci-Fi", "Action", "Adventure", "Thriller", "Fantasy", "Mystery"];
  } else if (low.includes("comedy")) {
    pool = ["Comedy", "Romance", "Drama", "Crime", "Adventure", "Family"];
  } else {
    pool = ["Drama", "Thriller", "Mystery", "Crime", "Romance", "Biography"];
  }
  const combined = [...anchorGenres];
  for (const g of pool) {
    if (!combined.includes(g)) combined.push(g);
    if (combined.length >= 6) break;
  }
  return combined;
}

function coreAspectsFor(genres: string[]): AspectDef[] {
  const low = genres.join(" ").toLowerCase();
  if (low.includes("horror") || low.includes("thriller") || low.includes("mystery")) {
    return [
      { id: "story", label: "Story" },
      { id: "suspense", label: "Suspense" },
      { id: "scares", label: "Scares & Gore" },
      { id: "twist", label: "Ending & Twist" },
      { id: "dialogue", label: "Dialogue" },
      { id: "cast", label: "Cast" },
    ];
  }
  if (low.includes("sci-fi") || low.includes("action") || low.includes("adventure") || low.includes("fantasy")) {
    return [
      { id: "story", label: "Story" },
      { id: "visuals", label: "CGI & Visuals" },
      { id: "action", label: "Action & Scale" },
      { id: "twist", label: "Ending & Twist" },
      { id: "dialogue", label: "Dialogue" },
      { id: "cast", label: "Cast" },
    ];
  }
  if (low.includes("comedy")) {
    return [
      { id: "story", label: "Story" },
      { id: "humor", label: "Humor" },
      { id: "dialogue", label: "Dialogue" },
      { id: "emotion", label: "Heart & Tone" },
      { id: "pacing", label: "Pacing" },
      { id: "cast", label: "Cast" },
    ];
  }
  return [
    { id: "story", label: "Story" },
    { id: "dialogue", label: "Dialogue" },
    { id: "emotion", label: "Emotion" },
    { id: "pacing", label: "Pacing" },
    { id: "atmosphere", label: "Atmosphere" },
    { id: "cast", label: "Cast" },
  ];
}

interface QuickPreset {
  id: string;
  label: string;
  genres?: string[];
  ratings: Record<string, AspectRating>;
  mood?: string;
}

function buildPresets(anchorGenres: string[]): QuickPreset[] {
  const low = anchorGenres.join(" ").toLowerCase();
  if (low.includes("horror") || low.includes("thriller") || low.includes("mystery")) {
    return [
      {
        id: "dread",
        label: "Same dread & premise",
        genres: anchorGenres.length > 0 ? anchorGenres : ["Horror", "Thriller"],
        ratings: { story: 2, suspense: 2, atmosphere: 1 },
        mood: "dark",
      },
      {
        id: "less-gore",
        label: "Suspense, lighter scares",
        genres: anchorGenres.includes("Thriller") ? ["Thriller", "Mystery"] : anchorGenres,
        ratings: { suspense: 2, scares: -1, twist: 1 },
        mood: "mindbending",
      },
      {
        id: "smarter",
        label: "Sharper twist & writing",
        genres: anchorGenres.length > 0 ? anchorGenres : ["Thriller", "Mystery"],
        ratings: { twist: 2, dialogue: 2, story: 1 },
      },
    ];
  }
  if (low.includes("sci-fi") || low.includes("action") || low.includes("fantasy")) {
    return [
      {
        id: "spectacle",
        label: "Big visuals & scale",
        genres: anchorGenres,
        ratings: { visuals: 2, action: 2, pacing: 1 },
        mood: "fastfun",
      },
      {
        id: "mindbend",
        label: "Mind-bending story",
        genres: anchorGenres,
        ratings: { story: 2, twist: 2, dialogue: 1 },
        mood: "mindbending",
      },
      {
        id: "grounded",
        label: "Grounded & tighter script",
        genres: anchorGenres,
        ratings: { visuals: -1, dialogue: 2, story: 2 },
        mood: "gritty",
      },
    ];
  }
  if (low.includes("comedy")) {
    return [
      {
        id: "sharp-humor",
        label: "Sharper banter & wit",
        genres: anchorGenres,
        ratings: { humor: 2, dialogue: 2 },
      },
      {
        id: "feelgood",
        label: "Warm & feel-good",
        genres: anchorGenres,
        ratings: { emotion: 2, humor: 1 },
        mood: "feelgood",
      },
      {
        id: "same-cast",
        label: "Same cast & tone",
        genres: anchorGenres,
        ratings: { cast: 2, humor: 1, pacing: 1 },
      },
    ];
  }
  return [
    {
      id: "story-first",
      label: "Similar story & mood",
      genres: anchorGenres,
      ratings: { story: 2, atmosphere: 1 },
    },
    {
      id: "sharp-script",
      label: "Sharper writing & acting",
      genres: anchorGenres,
      ratings: { dialogue: 2, emotion: 2 },
    },
    {
      id: "same-talent",
      label: "Same cast & director",
      genres: anchorGenres,
      ratings: { cast: 2, director: 2 },
    },
  ];
}

export function MoreLikeThisSection(props: MoreLikeThisSectionProps) {
  // Fast path: when Smart Suggestions ("Refine") is disabled in Settings, render only NetMirror's native grid
  if (!props.smartEnabled) {
    if (props.detail.suggest.length === 0) {
      return null;
    }
    return (
      <section className="space-y-3.5">
        <h2 className="font-display text-[17px] font-semibold text-[var(--ink-primary)]">
          More like this
        </h2>
        <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-6 gap-3">
          {props.detail.suggest.slice(0, 12).map((s) => (
            <button
              key={s.id}
              type="button"
              onMouseEnter={() => api.prefetchTitle(s.ott, s.id)}
              onClick={() => props.onOpenTitle(s.ott, s.id)}
              className="card-tile btn-press relative aspect-video rounded-xl overflow-hidden bg-[var(--surface-1)] border border-[var(--hairline)] cursor-pointer"
            >
              <MediaImage proxyBaseUrl={props.proxyBaseUrl} src={s.poster} />
              <div className="card-overlay absolute inset-0 bg-black/30 flex items-end justify-end p-2">
                <span className="card-overlay-pill h-7 w-7 rounded-full bg-[var(--ink-primary)] text-[var(--canvas)] flex items-center justify-center">
                  <Play className="h-3 w-3 fill-current translate-x-[0.5px]" />
                </span>
              </div>
            </button>
          ))}
        </div>
      </section>
    );
  }

  return <RefineMoreLikeThisSection {...props} />;
}

function RefineMoreLikeThisSection({
  detail,
  proxyBaseUrl,
  defaultPersonalize,
  onOpenTitle,
  onToast,
}: MoreLikeThisSectionProps) {
  const anchorGenres = useMemo(
    () => deriveAnchorGenres(detail.genres),
    [detail.genres],
  );
  const genreChoices = useMemo(
    () => adjacentGenresFor(anchorGenres),
    [anchorGenres],
  );
  const coreAspects = useMemo(
    () => coreAspectsFor(anchorGenres),
    [anchorGenres],
  );
  const extraAspects = useMemo(() => {
    const coreIds = new Set(coreAspects.map((a) => a.id));
    return ALL_EXTRA_ASPECTS.filter((a) => !coreIds.has(a.id)).slice(0, 4);
  }, [coreAspects]);
  const presets = useMemo(() => buildPresets(anchorGenres), [anchorGenres]);

  const [mode, setMode] = useState<"default" | "refine">("default");
  const [panelOpen, setPanelOpen] = useState(false);
  const [moreOpen, setMoreOpen] = useState(false);
  const { rendered: panelRendered, exiting: panelExiting } = useExitPresence(
    mode === "refine" && panelOpen,
    130,
  );
  const { rendered: moreRendered, exiting: moreExiting } = useExitPresence(
    moreOpen,
    130,
  );
  const [running, setRunning] = useState(false);
  const [response, setResponse] = useState<TitleRecommendationsResponse | null>(null);

  const [selectedGenres, setSelectedGenres] = useState<string[]>(anchorGenres);
  const [ratings, setRatings] = useState<Record<string, number>>({});
  const [mood, setMood] = useState<string>("any");
  const [language, setLanguage] = useState<string>("any");
  const [country, setCountry] = useState<string>("any");
  const [era, setEra] = useState<string>("any");
  const [personalize, setPersonalize] = useState<boolean>(defaultPersonalize);
  const [activePreset, setActivePreset] = useState<string | null>(null);

  const reqSeqRef = useRef(0);

  // Reset strictly to NetMirror default when switching titles (ZERO external calls on load!)
  useEffect(() => {
    reqSeqRef.current += 1;
    setMode("default");
    setPanelOpen(false);
    setMoreOpen(false);
    setRunning(false);
    setResponse(null);
    setSelectedGenres(anchorGenres);
    setRatings({});
    setMood("any");
    setLanguage("any");
    setCountry("any");
    setEra("any");
    setPersonalize(defaultPersonalize);
    setActivePreset(null);
  }, [detail.ott, detail.id, anchorGenres, defaultPersonalize]);

  // Switch into Refine mode: pre-fill any locally saved ratings (SQLite only, zero network!)
  const handleSelectMode = async (next: "default" | "refine") => {
    setMode(next);
    if (next === "default") {
      setPanelOpen(false);
      return;
    }
    setPanelOpen(true);
    if (Object.keys(ratings).length === 0) {
      try {
        const saved = await api.getSavedTitleRatings(detail.ott, detail.id);
        if (Object.keys(saved).length > 0) {
          setRatings(saved);
        }
      } catch {
        // ignore
      }
    }
  };

  const toggleGenre = (genre: string) => {
    setActivePreset(null);
    setSelectedGenres((prev) => {
      if (prev.includes(genre)) {
        // Keep at least one genre active when possible
        return prev.length > 1 ? prev.filter((g) => g !== genre) : prev;
      }
      return [...prev, genre];
    });
  };

  const setAspectRating = (aspectId: string, val: AspectRating) => {
    setActivePreset(null);
    setRatings((prev) => ({ ...prev, [aspectId]: val }));
  };

  const applyPreset = (preset: QuickPreset) => {
    setActivePreset(preset.id);
    if (preset.genres && preset.genres.length > 0) {
      setSelectedGenres(preset.genres);
    }
    setRatings(preset.ratings);
    setMood(preset.mood ?? "any");
  };

  const handleReset = async () => {
    setSelectedGenres(anchorGenres);
    setRatings({});
    setMood("any");
    setLanguage("any");
    setCountry("any");
    setEra("any");
    setActivePreset(null);
    await api.resetTitleRatings(detail.ott, detail.id).catch(() => {});
  };

  const handleDone = async () => {
    const seq = ++reqSeqRef.current;
    setRunning(true);
    const filters: RecommendFilterOptions = {
      selectedGenres,
      mood: mood !== "any" ? mood : null,
      language: language !== "any" ? language : null,
      country: country !== "any" ? country : null,
      era: era !== "any" ? era : null,
    };
    try {
      const res = await api.getTitleRecommendations({
        ott: detail.ott,
        titleId: detail.id,
        title: detail.title,
        year: detail.year,
        kind: detail.type,
        genres: detail.genres,
        desc: detail.desc,
        ratings,
        filters,
        personalizeOverride: personalize,
      });
      if (reqSeqRef.current !== seq) return;
      setResponse(res);
      setPanelOpen(false);
      if (res.items.length === 0) {
        onToast("No playable matches for those filters — try widening genre or era");
        setPanelOpen(true);
      }
    } catch (e) {
      if (reqSeqRef.current !== seq) return;
      onToast(mapFriendlyError(e, "Couldn't load refined matches. Try again."));
    } finally {
      if (reqSeqRef.current === seq) {
        setRunning(false);
      }
    }
  };

  const handleDismiss = async (item: RecommendedTitle) => {
    setResponse((prev) =>
      prev
        ? {
            ...prev,
            items: prev.items.filter(
              (x) => !(x.ott === item.ott && x.id === item.id),
            ),
          }
        : prev,
    );
    try {
      await api.dismissRecommendation(
        item.imdbId,
        item.title,
        item.ott,
        item.id,
        item.topAspect,
      );
      onToast(`Hidden "${item.title}"`);
    } catch {
      // ignore
    }
  };

  const handleOpenRec = (item: RecommendedTitle) => {
    api.recordRecommendationOpen(item.imdbId, item.ott, item.id, item.topAspect);
    onOpenTitle(item.ott, item.id);
  };

  const hasCustomInput = useMemo(() => {
    const rated = Object.values(ratings).some((v) => v !== 0);
    const filterSet =
      mood !== "any" || language !== "any" || country !== "any" || era !== "any";
    const genreChanged =
      selectedGenres.length !== anchorGenres.length ||
      selectedGenres.some((g) => !anchorGenres.includes(g));
    return rated || filterSet || genreChanged;
  }, [ratings, mood, language, country, era, selectedGenres, anchorGenres]);

  const activeSummary = useMemo(() => {
    const parts: string[] = [];
    if (selectedGenres.length > 0) {
      parts.push(selectedGenres.slice(0, 3).join(" · "));
    }
    const aspectLookup = new Map(
      [...coreAspects, ...extraAspects].map((a) => [a.id, a.label]),
    );
    for (const [k, v] of Object.entries(ratings)) {
      if (v === 2) parts.push(`${aspectLookup.get(k) ?? k} ++`);
      else if (v === 1) parts.push(`${aspectLookup.get(k) ?? k} +`);
      else if (v === -1) parts.push(`${aspectLookup.get(k) ?? k} −`);
    }
    if (mood !== "any") {
      const m = MOOD_OPTIONS.find((o) => o.value === mood)?.label;
      if (m) parts.push(m);
    }
    if (country !== "any") {
      const c = COUNTRY_OPTIONS.find((o) => o.value === country)?.label;
      if (c) parts.push(c);
    }
    if (language !== "any") {
      const l = LANGUAGE_OPTIONS.find((o) => o.value === language)?.label;
      if (l) parts.push(l);
    }
    if (era !== "any") parts.push(era);
    return parts.slice(0, 5);
  }, [selectedGenres, ratings, mood, country, language, era, coreAspects, extraAspects]);

  const showRefinedGrid = mode === "refine" && response !== null && response.items.length > 0;

  if (detail.suggest.length === 0 && !showRefinedGrid && mode === "default") {
    return null;
  }

  return (
    <section className="space-y-3.5">
      {/* Native Mirror section header with quiet segmented mode switcher */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3 min-w-0">
          <h2 className="font-display text-[17px] font-semibold text-[var(--ink-primary)]">
            More like this
          </h2>

          <div
            role="tablist"
            aria-label="Recommendation mode"
            className="inline-flex items-center p-0.5 rounded-lg bg-[var(--surface-1)] border border-[var(--hairline)]"
          >
            <button
              type="button"
              role="tab"
              aria-selected={mode === "default"}
              onClick={() => handleSelectMode("default")}
              className={`btn-press h-6.5 px-2.5 rounded-md text-[12px] font-medium cursor-pointer ${
                mode === "default"
                  ? "bg-white/[0.14] text-[var(--ink-primary)]"
                  : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
              }`}
            >
              Default
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={mode === "refine"}
              onClick={() => handleSelectMode("refine")}
              className={`btn-press h-6.5 px-2.5 rounded-md text-[12px] font-medium cursor-pointer ${
                mode === "refine"
                  ? "bg-white/[0.14] text-[var(--ink-primary)]"
                  : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
              }`}
            >
              Refine
            </button>
          </div>

          {running && (
            <span className="text-[12px] text-[var(--ink-muted)] inline-flex items-center gap-1.5">
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
              <span>Finding playable matches…</span>
            </span>
          )}
        </div>

        {mode === "refine" && !panelOpen && response && (
          <div className="flex items-center gap-2 min-w-0">
            <span className="text-[12px] text-[var(--ink-muted)] truncate max-w-[420px]">
              {activeSummary.join(" · ")}
            </span>
            <button
              type="button"
              onClick={() => setPanelOpen(true)}
              className="btn-press h-7 px-2.5 rounded-md bg-white/[0.06] hover:bg-white/[0.11] text-[12px] font-medium text-[var(--ink-primary)] cursor-pointer shrink-0"
            >
              Edit
            </button>
          </div>
        )}
      </div>

      {/* Minimal inline Refine panel — zero external calls until Done */}
      {panelRendered && (
        <div
          className={`rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] divide-y divide-white/[0.06] origin-top transition-[opacity,transform] duration-[130ms] ease-out ${
            panelExiting
              ? "opacity-0 -translate-y-1 pointer-events-none"
              : "animate-popover opacity-100 translate-y-0"
          }`}
        >
          {/* Row 1: Quick presets + Genre lock */}
          <div className="px-4 py-3 space-y-2.5">
            <div className="flex flex-wrap items-center gap-1.5">
              <span className="text-[12px] text-[var(--ink-muted)] mr-1">Presets</span>
              {presets.map((p) => {
                const selected = activePreset === p.id;
                return (
                  <button
                    key={p.id}
                    type="button"
                    onClick={() => applyPreset(p)}
                    className={`btn-press h-6.5 px-2.5 rounded-md text-[12px] cursor-pointer border ${
                      selected
                        ? "bg-white/[0.14] text-[var(--ink-primary)] border-white/[0.22]"
                        : "bg-white/[0.03] hover:bg-white/[0.07] text-[#a4a4b2] hover:text-[var(--ink-primary)] border-white/[0.06]"
                    }`}
                  >
                    {p.label}
                  </button>
                );
              })}
            </div>

            <div className="flex flex-wrap items-center gap-1.5">
              <span className="text-[12px] text-[var(--ink-muted)] mr-1">Genres</span>
              {genreChoices.map((g) => {
                const active = selectedGenres.includes(g);
                return (
                  <button
                    key={g}
                    type="button"
                    aria-pressed={active}
                    onClick={() => toggleGenre(g)}
                    className={`btn-press h-6.5 px-2.5 rounded-md text-[12px] font-medium cursor-pointer border ${
                      active
                        ? "bg-[var(--ink-primary)] text-[var(--canvas)] border-[var(--ink-primary)]"
                        : "bg-transparent hover:bg-white/[0.05] text-[var(--ink-muted)] hover:text-[#d4d4dc] border-white/[0.08]"
                    }`}
                  >
                    {g}
                  </button>
                );
              })}
            </div>
          </div>

          {/* Row 2: Core 6 genre-aware 4-level parameters (symmetric 3×2 grid) */}
          <div className="grid grid-cols-1 xl:grid-cols-2 divide-y xl:divide-y-0 divide-white/[0.06]">
            {coreAspects.map((aspect, idx) => {
              const current = (ratings[aspect.id] ?? 0) as AspectRating;
              const topBorder = idx >= 2 ? "xl:border-t xl:border-white/[0.06]" : "";
              const leftBorder = idx % 2 === 1 ? "xl:border-l xl:border-white/[0.06]" : "";
              return (
                <div
                  key={aspect.id}
                  className={`px-4 py-2.5 flex items-center justify-between gap-3 ${topBorder} ${leftBorder}`}
                >
                  <span className="text-[13px] font-medium text-[var(--ink-primary)] shrink-0">
                    {aspect.label}
                  </span>
                  <div
                    role="radiogroup"
                    aria-label={aspect.label}
                    className="inline-flex items-center gap-0.5 p-0.5 rounded-lg bg-[var(--canvas)] border border-[var(--hairline)]"
                  >
                    {RATING_OPTIONS.map((opt) => {
                      const active = current === opt.value;
                      return (
                        <button
                          key={opt.value}
                          type="button"
                          role="radio"
                          aria-checked={active}
                          onClick={() => setAspectRating(aspect.id, opt.value)}
                          className={`btn-press h-6.5 px-2.5 rounded-md text-[12px] transition-colors duration-150 cursor-pointer whitespace-nowrap ${
                            active
                              ? opt.activeClass
                              : "text-[var(--ink-muted)] hover:text-[#d4d4dc] border border-transparent"
                          }`}
                        >
                          {opt.label}
                        </button>
                      );
                    })}
                  </div>
                </div>
              );
            })}
          </div>

          {/* Row 3: Collapsible "More parameters" (extra craft + mood, language, country, era) */}
          <div>
            <button
              type="button"
              onClick={() => setMoreOpen((v) => !v)}
              className="w-full px-4 py-2.5 flex items-center justify-between text-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer"
            >
              <span>More parameters (mood, language, industry, era)</span>
              {moreOpen ? (
                <ChevronUp className="h-3.5 w-3.5" />
              ) : (
                <ChevronDown className="h-3.5 w-3.5" />
              )}
            </button>

            {moreRendered && (
              <div
                className={`border-t border-white/[0.06] divide-y divide-white/[0.06] transition-[opacity,transform] duration-[130ms] ease-out ${
                  moreExiting
                    ? "opacity-0 -translate-y-1 pointer-events-none"
                    : "animate-view opacity-100 translate-y-0"
                }`}
              >
                {/* 4 compact filter dropdowns in symmetric 2×2 */}
                <div className="px-4 py-3 grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
                  <div className="space-y-1">
                    <span className="block text-[11px] text-[var(--ink-muted)]">Mood &amp; Tone</span>
                    <Select
                      ariaLabel="Mood and tone"
                      value={mood}
                      options={MOOD_OPTIONS}
                      onChange={setMood}
                      minWidth={140}
                    />
                  </div>
                  <div className="space-y-1">
                    <span className="block text-[11px] text-[var(--ink-muted)]">Language</span>
                    <Select
                      ariaLabel="Language"
                      value={language}
                      options={LANGUAGE_OPTIONS}
                      onChange={setLanguage}
                      minWidth={140}
                    />
                  </div>
                  <div className="space-y-1">
                    <span className="block text-[11px] text-[var(--ink-muted)]">Country / Industry</span>
                    <Select
                      ariaLabel="Country or industry"
                      value={country}
                      options={COUNTRY_OPTIONS}
                      onChange={setCountry}
                      minWidth={140}
                    />
                  </div>
                  <div className="space-y-1">
                    <span className="block text-[11px] text-[var(--ink-muted)]">Era</span>
                    <Select
                      ariaLabel="Era"
                      value={era}
                      options={ERA_OPTIONS}
                      onChange={setEra}
                      minWidth={140}
                    />
                  </div>
                </div>

                {/* 4 extra craft 4-level rows in symmetric 2×2 */}
                <div className="grid grid-cols-1 xl:grid-cols-2 divide-y xl:divide-y-0 divide-white/[0.06]">
                  {extraAspects.map((aspect, idx) => {
                    const current = (ratings[aspect.id] ?? 0) as AspectRating;
                    const topBorder = idx >= 2 ? "xl:border-t xl:border-white/[0.06]" : "";
                    const leftBorder = idx % 2 === 1 ? "xl:border-l xl:border-white/[0.06]" : "";
                    return (
                      <div
                        key={aspect.id}
                        className={`px-4 py-2.5 flex items-center justify-between gap-3 ${topBorder} ${leftBorder}`}
                      >
                        <span className="text-[13px] font-medium text-[#c8c8d2] shrink-0">
                          {aspect.label}
                        </span>
                        <div
                          role="radiogroup"
                          aria-label={aspect.label}
                          className="inline-flex items-center gap-0.5 p-0.5 rounded-lg bg-[var(--canvas)] border border-[var(--hairline)]"
                        >
                          {RATING_OPTIONS.map((opt) => {
                            const active = current === opt.value;
                            return (
                              <button
                                key={opt.value}
                                type="button"
                                role="radio"
                                aria-checked={active}
                                onClick={() => setAspectRating(aspect.id, opt.value)}
                                className={`btn-press h-6.5 px-2.5 rounded-md text-[12px] transition-colors duration-150 cursor-pointer whitespace-nowrap ${
                                  active
                                    ? opt.activeClass
                                    : "text-[var(--ink-muted)] hover:text-[#d4d4dc] border border-transparent"
                                }`}
                              >
                                {opt.label}
                              </button>
                            );
                          })}
                        </div>
                      </div>
                    );
                  })}
                </div>
              </div>
            )}
          </div>

          {/* Row 4: Footer — watch history switch + Reset + explicit Done */}
          <div className="px-4 py-2.5 flex flex-wrap items-center justify-between gap-3">
            <button
              type="button"
              role="switch"
              aria-checked={personalize}
              onClick={() => setPersonalize((v) => !v)}
              className="inline-flex items-center gap-2 text-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer"
            >
              <span
                className={`relative w-7.5 h-4 rounded-full transition-colors duration-150 ${
                  personalize ? "bg-[var(--ink-primary)]" : "bg-white/[0.14]"
                }`}
              >
                <span
                  className={`absolute top-0.5 left-0.5 h-3 w-3 rounded-full bg-[var(--canvas)] transition-transform duration-150 ${
                    personalize ? "translate-x-3.5" : "translate-x-0"
                  }`}
                />
              </span>
              <span>Use watch history</span>
            </button>

            <div className="flex items-center gap-2">
              {hasCustomInput && (
                <button
                  type="button"
                  onClick={handleReset}
                  className="btn-press h-8 px-3 rounded-lg bg-white/[0.05] hover:bg-white/[0.1] text-[12px] font-medium text-[#c8c8d2] inline-flex items-center gap-1.5 cursor-pointer"
                >
                  <RotateCcw className="h-3 w-3" />
                  <span>Reset</span>
                </button>
              )}
              <button
                type="button"
                disabled={running}
                onClick={handleDone}
                className="btn-press h-8 px-4 rounded-lg bg-[var(--ink-primary)] hover:bg-white text-[var(--canvas)] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
              >
                {running && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                <span>{running ? "Matching…" : "Done"}</span>
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Results Grid — 16:9 aspect-video cards (matches NetMirror landscape posters, zero clipping!) */}
      {showRefinedGrid ? (
        <div
          className={`grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-4 gap-3.5 transition-opacity duration-150 ${
            running ? "opacity-60" : "opacity-100"
          }`}
        >
          {response!.items.slice(0, 12).map((item) => (
            <div
              key={`${item.ott}:${item.id}`}
              className="card-tile group relative rounded-xl overflow-hidden bg-[var(--surface-1)] border border-[var(--hairline)] flex flex-col"
            >
              <button
                type="button"
                onMouseEnter={() => api.prefetchTitle(item.ott, item.id)}
                onClick={() => handleOpenRec(item)}
                className="block w-full text-left cursor-pointer flex-1 flex flex-col"
              >
                <div className="relative aspect-video w-full overflow-hidden bg-[var(--surface-inset)]">
                  <MediaImage
                    proxyBaseUrl={proxyBaseUrl}
                    src={item.poster}
                    alt={item.title}
                    fallbackLabel={item.title}
                  />
                  <div className="absolute top-2 left-2 flex items-center gap-1.5">
                    {item.imdbRating > 0 && (
                      <span className="px-1.5 py-0.5 rounded bg-[var(--canvas)]/85 border border-white/[0.1] tabular-nums text-[11px] text-[var(--ink-primary)] inline-flex items-center gap-0.5">
                        <Star className="h-2.5 w-2.5 fill-[var(--accent)] text-[var(--accent)]" />
                        {item.imdbRating.toFixed(1)}
                      </span>
                    )}
                  </div>
                  <div className="card-overlay absolute inset-0 bg-black/35 flex items-end justify-end p-2.5">
                    <span className="card-overlay-pill h-8 w-8 rounded-full bg-[var(--ink-primary)] text-[var(--canvas)] flex items-center justify-center">
                      <Play className="h-3.5 w-3.5 fill-current translate-x-[0.5px]" />
                    </span>
                  </div>
                </div>
                <div className="px-3 py-2.5 space-y-0.5 min-w-0">
                  <div className="flex items-baseline justify-between gap-2">
                    <p className="text-[13px] font-medium text-[var(--ink-primary)] truncate">
                      {item.title}
                    </p>
                    {item.year && (
                      <span className="tabular-nums text-[11px] text-[var(--ink-muted)] shrink-0">
                        {item.year.slice(0, 4)}
                      </span>
                    )}
                  </div>
                  {item.reasons.length > 0 && (
                    <p className="text-[12px] text-[var(--ink-secondary)] truncate">
                      {item.reasons.slice(0, 2).join(" · ")}
                    </p>
                  )}
                </div>
              </button>
              <button
                type="button"
                title="Not for me"
                aria-label={`Hide ${item.title}`}
                onClick={() => handleDismiss(item)}
                className="card-overlay absolute top-2 right-2 h-6 w-6 rounded-full bg-[var(--canvas)]/90 text-[var(--ink-secondary)] hover:text-white flex items-center justify-center cursor-pointer"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            </div>
          ))}
        </div>
      ) : (
        /* Native More Like This — shown by default until user clicks Done */
        detail.suggest.length > 0 && (
          <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-6 gap-3">
            {detail.suggest.slice(0, 12).map((s) => {
              const isAnimeCard = s.ott === "anime";
              return (
                <button
                  key={s.id}
                  type="button"
                  aria-label={s.title || "Open recommendation"}
                  onMouseEnter={() => api.prefetchTitle(s.ott, s.id)}
                  onClick={() => onOpenTitle(s.ott, s.id)}
                  className={`card-tile btn-press relative ${
                    isAnimeCard ? "aspect-[2/3]" : "aspect-video"
                  } rounded-xl overflow-hidden bg-[var(--surface-1)] border border-[var(--hairline)] cursor-pointer`}
                >
                  <MediaImage
                    proxyBaseUrl={proxyBaseUrl}
                    src={s.poster}
                    fallbackLabel={s.title}
                    className={isAnimeCard ? "object-top" : undefined}
                  />
                  {isAnimeCard && s.title && (
                    <div className="pointer-events-none absolute inset-x-0 bottom-0 bg-gradient-to-t from-[var(--canvas)]/95 via-[var(--canvas)]/65 to-transparent px-2.5 pt-7 pb-2 text-left">
                      <p className="text-[12px] font-medium leading-snug text-[var(--ink-primary)] line-clamp-2">
                        {s.title}
                      </p>
                    </div>
                  )}
                  <div className="card-overlay absolute inset-0 bg-black/30 flex items-end justify-end p-2">
                    <span className="card-overlay-pill h-7 w-7 rounded-full bg-[var(--ink-primary)] text-[var(--canvas)] flex items-center justify-center">
                      <Play className="h-3 w-3 fill-current translate-x-[0.5px]" />
                    </span>
                  </div>
                </button>
              );
            })}
          </div>
        )
      )}
    </section>
  );
}
