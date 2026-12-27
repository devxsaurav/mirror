import { DEFAULT_CONCURRENT_DOWNLOADS, MAX_CONCURRENT_DOWNLOADS } from "@mirror/client";
import { formatUserError } from "../errors";
import { useEffect, useRef, useState } from "react";
import {
  Check,
  ChevronDown,
  Copy,
  Download,
  ExternalLink,
  Send,
  KeyRound,
  Loader2,
  Plus,
  RefreshCw,
  RotateCcw,
  Trash2,
} from "lucide-react";
import {
  DEFAULT_ANIME_PROVIDER_OPTIONS,
  DEFAULT_API_CONFIG,
  formatBytes,
  normalizeApiConfig,
  patchAnimePreferencesInSettings,
  providersToOptions,
  resolveAnimePreferences,
  useLibraryStore,
  writeLocalAnimePreferences,
  type AnimeAudioEdition,
  type AnimeProviderInfo,
  type AnimeSkipMode,
  type AppSettings,
  type CacheStats,
  type PlatformCapabilities,
  type TokenStatus,
  type UpdateInfo,
} from "@mirror/client";
import { MalImportSection, Select } from "@mirror/ui";
import { api } from "../api";
import { Avatar } from "../profiles/Avatar";
import { useProfiles } from "../profiles/context";
import {
  ALTSTORE_SOURCE_URL,
  buildAltStoreSourceUrl,
  buildSideStoreSourceUrl,
  copyToClipboard,
} from "../updates";
import { TELEGRAM_URL } from "../community";
import { DiscordMark } from "./DiscordInviteModal";

const CONCURRENT_DOWNLOAD_OPTIONS = Array.from({ length: MAX_CONCURRENT_DOWNLOADS }, (_, i) => ({
  value: String(i + 1),
  label: String(i + 1),
}));

const DOWNLOAD_AUDIO_OPTIONS = [
  { value: "all", label: "All languages" },
  { value: "preferred", label: "Preferred audio only" },
];

interface SettingsViewProps {
  version: string;
  settings: AppSettings;
  capabilities: PlatformCapabilities;
  tokenStatus: TokenStatus;
  cacheStats: CacheStats;
  downloadsBytes: number;
  updateInfo: UpdateInfo | null;
  checkingUpdate: boolean;
  updateError: string | null;
  onCheckUpdates: () => void;
  onOpenExternalUrl: (url: string, fallbackMessage?: string) => void;
  onSaveSettings: (next: AppSettings) => Promise<void>;
  onClearCaches: () => Promise<void>;
  onOpenOtp: () => void;
  discordInviteAvailable: boolean;
  onOpenDiscord: () => void;
  onToast: (msg: string) => void;
}

const LANGUAGE_OPTIONS = [
  { value: "en", label: "English" },
  { value: "hi", label: "Hindi" },
  { value: "ta", label: "Tamil" },
  { value: "te", label: "Telugu" },
  { value: "ml", label: "Malayalam" },
  { value: "kn", label: "Kannada" },
  { value: "ja", label: "Japanese" },
  { value: "ko", label: "Korean" },
  { value: "es", label: "Spanish" },
  { value: "fr", label: "French" },
  { value: "de", label: "German" },
];

const SUBTITLE_OPTIONS = [{ value: "off", label: "Off" }, ...LANGUAGE_OPTIONS];

const ANIME_SKIP_OPTIONS: { value: AnimeSkipMode; label: string }[] = [
  { value: "manual", label: "Manual" },
  { value: "auto", label: "Auto" },
  { value: "off", label: "Off" },
];

const FOCUS_RING =
  "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#e5a93b]/60";

