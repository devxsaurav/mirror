import { useEffect } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { create } from "zustand";
import { getAnimeAudioFromIds, type CastSnapshot } from "./types";

export interface DiscordSettings {
  enabled: boolean;
  mode: "full" | "minimal";
  spoilerFree: boolean;
  artwork: boolean;
  progress: boolean;
  showPaused: boolean;
  buttons: boolean;
  animeAudio: boolean;
  tv: boolean;
  clientId: string;
}

// Rich Presence asset registered on the Mirror Discord application.
export const mirrorIcon = "mirror";

export const defaults: DiscordSettings = {
  enabled: false,
  mode: "full",
  spoilerFree: false,
  artwork: true,
  progress: true,
  showPaused: true,
  buttons: true,
  animeAudio: false,
  // Off by default: other people in the house may be the ones watching the TV.
  tv: false,
  clientId: "",
};

export interface Playback {
  title: string;
  epLabel: string;
  epTitle: string;
  poster: string;
  contentId: string;
  positionSec: number;
  durationSec: number;
  speed: number;
  paused: boolean;
  buffering: boolean;
  animeAudio?: "sub" | "dub";
}

export interface DiscordActivity {
  type: 3;
  details?: string;
  state?: string;
  assets: { large_image: string; large_text: string; small_image?: string; small_text?: string };
  timestamps?: { start: number; end: number };
  buttons?: { label: string; url: string }[];
}

export type Status =
  | "disabled"
  | "unconfigured"
  | "connecting"
  | "connected"
  | "disconnected"
  | "error";
const storageKey = "mirror.discord.v1";

function readSettings(): DiscordSettings {
  try {
    const saved = JSON.parse(localStorage.getItem(storageKey) || "{}");
    const settings = { ...defaults };
    for (const key of Object.keys(defaults) as (keyof DiscordSettings)[]) {
      if (typeof saved[key] === typeof defaults[key])
        Object.assign(settings, { [key]: saved[key] });
    }
    return settings;
  } catch {
    return defaults;
  }
}

interface DiscordStore {
  settings: DiscordSettings;
  status: Status;
  preview: DiscordActivity | null;
  privateSession: boolean;
  update: (patch: Partial<DiscordSettings>) => void;
  setPrivateSession: (value: boolean) => void;
}

export const useDiscord = create<DiscordStore>((set, get) => ({
  settings: readSettings(),
  status: "disabled",
  preview: null,
  privateSession: false,
  update(patch) {
    const settings = { ...get().settings, ...patch };
    try {
      localStorage.setItem(storageKey, JSON.stringify(settings));
    } catch {
      // In a restricted webview changes still apply for this session.
    }
    set({ settings });
  },
  setPrivateSession: (privateSession) => set({ privateSession }),
}));

/** Sharing is opt-in per viewer, so a switch re-reads the incoming viewer's choice. */
export function reloadDiscordSettings() {
  useDiscord.setState({ settings: readSettings(), privateSession: false, preview: null });
}

// Never send local proxy paths, signed requests, or arbitrary provider URLs.
function publicPoster(value: string) {
  try {
    const url = new URL(value);
    if (
      url.protocol !== "https:" ||
      url.username ||
      url.password ||
      url.port ||
      url.search ||
      url.hash ||
      value.length > 256
    )
      return;
    if (
      ![
        "imgcdn.kim",
        "image.tmdb.org",
        "s4.anilist.co",
        "cdn.myanimelist.net",
        "media.kitsu.app",
        "media.kitsu.io",
      ].includes(url.hostname)
    )
      return;
    if (/\.(jpe?g|webp|png|avif)$/i.test(url.pathname)) return url.href;
  } catch {
    return;
  }
}

function line(value: string) {
  return Array.from(value.replace(/[\s\u0000-\u001f\u007f-\u009f]+/g, " ").trim())
    .slice(0, 128)
    .join("");
}

export function buildActivity(
  p: Playback,
  settings: DiscordSettings,
  now: number,
): DiscordActivity | null {
  if (!settings.enabled || (p.paused && !settings.showPaused)) return null;
  const activity: DiscordActivity = {
    type: 3,
    assets: { large_image: mirrorIcon, large_text: "Mirror" },
  };
  if (settings.mode !== "full") return activity;
  const title = line(p.title);
  if (title) activity.details = title;
  const episode = [
    p.epLabel,
    !settings.spoilerFree && p.epTitle,
    settings.animeAudio && p.animeAudio?.toUpperCase(),
  ]
    .filter(Boolean)
    .join(" · ");
  const state = line(
    [p.paused ? "Paused" : p.buffering ? "Buffering" : "", episode].filter(Boolean).join(" · "),
  );
  if (state) activity.state = state;
  const poster = settings.artwork && publicPoster(p.poster);
  if (poster)
    activity.assets = {
      large_image: poster,
      large_text: title || "Mirror",
      small_image: mirrorIcon,
      small_text: "Mirror",
    };
  if (settings.buttons) {
    activity.buttons = [];
    const url = "https://www.themoviedb.org/search?query=" + encodeURIComponent(title);
    if (title && url.length <= 512)
      activity.buttons.push({
        label: "Find on TMDB",
        url,
      });
    activity.buttons.push({
      label: "Get Mirror",
      url: "https://devxsaurav.github.io/mirror/#downloads",
    });
  }
  const { positionSec, durationSec, speed } = p;
  if (
    settings.progress &&
    !p.paused &&
    !p.buffering &&
    positionSec >= 0 &&
    durationSec > positionSec &&
    speed > 0 &&
    [positionSec, durationSec, speed].every(Number.isFinite)
  ) {
    const start = Math.floor(now - positionSec / speed);
    activity.timestamps = { start, end: start + Math.ceil(durationSec / speed) };
  }
  return activity;
}

