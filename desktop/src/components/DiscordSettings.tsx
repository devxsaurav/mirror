import { useEffect, useId, useMemo, useState } from "react";
import { ChevronDown, EyeOff, ExternalLink, Pause, Play, RotateCcw } from "lucide-react";
import { api } from "../api";
import {
  buildActivity,
  mirrorIcon,
  useDiscord,
  type Status,
  type DiscordSettings as Preferences,
} from "../discord";
import { MirrorLogo } from "./MirrorLogo";

interface DiscordSettingsProps {
  onToast?: (msg: string) => void;
}

const CLIENT_ID_RE = /^\d{17,20}$/;
const SAMPLE_ELAPSED_SEC = 14 * 60 + 22;
const SAMPLE_DURATION_SEC = 24 * 60;

interface StatusMeta {
  label: string;
  detail: string;
  dotClass: string;
  badgeClass: string;
  pulse?: boolean;
}

function prefersReducedMotion(): boolean {
  if (typeof window === "undefined" || typeof window.matchMedia !== "function") return false;
  return window.matchMedia("(prefers-reduced-motion: reduce)").matches;
}

function getStatusMeta(status: Status): StatusMeta {
  switch (status) {
    case "connected":
      return {
        label: "Connected",
        detail: "Discord desktop is connected",
        dotClass: "bg-emerald-400",
        badgeClass: "bg-emerald-500/15 text-emerald-300",
      };
    case "connecting":
      return {
        label: "Connecting",
        detail: "Looking for the Discord desktop app",
        dotClass: "bg-amber-300",
        badgeClass: "bg-amber-500/15 text-amber-300",
        pulse: true,
      };
    case "unconfigured":
      return {
        label: "Not configured",
        detail: "Add an Application ID below to connect",
        dotClass: "bg-amber-300",
        badgeClass: "bg-amber-500/15 text-amber-300",
      };
    case "error":
      return {
        label: "Error",
        detail: "Check your Application ID and restart Discord",
        dotClass: "bg-rose-400",
        badgeClass: "bg-rose-500/15 text-rose-300",
      };
    case "disconnected":
      return {
        label: "Waiting",
        detail: "Open Discord desktop to connect",
        dotClass: "bg-[var(--ink-muted)]",
        badgeClass: "bg-white/[0.06] text-[var(--ink-secondary)]",
      };
    case "disabled":
    default:
      return {
        label: "Off",
        detail: "Rich Presence is turned off",
        dotClass: "bg-[var(--ink-muted)]",
        badgeClass: "bg-white/[0.06] text-[var(--ink-secondary)]",
      };
  }
}

function isHttpUrl(raw: string | undefined): raw is string {
  if (!raw) return false;
  return /^https?:\/\//i.test(raw.trim());
}

function isValidClientId(raw: string): boolean {
  const trimmed = raw.trim();
  return trimmed === "" || CLIENT_ID_RE.test(trimmed);
}

function formatClock(totalSeconds: number): string {
  const safe = Math.max(0, Math.floor(totalSeconds));
  const hours = Math.floor(safe / 3600);
  const minutes = Math.floor((safe % 3600) / 60);
  const seconds = safe % 60;
  const pad = (n: number) => String(n).padStart(2, "0");
  if (hours > 0) {
    return `${hours}:${pad(minutes)}:${pad(seconds)}`;
  }
  return `${minutes}:${pad(seconds)}`;
}

function buildSamplePreview(settings: Preferences, paused: boolean, anchorSec: number) {
  return buildActivity(
    {
      title: "Frieren: Beyond Journey's End",
      epLabel: "S1 E1",
      epTitle: "The Journey's End",
      animeAudio: "sub",
      poster: "",
      contentId: "sample",
      positionSec: SAMPLE_ELAPSED_SEC,
      durationSec: SAMPLE_DURATION_SEC,
      speed: 1,
      paused,
      buffering: false,
    },
    { ...settings, enabled: true },
    anchorSec,
  );
}

