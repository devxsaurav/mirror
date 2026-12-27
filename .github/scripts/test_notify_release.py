import unittest
from unittest.mock import patch

from notify_release import FILES, changes, payload, ready, released, relevant


class NotificationTests(unittest.TestCase):
    def test_gate(self):
        self.assertTrue(ready([]))
        self.assertTrue(ready([dict(status="completed", conclusion="success")]))
        self.assertFalse(ready([dict(status="queued")]))
        for conclusion in ("failure", "cancelled"):
            with self.assertRaises(SystemExit):
                ready([dict(status="completed", conclusion=conclusion, html_url="run")])

    def test_long_notes(self):
        message = payload({"tv": ("v1.0.0", "https://example.org", "@everyone" + "🎉" * 3000)})
        self.assertLess(len(message["embeds"][0]["fields"][0]["value"].encode("utf-16-le")), 2048)
        self.assertEqual(message["allowed_mentions"]["parse"], [])

    @patch("notify_release.Path.read_text", return_value=(
        "## [android-v1.0.0 / tv-v2.0.0]\n### tv\nRemote\n### android\nTouch\n"
        "## [v1.0.0]\n### shared\nUnified"))
    def test_sections(self, read):
        self.assertEqual(changes("tv-v2.0.0", "tv"), "Remote")
        self.assertEqual(changes("android-v1.0.0", "android"), "Touch")
        self.assertEqual(changes("v1.0.0", "ios"), "Unified")

    @patch("notify_release.Path.read_text", return_value="")
    @patch("notify_release.output", side_effect=["v1.0.0", "- Bump all clients\n- Fix audio"])
    def test_local_merge(self, git, read):
        self.assertEqual(changes("v1.0.1", "tv"), "- Fix audio")
        self.assertIn("v1.0.0..v1.0.1", git.call_args.args)
        self.assertIn("android-app/app-tv", git.call_args.args)

    @patch("notify_release.changes", side_effect=lambda tag, client: client)
    @patch("notify_release.output")
    def test_versions(self, git, notes):
        import json
        from notify_release import entries_for

        def respond(*args):
            if args[0] == "git":
                return "sha"
            tag = args[-1].split("/")[-1]
            return json.dumps(dict(tag_name=tag, draft=False, html_url="https://example.org/" + tag))

        git.side_effect = respond
        entries = entries_for(["desktop-v2.0.0", "ios-v1.2.3"], "repo", True)
        fields = payload(entries)["embeds"][0]["fields"]
        self.assertEqual(len(fields), 2)
        self.assertIn("v2.0.0", fields[0]["name"])
        self.assertIn("ios-v1.2.3", fields[1]["value"])
        self.assertEqual(len(entries_for(["v1.0.0"], "repo", True)), 4)

    def test_partial_release(self):
        names = ["Mirror_1.0.0_amd64.deb", "Mirror_1.0.0_universal.dmg", "Mirror-v1.0.0-tv-lite.apk",
                 "Mirror-v1.0.0-android.apk", "SHA256SUMS.txt"]
        platforms = released([{"name": name} for name in names])
        self.assertEqual(platforms, {"Linux", "macOS", "android"})
        runs = [{"path": f".github/workflows/{name}.yml"} for name in ("desktop", "android", "ios", "pages")]
        self.assertEqual(relevant(runs, platforms), runs[3:])
        self.assertEqual(relevant(runs, set(FILES)), runs)

    @patch("notify_release.changes", side_effect=lambda tag, client: client)
    @patch("notify_release.output")
    def test_announces_only_released_platforms(self, git, notes):
        import json
        from notify_release import entries_for

        git.side_effect = lambda *args: "sha" if args[0] == "git" else json.dumps(dict(
            tag_name="v1.0.0", draft=False, html_url="https://example.org",
            assets=[{"name": "Mirror_1.0.0_amd64.AppImage"}, {"name": "Mirror-v1.0.0-tv.apk"}]))
        entries = entries_for(["v1.0.0"], "repo", True)
        self.assertEqual(list(entries), ["desktop", "tv"])
        self.assertEqual(entries["desktop"][0], "v1.0.0 (Linux only)")
