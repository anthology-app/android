#!/usr/bin/env python3
"""Validate a tagged build and prepare a GitHub draft. Never publish or replace files."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import release

REPO = "anthology-app/android"
ROOT = Path(__file__).resolve().parents[1]
PIN = release.CERTIFICATE.read_text().strip()
# Devices may already have this build even when the GitHub release list is empty.
FLOOR = dict(applicationId=release.PACKAGE, certificateSha256=PIN, version="0.7.2", versionCode=9)


def version(value):
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", value):
        raise RuntimeError("Expected a numeric major.minor.patch version")
    return tuple(map(int, value.split(".")))


def check_successor(current, prior):
    for name in ("applicationId", "certificateSha256"):
        if current[name] != prior[name]:
            raise RuntimeError("Application ID or certificate changed")
    if current["versionCode"] <= prior["versionCode"] or version(current["version"]) <= version(prior["version"]):
        raise RuntimeError("Both versionName and versionCode must increase")


def validate_target(env, metadata):
    tag = "v" + metadata["version"]
    if (env.get("GITHUB_REPOSITORY") != REPO or env.get("GITHUB_EVENT_NAME") != "push"
            or env.get("GITHUB_REF") != "refs/tags/" + tag):
        raise RuntimeError("Expected a version tag push matching the Android build")
    check_successor(metadata, FLOOR)
    return tag


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def gh(*args):
    return subprocess.check_output(["gh", *args])


def api(path, *args):
    return gh("api", "repos/" + REPO + path, *args)


def download(asset):
    return api(f"/releases/assets/{int(asset['id'])}", "-H", "Accept: application/octet-stream")


def release_state(metadata, tag):
    pages = json.loads(api("/releases?per_page=100", "--paginate", "--slurp"))
    draft = None
    for page in pages:
        for row in page:
            if row["tag_name"] == tag:
                if draft is not None or not row["draft"]:
                    raise RuntimeError("Refusing a published or ambiguous release")
                draft = row
            elif not row["draft"]:
                records = [a for a in row["assets"] if a["name"].endswith("-android.apk.json")]
                if len(records) != 1:
                    raise RuntimeError("Missing or ambiguous signing metadata")
                prior = json.loads(download(records[0]))
                if row["tag_name"] != "v" + prior["version"]:
                    raise RuntimeError("Previous tag and metadata disagree")
                check_successor(metadata, prior)
    return draft


def check():
    config = (ROOT / "app/build.gradle.kts").read_text()
    metadata = dict(FLOOR, version=re.search(r'versionName = "([^"]+)"', config)[1],
                    versionCode=int(re.search(r'versionCode = (\d+)', config)[1]))
    tag = validate_target(os.environ, metadata)
    commit = git("rev-parse", "HEAD")
    if commit != os.environ["GITHUB_SHA"] or git("rev-parse", f"refs/tags/{tag}^{{commit}}") != commit:
        raise RuntimeError("Tag and checked out commit disagree")
    git("merge-base", "--is-ancestor", commit, "refs/remotes/origin/main")
    return metadata, tag, release_state(metadata, tag)


def pending_assets(draft, paths):
    expected = {p.name: p for p in paths}
    seen = set()
    for asset in draft["assets"]:
        name = asset["name"]
        if name in seen or name not in expected:
            raise RuntimeError("Unexpected or duplicate release attachment")
        seen.add(name)
        if hashlib.sha256(download(asset)).hexdigest() != release.digest(expected[name]):
            raise RuntimeError("Existing attachment differs. Refusing to overwrite it")
    return [p for p in paths if p.name not in seen]


def prepare(metadata, tag, draft, apk):
    verified = release.validate(apk)
    if any(verified[k] != v for k, v in metadata.items()) or verified != json.loads(apk.with_suffix(".apk.json").read_text()):
        raise RuntimeError("Verified APK differs from the tagged version or its metadata")
    checksum = apk.with_suffix(".apk.sha256")
    if checksum.read_text() != f"{verified['sha256']}  {apk.name}\n":
        raise RuntimeError("Incorrect APK checksum attachment")
    paths = [checksum, apk.with_suffix(".apk.json"), apk]
    if draft is None:
        gh("release", "create", tag, "--repo", REPO, "--verify-tag", "--draft",
           "--title", tag, "--generate-notes", *map(str, paths))
    else:
        missing = pending_assets(draft, paths)
        if missing:
            gh("release", "upload", tag, "--repo", REPO, *map(str, missing))
    final = release_state(metadata, tag)
    if final is None or pending_assets(final, paths):
        raise RuntimeError("Incomplete draft after upload")
    print("Verified draft", final["html_url"])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("operation", choices=("check", "draft"))
    args = parser.parse_args()
    metadata, tag, draft = check()
    if args.operation == "draft":
        apk = ROOT.parent / "artifacts" / f"anthology-{metadata['version']}-android.apk"
        prepare(metadata, tag, draft, apk)


if __name__ == "__main__":
    main()