/** What the paired TV is playing. Discord only takes a status from the computer it runs on, so
 * the TV's goes out through this one. */
export function tvPlayback(snapshot: CastSnapshot | null): Playback | null {
  if (!snapshot?.activeTv || !snapshot.reachable) return null;
  const s = snapshot.status;
  if (!["playing", "paused", "buffering"].includes(s.state) || !s.title.trim()) return null;
  return {
    contentId: s.contentId,
    title: s.title,
    epLabel: s.episodeLabel,
    epTitle: s.episodeTitle,
    poster: s.poster,
    positionSec: s.positionMs / 1000,
    durationSec: s.durationMs / 1000,
    speed: 1,
    paused: s.state === "paused",
    buffering: s.state === "buffering",
    animeAudio:
      s.ott === "anime" ? (getAnimeAudioFromIds(s.contentId, s.seasonId) ?? undefined) : undefined,
  };
}

type Source = "embedded" | "mpv" | "tv";
interface Sample {
  playback: Playback;
  at: number;
  idleSince?: number;
}
const samples = new Map<Source, Sample>();
let refresh: (() => void) | undefined;

export function reportPlayback(source: Source, playback: Playback | null) {
  if (playback) {
    const last = samples.get(source);
    const at = Date.now();
    const same = last?.playback.contentId === playback.contentId;
    const idleSince =
      playback.paused || playback.buffering
        ? ((same ? last.idleSince : undefined) ?? at)
        : undefined;
    samples.set(source, { playback, at, idleSince });
  } else {
    samples.delete(source);
  }
  refresh?.();
}

function currentActivity(settings: DiscordSettings) {
  const sample =
    samples.get("embedded") ??
    samples.get("mpv") ??
    (settings.tv ? samples.get("tv") : undefined);
  if (!sample) return null;
  const now = Date.now();
  if (sample.idleSince !== undefined && now - sample.idleSince >= 300_000) return null;
  return buildActivity(sample.playback, settings, sample.at / 1000);
}

export function startDiscord() {
  let active = true;
  let previous = "";
  let revision = 0;
  const status = (value: Status) => {
    if (active) useDiscord.setState({ status: value });
  };
  const unlisten = listen<Status>("discord-status", (event) => {
    // A newer worker event takes precedence over a pending initial IPC response.
    revision++;
    status(event.payload);
  }).catch(() => undefined);
  refresh = () => {
    const { settings, privateSession, preview } = useDiscord.getState();
    const activity = privateSession ? null : currentActivity(settings);
    // Ignore clock jitter between samples. Discord advances its own timer.
    if (
      activity?.timestamps &&
      preview?.timestamps &&
      activity.timestamps.end - activity.timestamps.start ===
        preview.timestamps.end - preview.timestamps.start &&
      Math.abs(activity.timestamps.start - preview.timestamps.start) <= 2 &&
      Math.abs(activity.timestamps.end - preview.timestamps.end) <= 2
    ) {
      activity.timestamps = preview.timestamps;
    }
    const args = {
      enabled: settings.enabled,
      clientId: settings.clientId.trim() || null,
      activity,
    };
    const key = JSON.stringify(args);
    if (key === previous) return;
    previous = key;
    const request = ++revision;
    useDiscord.setState({ preview: activity });
    void invoke<Status>("discord_sync", args)
      .then((result) => {
        if (request === revision) status(result);
      })
      .catch(() => {
        if (request === revision) status("error");
      });
  };
  const unsubscribe = useDiscord.subscribe((next, prev) => {
    if (next.settings !== prev.settings || next.privateSession !== prev.privateSession) refresh?.();
  });
  const timer = setInterval(() => {
    const mpv = samples.get("mpv");
    if (mpv && Date.now() - mpv.at > 15_000) samples.delete("mpv");
    refresh?.();
  }, 5000);
  refresh();
  return () => {
    active = false;
    clearInterval(timer);
    unsubscribe();
    void unlisten.then((stop) => stop?.());
    refresh = undefined;
    samples.clear();
    void invoke("discord_sync", { enabled: false, clientId: null, activity: null }).catch(() => {});
  };
}

export function useDiscordPresence(mpv: Playback | null, cast: CastSnapshot | null) {
  useEffect(startDiscord, []);
  useEffect(() => reportPlayback("mpv", mpv), [mpv]);
  useEffect(() => reportPlayback("tv", tvPlayback(cast)), [cast]);
}
