#!/usr/bin/env python3
"""
Redpotify Version Manager CLI
Manages VERSION_NAME, VERSION_CODE (version.properties + app/build.gradle.kts fallback),
and CHANGELOG.md entries.

Usage:
  python3 scripts/version_manager.py show
  python3 scripts/version_manager.py bump patch [--note "..."]
  python3 scripts/version_manager.py bump minor [--note "..."]
  python3 scripts/version_manager.py bump major [--note "..."]
  python3 scripts/version_manager.py set 1.0.0 [--code 10] [--note "..."]
  python3 scripts/version_manager.py sync --github-output
"""

from __future__ import annotations

import argparse
import datetime as dt
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT_DIR = Path(__file__).resolve().parent.parent
VERSION_FILE = ROOT_DIR / "version.properties"
GRADLE_FILE = ROOT_DIR / "app" / "build.gradle.kts"
CHANGELOG_FILE = ROOT_DIR / "CHANGELOG.md"
SEMVER_RE = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)$")


def parse_semver(raw: str) -> tuple[int, int, int]:
    match = SEMVER_RE.match(raw.strip())
    if not match:
        raise ValueError(f"Invalid semantic version '{raw}'. Expected format: X.Y.Z")
    return int(match.group(1)), int(match.group(2)), int(match.group(3))


def read_props_text(text: str) -> dict[str, str]:
    data: dict[str, str] = {}
    for line in text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        k, v = stripped.split("=", 1)
        data[k.strip()] = v.strip()
    return data


def read_current_version() -> tuple[str, int]:
    if VERSION_FILE.exists():
        props = read_props_text(VERSION_FILE.read_text(encoding="utf-8"))
        name = props.get("VERSION_NAME", "").lstrip("v")
        code_str = props.get("VERSION_CODE", "")
        if name and code_str.isdigit():
            parse_semver(name)
            return name, int(code_str)
    raise RuntimeError("Could not read current version from version.properties")


def git_existing_tags() -> set[str]:
    try:
        out = subprocess.check_output(
            ["git", "tag", "--list"],
            cwd=ROOT_DIR,
            stderr=subprocess.DEVNULL,
            text=True,
        )
        return {line.strip() for line in out.splitlines() if line.strip()}
    except Exception:
        return set()


def recent_commit_bullets() -> list[str]:
    try:
        tags = subprocess.check_output(
            ["git", "tag", "--sort=-v:refname"],
            cwd=ROOT_DIR,
            stderr=subprocess.DEVNULL,
            text=True,
        ).splitlines()
        rev_range = f"{tags[0].strip()}..HEAD" if tags else "HEAD~10..HEAD"
        out = subprocess.check_output(
            ["git", "log", rev_range, "--pretty=format:%s"],
            cwd=ROOT_DIR,
            stderr=subprocess.DEVNULL,
            text=True,
        )
        lines = [
            line.strip()
            for line in out.splitlines()
            if line.strip() and "[skip ci]" not in line and not line.startswith("chore(release):")
        ]
        return lines[:12]
    except Exception:
        return []


def update_changelog(version_name: str, note: str | None) -> None:
    today = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%d")
    header = f"## [{version_name}] - {today}"
    bullets: list[str] = []
    if note and note.strip():
        for line in note.strip().splitlines():
            clean = line.strip().lstrip("- ").strip()
            if clean:
                bullets.append(f"- {clean}")
    else:
        for msg in recent_commit_bullets():
            bullets.append(f"- {msg}")
    if not bullets:
        bullets.append(f"- Release v{version_name}.")

    section = "\n".join([header, *bullets, ""])
    if not CHANGELOG_FILE.exists():
        CHANGELOG_FILE.write_text(
            f"# Changelog\n\nAll notable changes to Redpotify for Android are documented here.\n\n{section}",
            encoding="utf-8",
        )
        return

    existing = CHANGELOG_FILE.read_text(encoding="utf-8")
    if f"## [{version_name}]" in existing:
        return

    marker = re.search(r"(?m)^## \[", existing)
    if marker:
        updated = existing[: marker.start()] + section + "\n" + existing[marker.start() :]
    else:
        updated = existing.rstrip() + "\n\n" + section
    CHANGELOG_FILE.write_text(updated, encoding="utf-8")