export function DiscordShortcut() {
  const enabled = useDiscord((s) => s.settings.enabled);
  const hidden = useDiscord((s) => s.privateSession);
  return (
    <button
      type="button"
      className="flex w-full items-center gap-2.5 px-4 py-3.5 text-[14px] font-medium text-[var(--ink-primary)] hover:bg-white/[0.04] transition-colors duration-150 motion-reduce:transition-none cursor-pointer"
      onClick={() => {
        const section = document.getElementById("discord-settings-heading");
        section?.focus({ preventScroll: true });
        section?.scrollIntoView({
          behavior: prefersReducedMotion() ? "auto" : "smooth",
          block: "start",
        });
      }}
    >
      <img alt="" src="/discord.svg" className="w-4 h-4 shrink-0" />
      <span>Discord Rich Presence</span>
      <span className="ml-auto text-[12px] text-[var(--ink-secondary)]">
        {!enabled ? "Off" : hidden ? "Private" : "On"}
      </span>
      <ChevronDown size={15} className="text-[var(--ink-muted)]" aria-hidden="true" />
    </button>
  );
}

export function DiscordSettings({ onToast }: DiscordSettingsProps) {
  const { settings, update, status, privateSession, setPrivateSession, preview } = useDiscord();

  const [samplePaused, setSamplePaused] = useState(false);
  const [advancedOpen, setAdvancedOpen] = useState(status === "unconfigured");
  const [clientIdDraft, setClientIdDraft] = useState(settings.clientId);
  const [imgFailed, setImgFailed] = useState(false);
  const [sampleAnchorSec] = useState(() => Math.floor(Date.now() / 1000));
  const [nowSec, setNowSec] = useState(() => Math.floor(Date.now() / 1000));

  const advancedPanelId = useId();
  const clientIdInputId = useId();
  const clientIdHintId = useId();

  useEffect(() => {
    setClientIdDraft(settings.clientId);
  }, [settings.clientId]);

  useEffect(() => {
    if (status === "unconfigured") {
      setAdvancedOpen(true);
    }
  }, [status]);

  const liveImageUrl =
    preview?.assets.large_image !== mirrorIcon && isHttpUrl(preview?.assets?.large_image)
      ? preview?.assets?.large_image
      : undefined;

  useEffect(() => {
    setImgFailed(false);
  }, [liveImageUrl]);

  const isLivePreview = preview !== null;
  const activeActivity = useMemo(
    () => (isLivePreview ? preview : buildSamplePreview(settings, samplePaused, sampleAnchorSec)),
    [isLivePreview, preview, settings, samplePaused, sampleAnchorSec],
  );

  const hasLiveTimestamps =
    isLivePreview &&
    typeof preview?.timestamps?.start === "number" &&
    settings.enabled &&
    !privateSession;

  useEffect(() => {
    if (!hasLiveTimestamps) return;
    setNowSec(Math.floor(Date.now() / 1000));
    const timer = setInterval(() => {
      setNowSec(Math.floor(Date.now() / 1000));
    }, 1000);
    return () => clearInterval(timer);
  }, [hasLiveTimestamps]);

  const statusMeta = getStatusMeta(status);
  const trimmedDraft = clientIdDraft.trim();
  const trimmedSaved = settings.clientId.trim();
  const clientIdValid = isValidClientId(trimmedDraft);
  const clientIdDirty = trimmedDraft !== trimmedSaved;

  const showSamplePoster = !isLivePreview && settings.mode === "full" && settings.artwork;
  const previewHiddenReason = !settings.enabled
    ? "Presence off"
    : privateSession
      ? "Hidden · Private"
      : null;

  const progressStats = useMemo(() => {
    const start = activeActivity?.timestamps?.start;
    const end = activeActivity?.timestamps?.end;
    if (typeof start !== "number") return null;
    const refNow = isLivePreview ? nowSec : sampleAnchorSec;
    const elapsed = Math.max(0, refNow - start);
    if (typeof end === "number" && end > start) {
      const duration = end - start;
      const clampedElapsed = Math.min(duration, elapsed);
      const pct = Math.max(0, Math.min(100, (clampedElapsed / duration) * 100));
      return {
        elapsedLabel: formatClock(clampedElapsed),
        endLabel: formatClock(duration),
        ratio: pct / 100,
      };
    }
    return {
      elapsedLabel: `${formatClock(elapsed)} elapsed`,
      endLabel: null,
      ratio: null,
    };
  }, [
    activeActivity?.timestamps?.start,
    activeActivity?.timestamps?.end,
    isLivePreview,
    nowSec,
    sampleAnchorSec,
  ]);

  const handleSaveClientId = () => {
    if (!clientIdValid || !clientIdDirty) return;
    update({ clientId: trimmedDraft });
    onToast?.(
      trimmedDraft ? "Discord Application ID saved" : "Discord Application ID reset to default",
    );
  };

  const handleResetClientId = () => {
    setClientIdDraft("");
    if (trimmedSaved !== "") {
      update({ clientId: "" });
      onToast?.("Discord Application ID reset to default");
    }
  };

  const handleOpenButton = (url: string) => {
    if (!isHttpUrl(url)) return;
    void api.openExternalUrl(url).catch((err) => onToast?.(`Couldn't open link: ${err}`));
  };

  const visibleButtons = (activeActivity?.buttons ?? [])
    .filter((btn) => btn.label.trim().length > 0)
    .slice(0, 2);
  const headerDetail = privateSession && settings.enabled ? "Sharing is paused" : statusMeta.detail;

  return (
    <div className="space-y-2.5" aria-labelledby="discord-settings-heading">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2 min-w-0">
          <h3
            id="discord-settings-heading"
            tabIndex={-1}
            className="scroll-mt-24 text-[13px] font-medium text-[var(--ink-primary)]"
          >
            Discord Rich Presence
          </h3>
          <span
            aria-live="polite"
            className={`inline-flex items-center gap-1.5 px-2 py-0.5 rounded-md tabular-nums text-[11px] font-medium shrink-0 ${statusMeta.badgeClass}`}
          >
            <span
              className={`h-1.5 w-1.5 rounded-full shrink-0 ${statusMeta.dotClass} ${
                statusMeta.pulse ? "motion-safe:animate-pulse" : ""
              }`}
              aria-hidden="true"
            />
            <span>{statusMeta.label}</span>
          </span>
          {privateSession && settings.enabled && (
            <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-[11px] font-medium bg-amber-500/15 text-amber-300 shrink-0">
              <EyeOff className="h-3 w-3" aria-hidden="true" />
              <span>Private</span>
            </span>
          )}
        </div>
        <span className="text-[12px] text-[var(--ink-muted)]">{headerDetail}</span>
      </div>

      <div className="rounded-xl bg-[var(--surface-1)] border border-[var(--hairline)] overflow-hidden divide-y divide-[var(--hairline)]">
        <div className="grid grid-cols-1 lg:grid-cols-[minmax(0,1fr)_minmax(0,1.15fr)] divide-y lg:divide-y-0 lg:divide-x divide-[var(--hairline)]">
          {/* Left: Master switches + preview */}
          <div className="flex flex-col divide-y divide-[var(--hairline)] min-w-0">
            <SwitchRow
              label="Enable Rich Presence"
              note="Shows what you watch on your Discord profile"
              checked={settings.enabled}
              onChange={(enabled) => update({ enabled })}
            />

            <SwitchRow
              label="Private session"
              note="Hides activity until you turn this off or restart Mirror"
              checked={privateSession}
              onChange={setPrivateSession}
            />

            <div className="p-4 flex-1 flex flex-col justify-center gap-3 bg-[var(--surface-inset)] min-w-0">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2 min-w-0">
                  <span className="text-[12px] font-medium text-[var(--ink-secondary)]">
                    {isLivePreview ? "Live preview" : "Preview"}
                  </span>
                  {previewHiddenReason && (
                    <span className="tabular-nums text-[11px] px-1.5 py-0.5 rounded bg-white/[0.06] text-[var(--ink-muted)] truncate">
                      {previewHiddenReason}
                    </span>
                  )}
                </div>

                {!isLivePreview && (
                  <div
                    className="inline-flex p-0.5 rounded-md bg-[var(--surface-1)] border border-[var(--hairline)] shrink-0"
                    role="group"
                    aria-label="Sample playback state"
                  >
                    <button
                      type="button"
                      aria-pressed={!samplePaused}
                      onClick={() => setSamplePaused(false)}
                      className={`btn-press h-6 px-2 rounded text-[11px] font-medium inline-flex items-center gap-1 cursor-pointer transition-colors motion-reduce:transition-none ${
                        !samplePaused
                          ? "bg-[var(--ink-primary)] text-[var(--canvas)]"
                          : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                      }`}
                    >
                      <Play className="h-2.5 w-2.5" aria-hidden="true" />
                      <span>Playing</span>
                    </button>
                    <button
                      type="button"
                      aria-pressed={samplePaused}
                      onClick={() => setSamplePaused(true)}
                      className={`btn-press h-6 px-2 rounded text-[11px] font-medium inline-flex items-center gap-1 cursor-pointer transition-colors motion-reduce:transition-none ${
                        samplePaused
                          ? "bg-[var(--ink-primary)] text-[var(--canvas)]"
                          : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                      }`}
                    >
                      <Pause className="h-2.5 w-2.5" aria-hidden="true" />
                      <span>Paused</span>
                    </button>
                  </div>
                )}
              </div>

              <div className="pt-2 border-t border-[var(--hairline)]">
                {activeActivity ? (
                  <div className="space-y-3">
                    <div className="flex items-start gap-3 min-w-0">
                      <div
                        className={`h-14 w-14 rounded-lg border flex items-center justify-center overflow-hidden shrink-0 ${
                          showSamplePoster
                            ? "border-[var(--accent)]/30 bg-[var(--surface-1)]"
                            : "bg-[var(--canvas)] border-[var(--hairline)]"
                        }`}
                      >
                        {liveImageUrl && !imgFailed ? (
                          <img
                            src={liveImageUrl}
                            alt=""
                            onError={() => setImgFailed(true)}
                            className="h-full w-full object-cover"
                          />
                        ) : showSamplePoster ? (
                          <svg viewBox="0 0 64 64" aria-hidden="true">
                            <defs>
                              <linearGradient id="sample-sky" x2="0" y2="1">
                                <stop stopColor="#557c9c" />
                                <stop offset=".64" stopColor="#ffdfac" />
                              </linearGradient>
                            </defs>
                            <rect width="64" height="64" fill="url(#sample-sky)" />
                            <circle cx="42" cy="23" r="9" fill="#fff0bf" />
                            <path d="M0 31 10 20 27 40 38 32 49 38 64 26V64H0" fill="#738b92" />
                            <path d="M0 32Q27 53 64 35V64H0" fill="#375965" />
                            <path d="M0 53 17 48 33 50 64 40V64H0" fill="#152f3a" />
                            <path
                              d="M10 52V31M4 43 10 30 16 43M3 48 10 34 17 48"
                              stroke="#102c35"
                              fill="#102c35"
                            />
                          </svg>
                        ) : (
                          <MirrorLogo size={34} />
                        )}
                      </div>

                      <div className="min-w-0 flex-1 space-y-0.5">
                        <div className="text-[11px] font-medium text-[var(--ink-muted)]">
                          {activeActivity.details ? "Watching Mirror" : "Watching"}
                        </div>
                        <div className="text-[14px] font-semibold text-[var(--ink-primary)] truncate">
                          {activeActivity.details || "Mirror"}
                        </div>
                        {activeActivity.state && (
                          <div className="text-[12px] text-[var(--ink-secondary)] truncate">
                            {activeActivity.state}
                          </div>
                        )}
                        {!isLivePreview && samplePaused && settings.showPaused && (
                          <div className="tabular-nums text-[11px] text-[var(--accent)] pt-0.5">
                            {settings.mode === "minimal"
                              ? "Paused · clears after 5 min"
                              : "Clears after 5 min"}
                          </div>
                        )}
                      </div>
                    </div>

                    {progressStats && (
                      <div className="space-y-1.5">
                        {progressStats.ratio !== null && (
                          <div className="h-1 rounded-full bg-white/[0.08] overflow-hidden">
                            <div
                              className="h-full w-full rounded-full bg-[var(--ink-primary)] origin-left transition-transform duration-300 ease-[var(--ease-out)] motion-reduce:transition-none"
                              style={{ transform: `scaleX(${progressStats.ratio})` }}
                            />
                          </div>
                        )}
                        <div className="flex items-center justify-between tabular-nums text-[11px] text-[var(--ink-muted)]">
                          <span>{progressStats.elapsedLabel}</span>
                          {progressStats.endLabel && <span>{progressStats.endLabel}</span>}
                        </div>
                      </div>
                    )}

                    {visibleButtons.length > 0 && (
                      <div className="flex flex-wrap gap-2 pt-0.5">
                        {visibleButtons.map((btn, idx) =>
                          isLivePreview && isHttpUrl(btn.url) ? (
                            <button
                              key={`${btn.label}-${idx}`}
                              type="button"
                              onClick={() => handleOpenButton(btn.url)}
                              className="btn-press flex-1 min-w-[120px] h-8 px-2.5 rounded-md bg-white/[0.06] hover:bg-white/[0.11] border border-[var(--hairline)] text-[12px] font-medium text-[var(--ink-primary)] inline-flex items-center justify-center gap-1.5 cursor-pointer"
                            >
                              <span className="truncate">{btn.label}</span>
                              <ExternalLink
                                className="h-3 w-3 shrink-0 text-[var(--ink-muted)]"
                                aria-hidden="true"
                              />
                            </button>
                          ) : (
                            <span
                              key={`${btn.label}-${idx}`}
                              className="flex-1 min-w-[120px] h-8 px-2.5 rounded-md bg-white/[0.05] border border-[var(--hairline)] text-[12px] font-medium text-[var(--ink-secondary)] inline-flex items-center justify-center truncate"
                            >
                              {btn.label}
                            </span>
                          ),
                        )}
                      </div>
                    )}
                  </div>
                ) : (
                  <div className="py-5 text-center space-y-1">
                    <div className="text-[13px] font-medium text-[var(--ink-secondary)]">
                      Hidden while paused
                    </div>
                    <div className="text-[12px] text-[var(--ink-muted)]">
                      Turn on “Show while paused” to keep your status for 5 min
                    </div>
                  </div>
                )}
              </div>
            </div>
          </div>

          {/* Right: Display options */}
          <div className="divide-y divide-[var(--hairline)] min-w-0">
            <div className="px-4 py-3.5 flex items-center justify-between gap-4">
              <div className="min-w-0">
                <div className="text-[14px] font-medium text-[var(--ink-primary)]">
                  Display mode
                </div>
                <div className="text-[12px] text-[var(--ink-muted)]">
                  Minimal shows only “Watching Mirror”
                </div>
              </div>
              <div
                className="inline-flex p-0.5 rounded-lg bg-[var(--surface-inset)] border border-[var(--hairline)] shrink-0"
                role="group"
                aria-label="Discord display mode"
              >
                {(
                  [
                    ["minimal", "Minimal"],
                    ["full", "Full"],
                  ] as const
                ).map(([val, label]) => (
                  <button
                    key={val}
                    type="button"
                    aria-pressed={settings.mode === val}
                    onClick={() => update({ mode: val })}
                    className={`btn-press h-7 px-3 rounded-md text-[12px] font-medium cursor-pointer transition-colors motion-reduce:transition-none ${
                      settings.mode === val
                        ? "bg-[var(--ink-primary)] text-[var(--canvas)]"
                        : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                    }`}
                  >
                    {label}
                  </button>
                ))}
              </div>
            </div>

            <SwitchRow
              label="Show while paused"
              note="Clears automatically after 5 min"
              checked={settings.showPaused}
              onChange={(showPaused) => update({ showPaused })}
            />
            <SwitchRow
              label="Show what’s on your TV"
              note="Uses the TV paired with this computer. Mirror must stay open here"
              checked={settings.tv}
              onChange={(tv) => update({ tv })}
            />
            {settings.mode === "full" && (
              <div className="divide-y divide-[var(--hairline)]">
                <SwitchRow
                  label="Spoiler-free"
                  note="Hides episode titles"
                  checked={settings.spoilerFree}
                  onChange={(spoilerFree) => update({ spoilerFree })}
                />
                <SwitchRow
                  label="Show artwork"
                  note="Poster or Mirror emblem"
                  checked={settings.artwork}
                  onChange={(artwork) => update({ artwork })}
                />
                <SwitchRow
                  label="Playback progress"
                  note="Elapsed and remaining time"
                  checked={settings.progress}
                  onChange={(progress) => update({ progress })}
                />
                <SwitchRow
                  label="Action buttons"
                  note="Up to two links beneath your status"
                  checked={settings.buttons}
                  onChange={(buttons) => update({ buttons })}
                />
                <SwitchRow
                  label="Anime Sub/Dub label"
                  checked={settings.animeAudio}
                  onChange={(animeAudio) => update({ animeAudio })}
                />
              </div>
            )}
          </div>
        </div>

        {/* Collapsible Application ID override */}
        <div>
          <button
            type="button"
            aria-expanded={advancedOpen}
            aria-controls={advancedPanelId}
            onClick={() => setAdvancedOpen((prev) => !prev)}
            className="w-full px-4 py-3 flex items-center justify-between gap-2 hover:bg-white/[0.03] transition-colors duration-150 motion-reduce:transition-none cursor-pointer text-left"
          >
            <div className="min-w-0 flex items-center gap-2">
              <span className="text-[13px] font-medium text-[var(--ink-secondary)]">
                Application ID
              </span>
              {status === "unconfigured" ? (
                <span className="text-[11px] px-1.5 py-0.5 rounded bg-amber-500/15 text-amber-300 font-medium shrink-0">
                  Required
                </span>
              ) : trimmedSaved ? (
                <span className="text-[11px] px-1.5 py-0.5 rounded bg-white/[0.06] text-[var(--ink-secondary)] shrink-0">
                  Custom
                </span>
              ) : (
                <span className="text-[11px] text-[var(--ink-muted)] shrink-0">Default</span>
              )}
            </div>
            <ChevronDown
              className={`h-4 w-4 text-[var(--ink-muted)] shrink-0 transition-transform duration-150 ease-[var(--ease-out)] motion-reduce:transition-none ${
                advancedOpen ? "rotate-180" : "rotate-0"
              }`}
              aria-hidden="true"
            />
          </button>

          <div
            id={advancedPanelId}
            inert={!advancedOpen}
            aria-hidden={!advancedOpen}
            className={`grid transition-[grid-template-rows,opacity] duration-200 ease-[var(--ease-out)] motion-reduce:transition-none ${
              advancedOpen ? "grid-rows-[1fr] opacity-100" : "grid-rows-[0fr] opacity-0"
            }`}
          >
            <div className="overflow-hidden">
              <div className="px-4 pb-4 pt-3 border-t border-[var(--hairline)] bg-[var(--surface-inset)] space-y-2.5">
                <label
                  htmlFor={clientIdInputId}
                  className="block text-[12px] font-medium text-[var(--ink-secondary)]"
                >
                  Discord Application ID
                </label>
                <div className="flex flex-col sm:flex-row sm:items-center gap-2">
                  <input
                    id={clientIdInputId}
                    type="text"
                    inputMode="numeric"
                    autoComplete="off"
                    spellCheck={false}
                    value={clientIdDraft}
                    aria-invalid={!clientIdValid}
                    aria-describedby={clientIdHintId}
                    onChange={(e) => setClientIdDraft(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === "Enter" && clientIdValid && clientIdDirty) {
                        handleSaveClientId();
                      }
                    }}
                    placeholder="e.g. 123456789012345678"
                    className="input-shell flex-1 min-w-0 h-9 px-3 rounded-lg font-mono-num text-[12px] text-[var(--ink-primary)] placeholder:text-[var(--ink-muted)] outline-none"
                  />
                  <div className="flex items-center gap-2 shrink-0">
                    {trimmedSaved !== "" && (
                      <button
                        type="button"
                        onClick={handleResetClientId}
                        className="btn-press h-9 px-3 rounded-lg bg-white/[0.06] hover:bg-white/[0.11] text-[12px] font-medium text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] inline-flex items-center gap-1.5 cursor-pointer"
                      >
                        <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                        <span>Clear</span>
                      </button>
                    )}
                    <button
                      type="button"
                      disabled={!clientIdValid || !clientIdDirty}
                      onClick={handleSaveClientId}
                      className={`btn-press h-9 px-3.5 rounded-lg text-[12px] font-semibold transition-colors motion-reduce:transition-none ${
                        clientIdValid && clientIdDirty
                          ? "bg-[var(--ink-primary)] hover:opacity-90 text-[var(--canvas)] cursor-pointer"
                          : "bg-white/[0.06] text-[var(--ink-muted)] cursor-not-allowed"
                      }`}
                    >
                      Save ID
                    </button>
                  </div>
                </div>
                <p
                  id={clientIdHintId}
                  className={`text-[12px] ${clientIdValid ? "text-[var(--ink-muted)]" : "text-rose-300"}`}
                >
                  {clientIdValid
                    ? "Public ID only, never a bot token. Leave blank to use Mirror's default."
                    : "Enter a 17–20 digit number, or leave blank to clear."}
                </p>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}

function SwitchRow({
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
