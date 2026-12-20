/**
 * Centralized community links and release-scoped invitation tracking for Mirror iOS.
 * Update `DISCORD_INVITE_URL` here to rotate or disable the Discord invitation across iOS.
 */
export const DISCORD_INVITE_URL = "https://discord.gg/mx65pdSwA";
export const TELEGRAM_URL = "https://t.me/getmirror";

const DISCORD_INVITE_SEEN_VERSION_KEY = "mirror.ios.discordInviteSeenVersion";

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

export function shouldShowDiscordInvite(version: string): boolean {
  const cleanVersion = version.trim();
  if (!cleanVersion) return false;
  try {
    return localStorage.getItem(DISCORD_INVITE_SEEN_VERSION_KEY) !== cleanVersion;
  } catch {
    return false;
  }
}

export function markDiscordInviteSeen(version: string): void {
  const cleanVersion = version.trim();
  if (!cleanVersion) return;
  try {
    localStorage.setItem(DISCORD_INVITE_SEEN_VERSION_KEY, cleanVersion);
  } catch {
    // Ignore storage quota or restricted storage environments
  }
}
