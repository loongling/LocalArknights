#!/usr/bin/env python3
"""Compare local runtime files to the baseline. No downloading, running Java or reading secrets."""
import argparse
import hashlib
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "scripts" / "runtime-files.sha256"
STARTUP = ROOT / "src/main/java/com/hypergryph/arknights/ArknightsApplication.java"
FEATURES = {
    "data/excel/zone_table.json",
    "data/excel/activity_table.json", "data/excel/gacha_table.json",
    "data/excel/gamedata_const.json", "data/excel/mission_table.json", "data/shop/templateShop.json",
}


def expected_files():
    names = set(re.findall(r'"/(data/[^"]+\.json)"', STARTUP.read_text(encoding="utf-8")))
    if not names:
        raise ValueError("No literal data paths found in ArknightsApplication.java")
    return names | FEATURES


def digest(path):
    # A checkout on Windows may convert LF to CRLF; hash canonical text.
    content = path.read_bytes().replace(b"\r\n", b"\n")
    return hashlib.sha256(content).hexdigest()


def verify(runtime):
    recorded = {}
    for line in MANIFEST.read_text(encoding="ascii").splitlines():
        value, path = line.split("  ", 1)
        if path in recorded or not re.fullmatch("[0-9a-f]{64}", value):
            raise ValueError(f"Invalid manifest entry: {path}")
        recorded[path] = value
    if set(recorded) != expected_files():
        raise ValueError("Source paths differ from the runtime manifest; review table changes first")
    failures = 0
    if not (runtime / "config.json").is_file():
        print("MISSING config.json (supply your own; its values are never read here)")
        failures += 1
    for name, expected in sorted(recorded.items()):
        path = runtime / name
        if not path.is_file():
            print(f"MISSING {name}")
        elif digest(path) != expected:
            print(f"DIFFERENT {name}")
        else:
            continue
        failures += 1
    print(f"Checked {len(recorded)} baseline files and config.json presence; {failures} differences.")
    return int(failures != 0)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path, help="Directory containing your own config.json and data/")
    raise SystemExit(verify(parser.parse_args().runtime))
