import { useEffect, useState } from "react";
import {
  Download,
  ExternalLink,
  KeyRound,
  Loader2,
  Plus,
  RefreshCw,
  RotateCcw,
  Trash2,
} from "lucide-react";
import {
  DEFAULT_API_CONFIG,
  formatBytes,
  normalizeApiConfig,
  type AppSettings,
  type CacheStats,
  type PlatformCapabilities,
  type TokenStatus,
  type UpdateInfo,
} from "@mirror/client";
import { Select } from "@mirror/ui";
import {
  buildAltStoreInstallUrl,
  buildAltStoreSourceUrl,
  buildSideStoreInstallUrl,
  buildSideStoreSourceUrl,
} from "../updates";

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
  onToast,
}: SettingsViewProps) {
  const apiCfg = normalizeApiConfig(settings.apiConfig);
  const [baseUrl, setBaseUrl] = useState(apiCfg.baseUrl);
  const [streamReferer, setStreamReferer] = useState(apiCfg.streamReferer);
  const [savingApi, setSavingApi] = useState(false);

  useEffect(() => {
    setBaseUrl(apiCfg.baseUrl);
    setStreamReferer(apiCfg.streamReferer);
  }, [apiCfg.baseUrl, apiCfg.streamReferer]);

  const toggleSetting = async <K extends keyof AppSettings>(key: K, value: AppSettings[K]) => {
    try {
      await onSaveSettings({ ...settings, [key]: value });
    } catch (e) {
      onToast(`Could not save setting: ${String(e)}`);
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
      onToast("API endpoints saved");
    } catch (err) {
      onToast(`Could not save API endpoints: ${String(err)}`);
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
      onToast("API endpoints reset to defaults");
    } catch (err) {
      setBaseUrl(prevBaseUrl);
      setStreamReferer(prevStreamReferer);
      onToast(`Could not reset API endpoints: ${String(err)}`);
    }
  };

  const handleClearCaches = async () => {
    try {
      await onClearCaches();
    } catch (err) {
      onToast(`Could not clear caches: ${String(err)}`);
    }
  };

  return (
    <div className="h-full flex flex-col overflow-hidden">
      <header className="ios-header-bar shrink-0 border-b border-white/[0.065] px-4 pb-3">
        <div className="pt-2 flex items-baseline justify-between">
          <h1 className="font-display text-[20px] font-semibold text-[#f4f4f6]">Settings</h1>
          <span className="font-mono-num text-[12px] text-[#838391]">v{version}</span>
        </div>
      </header>

      <div className="flex-1 overflow-y-auto scroll-touch px-4 py-5 space-y-6 pb-12 max-w-[680px]">
        {/* Session */}
        <section className="space-y-2">
          <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">Playback Session</h2>
          <div className="rounded-xl bg-[#111115] border border-white/[0.075] divide-y divide-white/[0.06]">
            <div className="px-4 py-3 flex items-center justify-between gap-3">
              <div className="min-w-0">
                <div className="text-[14px] font-medium text-[#f4f4f6]">
                  {tokenStatus.hasToken ? "Verified" : "Verification required"}
                </div>
                <div className="text-[12px] font-mono-num text-[#838391]">
                  {tokenStatus.hasToken && tokenStatus.ageHours !== null
                    ? `Issued ${tokenStatus.ageHours.toFixed(1)}h ago`
                    : "Required before streaming or downloading"}
                </div>
              </div>
              <button
                type="button"
                onClick={onOpenOtp}
                className="btn-press min-h-[44px] px-3.5 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold inline-flex items-center gap-1.5 shrink-0 cursor-pointer"
              >
                <KeyRound className="h-4 w-4" />
                <span>{tokenStatus.hasToken ? "Refresh" : "Verify"}</span>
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
                <div className="text-[12px] text-[#838391]">8-second countdown after credits</div>
              </div>
              <button
                type="button"
                role="switch"
                aria-label="Auto-play next episode"
                aria-checked={settings.autoNext}
                onClick={() => void toggleSetting("autoNext", !settings.autoNext)}
                className="min-h-[44px] min-w-[48px] flex items-center justify-end shrink-0 cursor-pointer"
              >
                <span
                  className={`relative w-12 h-7 rounded-full transition-colors ${
                    settings.autoNext ? "bg-[#e5a93b]" : "bg-white/[0.14]"
                  }`}
                >
                  <span
                    className={`absolute top-0.5 left-0.5 h-6 w-6 rounded-full bg-white transition-transform ${
                      settings.autoNext ? "translate-x-5" : "translate-x-0"
                    }`}
                  />
                </span>
              </button>
            </div>

            <div className="px-4 py-3 flex items-center justify-between gap-3">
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

            <div className="px-4 py-3 flex items-center justify-between gap-3">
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

        {/* Storage & Cache */}
        <section className="space-y-2">
          <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">Storage</h2>
          <div className="rounded-xl bg-[#111115] border border-white/[0.075] divide-y divide-white/[0.06]">
            <div className="px-4 py-3 flex items-center justify-between text-[14px]">
              <span className="text-[#f4f4f6]">Offline downloads</span>
              <span className="font-mono-num text-[#9b9ba8]">{formatBytes(downloadsBytes)}</span>
            </div>
            <div className="px-4 py-3 flex items-center justify-between gap-3">
              <div>
                <div className="text-[14px] font-medium text-[#f4f4f6]">Image & catalog cache</div>
                <div className="text-[12px] font-mono-num text-[#838391]">
                  {cacheStats.fileCount} files · {formatBytes(cacheStats.totalBytes)}
                </div>
              </div>
              <button
                type="button"
                onClick={() => void handleClearCaches()}
                className="btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.06] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer"
              >
                <Trash2 className="h-4 w-4" />
                <span>Clear</span>
              </button>
            </div>
          </div>
        </section>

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
                className="min-h-[44px] min-w-[48px] flex items-center justify-end shrink-0 cursor-pointer"
              >
                <span
                  className={`relative w-12 h-7 rounded-full transition-colors ${
                    settings.autoUpdate ? "bg-[#e5a93b]" : "bg-white/[0.14]"
                  }`}
                >
                  <span
                    className={`absolute top-0.5 left-0.5 h-6 w-6 rounded-full bg-white transition-transform ${
                      settings.autoUpdate ? "translate-x-5" : "translate-x-0"
                    }`}
                  />
                </span>
              </button>
            </div>

            <div className="px-4 py-3 space-y-3">
              <div className="flex items-center justify-between gap-3">
                <div className="min-w-0">
                  <div className="text-[14px] font-medium text-[#f4f4f6]">
                    {updateInfo?.updateAvailable
                      ? `Mirror v${updateInfo.latestVersion} available`
                      : `Installed v${version}`}
                  </div>
                  {updateError ? (
                    <div className="text-[12px] text-rose-300 break-words leading-snug mt-0.5">
                      {updateError}
                    </div>
                  ) : (
                    <div className="text-[12px] font-mono-num text-[#838391] truncate">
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
                  className="btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.06] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center gap-1.5 shrink-0 cursor-pointer disabled:opacity-50"
                >
                  {checkingUpdate ? (
                    <Loader2 className="h-4 w-4 animate-spin" />
                  ) : (
                    <RefreshCw className="h-4 w-4" />
                  )}
                  <span>{checkingUpdate ? "Checking…" : "Check now"}</span>
                </button>
              </div>

              {updateInfo?.updateAvailable &&
                (updateInfo.assetUrl ? (
                  <div className="grid grid-cols-2 gap-2 pt-0.5">
                    <button
                      type="button"
                      onClick={() =>
                        onOpenExternalUrl(
                          buildSideStoreInstallUrl(updateInfo.assetUrl!),
                          "SideStore isn't installed — tap Download IPA or AltStore instead",
                        )
                      }
                      className="btn-press min-h-[44px] px-2.5 rounded-xl bg-[#e5a93b] text-[#08080a] text-[12.5px] leading-tight font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
                    >
                      <Download className="h-4 w-4 shrink-0" />
                      <span>Update in SideStore</span>
                    </button>
                    <button
                      type="button"
                      onClick={() =>
                        onOpenExternalUrl(
                          buildAltStoreInstallUrl(updateInfo.assetUrl!),
                          "AltStore isn't installed — tap Download IPA or SideStore instead",
                        )
                      }
                      className="btn-press min-h-[44px] px-2.5 rounded-xl bg-white/[0.1] text-[#f4f4f6] text-[12.5px] leading-tight font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
                    >
                      <Download className="h-4 w-4 shrink-0" />
                      <span>Update in AltStore</span>
                    </button>
                    <button
                      type="button"
                      onClick={() =>
                        onOpenExternalUrl(
                          updateInfo.assetUrl!,
                          "Could not open IPA download link in Safari",
                        )
                      }
                      className="btn-press min-h-[44px] px-2.5 rounded-xl bg-white/[0.06] text-[#f4f4f6] text-[12.5px] leading-tight font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer"
                    >
                      <Download className="h-4 w-4 shrink-0" />
                      <span>Download IPA</span>
                    </button>
                    <button
                      type="button"
                      onClick={() =>
                        onOpenExternalUrl(
                          updateInfo.releaseUrl,
                          "Could not open release notes in Safari",
                        )
                      }
                      className="btn-press min-h-[44px] px-2.5 rounded-xl bg-white/[0.06] text-[#d4d4dc] text-[12.5px] leading-tight font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer"
                    >
                      <ExternalLink className="h-4 w-4 shrink-0" />
                      <span>Release Notes</span>
                    </button>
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
                      className="btn-press w-full min-h-[44px] px-3.5 rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[13px] font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer"
                    >
                      <ExternalLink className="h-4 w-4" />
                      <span>Release Notes</span>
                    </button>
                  </div>
                ))}
            </div>

            <div className="px-4 py-3 space-y-2.5">
              <div>
                <div className="text-[14px] font-medium text-[#f4f4f6]">
                  One-Tap Sideload Source
                </div>
                <div className="text-[12px] text-[#838391]">
                  Subscribe once to get automatic update alerts directly inside SideStore or AltStore
                </div>
              </div>
              <div className="grid grid-cols-2 gap-2">
                <button
                  type="button"
                  onClick={() =>
                    onOpenExternalUrl(
                      buildSideStoreSourceUrl(),
                      "SideStore isn't installed on this device",
                    )
                  }
                  className="btn-press min-h-[44px] px-2.5 rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[12.5px] font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer"
                >
                  <Plus className="h-4 w-4 shrink-0 text-[#e5a93b]" />
                  <span>Add to SideStore</span>
                </button>
                <button
                  type="button"
                  onClick={() =>
                    onOpenExternalUrl(
                      buildAltStoreSourceUrl(),
                      "AltStore isn't installed on this device",
                    )
                  }
                  className="btn-press min-h-[44px] px-2.5 rounded-xl bg-white/[0.08] text-[#f4f4f6] text-[12.5px] font-medium inline-flex items-center justify-center gap-1.5 cursor-pointer"
                >
                  <Plus className="h-4 w-4 shrink-0 text-[#e5a93b]" />
                  <span>Add to AltStore</span>
                </button>
              </div>
            </div>
          </div>
        </section>

        {/* API Endpoints */}
        <section className="space-y-2">
          <h2 className="text-[12.5px] font-medium text-[#9b9ba8] px-1">API Endpoints</h2>
          <form
            onSubmit={handleSaveApi}
            className="rounded-xl bg-[#111115] border border-white/[0.075] p-4 space-y-3"
          >
            <div className="space-y-1">
              <label htmlFor="ios-api-base" className="block text-[12px] text-[#9b9ba8]">
                Catalog base URL
              </label>
              <input
                id="ios-api-base"
                type="url"
                value={baseUrl}
                onChange={(e) => setBaseUrl(e.target.value)}
                className="input-shell w-full min-h-[44px] px-3 rounded-lg font-mono-num text-[16px] sm:text-[13px] text-[#f4f4f6] outline-none"
              />
            </div>

            <div className="space-y-1">
              <label htmlFor="ios-api-referer" className="block text-[12px] text-[#9b9ba8]">
                Stream referer
              </label>
              <input
                id="ios-api-referer"
                type="url"
                value={streamReferer}
                onChange={(e) => setStreamReferer(e.target.value)}
                className="input-shell w-full min-h-[44px] px-3 rounded-lg font-mono-num text-[16px] sm:text-[13px] text-[#f4f4f6] outline-none"
              />
            </div>

            <div className="flex items-center justify-end gap-2 pt-1">
              <button
                type="button"
                onClick={() => void handleResetApi()}
                className="btn-press min-h-[44px] px-3.5 rounded-xl bg-white/[0.06] text-[#d4d4dc] text-[13px] font-medium inline-flex items-center gap-1.5 cursor-pointer"
              >
                <RotateCcw className="h-3.5 w-3.5" />
                <span>Reset</span>
              </button>
              <button
                type="submit"
                disabled={savingApi}
                className="btn-press min-h-[44px] px-4 rounded-xl bg-[#f4f4f6] text-[#08080a] text-[13px] font-semibold cursor-pointer disabled:opacity-50"
              >
                Save
              </button>
            </div>
          </form>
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
              Distributed as an unsigned IPA for AltStore, SideStore, or Sideloadly. Free Apple IDs
              require refreshing the app every 7 days.
            </div>
          </div>
        </section>
      </div>
    </div>
  );
}
