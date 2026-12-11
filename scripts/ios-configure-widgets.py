#!/usr/bin/env python3
"""Configure Mirror's WidgetKit App Extension (MirrorWidgets) inside Tauri v2's
generated XcodeGen specification (`ios/src-tauri/gen/apple/project.yml`).

Uses Python 3 standard library only (no PyYAML required) and is fully idempotent.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import sys
from pathlib import Path
from typing import Optional

WIDGET_TARGET_NAME = "MirrorWidgets"
WIDGET_DEPLOYMENT_TARGET = "15.0"
DEFAULT_BUNDLE_ID = "com.netmirror.ios"
DEFAULT_APP_GROUP_ID = f"group.{DEFAULT_BUNDLE_ID}"
DEFAULT_VERSION = "0.1.0"
DEFAULT_BUILD_VERSION = "1"
MAIN_ENTITLEMENTS_FILENAME = "Mirror.entitlements"
WIDGET_ENTITLEMENTS_FILENAME = "MirrorWidgets.entitlements"


def _indent_of(line: str) -> int:
    return len(line) - len(line.lstrip(" "))


def _is_blank_or_comment(line: str) -> bool:
    stripped = line.strip()
    return not stripped or stripped.startswith("#")


def _find_block_range(lines: list[str], start_idx: int, parent_indent: int) -> int:
    """Return the exclusive end index of the YAML block starting after `start_idx`."""
    idx = start_idx + 1
    while idx < len(lines):
        line = lines[idx]
        if _is_blank_or_comment(line):
            idx += 1
            continue
        if _indent_of(line) <= parent_indent:
            break
        idx += 1
    # Trim trailing blank lines from the block so surrounding spacing is preserved.
    while idx > start_idx + 1 and lines[idx - 1].strip() == "":
        idx -= 1
    return idx


def _find_key_line(
    lines: list[str], key: str, indent: int, start: int = 0, end: Optional[int] = None
) -> Optional[int]:
    limit = len(lines) if end is None else end
    prefix = (" " * indent) + f"{key}:"
    for i in range(start, limit):
        line = lines[i]
        if line.startswith(prefix):
            rest = line[len(prefix) :]
            if rest == "" or rest[0] in (" ", "\t", "\n", "\r"):
                return i
    return None


def _extract_scalar_value(lines: list[str], key: str) -> Optional[str]:
    pattern = re.compile(rf"^\s*{re.escape(key)}:\s*(.+?)\s*$")
    for line in lines:
        if _is_blank_or_comment(line):
            continue
        m = pattern.match(line)
        if m:
            raw = m.group(1).strip()
            # Strip inline comments outside quotes
            if raw and raw[0] in ('"', "'"):
                q = raw[0]
                end_q = raw.find(q, 1)
                if end_q != -1:
                    return raw[1:end_q].strip()
            if " #" in raw:
                raw = raw.split(" #", 1)[0].strip()
            if raw and not raw.startswith("[") and not raw.startswith("{"):
                return raw.strip('"').strip("'")
    return None


def _detect_main_bundle_id(lines: list[str], root_dir: Path) -> str:
    # Prefer PRODUCT_BUNDLE_IDENTIFIER from project.yml (excluding .MirrorWidgets itself)
    pattern = re.compile(r"^\s*PRODUCT_BUNDLE_IDENTIFIER:\s*(.+?)\s*$")
    for line in lines:
        m = pattern.match(line)
        if m:
            val = m.group(1).strip().strip('"').strip("'")
            if val and not val.endswith(f".{WIDGET_TARGET_NAME}") and "$(" not in val:
                return val

    tauri_conf = root_dir / "ios" / "src-tauri" / "tauri.conf.json"
    if tauri_conf.is_file():
        try:
            data = json.loads(tauri_conf.read_text(encoding="utf-8"))
            ident = str(data.get("identifier", "")).strip()
            if ident:
                return ident
        except Exception:
            pass

    prefix = _extract_scalar_value(lines, "bundleIdPrefix")
    if prefix:
        return prefix

    return DEFAULT_BUNDLE_ID


def _detect_marketing_version(lines: list[str], root_dir: Path) -> str:
    tauri_conf = root_dir / "ios" / "src-tauri" / "tauri.conf.json"
    if tauri_conf.is_file():
        try:
            data = json.loads(tauri_conf.read_text(encoding="utf-8"))
            ver = str(data.get("version", "")).strip()
            if ver:
                return ver
        except Exception:
            pass
    val = _extract_scalar_value(lines, "CFBundleShortVersionString")
    if val and "$(" not in val:
        return val
    return DEFAULT_VERSION


def _detect_build_version(lines: list[str]) -> str:
    val = _extract_scalar_value(lines, "CFBundleVersion")
    if val and "$(" not in val:
        return val
    val = _extract_scalar_value(lines, "CURRENT_PROJECT_VERSION")
    if val and "$(" not in val:
        return val
    return DEFAULT_BUILD_VERSION


def _detect_development_team(lines: list[str]) -> Optional[str]:
    team = _extract_scalar_value(lines, "DEVELOPMENT_TEAM")
    if team and "$(" not in team:
        return team
    env_team = os.environ.get("APPLE_DEVELOPMENT_TEAM", "").strip().strip('"').strip("'")
    return env_team or None


def _find_main_ios_target(
    lines: list[str], targets_start: int, targets_end: int
) -> tuple[str, int, int]:
    """Locate the main iOS application target (e.g. `Mirror_iOS`) under `targets:`."""
    candidates: list[tuple[str, int, int, bool, bool]] = []
    idx = targets_start + 1
    while idx < targets_end:
        line = lines[idx]
        if not _is_blank_or_comment(line) and _indent_of(line) == 2 and line.rstrip().endswith(":"):
            name = line.strip()[:-1].strip()
            block_end = _find_block_range(lines, idx, 2)
            if name != WIDGET_TARGET_NAME:
                block_text = "\n".join(lines[idx:block_end])
                is_app = bool(re.search(r"^\s{4}type:\s*application\b", block_text, re.MULTILINE))
                is_ios = bool(re.search(r"^\s{4}platform:\s*iOS\b", block_text, re.MULTILINE))
                candidates.append((name, idx, block_end, is_app, is_ios))
            idx = block_end
            continue
        idx += 1

    for name, start, end, is_app, is_ios in candidates:
        if is_app and is_ios:
            return name, start, end
    for name, start, end, _is_app, is_ios in candidates:
        if is_ios:
            return name, start, end
    if candidates:
        name, start, end, _, _ = candidates[0]
        return name, start, end

    raise RuntimeError("Could not find main iOS application target under `targets:` in project.yml")


def _update_main_target_block(target_lines: list[str], app_group_id: str) -> list[str]:
    """Ensure the main iOS app target declares entitlements (with App Group properties),
    CODE_SIGN_ENTITLEMENTS, and embeds the MirrorWidgets app extension."""
    lines = list(target_lines)

    # 1. Ensure `entitlements:` block points to Mirror.entitlements AND declares App Group
    #    properties so XcodeGen does not overwrite Mirror.entitlements with an empty dict.
    ent_idx = _find_key_line(lines, "entitlements", indent=4)
    entitlements_block = [
        "    entitlements:",
        f"      path: {MAIN_ENTITLEMENTS_FILENAME}",
        "      properties:",
        "        com.apple.security.application-groups:",
        f"          - {app_group_id}",
    ]
    if ent_idx is not None:
        ent_end = _find_block_range(lines, ent_idx, 4)
        lines[ent_idx:ent_end] = entitlements_block
    else:
        info_idx = _find_key_line(lines, "info", indent=4)
        if info_idx is not None:
            insert_at = _find_block_range(lines, info_idx, 4)
        else:
            insert_at = 1
        lines[insert_at:insert_at] = entitlements_block

    # 2. Ensure `settings.base.CODE_SIGN_ENTITLEMENTS` points to Mirror.entitlements
    settings_idx = _find_key_line(lines, "settings", indent=4)
    if settings_idx is None:
        lines.extend(
            [
                "    settings:",
                "      base:",
                f"        CODE_SIGN_ENTITLEMENTS: {MAIN_ENTITLEMENTS_FILENAME}",
            ]
        )
    else:
        settings_end = _find_block_range(lines, settings_idx, 4)
        base_idx = _find_key_line(lines, "base", indent=6, start=settings_idx + 1, end=settings_end)
        if base_idx is None:
            lines[settings_idx + 1 : settings_idx + 1] = [
                "      base:",
                f"        CODE_SIGN_ENTITLEMENTS: {MAIN_ENTITLEMENTS_FILENAME}",
            ]
        else:
            base_end = _find_block_range(lines, base_idx, 6)
            cse_idx = _find_key_line(
                lines,
                "CODE_SIGN_ENTITLEMENTS",
                indent=8,
                start=base_idx + 1,
                end=base_end,
            )
            cse_line = f"        CODE_SIGN_ENTITLEMENTS: {MAIN_ENTITLEMENTS_FILENAME}"
            if cse_idx is not None:
                lines[cse_idx] = cse_line
            else:
                lines.insert(base_end, cse_line)

    # 3. Ensure `dependencies:` embeds MirrorWidgets without duplicating it
    dep_idx = _find_key_line(lines, "dependencies", indent=4)
    embed_entry = [
        f"      - target: {WIDGET_TARGET_NAME}",
        "        embed: true",
    ]
    if dep_idx is None:
        lines.append("    dependencies:")
        lines.extend(embed_entry)
    else:
        dep_end = _find_block_range(lines, dep_idx, 4)
        existing_idx: Optional[int] = None
        for i in range(dep_idx + 1, dep_end):
            stripped = lines[i].strip()
            if stripped == f"- target: {WIDGET_TARGET_NAME}" or stripped == f'- target: "{WIDGET_TARGET_NAME}"':
                existing_idx = i
                break
        if existing_idx is not None:
            item_indent = _indent_of(lines[existing_idx])
            item_end = existing_idx + 1
            while item_end < dep_end:
                if _is_blank_or_comment(lines[item_end]):
                    item_end += 1
                    continue
                if _indent_of(lines[item_end]) <= item_indent:
                    break
                item_end += 1
            while item_end > existing_idx + 1 and lines[item_end - 1].strip() == "":
                item_end -= 1
            lines[existing_idx:item_end] = embed_entry
        else:
            lines[dep_end:dep_end] = embed_entry

    return lines


def _build_widget_target_block(
    widget_bundle_id: str,
    app_group_id: str,
    marketing_version: str,
    build_version: str,
    development_team: Optional[str],
) -> list[str]:
    block = [
        f"  {WIDGET_TARGET_NAME}:",
        "    type: app-extension",
        "    platform: iOS",
        f'    deploymentTarget: "{WIDGET_DEPLOYMENT_TARGET}"',
        "    sources:",
        f"      - path: {WIDGET_TARGET_NAME}",
        "        excludes:",
        "          - Info.plist",
        f"          - {WIDGET_ENTITLEMENTS_FILENAME}",
        "    entitlements:",
        f"      path: {WIDGET_TARGET_NAME}/{WIDGET_ENTITLEMENTS_FILENAME}",
        "      properties:",
        "        com.apple.security.application-groups:",
        f"          - {app_group_id}",
        "    settings:",
        "      base:",
        f"        PRODUCT_NAME: {WIDGET_TARGET_NAME}",
        f"        PRODUCT_BUNDLE_IDENTIFIER: {widget_bundle_id}",
        f"        INFOPLIST_FILE: {WIDGET_TARGET_NAME}/Info.plist",
        f'        IPHONEOS_DEPLOYMENT_TARGET: "{WIDGET_DEPLOYMENT_TARGET}"',
        '        TARGETED_DEVICE_FAMILY: "1,2"',
        '        SWIFT_VERSION: "5.0"',
        f'        MARKETING_VERSION: "{marketing_version}"',
        f'        CURRENT_PROJECT_VERSION: "{build_version}"',
        f"        CODE_SIGN_ENTITLEMENTS: {WIDGET_TARGET_NAME}/{WIDGET_ENTITLEMENTS_FILENAME}",
        "        CODE_SIGN_STYLE: Automatic",
        "        APPLICATION_EXTENSION_API_ONLY: YES",
        "        GENERATE_INFOPLIST_FILE: NO",
        "        SKIP_INSTALL: YES",
        "        ENABLE_BITCODE: NO",
        '        LD_RUNPATH_SEARCH_PATHS: ["$(inherited)", "@executable_path/Frameworks", "@executable_path/../../Frameworks"]',
    ]
    if development_team:
        block.append(f'        DEVELOPMENT_TEAM: "{development_team}"')
    block.extend(
        [
            "    dependencies:",
            "      - sdk: WidgetKit.framework",
            "      - sdk: SwiftUI.framework",
        ]
    )
    return block


def _rewrite_app_group(file_path: Path, app_group_id: str) -> None:
    if app_group_id == DEFAULT_APP_GROUP_ID or not file_path.is_file():
        return
    content = file_path.read_text(encoding="utf-8")
    if DEFAULT_APP_GROUP_ID in content:
        file_path.write_text(
            content.replace(DEFAULT_APP_GROUP_ID, app_group_id),
            encoding="utf-8",
        )


def sync_widget_files(
    root_dir: Path,
    gen_apple_dir: Path,
    main_bundle_id: str = DEFAULT_BUNDLE_ID,
) -> None:
    """Copy main app entitlements and native WidgetKit extension sources into `gen/apple/`."""
    main_ent_src = root_dir / "ios" / "src-tauri" / MAIN_ENTITLEMENTS_FILENAME
    widget_src_dir = root_dir / "ios" / "widget-extension"

    if not main_ent_src.is_file():
        raise FileNotFoundError(f"Main app entitlements not found: {main_ent_src}")
    if not widget_src_dir.is_dir():
        raise FileNotFoundError(f"Widget extension directory not found: {widget_src_dir}")

    gen_apple_dir.mkdir(parents=True, exist_ok=True)
    main_ent_dst = gen_apple_dir / MAIN_ENTITLEMENTS_FILENAME
    shutil.copy2(main_ent_src, main_ent_dst)

    widget_dst_dir = gen_apple_dir / WIDGET_TARGET_NAME
    if widget_dst_dir.exists():
        shutil.rmtree(widget_dst_dir)
    shutil.copytree(widget_src_dir, widget_dst_dir)

    app_group_id = f"group.{main_bundle_id}"
    _rewrite_app_group(main_ent_dst, app_group_id)
    _rewrite_app_group(widget_dst_dir / WIDGET_ENTITLEMENTS_FILENAME, app_group_id)
    _rewrite_app_group(widget_dst_dir / "Info.plist", app_group_id)


def configure_project_yml(project_yml_text: str, root_dir: Path) -> tuple[str, str, str]:
    """Return `(updated_yaml, main_bundle_id, widget_bundle_id)`."""
    lines = project_yml_text.splitlines()

    targets_idx = _find_key_line(lines, "targets", indent=0)
    if targets_idx is None:
        raise RuntimeError("Missing top-level `targets:` section in project.yml")
    targets_end = _find_block_range(lines, targets_idx, parent_indent=0)

    main_bundle_id = _detect_main_bundle_id(lines, root_dir)
    widget_bundle_id = f"{main_bundle_id}.{WIDGET_TARGET_NAME}"
    app_group_id = f"group.{main_bundle_id}"
    if not widget_bundle_id.startswith(f"{main_bundle_id}."):
        raise ValueError(
            f"Widget bundle ID {widget_bundle_id!r} must be prefixed by main bundle ID {main_bundle_id!r}"
        )

    marketing_version = _detect_marketing_version(lines, root_dir)
    build_version = _detect_build_version(lines)
    dev_team = _detect_development_team(lines)

    # 1. Update main iOS target block
    _main_name, main_start, main_end = _find_main_ios_target(lines, targets_idx, targets_end)
    updated_main = _update_main_target_block(lines[main_start:main_end], app_group_id)
    delta = len(updated_main) - (main_end - main_start)
    lines[main_start:main_end] = updated_main
    targets_end += delta

    # 2. Insert or replace `MirrorWidgets` target under `targets:`
    widget_block = _build_widget_target_block(
        widget_bundle_id=widget_bundle_id,
        app_group_id=app_group_id,
        marketing_version=marketing_version,
        build_version=build_version,
        development_team=dev_team,
    )
    existing_widget_idx = _find_key_line(
        lines, WIDGET_TARGET_NAME, indent=2, start=targets_idx + 1, end=targets_end
    )
    if existing_widget_idx is not None:
        widget_end = _find_block_range(lines, existing_widget_idx, parent_indent=2)
        lines[existing_widget_idx:widget_end] = widget_block
    else:
        lines[targets_end:targets_end] = widget_block

    return "\n".join(lines) + "\n", main_bundle_id, widget_bundle_id


def configure_widgets(root_dir: Path, gen_apple_dir: Path) -> tuple[str, str]:
    project_yml_path = gen_apple_dir / "project.yml"
    if not project_yml_path.is_file():
        raise FileNotFoundError(
            f"XcodeGen spec not found at {project_yml_path}. Run `tauri ios init --ci` first."
        )

    original = project_yml_path.read_text(encoding="utf-8")
    updated, main_bundle_id, widget_bundle_id = configure_project_yml(original, root_dir)
    sync_widget_files(root_dir, gen_apple_dir, main_bundle_id=main_bundle_id)
    project_yml_path.write_text(updated, encoding="utf-8")
    return main_bundle_id, widget_bundle_id


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(
        description="Inject MirrorWidgets WidgetKit extension into Tauri v2 XcodeGen project.yml."
    )
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
        help="Repository root directory.",
    )
    parser.add_argument(
        "--gen-apple",
        type=Path,
        default=None,
        help="Path to ios/src-tauri/gen/apple directory.",
    )
    args = parser.parse_args(argv)
    root_dir = args.root.resolve()
    gen_apple_dir = (
        args.gen_apple.resolve()
        if args.gen_apple is not None
        else (root_dir / "ios" / "src-tauri" / "gen" / "apple")
    )

    main_id, widget_id = configure_widgets(root_dir, gen_apple_dir)
    print(f"Configured {WIDGET_TARGET_NAME} ({widget_id}) embedded in {main_id} at {gen_apple_dir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
