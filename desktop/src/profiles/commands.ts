import { invoke } from "@tauri-apps/api/core";
import type { Ott, WatchProgress } from "../types";

export interface Profile {
  id: string;
  name: string;
  avatarId: string;
  locked: boolean;
}

export interface ProfileState {
  profiles: Profile[];
  activeProfileId: string | null;
  lastProfileId: string | null;
}

export interface NewProfile {
  name: string;
  avatarId: string;
  pin: string | null;
  withRecoveryCode: boolean;
}

export const profileApi = {
  state: () => invoke<ProfileState>("profile_state"),
  create: (profile: NewProfile) =>
    invoke<{ profile: Profile; recoveryCode: string | null }>("create_profile", { profile }),
  update: (id: string, currentPin: string | null, name: string, avatarId: string) =>
    invoke<Profile>("update_profile", { id, currentPin, name, avatarId }),
  setPin: (id: string, currentPin: string | null, newPin: string | null, withRecoveryCode: boolean) =>
    invoke<string | null>("set_profile_pin", { id, currentPin, newPin, withRecoveryCode }),
  remove: (id: string, confirmName: string, currentPin: string | null) =>
    invoke<void>("delete_profile", { id, confirmName, currentPin }),
  unlock: (id: string, pin: string | null) => invoke<void>("unlock_profile", { id, pin }),
  recover: (id: string, recoveryCode: string, newPin: string | null) =>
    invoke<void>("recover_profile", { id, recoveryCode, newPin }),
  lock: () => invoke<void>("lock_session"),
  backgrounded: () => invoke<void>("app_backgrounded"),
  foregrounded: (playbackActive: boolean) =>
    invoke<boolean>("app_foregrounded", { playbackActive }),
  beginPlayback: () => invoke<string>("begin_playback"),
  previewAvatar: (url: string) => invoke<string>("preview_avatar", { url }),
  history: (limit: number, offset: number) =>
    invoke<WatchProgress[]>("get_history", { limit, offset }),
  titleProgress: (ott: Ott, titleId: string) =>
    invoke<Record<string, WatchProgress>>("get_title_progress", { ott, titleId }),
  removeFromHistory: (ott: Ott, titleId: string) =>
    invoke<void>("remove_from_history", { ott, titleId }),
  clearHistory: () => invoke<void>("clear_history"),
};

/** Backend messages are short lowercase sentences; show them as sentences. */
export function profileError(error: unknown) {
  const text = String(error).trim();
  return text ? text[0].toUpperCase() + text.slice(1) : "Something went wrong. Try again.";
}

/** Seconds the backend asks us to wait after repeated wrong PINs. */
export function retryDelay(error: unknown) {
  return Number(/try again in (\d+)s/.exec(String(error))?.[1] ?? 0);
}
