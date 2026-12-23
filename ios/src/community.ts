/**
 * Centralized community links and persistent prompt tracking for Mirror iOS.
 * Update `DISCORD_INVITE_URL` here to rotate or disable the Discord invitation across iOS.
 */
export const DISCORD_INVITE_URL = "https://discord.gg/mx65pdSwA";
export const TELEGRAM_URL = "https://t.me/getmirror";

export const FINISHED_PLAYBACK_THRESHOLD = 3;

const FINISHED_PLAYBACK_COUNT_KEY = "mirror.ios.finishedPlaybackCount";
const COMMUNITY_CARD_DISMISSED_KEY = "mirror.ios.communityCardDismissed";

export function getValidDiscordInviteUrl(raw: string = DISCORD_INVITE_URL): string | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;
  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== "https:" || !parsed.hostname) return null;
    if (parsed.username || parsed.password) return null;
    return parsed.toString();
  } catch {
    return null;
  }
}

export function getFinishedPlaybackCount(): number {
  try {
    const raw = localStorage.getItem(FINISHED_PLAYBACK_COUNT_KEY);
    const parsed = raw ? Number.parseInt(raw, 10) : 0;
    return Number.isFinite(parsed) && parsed > 0 ? parsed : 0;
  } catch {
    return 0;
  }
}

export function recordFinishedPlayback(): number {
  const next = getFinishedPlaybackCount() + 1;
  try {
    localStorage.setItem(FINISHED_PLAYBACK_COUNT_KEY, String(next));
  } catch {
    // Ignore storage quota or restricted storage environments
  }
  return next;
}

export function isCommunityCardDismissed(): boolean {
  try {
    return localStorage.getItem(COMMUNITY_CARD_DISMISSED_KEY) === "1";
  } catch {
    return false;
  }
}

export function dismissCommunityCard(): void {
  try {
    localStorage.setItem(COMMUNITY_CARD_DISMISSED_KEY, "1");
  } catch {
    // Ignore storage quota or restricted storage environments
  }
}

export function shouldShowCommunityCard(): boolean {
  if (isCommunityCardDismissed()) return false;
  return getFinishedPlaybackCount() >= FINISHED_PLAYBACK_THRESHOLD;
}
