import { DEFAULT_CONCURRENT_DOWNLOADS, MAX_CONCURRENT_DOWNLOADS } from "@mirror/client";
import { useEffect, useId, useRef, useState } from "react";
import {
  Cast,
  Check,
  ChevronDown,
  Copy,
  Download,
  ExternalLink,
  FolderOpen,
  KeyRound,
  Loader2,
  RefreshCw,
  RotateCw,
  Terminal,
  Trash2,
} from "lucide-react";
import {
  DEFAULT_ANIME_PROVIDER_OPTIONS,
  DEFAULT_API_CONFIG,
  normalizeApiConfig,
  patchAnimePreferencesInSettings,
  providersToOptions,
  resolveAnimePreferences,
  useLibraryStore,
  type AnimeAudioEdition,
  type AnimeProviderInfo,
  type AnimeSkipMode,
} from "@mirror/client";
import { MalImportSection } from "@mirror/ui";
import { api, formatBytes } from "../api";
import type {
  ApiConfig,
  AppSettings,
  CacheStats,
  DepInstallProgress,
  DependencyStatus,
  InstalledUpdate,
  SavedTvDevice,
  SemanticModelStatus,
  TasteStats,
  TokenStatus,
  UpdateDownloadProgress,
  UpdateInfo,
} from "../types";
import { Select, SelectOption } from "./Select";
import { Avatar } from "../profiles/Avatar";
import { useViewer } from "../profiles/context";
import { quietButton } from "../profiles/ui";
import { DiscordSettings } from "./DiscordSettings";
import { MirrorLogo } from "./MirrorLogo";
import { subtitleHeightPercent, subtitleTextShadow } from "../subtitleStyle";
import { getManualUpdateOpenLabel } from "./UpdateBanners";

const CONCURRENT_DOWNLOAD_OPTIONS = Array.from({ length: MAX_CONCURRENT_DOWNLOADS }, (_, i) => ({
  value: String(i + 1),
  label: String(i + 1),
}));

const DOWNLOAD_AUDIO_OPTIONS = [
  { value: "all", label: "All languages" },
  { value: "preferred", label: "Preferred audio only" },
];

interface SettingsViewProps {
  currentVersion: string;
  settings: AppSettings;
  cacheStats: CacheStats;
  tokenStatus: TokenStatus;
  zoom: number;
  mpvAvailable: boolean;
  ffmpegAvailable: boolean;
  embeddedCodecsReady: boolean;
  dependencies: DependencyStatus | null;
  depProgress: DepInstallProgress | null;
  updateInfo: UpdateInfo | null;
  checkingUpdate: boolean;
  updateProgress: UpdateDownloadProgress | null;
  installedUpdate: InstalledUpdate | null;
  restartingForUpdate: boolean;
  updateError: string | null;
  activeTv: SavedTvDevice | null;
  tvReachable: boolean;
  savedTvCount: number;
  isMac?: boolean;
  isWindowFullscreen?: boolean;
  onOpenTvRemote: () => void;
  onCheckUpdates: () => void;
  onDownloadUpdate: () => void;
  onRestartForUpdate: () => void;
  onOpenUpdate: (openFolder?: boolean) => void;
  onRecheckDeps: () => void;
  onInstallFfmpeg: () => Promise<void> | void;
  onInstallMpv: () => void;
  onChangeZoom: (next: number) => void;
  onOpenOtp: () => void;
  onUpdateSettings: (next: AppSettings) => void;
  onClearCaches: () => void;
  onToast: (msg: string) => void;
}

type SectionId =
  | "playback"
  | "audio"
  | "anime"
  | "downloads"
  | "tv"
  | "updates"
  | "advanced";

const NAV_SECTIONS: { id: SectionId; label: string }[] = [
  { id: "playback", label: "Playback" },
  { id: "audio", label: "Audio & subtitles" },
  { id: "anime", label: "Anime" },
  { id: "downloads", label: "Downloads" },
  { id: "tv", label: "TV" },
  { id: "updates", label: "Updates" },
  { id: "advanced", label: "Advanced" },
];

const SUB_COLORS = [
  { hex: "#ffffff", label: "White" },
  { hex: "#f4cf7e", label: "Warm cream" },
  { hex: "#e5a93b", label: "Amber" },
  { hex: "#93c5fd", label: "Soft blue" },
];

const AUDIO_LANG_OPTIONS: SelectOption[] = [
  { value: "en", label: "English", hint: "en" },
  { value: "hi", label: "Hindi", hint: "hi" },
  { value: "ta", label: "Tamil", hint: "ta" },
  { value: "te", label: "Telugu", hint: "te" },
  { value: "ml", label: "Malayalam", hint: "ml" },
  { value: "kn", label: "Kannada", hint: "kn" },
  { value: "bn", label: "Bengali", hint: "bn" },
  { value: "ja", label: "Japanese", hint: "ja" },
  { value: "ko", label: "Korean", hint: "ko" },
];

const SUB_LANG_OPTIONS: SelectOption[] = [
  { value: "off", label: "Off" },
  { value: "en", label: "English", hint: "en" },
  { value: "hi", label: "Hindi", hint: "hi" },
  { value: "ta", label: "Tamil", hint: "ta" },
  { value: "te", label: "Telugu", hint: "te" },
  { value: "es", label: "Spanish", hint: "es" },
  { value: "fr", label: "French", hint: "fr" },
];

const SKIP_MODE_OPTIONS: readonly [AnimeSkipMode, string][] = [
  ["manual", "Button"],
  ["auto", "Automatic"],
  ["off", "Off"],
];

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);

function prefersReducedMotion(): boolean {
  if (typeof window === "undefined" || typeof window.matchMedia !== "function") return false;
  return window.matchMedia("(prefers-reduced-motion: reduce)").matches;
}

function buildShortcuts(isMac: boolean): [string, string][] {
  const mod = isMac ? "⌘" : "Ctrl ";
  return [
    [`${mod}K / /`, "Quick search"],
    [`${mod}T`, "Play on TV"],
    [`${mod}B`, "Toggle sidebar"],
    [`${mod},`, "Settings"],
    ...(isMac
      ? ([
          ["⌘W", "Hide window"],
          ["⌘Q", "Quit Mirror"],
          ["⌃⌘F", "Enter full screen"],
        ] as [string, string][])
      : []),
    [`${mod}+ / -`, "Zoom in / out"],
    [`${mod}0`, "Reset zoom"],
    ["1 / 2 / 3 / 4", "Switch platform"],
    ["Space / K", "Play or pause"],
    ["← / →", "Seek ±10s"],
    ["J / L", "Seek ±15s"],
    ["0 – 9", "Jump 0% – 90%"],
    [", / .", "Frame step (paused)"],
    ["↑ / ↓", "Volume ±5%"],
    ["M", "Mute / unmute"],
    ["F", "Fullscreen"],
    ["P", isMac ? "Picture-in-Picture" : "Mini-player"],
    ["C", "Toggle subtitles"],
    ["[ / ]", "Playback speed"],
    ["S", "Skip intro / outro"],
    ["Shift + N", "Next episode"],
    ["Esc", "Close / exit player"],
  ];
}

function ProfileCard() {
  const { active, switchProfile, editProfile } = useViewer();
  if (!active) return null;
  return (
    <section
      aria-label="Profile"
      className="flex flex-wrap items-center gap-3 rounded-xl border border-[var(--hairline)] bg-[var(--surface-1)] p-4"
    >
      <Avatar id={active.avatarId} name={active.name} className="h-11 w-11 rounded-xl" />
      <div className="min-w-0 flex-1">
        <p className="truncate text-[14px] font-medium text-[var(--ink-primary)]">{active.name}</p>
        <p className="text-[12px] text-[var(--ink-muted)]">
          Playback, audio and Discord choices here belong to this profile
        </p>
      </div>
      <button type="button" onClick={editProfile} className={quietButton}>
        Edit profile
      </button>
      <button type="button" onClick={switchProfile} className={quietButton}>
        Switch profile
      </button>
    </section>
  );
}

