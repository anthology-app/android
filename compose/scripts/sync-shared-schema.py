#!/usr/bin/env python3
"""Vendor the desktop-owned, versioned SQLite/protocol assets and reject accidental drift.

Run --desktop ../Anthology to update; ordinary builds run --check without requiring
that the sibling repository exists. Schema/protocol changes must originate in Desktop.
"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import sqlite3

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "compose/app/src/main/assets/shared"


def check(directory):
    manifest = json.loads((directory / "manifest.json").read_text())
    if manifest["schema_version"] != 9 or manifest["protocol_version"] != 1:
        raise SystemExit("Unsupported shared schema/protocol; update both adapters together")
    for name, expected in manifest["files"].items():
        if Path(name).name != name:
            raise SystemExit("Shared manifest contains an invalid asset name")
        actual = hashlib.sha256((directory / name).read_bytes()).hexdigest()
        if actual != expected:
            raise SystemExit(f"Shared schema drift in {name}; regenerate from Desktop")
    database = sqlite3.connect(":memory:")
    database.execute("PRAGMA foreign_keys=ON")
    for name in ("schema-v8", "sync-v1", "materialize-v1"):
        statements = json.loads((directory / f"{name}.statements.json").read_text())
        for statement in statements:
            database.execute(statement)
    if database.execute("PRAGMA foreign_key_check").fetchone():
        raise SystemExit("Shared schema has invalid relationships")
    model = json.loads((directory / "sync-model.json").read_text())
    if set(model["portable_tables"]) & set(model["local_tables"]):
        raise SystemExit("Shared schema sync allowlist includes device-local infrastructure")
    print(f"Shared schema {manifest['schema_version']}, protocol {manifest['protocol_version']}: verified")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--desktop", type=Path, help="Desktop source repository; omitted for offline verification")
    parser.add_argument("--check", action="store_true", help="Verify vendored assets; with --desktop also compare to source")
    args = parser.parse_args()
    if args.desktop:
        source = args.desktop.resolve() / "shared"
        check(source)
        names = set(json.loads((source / "manifest.json").read_text())["files"]) | {"manifest.json", "schema-v8.sql"}
        if args.check:
            for name in names:
                if (source / name).read_bytes() != (ASSETS / name).read_bytes():
                    raise SystemExit(f"Desktop/Android shared schema drift in {name}")
        else:
            ASSETS.mkdir(parents=True, exist_ok=True)
            for name in names:
                shutil.copyfile(source / name, ASSETS / name)
    check(ASSETS)


if __name__ == "__main__":
    main()
