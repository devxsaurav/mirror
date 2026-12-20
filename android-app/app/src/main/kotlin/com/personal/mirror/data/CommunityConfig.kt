package com.personal.mirror.data

import android.net.Uri

/**
 * Centralized community links and release-scoped prompt identity for Mirror Android.
 * Update [DISCORD_INVITE_URL] here to rotate or disable the Discord invitation across the app.
 */
object CommunityConfig {
    const val TELEGRAM_URL = "https://t.me/getmirror"
    const val DISCORD_INVITE_URL: String = "https://discord.gg/mx65pdSwA"

    fun validDiscordInviteUrl(raw: String = DISCORD_INVITE_URL): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (scheme != "https" || host.isBlank()) return null
        return trimmed
    }

    fun discordInviteVersionKey(versionName: String, versionCode: Int): String =
        "${versionName.trim()}|$versionCode"
}
