package com.personal.mirror.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun semverComparisonHandlesStandardAndPrereleaseVersions() {
        assertTrue(AppUpdater.isNewerVersion("1.0.1", "1.0.0"))
        assertTrue(AppUpdater.isNewerVersion("v1.2.0", "1.1.9"))
        assertTrue(AppUpdater.isNewerVersion("2.0.0", "1.9.9"))
        assertTrue(AppUpdater.isNewerVersion("1.1.0", "1.1.0-beta.1"))
        assertFalse(AppUpdater.isNewerVersion("1.1.0-beta.1", "1.1.0"))
        assertFalse(AppUpdater.isNewerVersion("1.0.0", "1.0.0"))
        assertFalse(AppUpdater.isNewerVersion("0.9.9", "1.0.0"))
        assertFalse(AppUpdater.isNewerVersion("not-a-version", "1.0.0"))
    }

    @Test
    fun parseReleaseJsonSelectsBestApkAndIgnoresDesktopAssets() {
        val json = """
            {
              "tag_name": "v1.2.0",
              "name": "Mirror v1.2.0",
              "body": "Bug fixes and improvements",
              "html_url": "https://github.com/devxsaurav/mirror/releases/tag/v1.2.0",
              "assets": [
                {
                  "name": "Mirror_1.2.0_amd64.AppImage",
                  "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v1.2.0/Mirror.AppImage",
                  "size": 95000000
                },
                {
                  "name": "Mirror-v1.2.0-android-debug.apk",
                  "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v1.2.0/debug.apk",
                  "size": 14000000
                },
                {
                  "name": "Mirror-v1.2.0-android.apk",
                  "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v1.2.0/release.apk",
                  "size": 12000000
                }
              ]
            }
        """.trimIndent()

        val info = AppUpdater.parseReleaseJson(json, currentVersion = "1.0.0")
        assertTrue(info.updateAvailable)
        assertEquals("1.2.0", info.latestVersion)
        assertEquals("Mirror-v1.2.0-android.apk", info.apkName)
        assertEquals(
            "https://github.com/devxsaurav/mirror/releases/download/v1.2.0/release.apk",
            info.apkUrl,
        )
        assertEquals(12000000L, info.apkSize)
    }

    @Test
    fun parseReleaseJsonHandlesDesktopOnlyReleaseWithoutApk() {
        val json = """
            {
              "tag_name": "v1.0.0",
              "assets": [
                {
                  "name": "Mirror_1.0.0_x64-setup.exe",
                  "browser_download_url": "https://example.com/setup.exe",
                  "size": 34000000
                }
              ]
            }
        """.trimIndent()

        val info = AppUpdater.parseReleaseJson(json, currentVersion = "1.0.0")
        assertFalse(info.updateAvailable)
        assertNull(info.apkName)
        assertNull(info.apkUrl)
    }

    @Test
    fun sanitizeApkFileNameStripsTraversal() {
        assertEquals("Mirror-v1.2.0-android.apk", AppUpdater.sanitizeApkFileName("../../Mirror-v1.2.0-android.apk"))
        assertEquals("mirror-update.apk", AppUpdater.sanitizeApkFileName(".."))
    }

    @Test
    fun parseReleaseJsonSeparatesMobileAndTvApks() {
        val json = """
            {
              "tag_name": "v2.0.0",
              "name": "Mirror v2.0.0",
              "assets": [
                {
                  "name": "Mirror-v2.0.0-android-tv.apk",
                  "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v2.0.0/tv.apk",
                  "size": 8000000
                },
                {
                  "name": "Mirror-v2.0.0-android.apk",
                  "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v2.0.0/mobile.apk",
                  "size": 14000000
                }
              ]
            }
        """.trimIndent()

        val mobile = AppUpdater.parseReleaseJson(json, currentVersion = "1.0.0", target = UpdateTarget.MOBILE)
        assertEquals("Mirror-v2.0.0-android.apk", mobile.apkName)
        assertEquals("https://github.com/devxsaurav/mirror/releases/download/v2.0.0/mobile.apk", mobile.apkUrl)

        val tv = AppUpdater.parseReleaseJson(json, currentVersion = "1.0.0", target = UpdateTarget.TV)
        assertEquals("Mirror-v2.0.0-android-tv.apk", tv.apkName)
        assertEquals("https://github.com/devxsaurav/mirror/releases/download/v2.0.0/tv.apk", tv.apkUrl)
    }

    @Test
    fun parseReleaseJsonHandlesShortTvApkNamingAndMobileFirstOrdering() {
        val json = """
            {
              "tag_name": "v0.3.1",
              "name": "Mirror v0.3.1",
              "assets": [
                {
                  "name": "Mirror-v0.3.1-android.apk",
                  "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.3.1/Mirror-v0.3.1-android.apk",
                  "size": 16653460
                },
                {
                  "name": "Mirror-v0.3.1-tv.apk",
                  "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.3.1/Mirror-v0.3.1-tv.apk",
                  "size": 2545298
                }
              ]
            }
        """.trimIndent()

        // Ensure mobile APK sorts lexicographically before TV APK so pre-v0.3.0 mobile updaters
        // (which pick the first non-debug .apk in GitHub's sorted assets list) install Mobile.
        assertTrue("Mirror-v0.3.1-android.apk" < "Mirror-v0.3.1-tv.apk")

        val mobile = AppUpdater.parseReleaseJson(json, currentVersion = "0.3.0", target = UpdateTarget.MOBILE)
        assertEquals("Mirror-v0.3.1-android.apk", mobile.apkName)

        val tv = AppUpdater.parseReleaseJson(json, currentVersion = "0.3.0", target = UpdateTarget.TV)
        assertEquals("Mirror-v0.3.1-tv.apk", tv.apkName)
    }

    @Test
    fun isPackageCompatibleBlocksCrossTargetInstalls() {
        assertTrue(AppUpdater.isPackageCompatible("com.personal.mirror", "com.personal.mirror"))
        assertTrue(AppUpdater.isPackageCompatible("com.personal.mirror", "com.personal.mirror.debug"))
        assertTrue(AppUpdater.isPackageCompatible("com.personal.mirror.tv", "com.personal.mirror.tv"))
        assertTrue(AppUpdater.isPackageCompatible("com.personal.mirror.tv", "com.personal.mirror.tv.debug"))

        // Mobile must never install the TV package, and TV must never install the Mobile package
        assertFalse(AppUpdater.isPackageCompatible("com.personal.mirror.tv", "com.personal.mirror"))
        assertFalse(AppUpdater.isPackageCompatible("com.personal.mirror.tv", "com.personal.mirror.debug"))
        assertFalse(AppUpdater.isPackageCompatible("com.personal.mirror", "com.personal.mirror.tv"))
        assertFalse(AppUpdater.isPackageCompatible("com.personal.mirror", "com.personal.mirror.tv.debug"))
    }
}
