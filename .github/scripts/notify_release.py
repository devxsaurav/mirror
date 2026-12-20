"""Announce a published Mirror release after same-commit main builds succeed."""
import json
import os
from pathlib import Path
import re
import subprocess
import time


def output(*args):
    return subprocess.check_output(args, text=True).strip()


PLATFORMS = {
    "desktop": ("Desktop (Windows, macOS, Linux)", ["desktop", "packages", "crates"]),
    "android": ("Android Mobile", ["android-app/app", "android-app/core-*"]),
    "tv": ("Android TV", ["android-app/app-tv", "android-app/core-*"]),
    "ios": ("iOS / iPadOS", ["ios", "packages", "crates"]),
}


def changes(tag, client):
    sections = re.split(r"^## ", Path("CHANGELOG.md").read_text(), flags=re.M)
    for section in sections[1:]:
        title, _, body = section.partition("\n")
        tags = re.findall(r"(?:[a-z]+-)?v\d+\.\d+\.\d+(?:[-+][\w.-]+)?", title)
        if tag not in tags:
            continue
        blocks = re.split(r"^### (desktop|android|tv|ios|shared)\s*$", body, flags=re.M)
        if len(blocks) > 1:
            notes = [b.strip() for k, b in zip(blocks[1::2], blocks[2::2])
                     if k in (client, "shared") and b.strip()]
            if notes:
                return "\n".join(notes)
        elif len(tags) == 1 and tag.startswith(client + "-") and body.strip():
            return body.strip()

    previous = output("git", "describe", "--tags", "--abbrev=0", "--always",
                      "--match=v[0-9]*", f"--match={client}-v[0-9]*", tag + "^")
    revision = f"{previous}..{tag}" if "v" in previous else tag
    log = output("git", "log", "--no-merges", "--format=- %s", revision,
                 "--", *PLATFORMS[client][1])
    return "\n".join(line for line in log.splitlines()
                     if not re.match(r"- (?:chore: )?bump ", line, re.I)) or "See the release page for build details."


def ready(runs):
    for run in runs:
        if run["status"] == "completed" and run["conclusion"] != "success":
            raise SystemExit(f"Announcement blocked by {run['html_url']}")
    return all(run["status"] == "completed" for run in runs)


def payload(entries, test=False):
    title = "TEST • Mirror release preview (historical versions)" if test else "Mirror released"
    fields = []
    for client, (version, url, notes) in entries.items():
        summary = notes.encode("utf-16-le")[:1500].decode("utf-16-le", "ignore")
        if summary != notes:
            summary += "…"
        fields.append({"name": f"{PLATFORMS[client][0]} · {version}",
                       "value": f"{summary}\n[Download & release notes]({url})"})
    return {
        "username": "Mirror Releases",
        "allowed_mentions": {"parse": []},
        "embeds": [{"title": title, "color": 0xEAA93B if test else 0x24B47E,
                    "fields": fields, "footer": {"text": "Full changelog attached"}}],
    }


def entries_for(tags, repo, test=False, assets=None):
    entries = {}
    for tag in tags:
        if not re.fullmatch(r"(?:(desktop|android|tv|ios)-)?v\d+\.\d+\.\d+(?:[-+][\w.-]+)?", tag):
            raise SystemExit("Invalid release tag")
        scope, version = ("all", tag) if tag.startswith("v") else tag.split("-", 1)
        sha = output("git", "rev-parse", tag + "^{commit}")
        endpoint = f"repos/{repo}/actions/runs?branch=main&event=push&head_sha={sha}&per_page=100"
        while not test:
            pages = json.loads(output("gh", "api", "--paginate", "--slurp", endpoint))
            if ready([run for page in pages for run in page["workflow_runs"]]):
                break
            time.sleep(30)
        release = json.loads(output("gh", "api", f"repos/{repo}/releases/tags/{tag}"))
        if release["draft"] or release["tag_name"] != tag:
            raise SystemExit("Expected a published release for this tag.")
        for client in (PLATFORMS if scope == "all" else [scope]):
            if client in entries:
                raise SystemExit("Supply one version per platform.")
            if assets is not None:
                assets[client] = release["assets"]
            entries[client] = version, release["html_url"], changes(tag, client)
    return entries


def main():
    webhook = os.environ.get("DISCORD_WEBHOOK_URL")
    if not webhook:
        raise SystemExit("Set the DISCORD_WEBHOOK_URL Actions secret and rerun this job.")
    test = os.getenv("DISCORD_TEST") == "true"
    entries = entries_for([tag.strip() for tag in os.environ["TAG"].split(",")], os.environ["GITHUB_REPOSITORY"], test)
    notes = "\n\n".join(f"## {PLATFORMS[key][0]} {version}\n{url}\n\n{body}"
                        for key, (version, url, body) in entries.items())
    data = json.dumps(payload(entries, test))
    # curl reads the full Markdown attachment from stdin.
    result = subprocess.run([
        "curl", "--silent", "--show-error", "--fail", "--max-time", "30",
        "--form-string", f"payload_json={data}",
        "--form", "files[0]=@-;filename=CHANGELOG.md;type=text/markdown",
        webhook + ("&" if "?" in webhook else "?") + "wait=true",
    ], input=notes, text=True, stdout=subprocess.PIPE)
    if result.returncode:
        raise SystemExit("Discord delivery failed. Check the webhook and rerun this job.")

    message = json.loads(result.stdout)
    if not message.get("attachments") or len(message["embeds"][0]["fields"]) != len(entries):
        raise SystemExit("Discord returned an incomplete message.")
    print(f"Delivered message {message['id']} in channel {message['channel_id']}")


if __name__ == "__main__":
    main()