export function SettingsView({
  currentVersion,
  settings,
  cacheStats,
  tokenStatus,
  zoom,
  mpvAvailable,
  ffmpegAvailable,
  embeddedCodecsReady,
  dependencies,
  depProgress,
  updateInfo,
  checkingUpdate,
  updateProgress,
  installedUpdate,
  restartingForUpdate,
  updateError,
  activeTv,
  tvReachable,
  savedTvCount,
  isMac: isMacProp,
  isWindowFullscreen = false,
  onOpenTvRemote,
  onCheckUpdates,
  onDownloadUpdate,
  onRestartForUpdate,
  onOpenUpdate,
  onRecheckDeps,
  onInstallFfmpeg,
  onInstallMpv,
  onChangeZoom,
  onOpenOtp,
  onUpdateSettings,
  onClearCaches,
  onToast,
}: SettingsViewProps) {
  const scrollContainerRef = useRef<HTMLDivElement | null>(null);
  const { active } = useViewer();
  const scrollLockRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [activeSection, setActiveSection] = useState<SectionId>("playback");
  const [advancedOpen, setAdvancedOpen] = useState(false);

  const [tmdbInput, setTmdbInput] = useState(settings.tmdbApiKey);
  const [dlDirInput, setDlDirInput] = useState(settings.downloadDir);
  const [apiDraft, setApiDraft] = useState<ApiConfig>(() =>
    normalizeApiConfig(settings.apiConfig),
  );
  const [subDraft, setSubDraft] = useState(settings.subtitleStyle);
  const subSaveTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [tasteStats, setTasteStats] = useState<TasteStats | null>(null);
  const [modelStatus, setModelStatus] = useState<SemanticModelStatus | null>(null);
  const [downloadingModel, setDownloadingModel] = useState(false);
  const [confirmClearTaste, setConfirmClearTaste] = useState(false);
  const [launchingTerminal, setLaunchingTerminal] = useState(false);
  const terminalTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [copiedBrewCmd, setCopiedBrewCmd] = useState(false);
  const copiedBrewTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [animeProviders, setAnimeProviders] = useState<AnimeProviderInfo[]>([]);

  const advancedPanelId = useId();
  const animePrefs = resolveAnimePreferences(settings);
  const isMac =
    isMacProp ?? (dependencies?.platform === "macos" || (!dependencies && IS_MAC));
  const shortcuts = buildShortcuts(isMac);

  const normalizedSavedApi = normalizeApiConfig(settings.apiConfig);
  const normalizedDraftApi = normalizeApiConfig(apiDraft);
  const dlDirDirty = (dlDirInput.trim() || settings.downloadDir) !== settings.downloadDir;
  const tmdbDirty = tmdbInput.trim() !== settings.tmdbApiKey.trim();
  const apiDirty =
    normalizedDraftApi.baseUrl !== normalizedSavedApi.baseUrl ||
    normalizedDraftApi.streamReferer !== normalizedSavedApi.streamReferer ||
    normalizedDraftApi.requestedWith !== normalizedSavedApi.requestedWith ||
    normalizedDraftApi.userAgent !== normalizedSavedApi.userAgent;

  const scrollToSection = (id: SectionId) => {
    setActiveSection(id);
    if (id === "advanced") setAdvancedOpen(true);
    if (scrollLockRef.current) clearTimeout(scrollLockRef.current);
    scrollLockRef.current = setTimeout(() => {
      scrollLockRef.current = null;
    }, 600);
    const el = document.getElementById(`settings-${id}`);
    const root = scrollContainerRef.current;
    if (!root || !el) return;
    const inset = window.matchMedia("(min-width: 1024px)").matches ? 96 : 144;
    const scroll = () => root.scrollTo({
      top: root.scrollTop + el.getBoundingClientRect().top - root.getBoundingClientRect().top - inset,
      behavior: prefersReducedMotion() ? "auto" : "smooth",
    });
    // Wait for the disclosure to contribute its height before computing the scroll limit.
    if (id === "advanced" && !advancedOpen && !prefersReducedMotion()) {
      el.addEventListener("transitionend", scroll, { once: true });
    } else {
      requestAnimationFrame(scroll);
    }
  };

  useEffect(() => {
    const root = scrollContainerRef.current;
    if (!root || typeof IntersectionObserver === "undefined") return;
    const elements = NAV_SECTIONS.map((s) => document.getElementById(`settings-${s.id}`)).filter(
      (el): el is HTMLElement => Boolean(el),
    );
    if (elements.length === 0) return;

    const observer = new IntersectionObserver(
      (entries) => {
        if (scrollLockRef.current) return;
        const visible = entries
          .filter((entry) => entry.isIntersecting)
          .sort((a, b) => a.boundingClientRect.top - b.boundingClientRect.top);
        if (visible[0]?.target?.id) {
          const next = visible[0].target.id.replace(/^settings-/, "") as SectionId;
          setActiveSection(next);
        }
      },
      {
        root,
        rootMargin: "-15% 0px -65% 0px",
        threshold: 0,
      },
    );

    elements.forEach((el) => observer.observe(el));
    return () => observer.disconnect();
  }, []);

  const handleRunFfmpegInTerminal = async () => {
    if (launchingTerminal) return;
    setLaunchingTerminal(true);
    try {
      await onInstallFfmpeg();
    } finally {
      if (terminalTimerRef.current) clearTimeout(terminalTimerRef.current);
      terminalTimerRef.current = setTimeout(() => {
        terminalTimerRef.current = null;
        setLaunchingTerminal(false);
      }, 900);
    }
  };

  const handleCopyBrewFfmpeg = async () => {
    const cmd = "brew install ffmpeg";
    try {
      await navigator.clipboard.writeText(cmd);
      setCopiedBrewCmd(true);
      onToast("Copied: brew install ffmpeg");
      if (copiedBrewTimerRef.current) clearTimeout(copiedBrewTimerRef.current);
      copiedBrewTimerRef.current = setTimeout(() => {
        copiedBrewTimerRef.current = null;
        setCopiedBrewCmd(false);
      }, 1800);
    } catch {
      onToast("Copy `brew install ffmpeg` and run it in Terminal");
    }
  };

  useEffect(() => {
    setTmdbInput(settings.tmdbApiKey);
  }, [settings.tmdbApiKey]);

  useEffect(() => {
    setDlDirInput(settings.downloadDir);
  }, [settings.downloadDir]);

  useEffect(() => {
    setApiDraft(normalizeApiConfig(settings.apiConfig));
  }, [settings.apiConfig]);

  useEffect(() => {
    setSubDraft(settings.subtitleStyle);
  }, [settings.subtitleStyle]);

  useEffect(() => {
    return () => {
      if (subSaveTimerRef.current) clearTimeout(subSaveTimerRef.current);
      if (copiedBrewTimerRef.current) clearTimeout(copiedBrewTimerRef.current);
      if (terminalTimerRef.current) clearTimeout(terminalTimerRef.current);
      if (scrollLockRef.current) clearTimeout(scrollLockRef.current);
    };
  }, []);

  useEffect(() => {
    let active = true;
    api
      .listAnimeProviders()
      .then((list) => {
        if (active && Array.isArray(list)) setAnimeProviders(list);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (!settings.smartRecommendations) return;
    api.getTasteStats().then(setTasteStats).catch(() => {});
    api.getSemanticModelStatus().then(setModelStatus).catch(() => {});
  }, [settings.smartRecommendations]);

  const handleClearTaste = async () => {
    setConfirmClearTaste(false);
    try {
      const next = await api.clearTasteHistory();
      setTasteStats(next);
      onToast("Taste history cleared");
    } catch (e) {
      onToast(`Couldn't clear taste history: ${e}`);
    }
  };

  const handleDownloadModel = async () => {
    setDownloadingModel(true);
    try {
      const st = await api.downloadSemanticModel();
      setModelStatus(st);
      onToast("Local model ready");
    } catch (e) {
      onToast(`Model download failed: ${e}`);
    } finally {
      setDownloadingModel(false);
    }
  };

  const patch = (partial: Partial<AppSettings>) => {
    onUpdateSettings({ ...settings, ...partial });
  };

  const patchAnime = (partial: {
    audioEdition?: AnimeAudioEdition;
    provider?: string;
    skipIntroMode?: AnimeSkipMode;
    skipOutroMode?: AnimeSkipMode;
  }) => {
    const nextBase: AppSettings =
      partial.skipIntroMode !== undefined
        ? { ...settings, skipIntro: partial.skipIntroMode !== "off" }
        : settings;
    onUpdateSettings(patchAnimePreferencesInSettings(nextBase, partial));
  };

  const animeProviderOptions: SelectOption[] =
    animeProviders.length > 0
      ? providersToOptions(animeProviders).map((o) => ({
          value: o.id,
          label: o.label,
          hint: o.note,
        }))
      : DEFAULT_ANIME_PROVIDER_OPTIONS.map((o) => ({
          value: o.id,
          label: o.label,
          hint: o.note,
        }));

  const patchSubStyle = (partial: Partial<AppSettings["subtitleStyle"]>, debounce = false) => {
    const nextSub = { ...subDraft, ...partial };
    setSubDraft(nextSub);
    if (subSaveTimerRef.current) {
      clearTimeout(subSaveTimerRef.current);
      subSaveTimerRef.current = null;
    }
    if (debounce) {
      subSaveTimerRef.current = setTimeout(() => {
        subSaveTimerRef.current = null;
        onUpdateSettings({
          ...settings,
          subtitleStyle: nextSub,
        });
      }, 200);
    } else {
      onUpdateSettings({
        ...settings,
        subtitleStyle: nextSub,
      });
    }
  };

  const verificationLabel = tokenStatus.hasToken ? "Verified" : "Verification needed";
  const verificationDetail = tokenStatus.hasToken
    ? tokenStatus.ageHours != null && Number.isFinite(tokenStatus.ageHours)
      ? `Verified · ${Math.floor(tokenStatus.ageHours)}h ago`
      : "Verified"
    : "Verification needed to unlock streams";

  return (
    <div ref={scrollContainerRef} className="h-full overflow-y-auto">
      <div
        data-tauri-drag-region={isMac && !isWindowFullscreen ? true : undefined}
        className="sticky top-0 z-20 bg-[var(--canvas)] border-b border-[var(--hairline)] px-6 sm:px-8 pt-6 pb-4 flex items-center justify-between gap-4"
      >
        <div className="flex items-center gap-3 min-w-0">
          <h1 className="font-display text-[22px] font-semibold text-[var(--ink-primary)]">
            Settings
          </h1>
          <span className="inline-flex items-center gap-1.5 px-2 py-0.5 rounded-md bg-white/[0.05] border border-[var(--hairline)] tabular-nums text-[12px] text-[var(--ink-secondary)] shrink-0">
            <MirrorLogo size={14} />
            <span>v{currentVersion}</span>
          </span>
        </div>
        <span className="tabular-nums text-[12px] text-[var(--ink-muted)] shrink-0">
          Zoom {Math.round(zoom * 100)}%
        </span>
      </div>

      {/* Narrow-window horizontal section rail */}
      <nav
        aria-label="Settings sections"
        className="lg:hidden sticky top-[73px] z-10 bg-[var(--canvas)] border-b border-[var(--hairline)] px-6 py-2 flex items-center gap-1.5 overflow-x-auto no-scrollbar"
      >
        {NAV_SECTIONS.map((sec) => {
          const active = activeSection === sec.id;
          return (
            <button
              key={sec.id}
              type="button"
              aria-current={active ? "location" : undefined}
              onClick={() => scrollToSection(sec.id)}
              className={`btn-press h-8 px-3 rounded-lg text-[13px] font-medium whitespace-nowrap shrink-0 cursor-pointer transition-colors motion-reduce:transition-none ${
                active
                  ? "bg-white/[0.1] text-[var(--ink-primary)]"
                  : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-white/[0.04]"
              }`}
            >
              {sec.label}
            </button>
          );
        })}
      </nav>

      <div className="mx-auto w-full max-w-[1060px] px-6 sm:px-8 pt-6 pb-20 flex items-start gap-10">
        {/* Desktop sticky vertical section rail */}
        <nav
          aria-label="Settings sections"
          className="hidden lg:flex flex-col gap-0.5 w-44 shrink-0 sticky top-[96px]"
        >
          {NAV_SECTIONS.map((sec) => {
            const active = activeSection === sec.id;
            return (
              <button
                key={sec.id}
                type="button"
                aria-current={active ? "location" : undefined}
                onClick={() => scrollToSection(sec.id)}
                className={`w-full text-left h-9 px-3 rounded-lg text-[13px] font-medium transition-colors duration-150 motion-reduce:transition-none cursor-pointer flex items-center justify-between gap-2 ${
                  active
                    ? "bg-white/[0.08] text-[var(--ink-primary)]"
                    : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-white/[0.04]"
                }`}
              >
                <span className="truncate">{sec.label}</span>
                {sec.id === "updates" && updateInfo?.updateAvailable && (
                  <span
                    className="h-1.5 w-1.5 rounded-full bg-[var(--accent)] shrink-0"
                    aria-label="Update available"
                  />
                )}
                {sec.id === "playback" && !tokenStatus.hasToken && (
                  <span
                    className="h-1.5 w-1.5 rounded-full bg-[var(--accent)] shrink-0"
                    aria-label="Verification needed"
                  />
                )}
              </button>
            );
          })}
        </nav>

        {/* Single focused reading column */}
        <div className="flex-1 min-w-0 max-w-[740px] space-y-8">
          {/* 1. Playback */}
          <ProfileCard />

          <section id="settings-playback" className="scroll-mt-28 space-y-2.5">
            <h2 className="text-[17px] font-semibold tracking-[-0.015em] text-[var(--ink-primary)]">
              Playback
            </h2>
            <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] divide-y divide-[var(--hairline)]">
              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Player engine
                  </div>
                  {!embeddedCodecsReady ? (
                    <div className="text-[12px] text-[var(--accent)]">
                      Built-in video support is missing; using mpv instead
                    </div>
                  ) : !mpvAvailable ? (
                    <div className="text-[12px] text-[var(--ink-muted)]">
                      Install mpv to play videos in an external window
                    </div>
                  ) : null}
                </div>
                <div
                  role="group"
                  aria-label="Player engine"
                  className="inline-flex p-0.5 rounded-lg bg-[var(--surface-inset)] border border-[var(--hairline)] shrink-0"
                >
                  {(
                    [
                      ["embedded", "Embedded"],
                      ["mpv", "mpv"],
                    ] as const
                  ).map(([val, label]) => (
                    <button
                      key={val}
                      type="button"
                      aria-pressed={settings.playerEngine === val}
                      disabled={val === "mpv" && !mpvAvailable}
                      onClick={() => patch({ playerEngine: val })}
                      className={`btn-press h-7.5 px-3 rounded-md text-[12px] font-medium cursor-pointer transition-colors motion-reduce:transition-none disabled:opacity-35 disabled:cursor-not-allowed ${
                        settings.playerEngine === val
                          ? "bg-[var(--ink-primary)] text-[var(--canvas)]"
                          : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                      }`}
                    >
                      {label}
                    </button>
                  ))}
                </div>
              </div>

              <ToggleRow
                label="Hardware video decoding"
                note="Smoother video in mpv, using your graphics card"
                checked={settings.hwAccel}
                onChange={(v) => patch({ hwAccel: v })}
              />

              <ToggleRow
                label="Auto-play next episode"
                note="Plays the next episode after 10 seconds"
                checked={settings.autoNext}
                onChange={(v) => patch({ autoNext: v })}
              />

              {/* Unified Skip intro (D15: applies to movies, shows, and anime) */}
              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Skip intro
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">
                    Applies to movies, shows, and anime
                  </div>
                </div>
                <div
                  role="group"
                  aria-label="Skip intro"
                  className="inline-flex p-0.5 rounded-lg bg-[var(--surface-inset)] border border-[var(--hairline)] shrink-0"
                >
                  {SKIP_MODE_OPTIONS.map(([mode, modeLabel]) => (
                    <button
                      key={mode}
                      type="button"
                      aria-pressed={animePrefs.skipIntroMode === mode}
                      onClick={() => patchAnime({ skipIntroMode: mode })}
                      className={`btn-press h-7.5 px-2.5 rounded-md text-[12px] font-medium cursor-pointer transition-colors motion-reduce:transition-none ${
                        animePrefs.skipIntroMode === mode
                          ? "bg-[var(--ink-primary)] text-[var(--canvas)]"
                          : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                      }`}
                    >
                      {modeLabel}
                    </button>
                  ))}
                </div>
              </div>

              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Skip outro
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">
                    Used when outro timestamps are available
                  </div>
                </div>
                <div
                  role="group"
                  aria-label="Skip outro"
                  className="inline-flex p-0.5 rounded-lg bg-[var(--surface-inset)] border border-[var(--hairline)] shrink-0"
                >
                  {SKIP_MODE_OPTIONS.map(([mode, modeLabel]) => (
                    <button
                      key={mode}
                      type="button"
                      aria-pressed={animePrefs.skipOutroMode === mode}
                      onClick={() => patchAnime({ skipOutroMode: mode })}
                      className={`btn-press h-7.5 px-2.5 rounded-md text-[12px] font-medium cursor-pointer transition-colors motion-reduce:transition-none ${
                        animePrefs.skipOutroMode === mode
                          ? "bg-[var(--ink-primary)] text-[var(--canvas)]"
                          : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                      }`}
                    >
                      {modeLabel}
                    </button>
                  ))}
                </div>
              </div>

              <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Interface zoom
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">
                    Shortcut: {isMac ? "⌘" : "Ctrl "}+ / - / 0
                  </div>
                </div>
                <div className="flex items-center gap-1.5 shrink-0">
                  <button
                    type="button"
                    onClick={() => onChangeZoom(zoom - 0.1)}
                    aria-label="Zoom out"
                    className="btn-press h-7.5 w-7.5 rounded-md bg-white/[0.06] hover:bg-white/[0.12] tabular-nums text-[14px] text-[var(--ink-primary)] cursor-pointer"
                  >
                    −
                  </button>
                  <button
                    type="button"
                    onClick={() => onChangeZoom(1)}
                    aria-label={`Reset zoom (current ${Math.round(zoom * 100)}%)`}
                    className="btn-press h-7.5 px-2.5 rounded-md bg-white/[0.04] hover:bg-white/[0.1] tabular-nums text-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] min-w-[54px] cursor-pointer"
                  >
                    {Math.round(zoom * 100)}%
                  </button>
                  <button
                    type="button"
                    onClick={() => onChangeZoom(zoom + 0.1)}
                    aria-label="Zoom in"
                    className="btn-press h-7.5 w-7.5 rounded-md bg-white/[0.06] hover:bg-white/[0.12] tabular-nums text-[14px] text-[var(--ink-primary)] cursor-pointer"
                  >
                    +
                  </button>
                </div>
              </div>

              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="flex items-center gap-2">
                    <span className="text-[14px] font-medium text-[var(--ink-primary)]">
                      Playback verification
                    </span>
                    <span
                      className={`px-2 py-0.5 rounded-md text-[11px] font-medium shrink-0 ${
                        tokenStatus.hasToken
                          ? "bg-emerald-500/15 text-emerald-300"
                          : "bg-amber-500/15 text-amber-300"
                      }`}
                    >
                      {verificationLabel}
                    </span>
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)] tabular-nums">
                    {verificationDetail}
                  </div>
                </div>
                <button
                  type="button"
                  onClick={onOpenOtp}
                  className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] text-[13px] font-medium text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer shrink-0"
                >
                  <KeyRound className="h-3.5 w-3.5 text-[var(--ink-secondary)]" aria-hidden="true" />
                  <span>{tokenStatus.hasToken ? "Verify again" : "Verify playback"}</span>
                </button>
              </div>
            </div>
          </section>

          {/* 2. Audio & subtitles */}
          <section id="settings-audio" className="scroll-mt-28 space-y-2.5">
            <h2 className="text-[17px] font-semibold tracking-[-0.015em] text-[var(--ink-primary)]">
              Audio &amp; subtitles
            </h2>
            <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] divide-y divide-[var(--hairline)] overflow-hidden">
              <div className="relative px-4 bg-[var(--surface-inset)] flex flex-col items-center h-[128px] overflow-hidden">
                <div
                  className="absolute px-3.5 py-1.5 rounded-lg text-center leading-[1.38]"
                  style={{
                    bottom: `${subtitleHeightPercent(subDraft)}%`,
                    transform: `translate3d(0, ${subtitleHeightPercent(subDraft)}%, 0)`,
                    fontSize: `${Math.round(subDraft.fontSize * 0.78)}px`,
                    color: subDraft.color,
                    backgroundColor: `rgba(8, 8, 10, ${subDraft.bgOpacity})`,
                    textShadow: subtitleTextShadow(subDraft),
                  }}
                >
                  Subtitle preview
                </div>
                <div className="absolute bottom-0 inset-x-0 h-[2px] bg-white/[0.08]" />
              </div>

              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Preferred audio language
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">Also used on your TV</div>
                </div>
                <Select
                  ariaLabel="Preferred audio language"
                  value={settings.defaultAudioLang}
                  options={AUDIO_LANG_OPTIONS}
                  onChange={(val) =>
                    patch({
                      defaultAudioLang: val,
                      ...(settings.downloadAudioLangs?.length ? { downloadAudioLangs: [val] } : {}),
                    })
                  }
                  minWidth={154}
                />
              </div>

              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Preferred subtitle language
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">Also used on your TV</div>
                </div>
                <Select
                  ariaLabel="Preferred subtitle language"
                  value={settings.defaultSubLang}
                  options={SUB_LANG_OPTIONS}
                  onChange={(val) => patch({ defaultSubLang: val })}
                  minWidth={154}
                />
              </div>

              <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                  Subtitle color
                </div>
                <div className="flex items-center gap-2.5">
                  {SUB_COLORS.map((c) => {
                    const selected = subDraft.color.toLowerCase() === c.hex;
                    return (
                      <button
                        key={c.hex}
                        type="button"
                        title={c.label}
                        aria-label={`Subtitle color: ${c.label}`}
                        aria-pressed={selected}
                        onClick={() => patchSubStyle({ color: c.hex })}
                        className={`h-5.5 w-5.5 rounded-full cursor-pointer transition-transform duration-150 motion-reduce:transition-none ${
                          selected
                            ? "ring-2 ring-[var(--ink-primary)] ring-offset-2 ring-offset-[var(--surface-1)] scale-105"
                            : "ring-1 ring-white/25 hover:scale-105"
                        }`}
                        style={{ backgroundColor: c.hex }}
                      />
                    );
                  })}
                </div>
              </div>

              <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                  Subtitle size
                </div>
                <div className="flex items-center gap-3 shrink-0">
                  <input
                    type="range"
                    aria-label="Subtitle size"
                    min={16}
                    max={40}
                    step={2}
                    value={subDraft.fontSize}
                    onChange={(e) =>
                      patchSubStyle({ fontSize: Number(e.target.value) }, true)
                    }
                    className="player-range w-32 sm:w-36"
                  />
                  <span className="tabular-nums text-[12px] text-[var(--ink-secondary)] w-11 text-right">
                    {subDraft.fontSize}px
                  </span>
                </div>
              </div>

              <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                  Subtitle background
                </div>
                <div className="flex items-center gap-3 shrink-0">
                  <input
                    type="range"
                    aria-label="Subtitle background opacity"
                    min={0}
                    max={1}
                    step={0.05}
                    value={subDraft.bgOpacity}
                    onChange={(e) =>
                      patchSubStyle({ bgOpacity: Number(e.target.value) }, true)
                    }
                    className="player-range w-32 sm:w-36"
                  />
                  <span className="tabular-nums text-[12px] text-[var(--ink-secondary)] w-11 text-right">
                    {Math.round(subDraft.bgOpacity * 100)}%
                  </span>
                </div>
              </div>

              <ToggleRow
                label="Subtitle shadow"
                checked={subDraft.shadow !== false}
                onChange={(shadow) => patchSubStyle({ shadow })}
              />

              <ToggleRow
                label="Subtitle outline"
                checked={Boolean(subDraft.outline)}
                onChange={(outline) => patchSubStyle({ outline })}
              />

              <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Subtitle position
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">
                    From the bottom edge to the top. Lifts when controls are open
                  </div>
                </div>
                <div className="flex items-center gap-3 shrink-0">
                  <input
                    type="range"
                    aria-label="Subtitle position"
                    aria-valuetext={`${subtitleHeightPercent(subDraft)}% up`}
                    min={0}
                    max={100}
                    step={1}
                    value={subtitleHeightPercent(subDraft)}
                    onChange={(e) =>
                      patchSubStyle({ heightPercent: Number(e.target.value) }, true)
                    }
                    className="player-range w-32 sm:w-36"
                  />
                  <span className="tabular-nums text-[12px] text-[var(--ink-secondary)] w-11 text-right">
                    {subtitleHeightPercent(subDraft)}%
                  </span>
                </div>
              </div>
            </div>
          </section>

          {/* 3. Anime */}
          <section id="settings-anime" className="scroll-mt-28 space-y-2.5">
            <h2 className="text-[17px] font-semibold tracking-[-0.015em] text-[var(--ink-primary)]">
              Anime
            </h2>
            <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] divide-y divide-[var(--hairline)]">
              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Default audio
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">
                    Used when an anime has no watch history yet
                  </div>
                </div>
                <div
                  role="group"
                  aria-label="Default anime audio"
                  className="inline-flex p-0.5 rounded-lg bg-[var(--surface-inset)] border border-[var(--hairline)] shrink-0"
                >
                  {(
                    [
                      ["sub", "Subtitled"],
                      ["dub", "English dub"],
                    ] as const
                  ).map(([val, label]) => (
                    <button
                      key={val}
                      type="button"
                      aria-pressed={animePrefs.audioEdition === val}
                      onClick={() => patchAnime({ audioEdition: val })}
                      className={`btn-press h-7.5 px-3 rounded-md text-[12px] font-medium cursor-pointer transition-colors motion-reduce:transition-none ${
                        animePrefs.audioEdition === val
                          ? "bg-[var(--ink-primary)] text-[var(--canvas)]"
                          : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                      }`}
                    >
                      {label}
                    </button>
                  ))}
                </div>
              </div>

              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Stream source
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">
                    Picks the fastest source that works
                  </div>
                </div>
                <Select
                  ariaLabel="Preferred anime stream source"
                  value={animePrefs.provider}
                  options={animeProviderOptions}
                  onChange={(val) => patchAnime({ provider: val })}
                  minWidth={176}
                />
              </div>

              {active && (
                <p className="text-[12px] text-[var(--ink-muted)]">
                  Imported titles go to {active.name}’s watchlist.
                </p>
              )}
              <MalImportSection
                api={api}
                variant="desktop"
                onWatchlistUpdated={() => useLibraryStore.getState().refreshLibrary(api)}
                onToast={onToast}
              />
            </div>
          </section>

          {/* 4. Downloads */}
          <section id="settings-downloads" className="scroll-mt-28 space-y-2.5">
            <h2 className="text-[17px] font-semibold tracking-[-0.015em] text-[var(--ink-primary)]">
              Downloads
            </h2>
            <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] divide-y divide-[var(--hairline)]">
              <div className="p-4 space-y-2.5">
                <div className="flex items-center justify-between gap-3">
                  <label
                    htmlFor="download-folder"
                    className="text-[14px] font-medium text-[var(--ink-primary)]"
                  >
                    Download folder
                  </label>
                  <span
                    className={`text-[11px] font-medium px-2 py-0.5 rounded-md inline-flex items-center gap-1 shrink-0 ${
                      ffmpegAvailable
                        ? "bg-emerald-500/15 text-emerald-300"
                        : "bg-amber-500/15 text-amber-300"
                    }`}
                  >
                    {ffmpegAvailable && <Check className="h-3 w-3" aria-hidden="true" />}
                    <span>{ffmpegAvailable ? "Ready" : "Needs ffmpeg"}</span>
                  </span>
                </div>
                <div className="flex flex-col sm:flex-row sm:items-center gap-2">
                  <input
                    id="download-folder"
                    name="downloadDir"
                    type="text"
                    autoComplete="off"
                    spellCheck={false}
                    value={dlDirInput}
                    onChange={(e) => setDlDirInput(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === "Enter" && dlDirDirty) {
                        patch({ downloadDir: dlDirInput.trim() || settings.downloadDir });
                        onToast("Download folder saved");
                      }
                    }}
                    className="input-shell flex-1 min-w-0 h-9.5 px-3 rounded-lg text-[13px] font-mono-num text-[var(--ink-primary)] outline-none"
                  />
                  <button
                    type="button"
                    disabled={!dlDirDirty}
                    onClick={() => {
                      patch({ downloadDir: dlDirInput.trim() || settings.downloadDir });
                      onToast("Download folder saved");
                    }}
                    className={`btn-press h-9.5 px-4 rounded-lg text-[13px] font-semibold transition-colors motion-reduce:transition-none shrink-0 ${
                      dlDirDirty
                        ? "bg-[var(--ink-primary)] hover:opacity-90 text-[var(--canvas)] cursor-pointer"
                        : "bg-white/[0.06] text-[var(--ink-muted)] cursor-not-allowed"
                    }`}
                  >
                    Save
                  </button>
                </div>
              </div>

              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Downloads at once
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">
                    They share your connection, so more isn&apos;t always faster
                  </div>
                </div>
                <Select
                  ariaLabel="Downloads at once"
                  value={String(settings.maxConcurrentDownloads ?? DEFAULT_CONCURRENT_DOWNLOADS)}
                  options={CONCURRENT_DOWNLOAD_OPTIONS}
                  onChange={(val) => patch({ maxConcurrentDownloads: Number(val) })}
                  minWidth={96}
                />
              </div>

              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                    Audio to download
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">
                    You can change this for each download
                  </div>
                </div>
                <Select
                  ariaLabel="Audio to download"
                  value={settings.downloadAudioLangs?.length ? "preferred" : "all"}
                  options={DOWNLOAD_AUDIO_OPTIONS}
                  onChange={(val) =>
                    patch({
                      downloadAudioLangs: val === "preferred" ? [settings.defaultAudioLang] : [],
                    })
                  }
                  minWidth={172}
                />
              </div>

              {!ffmpegAvailable && (
                <div className="p-4 space-y-2.5 bg-[var(--surface-inset)]">
                  <div className="flex flex-wrap items-center justify-between gap-3">
                    <div className="min-w-0">
                      <div className="text-[13px] font-medium text-[var(--ink-primary)]">
                        Install download helper (ffmpeg)
                      </div>
                      <div className="text-[12px] text-[var(--ink-muted)]">
                        Needed to save episodes and movies as video files
                      </div>
                    </div>
                    {dependencies?.canAutoInstallFfmpeg && !isMac ? (
                      <button
                        type="button"
                        disabled={depProgress !== null}
                        onClick={onInstallFfmpeg}
                        className="btn-press h-8.5 px-3.5 rounded-lg bg-[var(--ink-primary)] hover:opacity-90 text-[var(--canvas)] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 shrink-0"
                      >
                        {depProgress?.tool === "ffmpeg" ? (
                          <Loader2 className="h-3.5 w-3.5 motion-safe:animate-spin" aria-hidden="true" />
                        ) : (
                          <Download className="h-3.5 w-3.5" aria-hidden="true" />
                        )}
                        <span>{depProgress?.tool === "ffmpeg" ? "Installing…" : "Install"}</span>
                      </button>
                    ) : null}
                  </div>

                  {depProgress?.tool === "ffmpeg" && (
                    <div className="space-y-1">
                      <div className="h-1 rounded-full bg-white/[0.08] overflow-hidden">
                        <div
                          className="h-full w-full bg-[var(--ink-primary)] origin-left transition-transform duration-200 ease-[var(--ease-out)] motion-reduce:transition-none"
                          style={{ transform: `scaleX(${Math.max(0.04, depProgress.progress / 100)})` }}
                        />
                      </div>
                      <p className="tabular-nums text-[11px] text-[var(--ink-muted)]">
                        {depProgress.stage} ({Math.round(depProgress.progress)}%)
                      </p>
                    </div>
                  )}

                  {isMac && (
                    <div className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 rounded-lg bg-[var(--surface-1)] border border-[var(--hairline)]">
                      <div className="flex items-center gap-2 min-w-0">
                        <Terminal className="h-3.5 w-3.5 text-[var(--ink-muted)] shrink-0" aria-hidden="true" />
                        <code className="font-mono-num text-[12px] text-[var(--ink-primary)] truncate select-all">
                          brew install ffmpeg
                        </code>
                      </div>
                      <div className="flex items-center gap-1.5 shrink-0">
                        {dependencies?.canAutoInstallFfmpeg && (
                          <button
                            type="button"
                            disabled={launchingTerminal}
                            onClick={handleRunFfmpegInTerminal}
                            className="btn-press h-7.5 px-2.5 rounded-md bg-[var(--ink-primary)] hover:opacity-90 text-[var(--canvas)] text-[12px] font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-60"
                          >
                            {launchingTerminal ? (
                              <Loader2 className="h-3 w-3 motion-safe:animate-spin" aria-hidden="true" />
                            ) : (
                              <Terminal className="h-3 w-3" aria-hidden="true" />
                            )}
                            <span>{launchingTerminal ? "Opening…" : "Run in Terminal"}</span>
                          </button>
                        )}
                        <button
                          type="button"
                          onClick={handleCopyBrewFfmpeg}
                          className="btn-press h-7.5 px-2.5 rounded-md bg-white/[0.08] hover:bg-white/[0.14] text-[var(--ink-primary)] text-[12px] font-medium inline-flex items-center gap-1 cursor-pointer"
                        >
                          {copiedBrewCmd ? (
                            <Check className="h-3 w-3 text-emerald-300" aria-hidden="true" />
                          ) : (
                            <Copy className="h-3 w-3" aria-hidden="true" />
                          )}
                          <span>{copiedBrewCmd ? "Copied" : "Copy"}</span>
                        </button>
                      </div>
                    </div>
                  )}
                </div>
              )}
            </div>
          </section>

          {/* 5. TV */}
          <section id="settings-tv" className="scroll-mt-28 space-y-2.5">
            <h2 className="text-[17px] font-semibold tracking-[-0.015em] text-[var(--ink-primary)]">
              TV
            </h2>
            <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] divide-y divide-[var(--hairline)]">
              <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[var(--ink-primary)]">Your TV</div>
                  <div className="text-[12px] text-[var(--ink-muted)] truncate tabular-nums">
                    {activeTv
                      ? `${activeTv.name} · ${tvReachable ? "Connected" : "Offline"}`
                      : savedTvCount > 0
                        ? `${savedTvCount} paired ${savedTvCount === 1 ? "TV" : "TVs"} saved`
                        : "No TV paired on your network"}
                  </div>
                </div>
                <button
                  type="button"
                  onClick={onOpenTvRemote}
                  className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.12] text-[13px] font-medium text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer shrink-0"
                >
                  <Cast className="h-3.5 w-3.5 text-[var(--accent)]" aria-hidden="true" />
                  <span>{activeTv ? "Open remote" : "Connect TV"}</span>
                </button>
              </div>
            </div>
          </section>

          {/* 6. Updates */}
          <section id="settings-updates" className="scroll-mt-28 space-y-2.5">
            <div className="flex items-center justify-between gap-3">
              <h2 className="text-[17px] font-semibold tracking-[-0.015em] text-[var(--ink-primary)]">
                Updates
              </h2>
              <button
                type="button"
                disabled={checkingUpdate}
                onClick={onCheckUpdates}
                className="text-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
              >
                <RefreshCw
                  className={`h-3.5 w-3.5 ${checkingUpdate ? "motion-safe:animate-spin" : ""}`}
                  aria-hidden="true"
                />
                <span>{checkingUpdate ? "Checking…" : "Check now"}</span>
              </button>
            </div>
            <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] divide-y divide-[var(--hairline)]">
              <ToggleRow
                label="Auto-check for updates"
                note="Checks automatically when Mirror starts"
                checked={settings.autoUpdate}
                onChange={(v) => patch({ autoUpdate: v })}
              />
              <div className="px-4 py-3.5 space-y-2.5">
                <div className="flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                  <div className="min-w-0">
                    <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                      {installedUpdate?.needsRestart
                        ? `Mirror v${installedUpdate.version} installed`
                        : updateInfo?.updateAvailable
                          ? `Mirror v${updateInfo.latestVersion} is ready`
                          : `Mirror v${currentVersion}`}
                    </div>
                    <div
                      className={`text-[12px] mt-0.5 tabular-nums ${
                        updateError
                          ? "text-rose-300 leading-relaxed break-words"
                          : installedUpdate
                            ? "text-[var(--ink-muted)] leading-relaxed break-words"
                            : "text-[var(--ink-muted)] truncate"
                      }`}
                    >
                      {updateError
                        ? updateError
                        : installedUpdate
                          ? installedUpdate.message
                          : updateProgress?.stage === "installing"
                            ? "Installing update…"
                            : updateInfo?.updateAvailable
                              ? updateInfo.canInstallInPlace
                                ? `${updateInfo.assetSize ? `${formatBytes(updateInfo.assetSize)} · ` : ""}Installs in the background`
                                : updateInfo.assetName
                                  ? `${updateInfo.assetName}${updateInfo.assetSize ? ` · ${formatBytes(updateInfo.assetSize)}` : ""}`
                                  : "Open release page to download"
                              : updateInfo
                                ? "You're up to date"
                                : "Updates come from GitHub Releases"}
                    </div>
                  </div>
                  {installedUpdate?.needsRestart ? (
                    <button
                      type="button"
                      disabled={restartingForUpdate}
                      onClick={onRestartForUpdate}
                      className="btn-press h-8.5 px-3.5 rounded-lg bg-[var(--ink-primary)] hover:opacity-90 text-[var(--canvas)] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-60 shrink-0"
                    >
                      {restartingForUpdate ? (
                        <Loader2 className="h-3.5 w-3.5 motion-safe:animate-spin" aria-hidden="true" />
                      ) : (
                        <RotateCw className="h-3.5 w-3.5" aria-hidden="true" />
                      )}
                      <span>{restartingForUpdate ? "Restarting…" : "Restart now"}</span>
                    </button>
                  ) : updateInfo?.updateAvailable ? (
                    <div className="flex flex-wrap items-center justify-end gap-2 shrink-0">
                      {installedUpdate && !installedUpdate.needsRestart ? (
                        <>
                          <button
                            type="button"
                            onClick={() => onOpenUpdate(false)}
                            className="btn-press h-8.5 px-3.5 rounded-lg bg-[var(--ink-primary)] hover:opacity-90 text-[var(--canvas)] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                          >
                            <Download className="h-3.5 w-3.5" aria-hidden="true" />
                            <span>{getManualUpdateOpenLabel(installedUpdate.filePath)}</span>
                          </button>
                          <button
                            type="button"
                            onClick={() => onOpenUpdate(true)}
                            className="btn-press h-8.5 px-2.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[var(--ink-primary)] text-[12px] inline-flex items-center cursor-pointer"
                            title="Open folder"
                            aria-label="Open update folder"
                          >
                            <FolderOpen className="h-3.5 w-3.5" aria-hidden="true" />
                          </button>
                          {updateInfo.assetUrl && (
                            <button
                              type="button"
                              disabled={updateProgress !== null}
                              onClick={onDownloadUpdate}
                              className="btn-press h-8.5 px-2.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[var(--ink-secondary)] text-[12px] font-medium inline-flex items-center gap-1 cursor-pointer disabled:opacity-50"
                              title="Re-download update file"
                            >
                              <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                              <span>Re-download</span>
                            </button>
                          )}
                        </>
                      ) : updateInfo.assetUrl ? (
                        <button
                          type="button"
                          disabled={updateProgress !== null}
                          onClick={onDownloadUpdate}
                          className="btn-press h-8.5 px-3.5 rounded-lg bg-[var(--ink-primary)] hover:opacity-90 text-[var(--canvas)] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                        >
                          {updateProgress ? (
                            <Loader2 className="h-3.5 w-3.5 motion-safe:animate-spin" aria-hidden="true" />
                          ) : (
                            <Download className="h-3.5 w-3.5" aria-hidden="true" />
                          )}
                          <span>
                            {updateProgress?.stage === "installing"
                              ? "Installing…"
                              : updateProgress
                                ? "Downloading…"
                                : updateInfo.canInstallInPlace
                                  ? "Install update"
                                  : "Download"}
                          </span>
                        </button>
                      ) : null}
                      <a
                        href={updateInfo.releaseUrl}
                        target="_blank"
                        rel="noreferrer"
                        onClick={(e) => {
                          e.preventDefault();
                          void api
                            .openExternalUrl(updateInfo.releaseUrl)
                            .catch((err) => onToast(`Couldn't open link: ${err}`));
                        }}
                        className="btn-press h-8.5 px-2.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[var(--ink-primary)] text-[12px] inline-flex items-center"
                        title="Open release page"
                        aria-label="Open release page"
                      >
                        <ExternalLink className="h-3.5 w-3.5" aria-hidden="true" />
                      </a>
                    </div>
                  ) : (
                    <button
                      type="button"
                      disabled={checkingUpdate}
                      onClick={onCheckUpdates}
                      className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[var(--ink-primary)] text-[12px] font-medium inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 shrink-0"
                    >
                      {checkingUpdate ? (
                        <Loader2 className="h-3.5 w-3.5 motion-safe:animate-spin" aria-hidden="true" />
                      ) : (
                        <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                      )}
                      <span>Check for updates</span>
                    </button>
                  )}
                </div>
                {updateProgress && (
                  <div className="space-y-1">
                    <div className="h-1 rounded-full bg-white/[0.08] overflow-hidden">
                      <div
                        className={`h-full w-full bg-[var(--ink-primary)] origin-left transition-transform duration-150 ease-[var(--ease-out)] motion-reduce:transition-none ${
                          updateProgress.stage === "installing" ? "motion-safe:animate-pulse" : ""
                        }`}
                        style={{
                          transform: `scaleX(${
                            updateProgress.stage === "installing"
                              ? 1
                              : Math.max(0.04, updateProgress.progress / 100)
                          })`,
                        }}
                      />
                    </div>
                    <p className="tabular-nums text-[11px] text-[var(--ink-muted)]">
                      {updateProgress.stage === "installing"
                        ? "Applying update…"
                        : `${formatBytes(updateProgress.downloadedBytes)}${
                            updateProgress.totalBytes
                              ? ` / ${formatBytes(updateProgress.totalBytes)} (${Math.round(updateProgress.progress)}%)`
                              : ""
                          }`}
                    </p>
                  </div>
                )}
              </div>
            </div>
          </section>

          {/* 7. Advanced (closed by default per A1 & D14) */}
          <section id="settings-advanced" className="scroll-mt-28 space-y-2.5">
            <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] overflow-hidden">
              <button
                type="button"
                aria-expanded={advancedOpen}
                aria-controls={advancedPanelId}
                onClick={() => setAdvancedOpen((prev) => !prev)}
                className="w-full px-4 py-4 flex items-center justify-between gap-4 hover:bg-white/[0.03] transition-colors duration-150 motion-reduce:transition-none cursor-pointer text-left"
              >
                <div className="min-w-0">
                  <div className="text-[17px] font-semibold tracking-[-0.015em] text-[var(--ink-primary)]">
                    Advanced
                  </div>
                  <div className="text-[12px] text-[var(--ink-muted)]">
                    Discord, recommendations, custom server, system checks, cache, shortcuts
                  </div>
                </div>
                <ChevronDown
                  className={`h-4.5 w-4.5 text-[var(--ink-secondary)] shrink-0 transition-transform duration-200 ease-[var(--ease-out)] motion-reduce:transition-none ${
                    advancedOpen ? "rotate-180" : "rotate-0"
                  }`}
                  aria-hidden="true"
                />
              </button>

              <div
                id={advancedPanelId}
                inert={!advancedOpen}
                aria-hidden={!advancedOpen}
                className={`grid transition-[grid-template-rows,opacity] duration-220 ease-[var(--ease-out)] motion-reduce:transition-none ${
                  advancedOpen ? "grid-rows-[1fr] opacity-100" : "grid-rows-[0fr] opacity-0"
                }`}
              >
                <div className="overflow-hidden">
                  <div className="px-4 pb-5 pt-4 border-t border-[var(--hairline)] bg-[var(--canvas)] space-y-7">
                    {/* Discord Rich Presence */}
                    <DiscordSettings onToast={onToast} />

                    {/* Recommendations */}
                    <div className="space-y-2.5">
                      <h3 className="text-[13px] font-medium text-[var(--ink-primary)]">
                        Recommendations
                      </h3>
                      <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] divide-y divide-[var(--hairline)]">
                        <ToggleRow
                          label="Smart suggestions"
                          note="Adds the Refine tuner on title pages and Discover rows"
                          checked={settings.smartRecommendations}
                          onChange={(v) => patch({ smartRecommendations: v })}
                        />

                        {settings.smartRecommendations && (
                          <>
                            <ToggleRow
                              label="Personalize with watch history"
                              checked={settings.personalizeRecommendations}
                              onChange={(v) => patch({ personalizeRecommendations: v })}
                            />

                            <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                              <div className="min-w-0">
                                <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                                  Local recommendation model
                                </div>
                                <div className="text-[12px] text-[var(--ink-muted)] truncate tabular-nums">
                                  {modelStatus?.ready
                                    ? `${modelStatus.modelName} · ${formatBytes(modelStatus.sizeBytes)}`
                                    : modelStatus?.downloading || downloadingModel
                                      ? "Downloading model (~29 MB)…"
                                      : "~29 MB, runs locally"}
                                </div>
                              </div>
                              {modelStatus?.ready ? (
                                <span className="text-[11px] px-2 py-0.5 rounded-md bg-emerald-500/15 text-emerald-300 font-medium inline-flex items-center gap-1 shrink-0">
                                  <Check className="h-3 w-3" aria-hidden="true" />
                                  Ready
                                </span>
                              ) : (
                                <button
                                  type="button"
                                  disabled={downloadingModel || modelStatus?.downloading}
                                  onClick={handleDownloadModel}
                                  className="btn-press h-8.5 px-3 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[var(--ink-primary)] text-[12px] font-medium inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 shrink-0"
                                >
                                  {downloadingModel || modelStatus?.downloading ? (
                                    <Loader2 className="h-3.5 w-3.5 motion-safe:animate-spin" aria-hidden="true" />
                                  ) : (
                                    <Download className="h-3.5 w-3.5" aria-hidden="true" />
                                  )}
                                  <span>
                                    {downloadingModel || modelStatus?.downloading
                                      ? "Downloading…"
                                      : "Download"}
                                  </span>
                                </button>
                              )}
                            </div>

                            <div className="px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                              <div className="min-w-0">
                                <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                                  Taste history
                                </div>
                                <div className="text-[12px] text-[var(--ink-muted)] truncate tabular-nums">
                                  {tasteStats
                                    ? `${tasteStats.ratedTitles} rated · ${tasteStats.dismissedTitles} hidden · ${tasteStats.completedWatches} watched`
                                    : "Stored locally only"}
                                </div>
                              </div>
                              {confirmClearTaste ? (
                                <div className="flex items-center gap-1.5 shrink-0">
                                  <button
                                    type="button"
                                    onClick={() => setConfirmClearTaste(false)}
                                    className="btn-press h-8 px-2.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer"
                                  >
                                    Cancel
                                  </button>
                                  <button
                                    type="button"
                                    onClick={handleClearTaste}
                                    className="btn-press h-8 px-3 rounded-lg bg-rose-500/25 hover:bg-rose-500/35 border border-rose-400/40 text-[12px] font-semibold text-rose-100 cursor-pointer"
                                  >
                                    Clear for {active?.name ?? "this profile"}
                                  </button>
                                </div>
                              ) : (
                                <button
                                  type="button"
                                  onClick={() => setConfirmClearTaste(true)}
                                  className="btn-press h-8.5 px-3.5 rounded-lg bg-rose-500/10 hover:bg-rose-500/20 border border-rose-500/20 text-[12px] font-medium text-rose-200 inline-flex items-center gap-1.5 cursor-pointer shrink-0"
                                >
                                  <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                                  <span>Clear history</span>
                                </button>
                              )}
                            </div>
                          </>
                        )}
                      </div>
                    </div>

                    {/* Metadata key */}
                    <div className="space-y-2.5">
                      <h3 className="text-[13px] font-medium text-[var(--ink-primary)]">
                        TMDB metadata
                      </h3>
                      <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] p-4 space-y-2.5">
                        <label
                          htmlFor="tmdb-api-key"
                          className="block text-[13px] font-medium text-[var(--ink-secondary)]"
                        >
                          API key or read token
                        </label>
                        <div className="flex flex-col sm:flex-row sm:items-center gap-2">
                          <input
                            id="tmdb-api-key"
                            name="tmdbApiKey"
                            type="password"
                            autoComplete="off"
                            spellCheck={false}
                            value={tmdbInput}
                            onChange={(e) => setTmdbInput(e.target.value)}
                            onKeyDown={(e) => {
                              if (e.key === "Enter" && tmdbDirty) {
                                patch({ tmdbApiKey: tmdbInput.trim() });
                                onToast("TMDB key saved");
                              }
                            }}
                            placeholder="Optional — cast photos, taglines, trailers"
                            className="input-shell flex-1 min-w-0 h-9.5 px-3 rounded-lg text-[13px] text-[var(--ink-primary)] placeholder:text-[var(--ink-muted)] outline-none"
                          />
                          <button
                            type="button"
                            disabled={!tmdbDirty}
                            onClick={() => {
                              patch({ tmdbApiKey: tmdbInput.trim() });
                              onToast("TMDB key saved");
                            }}
                            className={`btn-press h-9.5 px-4 rounded-lg text-[13px] font-semibold transition-colors motion-reduce:transition-none shrink-0 ${
                              tmdbDirty
                                ? "bg-[var(--ink-primary)] hover:opacity-90 text-[var(--canvas)] cursor-pointer"
                                : "bg-white/[0.06] text-[var(--ink-muted)] cursor-not-allowed"
                            }`}
                          >
                            Save
                          </button>
                        </div>
                      </div>
                    </div>

                    {/* Custom server */}
                    <div className="space-y-2.5">
                      <div className="flex items-center justify-between gap-3">
                        <h3 className="text-[13px] font-medium text-[var(--ink-primary)]">
                          Custom server
                        </h3>
                        <button
                          type="button"
                          onClick={() => {
                            const defaults = { ...DEFAULT_API_CONFIG };
                            setApiDraft(defaults);
                            onUpdateSettings({ ...settings, apiConfig: defaults });
                            onToast("Server settings reset");
                          }}
                          className="btn-press h-7.5 px-3 rounded-lg bg-white/[0.06] hover:bg-white/[0.11] text-[12px] font-medium text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] cursor-pointer shrink-0"
                        >
                          Reset defaults
                        </button>
                      </div>
                      <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] p-4 space-y-3">
                        <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                          <label className="space-y-1 block">
                            <span className="text-[12px] font-medium text-[var(--ink-secondary)]">
                              Base URL
                            </span>
                            <input
                              type="text"
                              value={apiDraft.baseUrl}
                              onChange={(e) =>
                                setApiDraft((prev) => ({ ...prev, baseUrl: e.target.value }))
                              }
                              placeholder={DEFAULT_API_CONFIG.baseUrl}
                              spellCheck={false}
                              className="input-shell w-full h-9 px-3 rounded-lg font-mono-num text-[12px] text-[var(--ink-primary)] placeholder:text-[var(--ink-muted)] outline-none"
                            />
                          </label>
                          <label className="space-y-1 block">
                            <span className="text-[12px] font-medium text-[var(--ink-secondary)]">
                              Stream Referer
                            </span>
                            <input
                              type="text"
                              value={apiDraft.streamReferer}
                              onChange={(e) =>
                                setApiDraft((prev) => ({ ...prev, streamReferer: e.target.value }))
                              }
                              placeholder={DEFAULT_API_CONFIG.streamReferer}
                              spellCheck={false}
                              className="input-shell w-full h-9 px-3 rounded-lg font-mono-num text-[12px] text-[var(--ink-primary)] placeholder:text-[var(--ink-muted)] outline-none"
                            />
                          </label>
                          <label className="space-y-1 block">
                            <span className="text-[12px] font-medium text-[var(--ink-secondary)]">
                              X-Requested-With
                            </span>
                            <input
                              type="text"
                              value={apiDraft.requestedWith}
                              onChange={(e) =>
                                setApiDraft((prev) => ({ ...prev, requestedWith: e.target.value }))
                              }
                              placeholder={DEFAULT_API_CONFIG.requestedWith}
                              spellCheck={false}
                              className="input-shell w-full h-9 px-3 rounded-lg font-mono-num text-[12px] text-[var(--ink-primary)] placeholder:text-[var(--ink-muted)] outline-none"
                            />
                          </label>
                          <label className="space-y-1 block">
                            <span className="text-[12px] font-medium text-[var(--ink-secondary)]">
                              User-Agent
                            </span>
                            <input
                              type="text"
                              value={apiDraft.userAgent}
                              onChange={(e) =>
                                setApiDraft((prev) => ({ ...prev, userAgent: e.target.value }))
                              }
                              placeholder={DEFAULT_API_CONFIG.userAgent}
                              spellCheck={false}
                              className="input-shell w-full h-9 px-3 rounded-lg font-mono-num text-[12px] text-[var(--ink-primary)] placeholder:text-[var(--ink-muted)] outline-none"
                            />
                          </label>
                        </div>
                        <div className="flex items-center justify-end pt-1">
                          <button
                            type="button"
                            disabled={!apiDirty}
                            onClick={() => {
                              const normalized = normalizeApiConfig(apiDraft);
                              setApiDraft(normalized);
                              onUpdateSettings({ ...settings, apiConfig: normalized });
                              onToast("Server settings saved");
                            }}
                            className={`btn-press h-8.5 px-4 rounded-lg text-[12px] font-semibold transition-colors motion-reduce:transition-none ${
                              apiDirty
                                ? "bg-[var(--ink-primary)] hover:opacity-90 text-[var(--canvas)] cursor-pointer"
                                : "bg-white/[0.06] text-[var(--ink-muted)] cursor-not-allowed"
                            }`}
                          >
                            Save server settings
                          </button>
                        </div>
                      </div>
                    </div>

                    {/* System checks */}
                    <div className="space-y-2.5">
                      <div className="flex items-center justify-between">
                        <h3 className="text-[13px] font-medium text-[var(--ink-primary)]">
                          System checks
                        </h3>
                        <button
                          type="button"
                          onClick={onRecheckDeps}
                          className="text-[12px] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] inline-flex items-center gap-1 cursor-pointer"
                        >
                          <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                          <span>Recheck</span>
                        </button>
                      </div>
                      <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] divide-y divide-[var(--hairline)]">
                        <div className="px-4 py-3 flex items-center justify-between gap-4">
                          <div className="min-w-0">
                            <div className="text-[13px] font-medium text-[var(--ink-primary)]">
                              Built-in video codecs
                            </div>
                            <div className="text-[12px] text-[var(--ink-muted)] truncate">
                              {embeddedCodecsReady
                                ? dependencies?.platform === "windows"
                                  ? "WebView2 + Windows Media Foundation"
                                  : dependencies?.platform === "macos"
                                    ? "WKWebView + macOS AVFoundation"
                                    : "GStreamer MP4 and AAC ready"
                                : "Install gst-plugins-good and gst-libav"}
                            </div>
                          </div>
                          <span
                            className={`text-[11px] font-medium px-2 py-0.5 rounded-md inline-flex items-center gap-1 shrink-0 ${
                              embeddedCodecsReady
                                ? "bg-emerald-500/15 text-emerald-300"
                                : "bg-amber-500/15 text-amber-300"
                            }`}
                          >
                            {embeddedCodecsReady && <Check className="h-3 w-3" aria-hidden="true" />}
                            {embeddedCodecsReady ? "Ready" : "Missing"}
                          </span>
                        </div>

                        <div className="px-4 py-3 flex items-center justify-between gap-4">
                          <div className="min-w-0">
                            <div className="text-[13px] font-medium text-[var(--ink-primary)]">
                              ffmpeg
                            </div>
                            <div
                              className="font-mono-num text-[11px] text-[var(--ink-muted)] truncate"
                              title={dependencies?.ffmpegPath ?? undefined}
                            >
                              {ffmpegAvailable
                                ? dependencies?.ffmpegPath || "Detected"
                                : "Not installed"}
                            </div>
                          </div>
                          <span
                            className={`text-[11px] font-medium px-2 py-0.5 rounded-md inline-flex items-center gap-1 shrink-0 ${
                              ffmpegAvailable
                                ? "bg-emerald-500/15 text-emerald-300"
                                : "bg-white/[0.06] text-[var(--ink-secondary)]"
                            }`}
                          >
                            {ffmpegAvailable && <Check className="h-3 w-3" aria-hidden="true" />}
                            {ffmpegAvailable ? "Ready" : "Missing"}
                          </span>
                        </div>

                        <div className="px-4 py-3 flex items-center justify-between gap-4">
                          <div className="min-w-0">
                            <div className="text-[13px] font-medium text-[var(--ink-primary)]">
                              mpv
                            </div>
                            <div
                              className="font-mono-num text-[11px] text-[var(--ink-muted)] truncate"
                              title={dependencies?.mpvPath ?? undefined}
                            >
                              {mpvAvailable
                                ? dependencies?.mpvPath || "Detected"
                                : "Optional external player"}
                            </div>
                          </div>
                          {mpvAvailable ? (
                            <span className="text-[11px] font-medium px-2 py-0.5 rounded-md bg-emerald-500/15 text-emerald-300 inline-flex items-center gap-1 shrink-0">
                              <Check className="h-3 w-3" aria-hidden="true" />
                              Ready
                            </span>
                          ) : dependencies?.canAutoInstallMpv ? (
                            <button
                              type="button"
                              disabled={depProgress !== null}
                              onClick={onInstallMpv}
                              className="btn-press h-8 px-3 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[var(--ink-primary)] text-[12px] font-medium inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 shrink-0"
                            >
                              {depProgress?.tool === "mpv" ? (
                                <Loader2 className="h-3.5 w-3.5 motion-safe:animate-spin" aria-hidden="true" />
                              ) : (
                                <Download className="h-3.5 w-3.5" aria-hidden="true" />
                              )}
                              <span>{depProgress?.tool === "mpv" ? "Installing…" : "Install"}</span>
                            </button>
                          ) : (
                            <span className="text-[11px] font-medium px-2 py-0.5 rounded-md bg-white/[0.06] text-[var(--ink-secondary)] shrink-0">
                              Optional
                            </span>
                          )}
                        </div>
                      </div>
                    </div>

                    {/* Cache (isolated destructive action) */}
                    <div className="space-y-2.5">
                      <h3 className="text-[13px] font-medium text-[var(--ink-primary)]">
                        Cache
                      </h3>
                      <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] px-4 py-3.5 flex flex-wrap sm:flex-nowrap items-center justify-between gap-4">
                        <div className="min-w-0">
                          <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                            Artwork and catalog cache
                          </div>
                          <div className="text-[12px] text-[var(--ink-muted)] tabular-nums">
                            {cacheStats.fileCount} files · {formatBytes(cacheStats.totalBytes)}
                          </div>
                        </div>
                        <button
                          type="button"
                          onClick={onClearCaches}
                          className="btn-press h-8.5 px-3.5 rounded-lg bg-rose-500/10 hover:bg-rose-500/20 border border-rose-500/20 text-[12px] font-medium text-rose-200 inline-flex items-center gap-1.5 cursor-pointer shrink-0"
                        >
                          <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                          <span>Clear cache</span>
                        </button>
                      </div>
                    </div>

                    {/* Keyboard shortcuts */}
                    <div className="space-y-2.5">
                      <h3 className="text-[13px] font-medium text-[var(--ink-primary)]">
                        Keyboard shortcuts
                      </h3>
                      <div className="rounded-xl border border-[var(--hairline)] bg-[var(--surface-1)] grid grid-cols-1 sm:grid-cols-2 overflow-hidden">
                        {shortcuts.map(([keys, desc], idx) => {
                          const isLastOdd =
                            idx === shortcuts.length - 1 && shortcuts.length % 2 === 1;
                          const isBottomRow =
                            shortcuts.length % 2 === 1
                              ? idx >= shortcuts.length - 1
                              : idx >= shortcuts.length - 2;
                          return (
                            <div
                              key={keys}
                              className={`px-4 py-2.5 flex items-center justify-between gap-3 ${
                                isBottomRow ? "" : "border-b border-[var(--hairline)]"
                              } ${
                                isLastOdd
                                  ? "sm:col-span-2"
                                  : idx % 2 === 0
                                    ? "sm:border-r sm:border-[var(--hairline)]"
                                    : ""
                              }`}
                            >
                              <span className="text-[13px] text-[var(--ink-secondary)]">{desc}</span>
                              <kbd className="font-mono-num text-[11px] px-2 py-0.5 rounded bg-white/[0.06] text-[var(--ink-primary)] shrink-0">
                                {keys}
                              </kbd>
                            </div>
                          );
                        })}
                      </div>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </section>

          <p className="text-[12px] text-[var(--ink-muted)]">
            Mirror is an independent open-source client. Catalog and streaming sources are third-party services outside our control.
          </p>
        </div>
      </div>
    </div>
  );
}

