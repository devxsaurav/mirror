import { useEffect, useId, useRef, useState } from "react";
import { Cast, Check, Copy, Download, ExternalLink, FolderOpen, KeyRound, Loader2, RefreshCw, RotateCw, Terminal, Trash2 } from "lucide-react";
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
import { DiscordSettings, DiscordShortcut } from "./DiscordSettings";
import { MirrorLogo } from "./MirrorLogo";
import { getManualUpdateOpenLabel } from "./UpdateBanners";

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

const IS_MAC =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);
function buildShortcuts(isMac: boolean): [string, string][] {
  const mod = isMac ? "⌘" : "Ctrl ";
  return [
    [`${mod}K / /`, "Quick search"],
    [`${mod}T`, "TV Remote / Cast"],
    [`${mod}B`, "Toggle sidebar"],
    [`${mod},`, "Settings"],
    ...(isMac
      ? ([
          ["⌘W", "Hide window"],
          ["⌘Q", "Quit Mirror"],
          ["⌃⌘F", "Enter Full Screen"],
        ] as [string, string][])
      : []),
    [`${mod}+ / -`, "Zoom in / out"],
    [`${mod}0`, "Reset zoom"],
    ["1 / 2 / 3 / 4", "Switch platform (incl. Anime)"],
    ["Space / K", "Play or pause (local & TV)"],
    ["← / →", "Seek ±10s (local & TV)"],
    ["J / L", "Seek ±15s"],
    ["0 – 9", "Jump 0% – 90%"],
    [", / .", "Frame step (paused)"],
    ["↑ / ↓", "Volume ±5%"],
    ["M", "Mute / unmute"],
    ["F", "Fullscreen"],
    ["P", isMac ? "Picture-in-Picture / Mini-player" : "Mini-player"],
    ["C", "Toggle subtitles"],
    ["[ / ]", "Playback speed"],
    ["S", "Skip intro / outro"],
    ["Shift + N", "Next episode"],
    ["Esc", "Close / Exit player"],
  ];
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
  const animePrefs = resolveAnimePreferences(settings);
  const isMac =
    isMacProp ?? (dependencies?.platform === "macos" || (!dependencies && IS_MAC));
  const shortcuts = buildShortcuts(isMac);

  const normalizedSavedApi = normalizeApiConfig(settings.apiConfig);
  const normalizedDraftApi = normalizeApiConfig(apiDraft);
  const pathsDirty =
    tmdbInput.trim() !== settings.tmdbApiKey.trim() ||
    (dlDirInput.trim() || settings.downloadDir) !== settings.downloadDir;
  const apiDirty =
    normalizedDraftApi.baseUrl !== normalizedSavedApi.baseUrl ||
    normalizedDraftApi.streamReferer !== normalizedSavedApi.streamReferer ||
    normalizedDraftApi.requestedWith !== normalizedSavedApi.requestedWith ||
    normalizedDraftApi.userAgent !== normalizedSavedApi.userAgent;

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
    if (!settings.smartRecommendations) {
      return;
    }
    api.getTasteStats().then(setTasteStats).catch(() => {});
    api.getSemanticModelStatus().then(setModelStatus).catch(() => {});
  }, [settings.smartRecommendations]);

  const handleClearTaste = async () => {
    setConfirmClearTaste(false);
    try {
      const next = await api.clearTasteHistory();
      setTasteStats(next);
      onToast("Recommendation taste history cleared");
    } catch (e) {
      onToast(`Failed to clear taste history: ${e}`);
    }
  };

  const handleDownloadModel = async () => {
    setDownloadingModel(true);
    try {
      const st = await api.downloadSemanticModel();
      setModelStatus(st);
      onToast("Local semantic model ready");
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
    onUpdateSettings(patchAnimePreferencesInSettings(settings, partial));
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

  const handleSavePaths = () => {
    patch({
      tmdbApiKey: tmdbInput.trim(),
      downloadDir: dlDirInput.trim() || settings.downloadDir,
    });
    onToast("Settings saved");
  };

  return (
    <div className="h-full overflow-y-auto">
      <div
        data-tauri-drag-region={isMac && !isWindowFullscreen ? true : undefined}
        className="sticky top-0 z-20 bg-[#08080a]/92 backdrop-blur-md border-b border-white/[0.065] px-8 pt-6 pb-4 flex items-center justify-between gap-4"
      >
        <div className="flex items-center gap-3 min-w-0">
          <h1 className="font-display text-[22px] font-semibold text-[#f4f4f6]">
            Settings
          </h1>
          <span className="inline-flex items-center gap-1.5 px-2 py-0.5 rounded-md bg-white/[0.04] border border-white/[0.07] font-mono-num text-[11px] text-[#8a8a98] shrink-0">
            <MirrorLogo size={14} />
            <span>Mirror v{currentVersion}</span>
          </span>
        </div>
        <span className="font-mono-num tabular-nums text-[12px] text-[#858593] shrink-0">
          Zoom {Math.round(zoom * 100)}%
        </span>
      </div>

      <div className="w-full px-8 pt-6 space-y-7 pb-16">

        {/* Full-width balanced 2-column primary settings */}
        <div className="grid grid-cols-1 xl:grid-cols-2 gap-6 items-start">
          {/* Column 1: Playback & Interface */}
          <div className="space-y-6">
            <section className="space-y-2">
              <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                Playback
              </h2>
              <div className="rounded-xl bg-[#111115] border border-white/[0.07] divide-y divide-white/[0.06]">
                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Player engine
                    </div>
                    {!embeddedCodecsReady ? (
                      <div className="text-[11.5px] text-amber-300/90">
                        Missing GStreamer codecs for embedded player (install gst-plugins-good & gst-libav); auto-using mpv
                      </div>
                    ) : !mpvAvailable ? (
                      <div className="text-[11.5px] text-[#858593]">
                        {isMac
                          ? "Install mpv via Homebrew (brew install mpv) or mpv.app for external hardware decoding"
                          : "Install mpv on PATH for external hardware decoding"}
                      </div>
                    ) : null}
                  </div>
                  <div className="inline-flex p-0.5 rounded-lg bg-[#08080a] border border-white/[0.08]">
                    {(
                      [
                        ["embedded", "Embedded"],
                        ["mpv", "mpv"],
                      ] as const
                    ).map(([val, label]) => (
                      <button
                        key={val}
                        type="button"
                        disabled={val === "mpv" && !mpvAvailable}
                        onClick={() => patch({ playerEngine: val })}
                        className={`btn-press h-7 px-3 rounded-md text-[12.5px] font-medium cursor-pointer disabled:opacity-35 disabled:cursor-not-allowed ${
                          settings.playerEngine === val
                            ? "bg-[#f4f4f6] text-[#08080a]"
                            : "text-[#8a8a98] hover:text-[#f4f4f6]"
                        }`}
                      >
                        {label}
                      </button>
                    ))}
                  </div>
                </div>

                <ToggleRow
                  label="Hardware video decoding"
                  note="Uses --hwdec=auto-safe when playing in mpv"
                  checked={settings.hwAccel}
                  onChange={(v) => patch({ hwAccel: v })}
                />
                <ToggleRow
                  label="Auto-play next episode"
                  note="Pre-resolves next episode with a 10s countdown"
                  checked={settings.autoNext}
                  onChange={(v) => patch({ autoNext: v })}
                />
                <ToggleRow
                  label="Skip intro button"
                  checked={settings.skipIntro}
                  onChange={(v) => patch({ skipIntro: v })}
                />
                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Interface zoom
                    </div>
                    <div className="text-[11.5px] text-[#858593]">
                      Also adjustable anytime with {isMac ? "⌘" : "Ctrl "}+ / - / 0
                    </div>
                  </div>
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      onClick={() => onChangeZoom(zoom - 0.1)}
                      aria-label="Zoom out"
                      className="btn-press h-7 w-7 rounded-md bg-white/[0.06] hover:bg-white/[0.12] font-mono-num text-[13px] text-[#f4f4f6] cursor-pointer"
                    >
                      −
                    </button>
                    <button
                      type="button"
                      onClick={() => onChangeZoom(1)}
                      aria-label={`Reset zoom (current ${Math.round(zoom * 100)}%)`}
                      className="btn-press h-7 px-2.5 rounded-md bg-white/[0.04] hover:bg-white/[0.1] font-mono-num tabular-nums text-[12px] text-[#d4d4dc] min-w-[54px] cursor-pointer"
                    >
                      {Math.round(zoom * 100)}%
                    </button>
                    <button
                      type="button"
                      onClick={() => onChangeZoom(zoom + 0.1)}
                      aria-label="Zoom in"
                      className="btn-press h-7 w-7 rounded-md bg-white/[0.06] hover:bg-white/[0.12] font-mono-num text-[13px] text-[#f4f4f6] cursor-pointer"
                    >
                      +
                    </button>
                  </div>
                </div>
                <DiscordShortcut />
              </div>
            </section>

            {/* Anime */}
            <section className="space-y-2">
              <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                Anime
              </h2>
              <div className="rounded-xl bg-[#111115] border border-white/[0.07] divide-y divide-white/[0.06]">
                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Default audio edition
                    </div>
                    <div className="text-[11.5px] text-[#858593]">
                      Used when opening an anime without watch history
                    </div>
                  </div>
                  <div className="inline-flex p-0.5 rounded-lg bg-[#08080a] border border-white/[0.08]">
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
                        className={`btn-press h-7 px-3 rounded-md text-[12.5px] font-medium cursor-pointer ${
                          animePrefs.audioEdition === val
                            ? "bg-[#f4f4f6] text-[#08080a]"
                            : "text-[#8a8a98] hover:text-[#f4f4f6]"
                        }`}
                      >
                        {label}
                      </button>
                    ))}
                  </div>
                </div>

                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Stream source
                    </div>
                    <div className="text-[11.5px] text-[#858593]">
                      Auto races all keyless sources and falls back on errors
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

                {(
                  [
                    ["skipIntroMode", "Skip intro", animePrefs.skipIntroMode],
                    ["skipOutroMode", "Skip outro", animePrefs.skipOutroMode],
                  ] as const
                ).map(([key, label, current]) => (
                  <div
                    key={key}
                    className="px-4 py-3.5 flex items-center justify-between gap-4"
                  >
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      {label}
                    </div>
                    <div className="inline-flex p-0.5 rounded-lg bg-[#08080a] border border-white/[0.08]">
                      {(
                        [
                          ["manual", "Manual"],
                          ["auto", "Auto"],
                          ["off", "Off"],
                        ] as const
                      ).map(([mode, modeLabel]) => (
                        <button
                          key={mode}
                          type="button"
                          aria-pressed={current === mode}
                          onClick={() => patchAnime({ [key]: mode })}
                          className={`btn-press h-7 px-2.5 rounded-md text-[12px] font-medium cursor-pointer ${
                            current === mode
                              ? "bg-[#f4f4f6] text-[#08080a]"
                              : "text-[#8a8a98] hover:text-[#f4f4f6]"
                          }`}
                        >
                          {modeLabel}
                        </button>
                      ))}
                    </div>
                  </div>
                ))}

                <MalImportSection
                  api={api}
                  variant="desktop"
                  onWatchlistUpdated={() => useLibraryStore.getState().refreshLibrary(api)}
                  onToast={onToast}
                />
              </div>
            </section>

            {/* Recommendations */}
            <section className="space-y-2">
              <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                Recommendations
              </h2>
              <div className="rounded-xl bg-[#111115] border border-white/[0.07] divide-y divide-white/[0.06]">
                <ToggleRow
                  label="Smart suggestions (Refine)"
                  note="Adds the Refine tuner on title pages and personalized Discover shelves"
                  checked={settings.smartRecommendations}
                  onChange={(v) => patch({ smartRecommendations: v })}
                />

                {settings.smartRecommendations && (
                  <>
                    <ToggleRow
                      label="Personalize with watch history"
                      note="Blends 20% watch & rating history with per-title tuning"
                      checked={settings.personalizeRecommendations}
                      onChange={(v) => patch({ personalizeRecommendations: v })}
                    />

                    <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                      <div className="min-w-0">
                        <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                          Local semantic model
                        </div>
                        <div className="font-mono-num text-[11.5px] text-[#858593] truncate">
                          {modelStatus?.ready
                            ? `${modelStatus.modelName} · ${formatBytes(modelStatus.sizeBytes)}`
                            : modelStatus?.downloading || downloadingModel
                              ? "Downloading potion-base-8M (~29 MB)…"
                              : "potion-base-8M (~29 MB, zero API keys)"}
                        </div>
                      </div>
                      {modelStatus?.ready ? (
                        <span className="font-mono-num text-[11px] px-2 py-0.5 rounded bg-emerald-500/15 text-emerald-300 inline-flex items-center gap-1 shrink-0">
                          <Check className="h-3 w-3" />
                          Ready
                        </span>
                      ) : (
                        <button
                          type="button"
                          disabled={downloadingModel || modelStatus?.downloading}
                          onClick={handleDownloadModel}
                          className="btn-press h-8 px-3 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[#f4f4f6] text-[12px] font-medium inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 shrink-0"
                        >
                          {downloadingModel || modelStatus?.downloading ? (
                            <Loader2 className="h-3.5 w-3.5 animate-spin" />
                          ) : (
                            <Download className="h-3.5 w-3.5" />
                          )}
                          <span>
                            {downloadingModel || modelStatus?.downloading
                              ? "Downloading…"
                              : "Download"}
                          </span>
                        </button>
                      )}
                    </div>

                    <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                      <div className="min-w-0">
                        <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                          Taste history
                        </div>
                        <div className="font-mono-num text-[11.5px] text-[#858593] truncate">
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
                            className="btn-press h-8 px-2.5 rounded-lg bg-white/[0.07] hover:bg-white/[0.12] text-[12px] text-[#d4d4dc] cursor-pointer"
                          >
                            Cancel
                          </button>
                          <button
                            type="button"
                            onClick={handleClearTaste}
                            className="btn-press h-8 px-3 rounded-lg bg-rose-500/25 hover:bg-rose-500/35 border border-rose-400/40 text-[12px] font-semibold text-rose-100 cursor-pointer"
                          >
                            Confirm clear
                          </button>
                        </div>
                      ) : (
                        <button
                          type="button"
                          onClick={() => setConfirmClearTaste(true)}
                          className="btn-press h-8.5 px-3.5 rounded-lg bg-rose-500/10 hover:bg-rose-500/20 border border-rose-500/20 text-[12.5px] font-medium text-rose-200 inline-flex items-center gap-1.5 cursor-pointer shrink-0"
                        >
                          <Trash2 className="h-3.5 w-3.5" />
                          <span>Clear history</span>
                        </button>
                      )}
                    </div>
                  </>
                )}
              </div>
            </section>

            {/* Metadata & Offline Folder */}
            <section className="space-y-2">
              <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                Metadata & Offline Folder
              </h2>
              <div className="rounded-xl bg-[#111115] border border-white/[0.07] p-4 space-y-4">
                <div className="space-y-1.5">
                  <label htmlFor="tmdb-api-key" className="block text-[13px] font-medium text-[#f4f4f6]">
                    TMDB API key or v4 read token
                  </label>
                  <input
                    id="tmdb-api-key"
                    name="tmdbApiKey"
                    type="password"
                    autoComplete="off"
                    spellCheck={false}
                    value={tmdbInput}
                    onChange={(e) => setTmdbInput(e.target.value)}
                    placeholder="Optional — cast photos, taglines & trailers"
                    className="input-shell w-full h-9.5 px-3 rounded-lg text-[13px] text-[#f4f4f6] placeholder-[#858593] outline-none"
                  />
                </div>

                <div className="space-y-1.5">
                  <div className="flex items-center justify-between">
                    <label htmlFor="download-folder" className="text-[13px] font-medium text-[#f4f4f6]">
                      Offline download folder
                    </label>
                    <span className="font-mono-num text-[11px] text-[#858593]">
                      ffmpeg: {ffmpegAvailable ? "ready" : "not found"}
                    </span>
                  </div>
                  <input
                    id="download-folder"
                    name="downloadDir"
                    type="text"
                    autoComplete="off"
                    spellCheck={false}
                    value={dlDirInput}
                    onChange={(e) => setDlDirInput(e.target.value)}
                    className="input-shell w-full h-9.5 px-3 rounded-lg text-[12.5px] font-mono-num text-[#f4f4f6] outline-none"
                  />
                </div>

                <div className="flex justify-end">
                  <button
                    type="button"
                    disabled={!pathsDirty}
                    onClick={handleSavePaths}
                    className={`btn-press h-8.5 px-4 rounded-lg text-[12.5px] font-semibold transition-colors ${
                      pathsDirty
                        ? "bg-[#f4f4f6] hover:bg-white text-[#08080a] cursor-pointer"
                        : "bg-white/[0.06] text-[#858593] cursor-not-allowed"
                    }`}
                  >
                    Save changes
                  </button>
                </div>
              </div>
            </section>
          </div>

          {/* Column 2: Audio & Subtitles + Storage/Session */}
          <div className="space-y-6">
            <section className="space-y-2">
              <h2 className="text-[12.5px] font-medium text-[#b8b8c4]">
                Audio & Subtitles
              </h2>
              <div className="rounded-xl bg-[#111115] border border-white/[0.07] divide-y divide-white/[0.06]">
                {/* Live Subtitle Preview */}
                <div className="relative px-4 pt-5 bg-[#0a0a0d] rounded-t-xl flex flex-col items-center justify-end h-[132px] overflow-hidden">
                  <div
                    className="px-3.5 py-1.5 rounded-lg text-center leading-[1.38] transition-[margin] duration-150"
                    style={{
                      marginBottom: `${subDraft.bottomOffset * 0.3}px`,
                      fontSize: `${subDraft.fontSize * 0.75}px`,
                      color: subDraft.color,
                      backgroundColor: `rgba(8, 8, 10, ${subDraft.bgOpacity})`,
                      textShadow:
                        "0 2px 6px rgba(0, 0, 0, 0.92), 0 0 2px rgba(0, 0, 0, 0.95)",
                    }}
                  >
                    Subtitle preview
                  </div>
                  <div className="absolute bottom-0 inset-x-0 h-[2px] bg-white/[0.08]" />
                </div>

                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Preferred audio language
                    </div>
                    <div className="text-[11.5px] text-[#b8b8c4]">
                      Also forwarded when casting to Mirror TV
                    </div>
                  </div>
                  <Select
                    ariaLabel="Preferred audio language"
                    value={settings.defaultAudioLang}
                    options={AUDIO_LANG_OPTIONS}
                    onChange={(val) => patch({ defaultAudioLang: val })}
                    minWidth={154}
                  />
                </div>

                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Preferred subtitle language
                    </div>
                    <div className="text-[11.5px] text-[#b8b8c4]">
                      Also forwarded when casting to Mirror TV
                    </div>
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
                  <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                    Subtitle color
                  </div>
                  <div className="flex items-center gap-2">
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
                          className={`h-5.5 w-5.5 rounded-full cursor-pointer ${
                            selected
                              ? "ring-2 ring-[#f4f4f6] ring-offset-2 ring-offset-[#111115]"
                              : "ring-1 ring-white/20"
                          }`}
                          style={{ backgroundColor: c.hex }}
                        />
                      );
                    })}
                  </div>
                </div>

                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                    Subtitle size
                  </div>
                  <div className="flex items-center gap-3">
                    <input
                      type="range"
                      aria-label="Subtitle size"
                      min={16}
                      max={40}
                      step={1}
                      value={subDraft.fontSize}
                      onChange={(e) =>
                        patchSubStyle({ fontSize: Number(e.target.value) }, true)
                      }
                      className="player-range w-36"
                    />
                    <span className="font-mono-num text-[12px] text-[#d4d4dc] w-10 text-right">
                      {subDraft.fontSize}px
                    </span>
                  </div>
                </div>

                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                    Subtitle background
                  </div>
                  <div className="flex items-center gap-3">
                    <input
                      type="range"
                      aria-label="Subtitle background opacity"
                      min={0}
                      max={1}
                      step={0.01}
                      value={subDraft.bgOpacity}
                      onChange={(e) =>
                        patchSubStyle({ bgOpacity: Number(e.target.value) }, true)
                      }
                      className="player-range w-36"
                    />
                    <span className="font-mono-num text-[12px] text-[#d4d4dc] w-10 text-right">
                      {Math.round(subDraft.bgOpacity * 100)}%
                    </span>
                  </div>
                </div>

                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Subtitle bottom margin
                    </div>
                    <div className="text-[11.5px] text-[#b8b8c4]">
                      Distance from bottom edge (auto-lifts above controls)
                    </div>
                  </div>
                  <div className="flex items-center gap-3">
                    <input
                      type="range"
                      aria-label="Subtitle bottom margin"
                      min={28}
                      max={180}
                      step={1}
                      value={subDraft.bottomOffset}
                      onChange={(e) =>
                        patchSubStyle({ bottomOffset: Number(e.target.value) }, true)
                      }
                      className="player-range w-36"
                    />
                    <span className="font-mono-num text-[12px] text-[#d4d4dc] w-10 text-right">
                      {subDraft.bottomOffset}px
                    </span>
                  </div>
                </div>
              </div>
            </section>

            {/* Storage & Session */}
            <section className="space-y-2">
              <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                Storage & Session
              </h2>
              <div className="rounded-xl bg-[#111115] border border-white/[0.07] divide-y divide-white/[0.06]">
                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div className="min-w-0">
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Mirror TV LAN cast
                    </div>
                    <div className="font-mono-num text-[11.5px] text-[#858593] truncate">
                      {activeTv
                        ? `${activeTv.name} · ${tvReachable ? "Connected" : "Offline"} (${activeTv.host}:${activeTv.port})`
                        : savedTvCount > 0
                          ? `${savedTvCount} paired ${savedTvCount === 1 ? "TV" : "TVs"} saved`
                          : "No TV paired on LAN"}
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={onOpenTvRemote}
                    className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.11] text-[12.5px] font-medium text-[#f4f4f6] inline-flex items-center gap-1.5 cursor-pointer shrink-0"
                  >
                    <Cast className="h-3.5 w-3.5 text-[#e5a93b]" />
                    <span>{activeTv ? "Open Remote" : "Connect TV"}</span>
                  </button>
                </div>

                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Playback OTP session
                    </div>
                    <div className="font-mono-num text-[11.5px] text-[#858593]">
                      {tokenStatus.hasToken
                        ? tokenStatus.ageHours !== null
                          ? `Active · ${Math.floor(tokenStatus.ageHours)}h old`
                          : "Active"
                        : "Not signed in"}
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={onOpenOtp}
                    className="btn-press h-8.5 px-3.5 rounded-lg bg-white/[0.06] hover:bg-white/[0.11] text-[12.5px] font-medium text-[#f4f4f6] inline-flex items-center gap-1.5 cursor-pointer"
                  >
                    <KeyRound className="h-3.5 w-3.5" />
                    <span>Refresh OTP</span>
                  </button>
                </div>

                <div className="px-4 py-3.5 flex items-center justify-between gap-4">
                  <div>
                    <div className="text-[13.5px] font-medium text-[#f4f4f6]">
                      Artwork & catalog cache
                    </div>
                    <div className="font-mono-num text-[11.5px] text-[#858593]">
                      {cacheStats.fileCount} files · {formatBytes(cacheStats.totalBytes)}
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={onClearCaches}
                    className="btn-press h-8.5 px-3.5 rounded-lg bg-rose-500/10 hover:bg-rose-500/20 border border-rose-500/20 text-[12.5px] font-medium text-rose-200 inline-flex items-center gap-1.5 cursor-pointer"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                    <span>Clear cache</span>
                  </button>
                </div>
              </div>
            </section>

            {/* App Updates */}
            <section className="space-y-2">
              <div className="flex items-center justify-between">
                <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                  Updates
                </h2>
                <button
                  type="button"
                  disabled={checkingUpdate}
                  onClick={onCheckUpdates}
                  className="text-[11.5px] text-[#858593] hover:text-[#d4d4dc] inline-flex items-center gap-1 cursor-pointer disabled:opacity-50"
                >
                  <RefreshCw className={`h-3 w-3 ${checkingUpdate ? "animate-spin" : ""}`} />
                  <span>{checkingUpdate ? "Checking…" : "Check now"}</span>
                </button>
              </div>
              <div className="rounded-xl bg-[#111115] border border-white/[0.07] divide-y divide-white/[0.06]">
                <ToggleRow
                  label="Auto-check for updates"
                  note="Check GitHub Releases automatically on startup"
                  checked={settings.autoUpdate}
                  onChange={(v) => patch({ autoUpdate: v })}
                />
                <div className="px-4 py-3.5 space-y-2.5">
                  <div className="flex items-center justify-between gap-4">
                    <div className="min-w-0">
                      <div className="text-[13px] font-medium text-[#f4f4f6]">
                        {installedUpdate?.needsRestart
                          ? `Mirror v${installedUpdate.version} installed — restart to switch`
                          : updateInfo?.updateAvailable
                            ? `Mirror v${updateInfo.latestVersion} is available`
                            : `Installed version v${currentVersion}`}
                      </div>
                      <div
                        className={`font-mono-num text-[11.5px] mt-0.5 ${
                          updateError
                            ? "text-rose-300 leading-relaxed break-words"
                            : installedUpdate
                              ? "text-[#858593] leading-relaxed break-words"
                              : "text-[#858593] truncate"
                        }`}
                      >
                        {updateError
                          ? updateError
                          : installedUpdate
                            ? installedUpdate.message
                            : updateProgress?.stage === "installing"
                              ? "Installing update in the background…"
                              : updateInfo?.updateAvailable
                                ? updateInfo.canInstallInPlace
                                  ? `${updateInfo.assetSize ? `${formatBytes(updateInfo.assetSize)} · ` : ""}Installs in the background`
                                  : updateInfo.assetName
                                    ? `${updateInfo.assetName}${updateInfo.assetSize ? ` · ${formatBytes(updateInfo.assetSize)}` : ""}`
                                    : "Open GitHub Releases to download"
                                : updateInfo
                                  ? "Up to date with GitHub Releases"
                                  : "Source: github.com/devxsaurav/mirror"}
                      </div>
                    </div>
                    {installedUpdate?.needsRestart ? (
                      <button
                        type="button"
                        disabled={restartingForUpdate}
                        onClick={onRestartForUpdate}
                        className="btn-press h-8 px-3 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-60 shrink-0"
                      >
                        {restartingForUpdate ? (
                          <Loader2 className="h-3.5 w-3.5 animate-spin" />
                        ) : (
                          <RotateCw className="h-3.5 w-3.5" />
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
                              className="btn-press h-8 px-3 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                            >
                              <Download className="h-3.5 w-3.5" />
                              <span>{getManualUpdateOpenLabel(installedUpdate.filePath)}</span>
                            </button>
                            <button
                              type="button"
                              onClick={() => onOpenUpdate(true)}
                              className="btn-press h-8 px-2.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[#f4f4f6] text-[12px] inline-flex items-center cursor-pointer"
                              title="Open folder"
                              aria-label="Open update folder"
                            >
                              <FolderOpen className="h-3.5 w-3.5" />
                            </button>
                            {updateInfo.assetUrl && (
                              <button
                                type="button"
                                disabled={updateProgress !== null}
                                onClick={onDownloadUpdate}
                                className="btn-press h-8 px-2.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[#d4d4dc] text-[12px] font-medium inline-flex items-center gap-1 cursor-pointer disabled:opacity-50"
                                title="Re-download update file"
                              >
                                <RefreshCw className="h-3.5 w-3.5" />
                                <span>Re-download</span>
                              </button>
                            )}
                          </>
                        ) : updateInfo.assetUrl ? (
                          <button
                            type="button"
                            disabled={updateProgress !== null}
                            onClick={onDownloadUpdate}
                            className="btn-press h-8 px-3 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                          >
                            {updateProgress ? (
                              <Loader2 className="h-3.5 w-3.5 animate-spin" />
                            ) : (
                              <Download className="h-3.5 w-3.5" />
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
                              .catch((err) => onToast(`Could not open link: ${err}`));
                          }}
                          className="btn-press h-8 px-2.5 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[#f4f4f6] text-[12px] inline-flex items-center gap-1"
                          title="Open GitHub Release"
                          aria-label="Open GitHub Release"
                        >
                          <ExternalLink className="h-3.5 w-3.5" />
                        </a>
                      </div>
                    ) : (
                      <button
                        type="button"
                        disabled={checkingUpdate}
                        onClick={onCheckUpdates}
                        className="btn-press h-8 px-3 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[#f4f4f6] text-[12px] font-medium inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 shrink-0"
                      >
                        {checkingUpdate ? (
                          <Loader2 className="h-3.5 w-3.5 animate-spin" />
                        ) : (
                          <RefreshCw className="h-3.5 w-3.5" />
                        )}
                        <span>Check for updates</span>
                      </button>
                    )}
                  </div>
                  {updateProgress && (
                    <div className="space-y-1">
                      <div className="h-1 rounded-full bg-white/[0.08] overflow-hidden">
                        <div
                          className={`h-full bg-[#f4f4f6] transition-[width] duration-150 ${
                            updateProgress.stage === "installing" ? "animate-pulse" : ""
                          }`}
                          style={{
                            width: `${
                              updateProgress.stage === "installing"
                                ? 100
                                : Math.max(4, updateProgress.progress)
                            }%`,
                          }}
                        />
                      </div>
                      <p className="font-mono-num text-[11px] text-[#8a8a98]">
                        {updateProgress.stage === "installing"
                          ? "Applying update in the background…"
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

            {/* System & Requirements */}
            <section className="space-y-2">
              <div className="flex items-center justify-between">
                <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                  System & Requirements
                </h2>
                <button
                  type="button"
                  onClick={onRecheckDeps}
                  className="text-[11.5px] text-[#858593] hover:text-[#d4d4dc] inline-flex items-center gap-1 cursor-pointer"
                >
                  <RefreshCw className="h-3 w-3" />
                  <span>Recheck</span>
                </button>
              </div>
              <div className="rounded-xl bg-[#111115] border border-white/[0.07] divide-y divide-white/[0.06]">
                <div className="px-4 py-3 flex items-center justify-between gap-4">
                  <div className="min-w-0">
                    <div className="text-[13px] font-medium text-[#f4f4f6]">
                      Embedded video codecs
                    </div>
                    <div className="text-[11.5px] text-[#858593] truncate">
                      {embeddedCodecsReady
                        ? dependencies?.platform === "windows"
                          ? "WebView2 + Windows Media Foundation"
                          : dependencies?.platform === "macos"
                            ? "WKWebView + macOS AVFoundation"
                            : "GStreamer MP4 & AAC plugins ready"
                        : "Install gst-plugins-good & gst-libav"}
                    </div>
                  </div>
                  <span
                    className={`font-mono-num text-[11px] px-2 py-0.5 rounded inline-flex items-center gap-1 shrink-0 ${
                      embeddedCodecsReady
                        ? "bg-emerald-500/15 text-emerald-300"
                        : "bg-amber-500/15 text-amber-300"
                    }`}
                  >
                    {embeddedCodecsReady && <Check className="h-3 w-3" />}
                    {embeddedCodecsReady ? "Ready" : "Missing"}
                  </span>
                </div>

                <div className="px-4 py-3 space-y-2">
                  <div className="flex items-center justify-between gap-4">
                    <div className="min-w-0">
                      <div className="text-[13px] font-medium text-[#f4f4f6]">
                        ffmpeg (Offline downloads)
                      </div>
                      <div
                        className="font-mono-num text-[11px] text-[#858593] truncate"
                        title={dependencies?.ffmpegPath ?? undefined}
                      >
                        {ffmpegAvailable
                          ? dependencies?.ffmpegPath || "Detected"
                          : "Required for downloading MP4 files"}
                      </div>
                    </div>
                    {ffmpegAvailable ? (
                      <span className="font-mono-num text-[11px] px-2 py-0.5 rounded bg-emerald-500/15 text-emerald-300 inline-flex items-center gap-1 shrink-0">
                        <Check className="h-3 w-3" />
                        Ready
                      </span>
                    ) : dependencies?.canAutoInstallFfmpeg && !isMac ? (
                      <button
                        type="button"
                        disabled={depProgress !== null}
                        onClick={onInstallFfmpeg}
                        className="btn-press h-8 px-3 rounded-lg bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[12px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 shrink-0"
                      >
                        {depProgress?.tool === "ffmpeg" ? (
                          <Loader2 className="h-3.5 w-3.5 animate-spin" />
                        ) : (
                          <Download className="h-3.5 w-3.5" />
                        )}
                        <span>
                          {depProgress?.tool === "ffmpeg" ? "Installing…" : "Install"}
                        </span>
                      </button>
                    ) : (
                      <span className="font-mono-num text-[11px] px-2 py-0.5 rounded bg-white/[0.06] text-[#8a8a98] shrink-0">
                        Not installed
                      </span>
                    )}
                  </div>
                  {depProgress?.tool === "ffmpeg" && (
                    <div className="space-y-1">
                      <div className="h-1 rounded-full bg-white/[0.08] overflow-hidden">
                        <div
                          className="h-full bg-[#f4f4f6] transition-[width] duration-200"
                          style={{ width: `${Math.max(4, depProgress.progress)}%` }}
                        />
                      </div>
                      <p className="font-mono-num text-[11px] text-[#8a8a98]">
                        {depProgress.stage} ({Math.round(depProgress.progress)}%)
                      </p>
                    </div>
                  )}
                  {!ffmpegAvailable && isMac && (
                    <div className="pt-1 space-y-2">
                      <div className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 rounded-lg bg-[#0a0a0d] border border-white/[0.07]">
                        <div className="flex items-center gap-2 min-w-0">
                          <Terminal className="h-3.5 w-3.5 text-[#858593] shrink-0" />
                          <code className="font-mono-num text-[12px] text-[#f4f4f6] truncate select-all">
                            brew install ffmpeg
                          </code>
                        </div>
                        <div className="flex items-center gap-1.5 shrink-0">
                          {dependencies?.canAutoInstallFfmpeg && (
                            <button
                              type="button"
                              disabled={launchingTerminal}
                              onClick={handleRunFfmpegInTerminal}
                              className="btn-press h-7 px-2.5 rounded-md bg-[#f4f4f6] hover:bg-white text-[#08080a] text-[11.5px] font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-60"
                            >
                              {launchingTerminal ? (
                                <Loader2 className="h-3 w-3 animate-spin" />
                              ) : (
                                <Terminal className="h-3 w-3" />
                              )}
                              <span>{launchingTerminal ? "Opening…" : "Run in Terminal"}</span>
                            </button>
                          )}
                          <button
                            type="button"
                            onClick={handleCopyBrewFfmpeg}
                            className="btn-press h-7 px-2.5 rounded-md bg-white/[0.08] hover:bg-white/[0.14] text-[#f4f4f6] text-[11.5px] font-medium inline-flex items-center gap-1 cursor-pointer"
                          >
                            {copiedBrewCmd ? (
                              <Check className="h-3 w-3 text-emerald-300" />
                            ) : (
                              <Copy className="h-3 w-3" />
                            )}
                            <span>{copiedBrewCmd ? "Copied" : "Copy"}</span>
                          </button>
                        </div>
                      </div>
                      <p className="text-[11px] text-[#858593]">
                        {dependencies?.canAutoInstallFfmpeg
                          ? "Homebrew detected. Launch in Terminal or copy the command, then click Recheck. "
                          : "Install Homebrew (brew.sh), run the command in Terminal, then click Recheck. "}
                        Mirror checks{" "}
                        <span className="font-mono-num text-[#9b9ba8]">/opt/homebrew/bin</span>,{" "}
                        <span className="font-mono-num text-[#9b9ba8]">/usr/local/bin</span>, and PATH.
                      </p>
                    </div>
                  )}
                </div>

                <div className="px-4 py-3 flex items-center justify-between gap-4">
                  <div className="min-w-0">
                    <div className="text-[13px] font-medium text-[#f4f4f6]">
                      mpv (Optional external player)
                    </div>
                    <div
                      className="font-mono-num text-[11px] text-[#858593] truncate"
                      title={dependencies?.mpvPath ?? undefined}
                    >
                      {mpvAvailable
                        ? dependencies?.mpvPath || "Detected"
                        : isMac
                          ? "Optional — install via brew install mpv or mpv.app"
                          : "Optional hardware-accelerated external window"}
                    </div>
                  </div>
                  {mpvAvailable ? (
                    <span className="font-mono-num text-[11px] px-2 py-0.5 rounded bg-emerald-500/15 text-emerald-300 inline-flex items-center gap-1 shrink-0">
                      <Check className="h-3 w-3" />
                      Ready
                    </span>
                  ) : dependencies?.canAutoInstallMpv ? (
                    <button
                      type="button"
                      disabled={depProgress !== null}
                      onClick={onInstallMpv}
                      className="btn-press h-8 px-3 rounded-lg bg-white/[0.08] hover:bg-white/[0.14] text-[#f4f4f6] text-[12px] font-medium inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 shrink-0"
                    >
                      {depProgress?.tool === "mpv" ? (
                        <Loader2 className="h-3.5 w-3.5 animate-spin" />
                      ) : (
                        <Download className="h-3.5 w-3.5" />
                      )}
                      <span>
                        {depProgress?.tool === "mpv" ? "Installing…" : "Install"}
                      </span>
                    </button>
                  ) : (
                    <span className="font-mono-num text-[11px] px-2 py-0.5 rounded bg-white/[0.06] text-[#8a8a98] shrink-0">
                      Optional
                    </span>
                  )}
                </div>
              </div>
            </section>
          </div>
        </div>

        {/* Discord Rich Presence */}
        <DiscordSettings onToast={onToast} />

        {/* Advanced / API Overrides */}
        <section className="space-y-2">
          <div className="flex items-center justify-between gap-3">
            <div>
              <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
                Advanced / API
              </h2>
              <p className="text-[11.5px] text-[#858593]">
                Override upstream NetMirror endpoints and headers if defaults change.
              </p>
            </div>
            <button
              type="button"
              onClick={() => {
                const defaults = { ...DEFAULT_API_CONFIG };
                setApiDraft(defaults);
                onUpdateSettings({ ...settings, apiConfig: defaults });
                onToast("API settings reset to defaults");
              }}
              className="btn-press h-8 px-3 rounded-lg bg-white/[0.06] hover:bg-white/[0.11] text-[12px] font-medium text-[#d4d4dc] cursor-pointer shrink-0"
            >
              Reset to defaults
            </button>
          </div>
          <div className="rounded-xl bg-[#111115] border border-white/[0.07] p-4 space-y-3">
            <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
              <label className="space-y-1 block">
                <span className="text-[12px] font-medium text-[#c8c8d2]">Base URL</span>
                <input
                  type="text"
                  value={apiDraft.baseUrl}
                  onChange={(e) => setApiDraft((prev) => ({ ...prev, baseUrl: e.target.value }))}
                  placeholder={DEFAULT_API_CONFIG.baseUrl}
                  spellCheck={false}
                  className="input-shell w-full h-9 px-3 rounded-lg font-mono-num text-[12px] text-[#f4f4f6] placeholder-[#858593] outline-none"
                />
              </label>
              <label className="space-y-1 block">
                <span className="text-[12px] font-medium text-[#c8c8d2]">Stream Referer</span>
                <input
                  type="text"
                  value={apiDraft.streamReferer}
                  onChange={(e) =>
                    setApiDraft((prev) => ({ ...prev, streamReferer: e.target.value }))
                  }
                  placeholder={DEFAULT_API_CONFIG.streamReferer}
                  spellCheck={false}
                  className="input-shell w-full h-9 px-3 rounded-lg font-mono-num text-[12px] text-[#f4f4f6] placeholder-[#858593] outline-none"
                />
              </label>
              <label className="space-y-1 block">
                <span className="text-[12px] font-medium text-[#c8c8d2]">X-Requested-With</span>
                <input
                  type="text"
                  value={apiDraft.requestedWith}
                  onChange={(e) =>
                    setApiDraft((prev) => ({ ...prev, requestedWith: e.target.value }))
                  }
                  placeholder={DEFAULT_API_CONFIG.requestedWith}
                  spellCheck={false}
                  className="input-shell w-full h-9 px-3 rounded-lg font-mono-num text-[12px] text-[#f4f4f6] placeholder-[#858593] outline-none"
                />
              </label>
              <label className="space-y-1 block">
                <span className="text-[12px] font-medium text-[#c8c8d2]">User-Agent</span>
                <input
                  type="text"
                  value={apiDraft.userAgent}
                  onChange={(e) =>
                    setApiDraft((prev) => ({ ...prev, userAgent: e.target.value }))
                  }
                  placeholder={DEFAULT_API_CONFIG.userAgent}
                  spellCheck={false}
                  className="input-shell w-full h-9 px-3 rounded-lg font-mono-num text-[12px] text-[#f4f4f6] placeholder-[#858593] outline-none"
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
                  onToast("API settings saved");
                }}
                className={`btn-press h-8.5 px-4 rounded-lg text-[12.5px] font-semibold transition-colors ${
                  apiDirty
                    ? "bg-[#f4f4f6] hover:bg-white text-[#08080a] cursor-pointer"
                    : "bg-white/[0.06] text-[#858593] cursor-not-allowed"
                }`}
              >
                Save API overrides
              </button>
            </div>
          </div>
        </section>

        {/* Full-width Keyboard Shortcuts Reference (3 cols on wide desktop) */}
        <section className="space-y-2">
          <h2 className="text-[12.5px] font-medium text-[#8a8a98]">
            Keyboard Shortcuts
          </h2>
          <div className="rounded-xl border border-white/[0.07] bg-[#111115] grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 overflow-hidden">
            {shortcuts.map(([keys, desc]) => (
              <div
                key={keys}
                className="px-4 py-2.5 bg-[#111115] border-b border-r border-white/[0.06] -mb-px -mr-px flex items-center justify-between gap-3"
              >
                <span className="text-[13px] text-[#c8c8d2]">{desc}</span>
                <kbd className="font-mono-num text-[11px] px-2 py-0.5 rounded bg-white/[0.05] text-[#f4f4f6] shrink-0">
                  {keys}
                </kbd>
              </div>
            ))}
          </div>
        </section>

        <p className="text-[11.5px] text-[#858593]">
          Mirror is an independent open-source client for macOS, Windows, Linux, Android, and iOS. All catalog and streaming APIs are third-party services outside our control.
        </p>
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
  return (
    <div className="px-4 py-3.5 flex items-center justify-between gap-4">
      <div>
        <div id={labelId} className="text-[13.5px] font-medium text-[#f4f4f6]">
          {label}
        </div>
        {note && <div className="text-[11.5px] text-[#858593]">{note}</div>}
      </div>
      <button
        type="button"
        role="switch"
        aria-checked={checked}
        aria-labelledby={labelId}
        onClick={() => onChange(!checked)}
        className={`relative w-9.5 h-5.5 rounded-full transition-colors duration-150 cursor-pointer shrink-0 ${
          checked ? "bg-[#f4f4f6]" : "bg-white/[0.12]"
        }`}
      >
        <span
          className={`absolute top-0.5 left-0.5 h-4.5 w-4.5 rounded-full bg-[#08080a] transition-transform duration-150 ${
            checked ? "translate-x-4" : "translate-x-0"
          }`}
        />
      </button>
    </div>
  );
}