def write_version(version_name: str, version_code: int, update_log: bool = False, note: str | None = None) -> None:
    major, minor, patch = parse_semver(version_name)
    clean_name = f"{major}.{minor}.{patch}"
    if version_code < 1:
        raise ValueError(f"VERSION_CODE must be >= 1, got {version_code}")

    VERSION_FILE.write_text(
        f"VERSION_NAME={clean_name}\nVERSION_CODE={version_code}\n",
        encoding="utf-8",
    )

    if GRADLE_FILE.exists():
        text = GRADLE_FILE.read_text(encoding="utf-8")
        text = re.sub(
            r'(val\s+appVersionCode\s*=\s*versionProps\.getProperty\("VERSION_CODE"\)\?\.trim\(\)\?\.toIntOrNull\(\)\s*\?:\s*)\d+',
            rf"\g<1>{version_code}",
            text,
        )
        text = re.sub(
            r'(val\s+appVersionName\s*=\s*versionProps\.getProperty\("VERSION_NAME"\)\?\.trim\(\)\?\.takeIf\s*\{\s*it\.isNotBlank\(\)\s*\}\s*\?:\s*)"[^"]+"',
            rf'\g<1>"{clean_name}"',
            text,
        )
        GRADLE_FILE.write_text(text, encoding="utf-8")

    if update_log:
        update_changelog(clean_name, note)


def next_free_version(major: int, minor: int, patch: int, bump_kind: str) -> str:
    tags = git_existing_tags()
    while True:
        cand = f"{major}.{minor}.{patch}"
        if f"v{cand}" not in tags:
            return cand
        if bump_kind == "major":
            major += 1
        elif bump_kind == "minor":
            minor += 1
        else:
            patch += 1


def emit_output(version_name: str, version_code: int, changed: bool, write_gh: bool) -> None:
    tag = f"v{version_name}"
    print(f"VERSION_NAME={version_name}")
    print(f"VERSION_CODE={version_code}")
    print(f"TAG={tag}")
    print(f"CHANGED={'true' if changed else 'false'}")
    if write_gh:
        gh_out = os.environ.get("GITHUB_OUTPUT")
        if gh_out:
            with open(gh_out, "a", encoding="utf-8") as fh:
                fh.write(f"version_name={version_name}\n")
                fh.write(f"version_code={version_code}\n")
                fh.write(f"tag={tag}\n")
                fh.write(f"changed={'true' if changed else 'false'}\n")


def main() -> int:
    parser = argparse.ArgumentParser(description="Redpotify Version Manager")
    sub = parser.add_subparsers(dest="command", required=True)

    p_show = sub.add_parser("show", help="Show current version")
    p_show.add_argument("--github-output", action="store_true")

    p_bump = sub.add_parser("bump", help="Bump semantic version, VERSION_CODE, and CHANGELOG.md")
    p_bump.add_argument("part", nargs="?", choices=["patch", "minor", "major"], default="patch")
    p_bump.add_argument("--note", default=None, help="Optional changelog note")
    p_bump.add_argument("--github-output", action="store_true")

    p_set = sub.add_parser("set", help="Set explicit semantic version X.Y.Z")
    p_set.add_argument("version", help="Target semantic version")
    p_set.add_argument("--code", type=int, default=None, help="Explicit Android VERSION_CODE")
    p_set.add_argument("--note", default=None, help="Optional changelog note")
    p_set.add_argument("--github-output", action="store_true")

    p_sync = sub.add_parser("sync", help="Sync Gradle fallback and emit version info")
    p_sync.add_argument("--github-output", action="store_true")

    args = parser.parse_args()
    cur_name, cur_code = read_current_version()

    if args.command == "show":
        emit_output(cur_name, cur_code, changed=False, write_gh=args.github_output)
        return 0

    if args.command == "bump":
        major, minor, patch = parse_semver(cur_name)
        if args.part == "major":
            major, minor, patch = major + 1, 0, 0
        elif args.part == "minor":
            major, minor, patch = major, minor + 1, 0
        else:
            major, minor, patch = major, minor, patch + 1
        new_name = next_free_version(major, minor, patch, args.part)
        new_code = cur_code + 1
        write_version(new_name, new_code, update_log=True, note=args.note)
        emit_output(new_name, new_code, changed=True, write_gh=args.github_output)
        return 0

    if args.command == "set":
        major, minor, patch = parse_semver(args.version)
        new_name = f"{major}.{minor}.{patch}"
        new_code = args.code if args.code is not None else (cur_code if new_name == cur_name else cur_code + 1)
        changed = (new_name != cur_name) or (new_code != cur_code)
        write_version(new_name, new_code, update_log=changed, note=args.note)
        emit_output(new_name, new_code, changed=changed, write_gh=args.github_output)
        return 0

    if args.command == "sync":
        write_version(cur_name, cur_code, update_log=False)
        emit_output(cur_name, cur_code, changed=False, write_gh=args.github_output)
        return 0

    return 1


if __name__ == "__main__":
    sys.exit(main())
