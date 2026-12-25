import unittest

from notify_telegram import payload


class TelegramTests(unittest.TestCase):
    def test_scoped_release(self):
        names = ["Mirror-tv-lite.apk", "Mirror-tv.apk", "Mirror-android.apk", "SHA256SUMS.txt"]
        assets = [{"name": n, "browser_download_url": "https://example.org/" + n} for n in names]
        entries = {"tv": ("v1", "https://example.org/release", "Fix audio")}
        message = payload(entries, {"tv": assets}, "@test", True)
        self.assertTrue(message["text"].startswith("TEST"))
        self.assertEqual(message["reply_markup"]["inline_keyboard"], [
            [{"text": "Android TV APK", "url": "https://example.org/Mirror-tv.apk"},
             {"text": "Android TV Lite APK (no Discord)", "url": "https://example.org/Mirror-tv-lite.apk"}],
            [{"text": "Release notes · v1", "url": "https://example.org/release"}],
        ])

    def test_combined_release(self):
        entries = dict.fromkeys(["desktop", "android", "tv", "ios"],
                                ("v1", "https://example.org", "🎉" * 5000))
        message = payload(entries, dict.fromkeys(entries, []), "@test")
        self.assertLess(len(message["text"].encode("utf-16-le")), 8192)
        self.assertEqual(len(message["reply_markup"]["inline_keyboard"]), 1)
