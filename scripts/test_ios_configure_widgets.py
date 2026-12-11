#!/usr/bin/env python3
"""Unit tests for scripts/ios-configure-widgets.py."""

from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
SCRIPT_PATH = REPO_ROOT / "scripts" / "ios-configure-widgets.py"

SPEC = importlib.util.spec_from_file_location("ios_configure_widgets", SCRIPT_PATH)
assert SPEC is not None and SPEC.loader is not None
MOD = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MOD)


REALISTIC_TAURI_PROJECT_YML = """name: Mirror
options:
  bundleIdPrefix: com.netmirror.ios
  developmentLanguage: en
fileGroups: [../../src]
configs:
  debug: debug
  release: release
settingGroups:
  app:
    base:
      PRODUCT_NAME: Mirror
      PRODUCT_BUNDLE_IDENTIFIER: com.netmirror.ios
targets:
  Mirror_iOS:
    type: application
    platform: iOS
    sources:
      - path: Sources
      - path: Assets.xcassets
      - path: Mirror_iOS
    info:
      path: Mirror_iOS/Info.plist
      properties:
        CFBundleShortVersionString: 0.1.0
        CFBundleVersion: "1"
        LSRequiresIPhoneOS: true
    entitlements:
      path: Mirror_iOS/Mirror_iOS.entitlements
    settings:
      base:
        ENABLE_BITCODE: false
        ARCHS: [arm64]
        VALID_ARCHS: arm64
        DEVELOPMENT_TEAM: 0000000000
      groups: [app]
    dependencies:
      - framework: libapp.a
        embed: false
      - sdk: AVKit.framework
      - sdk: WidgetKit.framework
      - package: tauri-plugin-mirror-player
        product: tauri-plugin-mirror-player
      - package: tauri-plugin-mirror-widgets
        product: tauri-plugin-mirror-widgets
    preBuildScripts:
      - script: pnpm tauri ios xcode-script
        name: Build Rust Code
"""


