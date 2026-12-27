/** Which viewer this webview is showing. Kept free of imports so anything can use it. */

let generation = 0;
let viewerId: string | null = null;
let playbackId: string | null = null;

/** These finish even after a switch: they belong to the device, not to a viewer. */
const SURVIVES_SWITCH = new Set([
  "check_for_updates",
  "download_app_update",
  "restart_app_for_update",
  "open_downloaded_update",
  "check_dependencies",
  "install_ffmpeg",
  "install_mpv",
]);

export const getViewerId = () => viewerId;

/** Capture on mount. A late player callback must never borrow a new viewer's handle. */
export function captureProgressWriter<T>(write: (progress: T, playbackId: string) => Promise<void>) {
  const owner = playbackId;
  const issued = generation;
  return async (progress: T) => {
    if (!owner) throw new Error("No playback session");
    await write(progress, owner);
    if (generation !== issued) throw new Error("Profile session changed");
  };
}

export function startViewerSession(id: string, playback: string | null) {
  generation += 1;
  viewerId = id;
  playbackId = playback;
}

/** The playback handle is kept so a save flushed during teardown still reaches its owner. */
export function endViewerSession() {
  generation += 1;
  viewerId = null;
}

/**
 * Wraps the backend transport. A call that settles after the viewer changed never
 * resolves, so the old screen's follow-up work (playing, saving, rendering) stops there.
 */
export function guardInvoke(
  invoke: <T>(command: string, args?: Record<string, unknown>) => Promise<T>,
) {
  return <T>(command: string, args?: Record<string, unknown>): Promise<T> => {
    const result = invoke<T>(
      command,
      command === "save_progress" && !args?.playbackId && playbackId ? { ...args, playbackId } : args,
    );
    if (SURVIVES_SWITCH.has(command)) return result;
    const issued = generation;
    const stale = () => new Promise<T>(() => {});
    return result.then(
      (value) => (issued === generation ? value : stale()),
      (error) => (issued === generation ? Promise.reject(error) : stale()),
    );
  };
}

/** Webview preferences that belong to a viewer rather than the device. */
const PERSONAL_KEYS = [
  "mirror.recentSearches",
  "mirror.desktop.downloadQuality",
  "mirror.anime.height",
  "mirror.anime.prefs.v1",
  "mirror.anime.malImport.v1",
  "mirror.downloadLangsByShow",
  "mirror.discord.v1",
];
const OWNER_KEY = "mirror.profile.storageOwner";

function move(from: string, to: string) {
  const value = localStorage.getItem(from);
  if (value === null) localStorage.removeItem(to);
  else localStorage.setItem(to, value);
}

// Between phases the live keys may be mixed. Retry from the saved copies only.
// Let storage errors reach the gate so it never shows another viewer's preferences.
const SWAPPING = "-";

export function scopeStorage(id: string, originalId = id) {
  const owner = localStorage.getItem(OWNER_KEY) ?? originalId;
  if (owner !== id) {
    if (owner !== SWAPPING) {
      for (const key of PERSONAL_KEYS) move(key, `${key}:${owner}`);
    }
    localStorage.setItem(OWNER_KEY, SWAPPING);
    for (const key of PERSONAL_KEYS) move(`${key}:${id}`, key);
  }
  localStorage.setItem(OWNER_KEY, id);
}

export function forgetStorage(id: string) {
  const owned = localStorage.getItem(OWNER_KEY) === id;
  if (owned) localStorage.setItem(OWNER_KEY, SWAPPING);
  for (const key of PERSONAL_KEYS) {
    localStorage.removeItem(`${key}:${id}`);
    if (owned) localStorage.removeItem(key);
  }
}