export function SettingsView({
  version,
  settings,
  capabilities,
  tokenStatus,
  cacheStats,
  downloadsBytes,
  updateInfo,
  checkingUpdate,
  updateError,
  onCheckUpdates,
  onOpenExternalUrl,
  onSaveSettings,
  onClearCaches,
  onOpenOtp,
  discordInviteAvailable,
  onOpenDiscord,
  onToast,
}: SettingsViewProps) {
  const profiles = useProfiles();
  const apiCfg = normalizeApiConfig(settings.apiConfig);
  const [baseUrl, setBaseUrl] = useState(apiCfg.baseUrl);
  const [streamReferer, setStreamReferer] = useState(apiCfg.streamReferer);
  const [savingApi, setSavingApi] = useState(false);
  const [animePrefs, setAnimePrefs] = useState(() => resolveAnimePreferences(settings));
  const [animeProviders, setAnimeProviders] = useState<AnimeProviderInfo[]>([]);
  const [copiedTarget, setCopiedTarget] = useState<"source" | "ipa" | null>(null);
  const copiedTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    return () => {
      if (copiedTimerRef.current) clearTimeout(copiedTimerRef.current);
    };
  }, []);

  const handleCopyUrl = async (target: "source" | "ipa", url: string, toastMessage: string) => {
    const ok = await copyToClipboard(url);
    if (ok) {
      setCopiedTarget(target);
      if (copiedTimerRef.current) clearTimeout(copiedTimerRef.current);
      copiedTimerRef.current = setTimeout(() => setCopiedTarget(null), 1800);
      onToast(toastMessage);
    } else {
      onToast("Couldn't copy link to clipboard");
    }
  };

  useEffect(() => {
    setBaseUrl(apiCfg.baseUrl);
    setStreamReferer(apiCfg.streamReferer);
  }, [apiCfg.baseUrl, apiCfg.streamReferer]);

  useEffect(() => {
    setAnimePrefs(resolveAnimePreferences(settings));
  }, [settings]);

  useEffect(() => {
    let cancelled = false;
    api
      .listAnimeProviders()
      .then((list) => {
        if (!cancelled && Array.isArray(list)) {
          setAnimeProviders(list);
        }
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, []);

  const animeProviderOptions = (
    animeProviders.length > 0
      ? providersToOptions(animeProviders)
      : DEFAULT_ANIME_PROVIDER_OPTIONS
  ).map((o) => ({
    value: o.id,
    label: o.label,
    hint: o.note,
  }));

  const updateAnimePref = async (
    patch: Partial<{
      audioEdition: AnimeAudioEdition;
      provider: string;
      skipIntroMode: AnimeSkipMode;
      skipOutroMode: AnimeSkipMode;
    }>,
  ) => {
    const nextPrefs = { ...animePrefs, ...patch };
    setAnimePrefs(nextPrefs);
    writeLocalAnimePreferences(nextPrefs);
    try {
      await onSaveSettings(patchAnimePreferencesInSettings(settings, nextPrefs));
    } catch {
      // Local preferences are already persisted even if backend settings omit anime fields.
    }
  };

  const toggleSetting = async <K extends keyof AppSettings>(key: K, value: AppSettings[K]) => {
    try {
      await onSaveSettings({ ...settings, [key]: value });
    } catch (e) {
      onToast(formatUserError(e, `Could not save setting. Try again.`).summary);
    }
  };

  const handleSaveApi = async (e: React.FormEvent) => {
    e.preventDefault();
    setSavingApi(true);
    try {
      await onSaveSettings({
        ...settings,
        apiConfig: normalizeApiConfig({
          ...apiCfg,
          baseUrl,
          streamReferer,
        }),
      });
      onToast("Server settings saved");
    } catch (err) {
      onToast(formatUserError(err, `Couldn't save server settings. Try again.`).summary);
    } finally {
      setSavingApi(false);
    }
  };

  const handleResetApi = async () => {
    const prevBaseUrl = baseUrl;
    const prevStreamReferer = streamReferer;
    setBaseUrl(DEFAULT_API_CONFIG.baseUrl);
    setStreamReferer(DEFAULT_API_CONFIG.streamReferer);
    try {
      await onSaveSettings({ ...settings, apiConfig: { ...DEFAULT_API_CONFIG } });
      onToast("Server settings reset to defaults");
    } catch (err) {
      setBaseUrl(prevBaseUrl);
      setStreamReferer(prevStreamReferer);
      onToast(formatUserError(err, `Couldn't reset server settings. Try again.`).summary);
    }
  };

  const handleClearCaches = async () => {
    try {
      await onClearCaches();
    } catch (err) {
      onToast(formatUserError(err, `Could not clear caches. Try again.`).summary);
    }
  };

  return (
    <div className="h-full flex flex-col overflow-hidden">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] pb-3">
        <div className="pt-2 flex items-baseline justify-between max-w-[680px] lg:max-w-[1040px] mx-auto w-full">
          <h1 className="font-display text-[20px] font-semibold text-[#f4f4f6]">Settings</h1>
          <span className="tabular-nums text-[12.5px] text-[#838391]">v{version}</span>
        </div>
      </header>

      <div className="flex-1 overflow-y-auto scroll-touch pl-[calc(16px+env(safe-area-inset-left,0px))] pr-[calc(16px+env(safe-area-inset-right,0px))] py-5 pb-12">
        <div className="mx-auto w-full max-w-[680px] lg:max-w-[1040px] grid grid-cols-1 lg:grid-cols-2 gap-6 items-start">
          <div className="space-y-6">
            {profiles && (
              <section className="space-y-2">
                <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">Profile</h2>
                <div className="rounded-xl bg-[#111115] border border-white/[0.075] p-3 flex items-center gap-3">
                  <Avatar avatarId={profiles.current.avatarId} name={profiles.current.name} className="h-11 w-11 rounded-xl" />
                  <span className="flex-1 min-w-0 truncate text-[14px] font-medium">{profiles.current.name}</span>
                  <button type="button" onClick={profiles.openSwitcher} className={`btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.08] text-[13px] font-medium cursor-pointer ${FOCUS_RING}`}>
                    Switch profile
                  </button>
                </div>
              </section>
            )}

            {/* Playback verification */}
            <section className="space-y-2">
              <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">Playback verification</h2>
              <div className="rounded-xl bg-[#111115] border border-white/[0.075] divide-y divide-white/[0.06]">
                <div className="px-4 py-3 flex flex-wrap items-center justify-between gap-3">
                  <div className="min-w-0">
                    <div className="text-[14px] font-medium text-[#f4f4f6]">
                      {tokenStatus.hasToken ? "Verified" : "Verification needed"}
                    </div>
                    <div className="text-[12px] tabular-nums text-[#838391]">
                      {tokenStatus.hasToken && tokenStatus.ageHours !== null
                        ? `Verified ${tokenStatus.ageHours.toFixed(1)}h ago`
                        : "Required before streaming or downloading"}
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={onOpenOtp}
                    className={`btn-press min-h-[44px] px-3.5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 shrink-0 cursor-pointer ${FOCUS_RING}`}
                  >
                    <KeyRound className="h-4 w-4" aria-hidden="true" />
                    <span>{tokenStatus.hasToken ? "Verify again" : "Verify playback"}</span>
                  </button>
                </div>
              </div>
            </section>

            {/* Playback */}
            <section className="space-y-2">
              <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">Playback</h2>
              <div className="rounded-xl bg-[#111115] border border-white/[0.075] divide-y divide-white/[0.06]">
                <div className="px-4 py-3 flex items-center justify-between gap-3">
                  <div>
                    <div className="text-[14px] font-medium text-[#f4f4f6]">Auto-play next episode</div>
                    <div className="text-[12px] text-[#838391]">Plays the next episode after 8 seconds</div>
                  </div>
                  <button
                    type="button"
                    role="switch"
                    aria-label="Auto-play next episode"
                    aria-checked={settings.autoNext}
                    onClick={() => void toggleSetting("autoNext", !settings.autoNext)}
                    className={`min-h-[44px] min-w-[48px] flex items-center justify-end shrink-0 cursor-pointer rounded-lg ${FOCUS_RING}`}
                  >
                    <span
                      aria-hidden="true"
                      className={`relative w-12 h-7 rounded-full transition-colors ${
                        settings.autoNext ? "bg-[#f4f4f6]" : "bg-white/[0.14]"
                      }`}
                    >
                      <span
                        className={`absolute top-0.5 left-0.5 h-6 w-6 rounded-full transition-transform ${
                          settings.autoNext ? "translate-x-5 bg-[#08080a]" : "translate-x-0 bg-[#f4f4f6]"
                        }`}
                      />
                    </span>
                  </button>
                </div>

            <div className="px-4 py-3 flex flex-wrap items-center justify-between gap-3">
              <span className="text-[14px] font-medium text-[#f4f4f6]">Preferred audio</span>
              <Select
                ariaLabel="Preferred audio language"
                value={settings.defaultAudioLang || "en"}
                onChange={(val) => void toggleSetting("defaultAudioLang", val)}
                minWidth={136}
                className="ios-select"
                options={LANGUAGE_OPTIONS}
              />
            </div>

            <div className="px-4 py-3 flex flex-wrap items-center justify-between gap-3">
              <span className="text-[14px] font-medium text-[#f4f4f6]">Preferred subtitles</span>
              <Select
                ariaLabel="Preferred subtitle language"
                value={settings.defaultSubLang || "en"}
                onChange={(val) => void toggleSetting("defaultSubLang", val)}
                minWidth={136}
                className="ios-select"
                options={SUBTITLE_OPTIONS}
              />
            </div>
          </div>
        </section>

        {/* Anime */}
        <section className="space-y-2">
          <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">Anime</h2>
          <div className="rounded-xl bg-[#111115] border border-white/[0.075] divide-y divide-white/[0.06]">
            <div className="px-4 py-3 flex flex-wrap items-center justify-between gap-3">
              <div className="min-w-0">
                <div className="text-[14px] font-medium text-[#f4f4f6]">Default audio</div>
                <div className="text-[12px] text-[#838391]">Edition used for new anime</div>
              </div>
              <div
                role="group"
                aria-label="Default anime audio edition"
                className="flex items-center bg-[#0b0b0e] border border-white/[0.08] rounded-xl p-1 gap-0.5 shrink-0"
              >
                {(
                  [
                    { id: "sub", label: "Sub" },
                    { id: "dub", label: "Dub" },
                  ] as const
                ).map((opt) => {
                  const active = animePrefs.audioEdition === opt.id;
                  return (
                    <button
                      key={opt.id}
                      type="button"
                      aria-pressed={active}
                      onClick={() => void updateAnimePref({ audioEdition: opt.id })}
                      className={`btn-press min-h-[44px] min-w-[54px] px-3 rounded-lg text-[13px] font-medium cursor-pointer ${FOCUS_RING} ${
                        active
                          ? "bg-[#f4f4f6] text-[#08080a] font-semibold"
                          : "text-[#9b9ba8]"
                      }`}
                    >
                      {opt.label}
                    </button>
                  );
                })}
              </div>
            </div>

            <div className="px-4 py-3 flex flex-wrap items-center justify-between gap-3">
              <div className="min-w-0">
                <div className="text-[14px] font-medium text-[#f4f4f6]">Stream source</div>
                <div className="text-[12px] text-[#838391]">Picks the fastest source that works</div>
              </div>
              <Select
                ariaLabel="Preferred anime stream source"
                value={animePrefs.provider}
                onChange={(val) => void updateAnimePref({ provider: val })}
                minWidth={152}
                className="ios-select"
                options={animeProviderOptions}
              />
            </div>

            <div className="px-4 py-3 flex flex-wrap items-center justify-between gap-3">
              <div className="min-w-0">
                <div className="text-[14px] font-medium text-[#f4f4f6]">Skip intro</div>
                <div className="text-[12px] text-[#838391]">When opening timestamps exist</div>
              </div>
              <Select
                ariaLabel="Anime skip intro mode"
                value={animePrefs.skipIntroMode}
                onChange={(val) => void updateAnimePref({ skipIntroMode: val as AnimeSkipMode })}
                minWidth={120}
                className="ios-select"
                options={ANIME_SKIP_OPTIONS}
              />
            </div>

            <div className="px-4 py-3 flex flex-wrap items-center justify-between gap-3">
              <div className="min-w-0">
                <div className="text-[14px] font-medium text-[#f4f4f6]">Skip outro</div>
                <div className="text-[12px] text-[#838391]">When ending timestamps exist</div>
              </div>
              <Select
                ariaLabel="Anime skip outro mode"
                value={animePrefs.skipOutroMode}
                onChange={(val) => void updateAnimePref({ skipOutroMode: val as AnimeSkipMode })}
                minWidth={120}
                className="ios-select"
                options={ANIME_SKIP_OPTIONS}
              />
            </div>

            {profiles && profiles.profiles.length > 1 && (
              <p className="text-[12px] text-[#9b9ba8] px-1">
                Imports go to {profiles.current.name}’s library only.
              </p>
            )}
            <MalImportSection
              api={api}
              variant="ios"
              onWatchlistUpdated={() => useLibraryStore.getState().refreshLibrary(api)}
              onToast={onToast}
            />

            <div className="px-4 py-2.5 text-[12px] text-[#838391] leading-relaxed">
              Anime works without playback verification.
            </div>
          </div>
        </section>

        {/* Storage & Cache */}
        <section className="space-y-2">
          <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">Storage</h2>
          <div className="rounded-xl bg-[#111115] border border-white/[0.075] divide-y divide-white/[0.06]">
            <div className="px-4 py-3 flex items-center justify-between text-[14px]">
              <span className="text-[#f4f4f6]">Offline downloads</span>
              <span className="tabular-nums text-[#9b9ba8]">{formatBytes(downloadsBytes)}</span>
            </div>
            <div className="px-4 py-3 flex flex-wrap items-center justify-between gap-3">
              <span className="text-[14px] font-medium text-[#f4f4f6]">Downloads at once</span>
              <Select
                ariaLabel="Downloads at once"
                value={String(settings.maxConcurrentDownloads ?? DEFAULT_CONCURRENT_DOWNLOADS)}
                onChange={(val) => void toggleSetting("maxConcurrentDownloads", Number(val))}
                minWidth={96}
                className="ios-select"
                options={CONCURRENT_DOWNLOAD_OPTIONS}
              />
            </div>
            <div className="px-4 py-3 flex flex-wrap items-center justify-between gap-3">
              <span className="text-[14px] font-medium text-[#f4f4f6]">Audio to download</span>
              <Select
                ariaLabel="Audio to download"
                value={settings.downloadAudioLangs?.length ? "preferred" : "all"}
                onChange={(val) =>
                  void toggleSetting(
                    "downloadAudioLangs",
                    val === "preferred" ? [settings.defaultAudioLang || "en"] : [],
                  )
                }
                minWidth={172}
                className="ios-select"
                options={DOWNLOAD_AUDIO_OPTIONS}
              />
            </div>
            <div className="px-4 py-3 flex items-center justify-between gap-3">
              <div>
                <div className="text-[14px] font-medium text-[#f4f4f6]">Image & catalog cache</div>
                <div className="text-[12px] tabular-nums text-[#838391]">
                  {cacheStats.fileCount} files · {formatBytes(cacheStats.totalBytes)}
                </div>
              </div>
              <button
                type="button"
                onClick={() => void handleClearCaches()}
                className={`btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.06] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
              >
                <Trash2 className="h-4 w-4" aria-hidden="true" />
                <span>Clear</span>
              </button>
            </div>
          </div>
        </section>
          </div>

          <div className="space-y-6">
            {/* Updates & Sideload Source */}
            <section className="space-y-2">
              <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">Updates</h2>
              <div className="rounded-xl bg-[#111115] border border-white/[0.075] divide-y divide-white/[0.06]">
                <div className="px-4 py-3 flex items-center justify-between gap-3">
                  <div>
                    <div className="text-[14px] font-medium text-[#f4f4f6]">Auto-check for updates</div>
                    <div className="text-[12px] text-[#838391]">Check GitHub Releases on startup</div>
                  </div>
                  <button
                    type="button"
                    role="switch"
                    aria-label="Auto-check for updates"
                    aria-checked={settings.autoUpdate}
                    onClick={() => void toggleSetting("autoUpdate", !settings.autoUpdate)}
                    className={`min-h-[44px] min-w-[48px] flex items-center justify-end shrink-0 cursor-pointer rounded-lg ${FOCUS_RING}`}
                  >
                    <span
                      aria-hidden="true"
                      className={`relative w-12 h-7 rounded-full transition-colors ${
                        settings.autoUpdate ? "bg-[#f4f4f6]" : "bg-white/[0.14]"
                      }`}
                    >
                      <span
                        className={`absolute top-0.5 left-0.5 h-6 w-6 rounded-full transition-transform ${
                          settings.autoUpdate ? "translate-x-5 bg-[#08080a]" : "translate-x-0 bg-[#f4f4f6]"
                        }`}
                      />
                    </span>
                  </button>
                </div>

            <div className="px-4 py-3 space-y-3">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[#f4f4f6]">
                    {updateInfo?.updateAvailable
                      ? `Mirror v${updateInfo.latestVersion} available`
                      : `Installed v${version}`}
                  </div>
                  {updateError ? (
                    <div
                      role="alert"
                      className="text-[12px] text-rose-300 break-words leading-snug mt-0.5"
                    >
                      {updateError}
                    </div>
                  ) : (
                    <div className="text-[12px] tabular-nums text-[#838391] truncate">
                      {updateInfo?.updateAvailable
                        ? updateInfo.assetSize
                          ? `${formatBytes(updateInfo.assetSize)} · ${updateInfo.assetName || "Unsigned IPA"}`
                          : updateInfo.assetName || "New iOS release published"
                        : updateInfo
                          ? "Up to date with GitHub Releases"
                          : "Source: github.com/devxsaurav/mirror"}
                    </div>
                  )}
                </div>
                <button
                  type="button"
                  disabled={checkingUpdate}
                  onClick={onCheckUpdates}
                  className={`btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.06] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center gap-1.5 shrink-0 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                >
                  {checkingUpdate ? (
                    <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" />
                  ) : (
                    <RefreshCw className="h-4 w-4" aria-hidden="true" />
                  )}
                  <span>{checkingUpdate ? "Checking…" : "Check now"}</span>
                </button>
              </div>

              {updateInfo?.updateAvailable &&
                (updateInfo.assetUrl ? (
                  <div className="space-y-2 pt-0.5">
                    <button
                      type="button"
                      onClick={() =>
                        onOpenExternalUrl(
                          buildSideStoreSourceUrl(),
                          "SideStore isn't installed — tap Download IPA or Copy IPA Link instead",
                        )
                      }
                      className={`btn-press w-full min-h-[44px] px-3 py-2 rounded-xl bg-[#e5a93b] text-[#08080a] text-[13px] leading-tight text-center font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                    >
                      <Download className="h-4 w-4 shrink-0" aria-hidden="true" />
                      <span>Update via SideStore Source</span>
                    </button>
                    <div className="grid grid-cols-2 gap-2">
                      <button
                        type="button"
                        onClick={() =>
                          onOpenExternalUrl(
                            buildAltStoreSourceUrl(),
                            "AltStore isn't installed — tap Download IPA or SideStore instead",
                          )
                        }
                        className={`btn-press min-h-[44px] px-2.5 py-2 rounded-xl bg-white/[0.1] text-[#f4f4f6] text-[12.5px] leading-tight text-center font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                      >
                        <Download className="h-4 w-4 shrink-0" aria-hidden="true" />
                        <span>AltStore Source</span>
                      </button>
                      <button
                        type="button"
                        onClick={() =>
                          onOpenExternalUrl(
                            updateInfo.assetUrl!,
                            "Could not open IPA download link in Safari",
                          )
                        }
                        className={`btn-press min-h-[44px] px-2.5 py-2 rounded-xl bg-white/[0.06] text-[#f4f4f6] text-[12.5px] leading-tight text-center font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                      >
                        <Download className="h-4 w-4 shrink-0" aria-hidden="true" />
                        <span>Download IPA</span>
                      </button>
                      <button
                        type="button"
                        onClick={() =>
                          void handleCopyUrl(
                            "ipa",
                            updateInfo.assetUrl!,
                            "IPA link copied — paste in SideStore, Feather, ESign, or LiveContainer",
                          )
                        }
                        className={`btn-press min-h-[44px] px-2.5 py-2 rounded-xl bg-white/[0.06] text-[#f4f4f6] text-[12.5px] leading-tight text-center font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                      >
                        {copiedTarget === "ipa" ? (
                          <Check className="h-4 w-4 shrink-0 text-[#e5a93b]" aria-hidden="true" />
                        ) : (
                          <Copy className="h-4 w-4 shrink-0" aria-hidden="true" />
                        )}
                        <span>{copiedTarget === "ipa" ? "Copied" : "Copy IPA Link"}</span>
                      </button>
                      <button
                        type="button"
                        onClick={() =>
                          onOpenExternalUrl(
                            updateInfo.releaseUrl,
                            "Could not open release notes in Safari",
                          )
                        }
                        className={`btn-press min-h-[44px] px-2.5 py-2 rounded-xl bg-white/[0.06] text-[#d4d4dc] text-[12.5px] leading-tight text-center font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                      >
                        <ExternalLink className="h-4 w-4 shrink-0" aria-hidden="true" />
                        <span>Release Notes</span>
                      </button>
                    </div>
                    <p className="text-[11.5px] text-[#838391] leading-relaxed">
                      Connect LocalDevVPN + Wi-Fi before updating in SideStore. If you installed
                      Mirror manually before, install once from the Source to enable in-place updates.
                    </p>
                  </div>
                ) : (
                  <div className="pt-0.5">
                    <button
                      type="button"
                      onClick={() =>
                        onOpenExternalUrl(
                          updateInfo.releaseUrl,
                          "Could not open release notes in Safari",
                        )
                      }
                      className={`btn-press w-full min-h-[44px] px-3.5 rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                    >
                      <ExternalLink className="h-4 w-4" aria-hidden="true" />
                      <span>Release Notes</span>
                    </button>
                  </div>
                ))}
            </div>

            <div className="px-4 py-3 space-y-2.5">
              <div>
                <div className="text-[14px] font-medium text-[#f4f4f6]">
                  Sideload Source
                </div>
                <div className="text-[12px] text-[#838391]">
                  Subscribe once for automatic updates in SideStore, AltStore, Feather, or ESign
                </div>
              </div>
              <div className="grid grid-cols-2 gap-2">
                <button
                  type="button"
                  onClick={() =>
                    onOpenExternalUrl(
                      buildSideStoreSourceUrl(),
                      "SideStore isn't installed — copy the source URL below instead",
                    )
                  }
                  className={`btn-press min-h-[44px] px-2.5 py-2 rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[12.5px] leading-tight text-center font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                >
                  <Plus className="h-4 w-4 shrink-0 text-[#e5a93b]" aria-hidden="true" />
                  <span>Add to SideStore</span>
                </button>
                <button
                  type="button"
                  onClick={() =>
                    onOpenExternalUrl(
                      buildAltStoreSourceUrl(),
                      "AltStore isn't installed — copy the source URL below instead",
                    )
                  }
                  className={`btn-press min-h-[44px] px-2.5 py-2 rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[12.5px] leading-tight text-center font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer ${FOCUS_RING}`}
                >
                  <Plus className="h-4 w-4 shrink-0 text-[#e5a93b]" aria-hidden="true" />
                  <span>Add to AltStore</span>
                </button>
              </div>
              <div className="flex items-center gap-2 rounded-xl bg-[#0b0b0e] border border-white/[0.08] pl-3 pr-1.5 py-1">
                <code className="min-w-0 flex-1 truncate text-[11.5px] text-[#9b9ba8] font-mono">
                  {ALTSTORE_SOURCE_URL}
                </code>
                <button
                  type="button"
                  onClick={() =>
                    void handleCopyUrl(
                      "source",
                      ALTSTORE_SOURCE_URL,
                      "Source URL copied — paste in SideStore, AltStore, Feather, or ESign",
                    )
                  }
                  aria-label="Copy sideload source URL"
                  className={`btn-press min-h-[36px] px-2.5 rounded-lg bg-white/[0.08] text-[#f4f4f6] text-[12px] font-medium inline-flex items-center gap-1 shrink-0 cursor-pointer ${FOCUS_RING}`}
                >
                  {copiedTarget === "source" ? (
                    <Check className="h-3.5 w-3.5 text-[#e5a93b]" aria-hidden="true" />
                  ) : (
                    <Copy className="h-3.5 w-3.5" aria-hidden="true" />
                  )}
                  <span>{copiedTarget === "source" ? "Copied" : "Copy"}</span>
                </button>
              </div>
            </div>
          </div>
        </section>

        {/* Community */}
        <section className="space-y-2">
          <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">Community</h2>
          <div className="rounded-xl bg-[#111115] border border-white/[0.075]">
            <div className="px-4 py-3 flex items-center justify-between gap-3">
              <div className="flex items-center gap-3 min-w-0">
                <div className="h-9 w-9 rounded-xl bg-[#5865F2]/15 border border-[#7B86FF]/35 text-[#A5AEFF] flex items-center justify-center shrink-0">
                  <DiscordMark className="h-4.5 w-4.5" />
                </div>
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[#f4f4f6]">Mirror Discord</div>
                  <div className="text-[12px] text-[#838391] leading-snug">
                    {discordInviteAvailable
                      ? "Updates, recommendations, movie talks & bug reports"
                      : "Invite link currently unavailable"}
                  </div>
                </div>
              </div>
              <button
                type="button"
                onClick={onOpenDiscord}
                className={`btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center gap-1.5 shrink-0 cursor-pointer ${FOCUS_RING}`}
              >
                <span>{discordInviteAvailable ? "Join" : "Details"}</span>
                <ExternalLink className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            </div>
            <div className="border-t border-white/[0.075] px-4 py-3 flex items-center justify-between gap-3">
              <div className="flex items-center gap-3 min-w-0">
                <div className="h-9 w-9 rounded-xl bg-[#12354a] border border-[#65c7fa]/25 text-[#95dbff] flex items-center justify-center shrink-0">
                  <Send aria-hidden="true" className="h-4.5 w-4.5" />
                </div>
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[#f4f4f6]">Mirror Telegram</div>
                  <div className="text-[12px] text-[#838391] leading-snug">
                    Release notes and direct downloads
                  </div>
                </div>
              </div>
              <button
                type="button"
                aria-label="Join Mirror on Telegram"
                onClick={() => void api.openExternalUrl(TELEGRAM_URL).catch(() => onToast("Open t.me/getmirror in your browser"))}
                className={`btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center gap-1.5 shrink-0 cursor-pointer ${FOCUS_RING}`}
              >
                <span>Join</span>
                <ExternalLink className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            </div>
          </div>
        </section>

        {/* About & Sideload Info */}
        <section className="space-y-2">
          <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">About Mirror iOS</h2>
          <div className="rounded-xl bg-[#111115] border border-white/[0.075] divide-y divide-white/[0.06] text-[13px]">
            <div className="px-4 py-3 flex items-center justify-between gap-3">
              <span className="text-[#9b9ba8] shrink-0">Player engine</span>
              <span className="text-[#f4f4f6] text-right">
                {capabilities.nativePlayer ? "Native AVPlayer (PiP · AirPlay)" : "Embedded"}
              </span>
            </div>
            <div className="px-4 py-3 flex items-center justify-between gap-3">
              <span className="text-[#9b9ba8] shrink-0">Downloads</span>
              <span className="text-[#f4f4f6] text-right">Offline video</span>
            </div>
            <div className="px-4 py-3 text-[12px] text-[#838391] leading-relaxed">
              Distributed as a single-App-ID unsigned IPA (no extensions or App Groups) for
              SideStore, AltStore, Sideloadly, Feather, ESign, or LiveContainer. Free Apple IDs
              require refreshing every 7 days.
            </div>
          </div>
        </section>

        {/* Advanced (collapsed by default) */}
        <section className="space-y-2">
          <details className="group rounded-xl bg-[#111115] border border-white/[0.075]">
            <summary
              className={`list-none px-4 py-3.5 flex items-center justify-between gap-3 cursor-pointer rounded-xl text-[14px] font-medium text-[#f4f4f6] ${FOCUS_RING}`}
            >
              <span>Advanced</span>
              <ChevronDown
                className="h-4 w-4 text-[#9b9ba8] transition-transform duration-150 group-open:rotate-180"
                aria-hidden="true"
              />
            </summary>
            <form
              onSubmit={handleSaveApi}
              className="px-4 pb-4 pt-2 border-t border-white/[0.06] space-y-3"
            >
              <div className="space-y-1">
                <label htmlFor="ios-api-base" className="block text-[12px] text-[#9b9ba8]">
                  Custom server
                </label>
                <input
                  id="ios-api-base"
                  type="url"
                  value={baseUrl}
                  onChange={(e) => setBaseUrl(e.target.value)}
                  className="input-shell w-full min-h-[44px] px-3 rounded-lg text-[16px] text-[#f4f4f6] outline-none"
                />
              </div>

              <div className="space-y-1">
                <label htmlFor="ios-api-referer" className="block text-[12px] text-[#9b9ba8]">
                  Stream origin
                </label>
                <input
                  id="ios-api-referer"
                  type="url"
                  value={streamReferer}
                  onChange={(e) => setStreamReferer(e.target.value)}
                  className="input-shell w-full min-h-[44px] px-3 rounded-lg text-[16px] text-[#f4f4f6] outline-none"
                />
              </div>

              <div className="flex items-center justify-end gap-2 pt-1">
                <button
                  type="button"
                  disabled={savingApi}
                  onClick={() => void handleResetApi()}
                  className={`btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.06] text-[#d4d4dc] text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                >
                  <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>Reset</span>
                </button>
                <button
                  type="submit"
                  disabled={savingApi}
                  className={`btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 ${FOCUS_RING}`}
                >
                  {savingApi && <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />}
                  <span>{savingApi ? "Saving…" : "Save"}</span>
                </button>
              </div>
            </form>
          </details>
        </section>
          </div>
        </div>
      </div>
    </div>
  );
}
