import { invoke } from "@tauri-apps/api/core";
import type { Ott, WatchProgress } from "@mirror/client";
import { guardSession } from "./session";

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

/** Profile management outlives sessions, so these calls are not guarded. */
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
  unlock: (id: string, pin: string | null) => invoke<unknown>("unlock_profile", { id, pin }),
  recover: (id: string, recoveryCode: string, newPin: string | null) =>
    invoke<unknown>("recover_profile", { id, recoveryCode, newPin }),
  lock: () => invoke<void>("lock_profile"),
  foregrounded: () => invoke<boolean>("profile_app_foregrounded"),
  setPrivacyCover: (enabled: boolean) => invoke<void>("set_privacy_cover", { enabled }),
  previewImage: (url: string) => invoke<string>("preview_profile_image", { url }),
};

export const historyApi = {
  list: (limit: number, offset: number) =>
    guardSession(invoke<WatchProgress[]>("get_history", { limit, offset })),
  episodes: (ott: Ott, titleId: string) =>
    guardSession(invoke<Record<string, WatchProgress>>("get_title_progress", { ott, titleId })),
  remove: (ott: Ott, titleId: string) =>
    guardSession(invoke<void>("remove_from_history", { ott, titleId })),
  clear: () => guardSession(invoke<void>("clear_history")),
};

/** Seconds the core says to wait after a wrong PIN, or 0. */
export function retryAfter(error: unknown): number {
  const match = /try again in (\d+)s/i.exec(String(error));
  return match ? Number(match[1]) : 0;
}

export function profileErrorMessage(error: unknown): string {
  const text = String(error);
  if (/incorrect PIN/i.test(text)) return "Incorrect PIN";
  if (/too many attempts/i.test(text)) return "Too many tries";
  return text.charAt(0).toUpperCase() + text.slice(1);
}