function ToggleRow({
  label,
  note,
  checked,
  onChange,
}: {
  label: string;
  note?: string;
  checked: boolean;
  onChange: (next: boolean) => void;
}) {
  const labelId = useId();
  const noteId = useId();
  return (
    <div className="px-4 py-3.5 flex items-center justify-between gap-4 min-w-0">
      <div className="min-w-0">
        <div id={labelId} className="text-[14px] font-medium text-[var(--ink-primary)]">
          {label}
        </div>
        {note && (
          <div id={noteId} className="text-[12px] text-[var(--ink-muted)]">
            {note}
          </div>
        )}
      </div>
      <button
        type="button"
        role="switch"
        aria-checked={checked}
        aria-labelledby={labelId}
        aria-describedby={note ? noteId : undefined}
        onClick={() => onChange(!checked)}
        className={`relative w-9.5 h-5.5 rounded-full transition-colors duration-150 ease-[var(--ease-out)] motion-reduce:transition-none cursor-pointer shrink-0 ${
          checked ? "bg-[var(--ink-primary)]" : "bg-white/[0.14]"
        }`}
      >
        <span
          className={`absolute top-0.5 left-0.5 h-4.5 w-4.5 rounded-full bg-[var(--canvas)] transition-transform duration-150 ease-[var(--ease-out)] motion-reduce:transition-none ${
            checked ? "translate-x-4" : "translate-x-0"
          }`}
        />
      </button>
    </div>
  );
}
