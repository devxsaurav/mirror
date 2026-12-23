#!/usr/bin/env python3
"""Unit tests for .github/scripts/update_manifest.py."""

from __future__ import annotations

import importlib.util
import json
import pathlib
import tempfile
import unittest

SCRIPT_PATH = pathlib.Path(__file__).resolve().parent / "update_manifest.py"
SPEC = importlib.util.spec_from_file_location("update_manifest", SCRIPT_PATH)
assert SPEC is not None and SPEC.loader is not None
update_manifest = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(update_manifest)


MAC_SHA = "a" * 64
DMG_SHA = "b" * 64
IOS_SHA = "c" * 64
LINUX_SHA = "d" * 64


def sample_release(tag: str, version: str, assets: list[dict], body: str = "Release notes") -> dict:
    return {
        "tag_name": tag,
        "name": f"Mirror {tag}",
        "body": body,
        "html_url": f"https://github.com/devxsaurav/mirror/releases/tag/{tag}",
        "published_at": "2026-12-11T10:00:00Z",
        "assets": assets,
    }


class UpdateManifestTests(unittest.TestCase):
    def test_parse_sha256sums_formats(self) -> None:
        raw = (
            f"# comment\n"
            f"{MAC_SHA}  Mirror_0.3.4_universal.app.tar.gz\n"
            f"{IOS_SHA.upper()} *./Mirror-v0.1.0-ios-unsigned.ipa\n"
            f"badhash  ignored.bin\n"
        )
        parsed = update_manifest.parse_sha256sums(raw)
        self.assertEqual(parsed["Mirror_0.3.4_universal.app.tar.gz"], MAC_SHA)
        self.assertEqual(parsed["Mirror-v0.1.0-ios-unsigned.ipa"], IOS_SHA)
        self.assertNotIn("ignored.bin", parsed)

    def test_merge_manifest_desktop_platforms_sha256_and_ios(self) -> None:
        release = sample_release(
            "v0.3.4",
            "0.3.4",
            [
                {
                    "name": "Mirror_0.3.4_universal.app.tar.gz",
                    "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.3.4/Mirror_0.3.4_universal.app.tar.gz",
                    "size": 38_000_000,
                },
                {
                    "name": "Mirror_0.3.4_universal.dmg",
                    "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.3.4/Mirror_0.3.4_universal.dmg",
                    "size": 40_000_000,
                },
                {
                    "name": "Mirror_0.3.4_linux_x64.tar.gz",
                    "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.3.4/Mirror_0.3.4_linux_x64.tar.gz",
                    "size": 15_000_000,
                },
                {
                    "name": "Mirror-v0.3.4-ios-unsigned.ipa",
                    "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.3.4/Mirror-v0.3.4-ios-unsigned.ipa",
                    "size": 19_000_000,
                },
                {
                    "name": "SHA256SUMS.txt",
                    "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.3.4/SHA256SUMS.txt",
                    "size": 512,
                },
            ],
        )
        sha_map = {
            "Mirror_0.3.4_universal.app.tar.gz": MAC_SHA,
            "Mirror_0.3.4_universal.dmg": DMG_SHA,
            "Mirror_0.3.4_linux_x64.tar.gz": LINUX_SHA,
            "Mirror-v0.3.4-ios-unsigned.ipa": IOS_SHA,
        }

        manifest = update_manifest.merge_manifest(
            {}, release, ["desktop", "ios"], "0.3.4", sha256_map=sha_map
        )

        desktop = manifest["clients"]["desktop"]
        self.assertEqual(desktop["version"], "0.3.4")
        asset_names = [a["name"] for a in desktop["assets"]]
        self.assertNotIn("Mirror_0.3.4_universal.app.tar.gz", asset_names)
        self.assertIn("Mirror_0.3.4_universal.dmg", asset_names)
        self.assertIn("Mirror_0.3.4_linux_x64.tar.gz", asset_names)
        self.assertNotIn("Mirror-v0.3.4-ios-unsigned.ipa", asset_names)
        self.assertNotIn("SHA256SUMS.txt", asset_names)

        by_name = {a["name"]: a for a in desktop["assets"]}
        self.assertEqual(by_name["Mirror_0.3.4_universal.dmg"]["sha256"], DMG_SHA)
        self.assertEqual(by_name["Mirror_0.3.4_linux_x64.tar.gz"]["sha256"], LINUX_SHA)

        platforms = desktop["platforms"]
        self.assertEqual(platforms["darwin-aarch64"]["name"], "Mirror_0.3.4_universal.app.tar.gz")
        self.assertEqual(platforms["darwin-x86_64"]["name"], "Mirror_0.3.4_universal.app.tar.gz")
        self.assertEqual(platforms["darwin-universal"]["name"], "Mirror_0.3.4_universal.app.tar.gz")
        self.assertEqual(platforms["darwin-aarch64"]["sha256"], MAC_SHA)
        self.assertEqual(platforms["darwin-x86_64"]["sha256"], MAC_SHA)
        self.assertEqual(platforms["darwin-universal"]["sha256"], MAC_SHA)

        ios = manifest["clients"]["ios"]
        self.assertEqual(ios["version"], "0.3.4")
        self.assertEqual(len(ios["assets"]), 1)
        self.assertEqual(ios["assets"][0]["name"], "Mirror-v0.3.4-ios-unsigned.ipa")
        self.assertEqual(ios["assets"][0]["sha256"], IOS_SHA)

    def test_altstore_source_creation_merge_dedup_and_semver_order(self) -> None:
        rel_010 = sample_release(
            "ios-v0.1.0",
            "0.1.0",
            [
                {
                    "name": "Mirror-v0.1.0-ios-unsigned.ipa",
                    "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/ios-v0.1.0/Mirror-v0.1.0-ios-unsigned.ipa",
                    "size": 18_000_000,
                }
            ],
            body="Initial iOS release",
        )
        src1 = update_manifest.merge_altstore_source(
            None,
            rel_010,
            "0.1.0",
            sha256_map={"Mirror-v0.1.0-ios-unsigned.ipa": IOS_SHA},
        )
        assert src1 is not None
        self.assertEqual(src1["name"], "Mirror")
        self.assertEqual(src1["identifier"], "com.netmirror.ios.source")
        self.assertEqual(src1["sourceURL"], update_manifest.ALTSTORE_SOURCE_URL)
        self.assertEqual(src1["iconURL"], update_manifest.ALTSTORE_ICON_URL)
        self.assertEqual(src1["website"], update_manifest.ALTSTORE_WEBSITE_URL)
        self.assertEqual(src1["tintColor"], "#E5A93B")
        self.assertEqual(src1["news"], [])
        self.assertEqual(len(src1["apps"]), 1)
        app = src1["apps"][0]
        self.assertEqual(app["bundleIdentifier"], "com.netmirror.ios")
        self.assertEqual(app["developerName"], "devxsaurav")
        self.assertEqual(app["tintColor"], "#E5A93B")
        self.assertEqual(app["category"], "entertainment")
        self.assertEqual(app["iconURL"], update_manifest.ALTSTORE_ICON_URL)
        self.assertEqual(app["version"], "0.1.0")
        self.assertEqual(
            app["downloadURL"],
            "https://github.com/devxsaurav/mirror/releases/download/ios-v0.1.0/Mirror-v0.1.0-ios-unsigned.ipa",
        )
        self.assertEqual(app["size"], 18_000_000)
        self.assertEqual(app["versionDescription"], "Initial iOS release")
        self.assertEqual(
            app["appPermissions"],
            {"entitlements": [], "privacy": {}},
        )
        self.assertEqual(len(app["versions"]), 1)
        self.assertEqual(app["versions"][0]["version"], "0.1.0")
        self.assertEqual(app["versions"][0]["buildVersion"], "0.1.0")
        self.assertEqual(app["versions"][0]["minOSVersion"], "15.0")
        self.assertEqual(app["versions"][0]["sha256"], IOS_SHA)

        # Merge newer version 0.2.0
        rel_020 = sample_release(
            "ios-v0.2.0",
            "0.2.0",
            [
                {
                    "name": "Mirror-v0.2.0-ios-unsigned.ipa",
                    "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/ios-v0.2.0/Mirror-v0.2.0-ios-unsigned.ipa",
                    "size": 19_500_000,
                }
            ],
            body="One-tap sideload updates",
        )
        src2 = update_manifest.merge_altstore_source(src1, rel_020, "0.2.0")
        assert src2 is not None
        self.assertEqual(src2["news"], [])
        versions2 = [v["version"] for v in src2["apps"][0]["versions"]]
        self.assertEqual(versions2, ["0.2.0", "0.1.0"])
        self.assertNotIn("sha256", src2["apps"][0]["versions"][0])
        self.assertEqual(src2["apps"][0]["versions"][1]["sha256"], IOS_SHA)

        # Re-publish 0.1.5 (between 0.1.0 and 0.2.0) and duplicate 0.2.0 with updated notes
        rel_015 = sample_release(
            "ios-v0.1.5",
            "0.1.5",
            [
                {
                    "name": "Mirror-v0.1.5-ios-unsigned.ipa",
                    "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/ios-v0.1.5/Mirror-v0.1.5-ios-unsigned.ipa",
                    "size": 18_700_000,
                }
            ],
            body="Hotfix",
        )
        src3 = update_manifest.merge_altstore_source(src2, rel_015, "0.1.5")
        assert src3 is not None
        rel_020_updated = dict(rel_020, body="Updated 0.2.0 notes")
        src4 = update_manifest.merge_altstore_source(src3, rel_020_updated, "0.2.0")
        assert src4 is not None
        entries = src4["apps"][0]["versions"]
        self.assertEqual([v["version"] for v in entries], ["0.2.0", "0.1.5", "0.1.0"])
        self.assertEqual([v["buildVersion"] for v in entries], ["0.2.0", "0.1.5", "0.1.0"])
        self.assertEqual(entries[0]["localizedDescription"], "Updated 0.2.0 notes")
        self.assertEqual(src4["apps"][0]["version"], "0.2.0")
        self.assertEqual(src4["apps"][0]["versionDescription"], "Updated 0.2.0 notes")

    def test_altstore_source_sanitizes_multiplatform_release_body_and_backfills_build_version(
        self,
    ) -> None:
        noisy_body = (
            "### Downloads\n"
            "- **Linux:** `.AppImage`, `.deb`\n"
            "- **Windows:** `*-setup.exe`\n"
            "- **iOS / iPadOS (Sideload):** `Mirror-v*-ios-unsigned.ipa`\n\n"
            "> **Third-Party API Notice:** Mirror is strictly a client.\n\n"
            "**Full Changelog**: https://github.com/devxsaurav/mirror/compare/v0.5.1...v0.5.2\n"
        )
        legacy_existing = {
            "apps": [
                {
                    "bundleIdentifier": "com.netmirror.ios",
                    "versions": [
                        {
                            "version": "0.5.1",
                            "date": "2026-12-19T14:45:35Z",
                            "localizedDescription": "Older release",
                            "downloadURL": "https://github.com/devxsaurav/mirror/releases/download/v0.5.1/Mirror-v0.5.1-ios-unsigned.ipa",
                            "size": 7_480_942,
                        }
                    ],
                }
            ]
        }
        rel = sample_release(
            "v0.5.2",
            "0.5.2",
            [
                {
                    "name": "Mirror-v0.5.2-ios-unsigned.ipa",
                    "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.5.2/Mirror-v0.5.2-ios-unsigned.ipa",
                    "size": 7_493_497,
                }
            ],
            body=noisy_body,
        )
        merged = update_manifest.merge_altstore_source(legacy_existing, rel, "0.5.2")
        assert merged is not None
        latest = merged["apps"][0]["versions"][0]
        older = merged["apps"][0]["versions"][1]
        self.assertEqual(latest["buildVersion"], "0.5.2")
        self.assertEqual(older["buildVersion"], "0.5.1")
        self.assertNotIn("Linux", latest["localizedDescription"])
        self.assertNotIn("Third-Party API Notice", latest["localizedDescription"])
        self.assertIn("Full Changelog", latest["localizedDescription"])

        # Pure boilerplate body falls back to a concise iOS release summary
        boilerplate_only = (
            "### Downloads\n"
            "- **iOS / iPadOS (Sideload):** `Mirror-v*-ios-unsigned.ipa`\n\n"
            "> **Third-Party API Notice:** Mirror is strictly a client.\n"
        )
        self.assertEqual(
            update_manifest.sanitize_ios_release_notes(boilerplate_only, "0.5.3"),
            "Mirror v0.5.3 for iOS & iPadOS.",
        )

    def test_cli_end_to_end_writes_manifest_and_altstore_source(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = pathlib.Path(tmp)
            manifest_path = tmp_dir / "updates.json"
            altstore_path = tmp_dir / "altstore-source.json"
            release_path = tmp_dir / "release.json"
            sums_path = tmp_dir / "SHA256SUMS.txt"

            release = sample_release(
                "v0.3.5",
                "0.3.5",
                [
                    {
                        "name": "Mirror_0.3.5_universal.app.tar.gz",
                        "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.3.5/Mirror_0.3.5_universal.app.tar.gz",
                        "size": 39_000_000,
                    },
                    {
                        "name": "Mirror-v0.3.5-ios-unsigned.ipa",
                        "browser_download_url": "https://github.com/devxsaurav/mirror/releases/download/v0.3.5/Mirror-v0.3.5-ios-unsigned.ipa",
                        "size": 20_000_000,
                    },
                ],
            )
            release_path.write_text(json.dumps(release), encoding="utf-8")
            sums_path.write_text(
                f"{MAC_SHA}  Mirror_0.3.5_universal.app.tar.gz\n"
                f"{IOS_SHA}  Mirror-v0.3.5-ios-unsigned.ipa\n",
                encoding="utf-8",
            )

            rc = update_manifest.main(
                [
                    "--manifest",
                    str(manifest_path),
                    "--release-json",
                    str(release_path),
                    "--clients",
                    "desktop,ios",
                    "--version",
                    "0.3.5",
                    "--sha256sums",
                    str(sums_path),
                    "--altstore-source",
                    str(altstore_path),
                ]
            )
            self.assertEqual(rc, 0)
            self.assertTrue(manifest_path.is_file())
            self.assertTrue(altstore_path.is_file())

            manifest_data = json.loads(manifest_path.read_text(encoding="utf-8"))
            self.assertEqual(manifest_data["clients"]["desktop"]["assets"], [])
            self.assertEqual(
                manifest_data["clients"]["desktop"]["platforms"]["darwin-aarch64"]["name"],
                "Mirror_0.3.5_universal.app.tar.gz",
            )
            self.assertEqual(
                manifest_data["clients"]["desktop"]["platforms"]["darwin-aarch64"]["sha256"],
                MAC_SHA,
            )
            self.assertEqual(
                manifest_data["clients"]["desktop"]["platforms"]["darwin-x86_64"]["sha256"],
                MAC_SHA,
            )
            self.assertEqual(
                manifest_data["clients"]["desktop"]["platforms"]["darwin-universal"]["sha256"],
                MAC_SHA,
            )
            self.assertEqual(
                manifest_data["clients"]["ios"]["assets"][0]["sha256"],
                IOS_SHA,
            )

            altstore_data = json.loads(altstore_path.read_text(encoding="utf-8"))
            self.assertEqual(altstore_data["news"], [])
            self.assertEqual(altstore_data["apps"][0]["versions"][0]["version"], "0.3.5")
            self.assertEqual(altstore_data["apps"][0]["versions"][0]["sha256"], IOS_SHA)


if __name__ == "__main__":
    unittest.main()
