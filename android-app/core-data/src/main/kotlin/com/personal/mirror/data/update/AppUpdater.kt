package com.personal.mirror.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val updateAvailable: Boolean,
    val releaseName: String,
    val releaseNotes: String,
    val releaseUrl: String,
    val apkName: String?,
    val apkUrl: String?,
    val apkSize: Long?,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val currentVersion: String) : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(
        val info: UpdateInfo,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : UpdateState {
        val progress: Float
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    data class Downloaded(val info: UpdateInfo, val apkFile: File) : UpdateState
    data class Error(val message: String) : UpdateState
}

enum class InstallApkResult {
    LAUNCHED,
    NEEDS_PERMISSION,
    FAILED,
}

enum class UpdateTarget {
    MOBILE,
    TV,
}

class AppUpdater(
    private val context: Context,
    private val http: OkHttpClient,
    private val currentVersion: String,
    private val applicationId: String = context.packageName,
    private val githubRepo: String = DEFAULT_GITHUB_REPO,
    private val target: UpdateTarget = UpdateTarget.MOBILE,
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    suspend fun checkForUpdate(silent: Boolean = false) {
        if (_state.value is UpdateState.Downloading) return
        if (!silent) {
            _state.value = UpdateState.Checking
        }

        val result = withContext(Dispatchers.IO) {
            runCatching {
                val url = "https://api.github.com/repos/$githubRepo/releases/latest"
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", "Mirror-Android/$currentVersion")
                    .build()

                http.newCall(req).execute().use { resp ->
                    if (resp.code == 404) {
                        return@runCatching UpdateInfo(
                            currentVersion = currentVersion,
                            latestVersion = currentVersion,
                            updateAvailable = false,
                            releaseName = "v$currentVersion",
                            releaseNotes = "",
                            releaseUrl = "https://github.com/$githubRepo/releases",
                            apkName = null,
                            apkUrl = null,
                            apkSize = null,
                        )
                    }
                    if (!resp.isSuccessful) {
                        error("GitHub Releases returned HTTP ${resp.code}")
                    }
                    val body = resp.body?.string().orEmpty()
                    parseReleaseJson(body, currentVersion, githubRepo, target)
                }
            }
        }

        result.onSuccess { info ->
            if (info.updateAvailable) {
                val existingApk = info.apkName?.let { name ->
                    val file = File(updatesDir(), sanitizeApkFileName(name))
                    if (file.exists() && file.length() > 0L && (info.apkSize == null || info.apkSize <= 0L || file.length() == info.apkSize)) {
                        if (isApkCompatibleWithApp(file)) {
                            file
                        } else {
                            file.delete()
                            null
                        }
                    } else {
                        null
                    }
                }
                _state.value = if (existingApk != null) {
                    UpdateState.Downloaded(info, existingApk)
                } else {
                    UpdateState.Available(info)
                }
            } else if (!silent) {
                _state.value = UpdateState.UpToDate(currentVersion)
            } else {
                _state.value = UpdateState.Idle
            }
        }.onFailure { err ->
            if (!silent) {
                _state.value = UpdateState.Error(err.message ?: "Unable to check for updates")
            }
        }
    }

    suspend fun downloadUpdate(info: UpdateInfo) {
        val url = info.apkUrl
        val rawName = info.apkName
        if (url.isNullOrBlank() || rawName.isNullOrBlank()) {
            _state.value = UpdateState.Error("No Android APK attached to this release")
            return
        }
        if (!url.startsWith("https://")) {
            _state.value = UpdateState.Error("Refusing non-HTTPS update URL")
            return
        }

        val safeName = sanitizeApkFileName(rawName)
        val dir = updatesDir()
        val finalFile = File(dir, safeName)
        val partFile = File(dir, "$safeName.part")

        _state.value = UpdateState.Downloading(
            info = info,
            downloadedBytes = 0L,
            totalBytes = info.apkSize ?: 0L,
        )

        val result = withContext(Dispatchers.IO) {
            runCatching {
                dir.mkdirs()
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mirror-Android/$currentVersion")
                    .build()

                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("APK download failed (HTTP ${resp.code})")
                    }
                    val body = resp.body ?: error("Empty APK response")
                    val total = body.contentLength().takeIf { it > 0L } ?: (info.apkSize ?: 0L)
                    var downloaded = 0L
                    var lastEmitMs = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmitMs >= 120L) {
                                    lastEmitMs = now
                                    _state.value = UpdateState.Downloading(
                                        info = info,
                                        downloadedBytes = downloaded,
                                        totalBytes = total,
                                    )
                                }
                            }
                            output.flush()
                        }
                    }

                    if (finalFile.exists()) finalFile.delete()
                    if (!partFile.renameTo(finalFile)) {
                        partFile.copyTo(finalFile, overwrite = true)
                        partFile.delete()
                    }
                    if (!isApkCompatibleWithApp(finalFile)) {
                        finalFile.delete()
                        error("Downloaded APK does not match this app package ($applicationId)")
                    }
                    finalFile
                }
            }.onFailure {
                partFile.delete()
            }
        }

        result.onSuccess { apk ->
            _state.value = UpdateState.Downloaded(info, apk)
        }.onFailure { err ->
            _state.value = UpdateState.Error(err.message ?: "Update download failed")
        }
    }

    fun installApk(hostContext: Context, apkFile: File): InstallApkResult {
        if (!apkFile.exists()) return InstallApkResult.FAILED
        if (!isApkCompatibleWithApp(apkFile)) {
            apkFile.delete()
            return InstallApkResult.FAILED
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !hostContext.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${hostContext.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching {
                hostContext.startActivity(settingsIntent)
                InstallApkResult.NEEDS_PERMISSION
            }.getOrDefault(InstallApkResult.FAILED)
        }

        return runCatching {
            val uri = FileProvider.getUriForFile(
                hostContext,
                "$applicationId.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            hostContext.startActivity(intent)
            InstallApkResult.LAUNCHED
        }.getOrDefault(InstallApkResult.FAILED)
    }

    private fun isApkCompatibleWithApp(apkFile: File): Boolean {
        val archivePackageName = runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
            }
            info?.packageName
        }.getOrNull() ?: return true
        return isPackageCompatible(archivePackageName, applicationId)
    }

    private fun updatesDir(): File = File(context.cacheDir, "updates")

    companion object {
        const val DEFAULT_GITHUB_REPO = "devxsaurav/mirror"

        private data class SemVer(
            val major: Int,
            val minor: Int,
            val patch: Int,
            val pre: String?,
        )

        private fun parseSemVer(raw: String): SemVer? {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V")
            if (cleaned.isEmpty()) return null
            val withoutBuild = cleaned.substringBefore('+')
            val core = withoutBuild.substringBefore('-')
            val pre = withoutBuild.substringAfter('-', "").ifEmpty { null }
            val parts = core.split('.')
            if (parts.isEmpty() || parts.size > 3) return null
            val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
            val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
            return SemVer(major, minor, patch, pre)
        }

        fun isNewerVersion(latest: String, current: String): Boolean {
            val l = parseSemVer(latest) ?: return false
            val c = parseSemVer(current) ?: return false
            if (l.major != c.major) return l.major > c.major
            if (l.minor != c.minor) return l.minor > c.minor
            if (l.patch != c.patch) return l.patch > c.patch
            return when {
                l.pre == null && c.pre != null -> true
                l.pre != null && c.pre == null -> false
                l.pre != null && c.pre != null -> l.pre > c.pre
                else -> false
            }
        }

        fun sanitizeApkFileName(name: String): String {
            val base = name.substringAfterLast('/').substringAfterLast('\\').trim()
            val cleaned = base.replace(Regex("[^A-Za-z0-9._-]"), "_")
            return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
                "mirror-update.apk"
            } else if (cleaned.endsWith(".apk", ignoreCase = true)) {
                cleaned
            } else {
                "$cleaned.apk"
            }
        }

        private val TV_APK_TOKEN = Regex("""(?:^|[-_.])tv(?=[-_.])""", RegexOption.IGNORE_CASE)

        fun isTvApkName(name: String): Boolean = TV_APK_TOKEN.containsMatchIn(name)

        /**
         * Ensures an update APK targets the same app flavor (Mobile vs Android TV) while still
         * allowing a `.debug` build to install the matching signed release package.
         */
        fun isPackageCompatible(archivePackageName: String, applicationId: String): Boolean {
            val expectedBase = applicationId.trim().removeSuffix(".debug")
            val archiveBase = archivePackageName.trim().removeSuffix(".debug")
            return expectedBase.isNotEmpty() && expectedBase == archiveBase
        }

        fun parseReleaseJson(
            rawJson: String,
            currentVersion: String,
            githubRepo: String = DEFAULT_GITHUB_REPO,
            target: UpdateTarget = UpdateTarget.MOBILE,
        ): UpdateInfo {
            val obj = JSONObject(rawJson)
            val tag = obj.optString("tag_name", "").trim()
            val latest = tag.removePrefix("v").removePrefix("V")
            val name = obj.optString("name", "").trim().ifEmpty { "v$latest" }
            val body = obj.optString("body", "").trim()
            val htmlUrl = obj.optString("html_url", "")
                .trim()
                .ifEmpty { "https://github.com/$githubRepo/releases/latest" }

            val assets = obj.optJSONArray("assets")
            val apkCandidates = buildList {
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        val assetName = a.optString("name", "").trim()
                        val downloadUrl = a.optString("browser_download_url", "").trim()
                        val size = a.optLong("size", 0L)
                        if (assetName.endsWith(".apk", ignoreCase = true) && downloadUrl.isNotBlank()) {
                            add(Triple(assetName, downloadUrl, size))
                        }
                    }
                }
            }

            val platformCandidates = when (target) {
                UpdateTarget.TV -> apkCandidates.filter { isTvApkName(it.first) }
                UpdateTarget.MOBILE -> apkCandidates.filter { !isTvApkName(it.first) }
            }

            // Prefer release/universal APK over a debug APK if multiple APKs exist
            val chosen = platformCandidates.firstOrNull { !it.first.contains("debug", ignoreCase = true) }
                ?: platformCandidates.firstOrNull()

            return UpdateInfo(
                currentVersion = currentVersion,
                latestVersion = latest,
                updateAvailable = isNewerVersion(latest, currentVersion),
                releaseName = name,
                releaseNotes = body,
                releaseUrl = htmlUrl,
                apkName = chosen?.first,
                apkUrl = chosen?.second,
                apkSize = chosen?.third,
            )
        }
    }
}
