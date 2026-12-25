"""Send one Telegram announcement per release workflow run."""
import json
import os
from urllib.error import URLError
from urllib.request import Request, urlopen

from notify_release import PLATFORMS, entries_for
from update_manifest import filter_assets_for_client

FORMATS = {
    ".exe": "Windows EXE", ".msi": "Windows MSI", ".dmg": "macOS DMG",
    ".appimage": "Linux AppImage", ".deb": "Linux DEB", ".rpm": "Linux RPM",
    ".ipa": "iOS / iPadOS IPA",
}


def payload(entries, assets, channel, test=False):
    lines = ["TEST • Mirror release preview" if test else "Mirror released"]
    buttons = []
    releases = {}
    for client, (version, url, notes) in entries.items():
        summary = notes.encode("utf-16-le")[:1600].decode("utf-16-le", "ignore")
        lines.append(f"{PLATFORMS[client][0]} · {version}\n{summary}" + ("…" if notes != summary else ""))
        releases[url] = f"Release notes · {version}"
        for asset in filter_assets_for_client(assets[client], client):
            name = asset["name"].lower()
            label = FORMATS.get(os.path.splitext(name)[1])
            if name.endswith(".apk"):
                label = "Android TV APK" if client == "tv" else "Android APK"
                if name.endswith("-tv-lite.apk"):
                    label = "Android TV Lite APK (no Discord)"
            elif name.endswith(".tar.gz") and "linux" in name:
                label = "Linux tar.gz"
            elif name.endswith("unsigned.ipa"):
                label = "iOS IPA (unsigned)"
            if label:
                buttons.append({"text": label, "url": asset["url"]})
    rows = [buttons[i:i + 2] for i in range(0, len(buttons), 2)]
    rows.extend([{"text": label, "url": url}] for url, label in releases.items())
    return {"chat_id": channel, "text": "\n\n".join(lines),
            "link_preview_options": {"is_disabled": True},
            "reply_markup": {"inline_keyboard": rows}}


def main():
    token = os.environ["TELEGRAM_BOT_TOKEN"]
    channel = os.environ["TELEGRAM_CHANNEL_ID"]
    if not token or not channel:
        raise SystemExit("Missing Telegram bot token or channel ID.")
    assets = {}
    test = os.getenv("TELEGRAM_TEST") == "true"
    entries = entries_for([tag.strip() for tag in os.environ["TAG"].split(",")],
                          os.environ["GITHUB_REPOSITORY"], test, assets)
    data = json.dumps(payload(entries, assets, channel, test)).encode()
    request = Request(f"https://api.telegram.org/bot{token}/sendMessage", data,
                      {"Content-Type": "application/json"})
    try:
        with urlopen(request, timeout=30) as response:
            result = json.load(response)
    except (URLError, TimeoutError, ValueError):
        raise SystemExit("Telegram delivery failed. Check channel permissions and secrets.") from None
    if not result.get("ok"):
        raise SystemExit("Telegram rejected the announcement.")
    print("Delivered Telegram message", result["result"]["message_id"])


if __name__ == "__main__":
    main()