class IosConfigureWidgetsTests(unittest.TestCase):
    def test_injects_widget_extension_entitlements_and_is_idempotent(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            gen_apple = Path(tmp) / "gen" / "apple"
            gen_apple.mkdir(parents=True, exist_ok=True)
            project_yml = gen_apple / "project.yml"
            project_yml.write_text(REALISTIC_TAURI_PROJECT_YML, encoding="utf-8")

            main_id, widget_id = MOD.configure_widgets(REPO_ROOT, gen_apple)
            self.assertEqual(main_id, "com.netmirror.ios")
            self.assertEqual(widget_id, "com.netmirror.ios.MirrorWidgets")

            first_output = project_yml.read_text(encoding="utf-8")

            # Verify MirrorWidgets target and required WidgetKit configuration
            self.assertIn("  MirrorWidgets:\n", first_output)
            widget_section = first_output.split("  MirrorWidgets:\n", 1)[1]
            self.assertIn("    type: app-extension\n", first_output)
            self.assertIn('    deploymentTarget: "15.0"\n', first_output)
            self.assertIn('        IPHONEOS_DEPLOYMENT_TARGET: "15.0"\n', first_output)
            self.assertIn("        PRODUCT_BUNDLE_IDENTIFIER: com.netmirror.ios.MirrorWidgets\n", first_output)
            self.assertIn("        INFOPLIST_FILE: MirrorWidgets/Info.plist\n", first_output)
            self.assertNotIn("    info:\n      path: MirrorWidgets/Info.plist\n", widget_section)
            self.assertIn(
                "    entitlements:\n      path: MirrorWidgets/MirrorWidgets.entitlements\n      properties:\n        com.apple.security.application-groups:\n          - group.com.netmirror.ios\n",
                widget_section,
            )
            self.assertIn("        CODE_SIGN_ENTITLEMENTS: MirrorWidgets/MirrorWidgets.entitlements\n", first_output)
            self.assertIn("        CODE_SIGN_STYLE: Automatic\n", first_output)
            self.assertIn("        SKIP_INSTALL: YES\n", first_output)
            self.assertIn(
                '        LD_RUNPATH_SEARCH_PATHS: ["$(inherited)", "@executable_path/Frameworks", "@executable_path/../../Frameworks"]\n',
                first_output,
            )
            self.assertNotIn("VALID_ARCHS:", widget_section)
            self.assertNotIn("ARCHS:", widget_section)
            self.assertIn('        DEVELOPMENT_TEAM: "0000000000"\n', first_output)
            self.assertIn("      - sdk: WidgetKit.framework\n", first_output)
            self.assertIn("      - sdk: SwiftUI.framework\n", first_output)

            # Verify main target embeds MirrorWidgets and sets main entitlements with App Group properties
            self.assertIn("      - target: MirrorWidgets\n        embed: true\n", first_output)
            self.assertIn("        CODE_SIGN_ENTITLEMENTS: Mirror.entitlements\n", first_output)
            self.assertIn(
                "    entitlements:\n      path: Mirror.entitlements\n      properties:\n        com.apple.security.application-groups:\n          - group.com.netmirror.ios\n",
                first_output,
            )
            self.assertNotIn("Mirror_iOS/Mirror_iOS.entitlements", first_output)

            # Verify files copied into gen/apple/
            self.assertTrue((gen_apple / "Mirror.entitlements").is_file())
            self.assertTrue((gen_apple / "MirrorWidgets" / "MirrorWidgets.entitlements").is_file())
            self.assertTrue((gen_apple / "MirrorWidgets" / "Info.plist").is_file())
            self.assertTrue((gen_apple / "MirrorWidgets" / "MirrorWidgetsBundle.swift").is_file())
            self.assertTrue((gen_apple / "MirrorWidgets" / "WidgetModels.swift").is_file())
            self.assertTrue((gen_apple / "MirrorWidgets" / "ContinueWatchingWidget.swift").is_file())
            self.assertTrue((gen_apple / "MirrorWidgets" / "QuickBarWidget.swift").is_file())
            self.assertTrue((gen_apple / "MirrorWidgets" / "WatchlistWidget.swift").is_file())

            # Verify strict idempotency on second run
            main_id_2, widget_id_2 = MOD.configure_widgets(REPO_ROOT, gen_apple)
            self.assertEqual((main_id_2, widget_id_2), (main_id, widget_id))
            second_output = project_yml.read_text(encoding="utf-8")
            self.assertEqual(first_output, second_output)
            self.assertEqual(second_output.count("  MirrorWidgets:\n"), 1)
            self.assertEqual(second_output.count("- target: MirrorWidgets"), 1)

    def test_handles_project_yml_without_existing_entitlements_section(self) -> None:
        minimal_yml = """name: Mirror
targets:
  Mirror_iOS:
    type: application
    platform: iOS
    sources:
      - path: Sources
    info:
      path: Mirror_iOS/Info.plist
    settings:
      base:
        PRODUCT_BUNDLE_IDENTIFIER: com.netmirror.ios
    dependencies:
      - framework: libapp.a
"""
        updated, main_id, widget_id = MOD.configure_project_yml(minimal_yml, REPO_ROOT)
        self.assertEqual(main_id, "com.netmirror.ios")
        self.assertEqual(widget_id, "com.netmirror.ios.MirrorWidgets")
        self.assertIn("    entitlements:\n      path: Mirror.entitlements\n", updated)
        self.assertIn("        CODE_SIGN_ENTITLEMENTS: Mirror.entitlements\n", updated)
        self.assertIn("      - target: MirrorWidgets\n        embed: true\n", updated)
        self.assertIn("  MirrorWidgets:\n", updated)

        # Idempotent on minimal fixture too
        updated_again, _, _ = MOD.configure_project_yml(updated, REPO_ROOT)
        self.assertEqual(updated, updated_again)

    def test_custom_bundle_id_rewrites_app_group_and_quotes_numeric_team(self) -> None:
        custom_yml = REALISTIC_TAURI_PROJECT_YML.replace(
            "com.netmirror.ios", "com.example.custommirror"
        ).replace("DEVELOPMENT_TEAM: 0000000000", "DEVELOPMENT_TEAM: 0123456789")
        with tempfile.TemporaryDirectory() as tmp:
            gen_apple = Path(tmp) / "gen" / "apple"
            gen_apple.mkdir(parents=True, exist_ok=True)
            project_yml = gen_apple / "project.yml"
            project_yml.write_text(custom_yml, encoding="utf-8")

            main_id, widget_id = MOD.configure_widgets(REPO_ROOT, gen_apple)
            self.assertEqual(main_id, "com.example.custommirror")
            self.assertEqual(widget_id, "com.example.custommirror.MirrorWidgets")

            output = project_yml.read_text(encoding="utf-8")
            widget_section = output.split("  MirrorWidgets:\n", 1)[1]
            self.assertIn(
                "        PRODUCT_BUNDLE_IDENTIFIER: com.example.custommirror.MirrorWidgets\n",
                widget_section,
            )
            self.assertIn('        DEVELOPMENT_TEAM: "0123456789"\n', widget_section)
            self.assertIn("          - group.com.example.custommirror\n", widget_section)

            for rel_path in (
                Path("Mirror.entitlements"),
                Path("MirrorWidgets") / "MirrorWidgets.entitlements",
                Path("MirrorWidgets") / "Info.plist",
            ):
                copied_text = (gen_apple / rel_path).read_text(encoding="utf-8")
                self.assertIn("group.com.example.custommirror", copied_text)
                self.assertNotIn("group.com.netmirror.ios", copied_text)

            # Re-running keeps DEVELOPMENT_TEAM quoted and output identical
            MOD.configure_widgets(REPO_ROOT, gen_apple)
            self.assertEqual(output, project_yml.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
