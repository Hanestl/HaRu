"""Validate the bundled tag catalog or reproduce it from the pinned CSV."""

import argparse
import csv
import hashlib
import io
import json
import re
from pathlib import Path

CATALOG = Path(__file__).resolve().parents[1] / "assets/translations/rule34video_tags_zh.json"
SOURCE_SHA256 = "fbea8c77f3074184d8a4d20e079deb7157f9f186c43d22c9a376cdcd0dd14315"
CJK = re.compile(r"[㐀-䶿一-鿿豈-﫿]")


def normalize(text):
    return " ".join(text.lower().replace("_", " ").split())


def build(source):
    rows = csv.reader(io.StringIO(source.lstrip("\ufeff"), newline=""), strict=True)
    header = [cell.strip().lower() for cell in next(rows, [])]
    key_col, value_col = header.index("name"), header.index("chinesename")
    entries = {}
    for row in rows:
        if len(row) <= max(key_col, value_col):
            continue
        key = normalize(row[key_col])
        value = " ".join(row[value_col].split())
        if not key or key == normalize(value) or not CJK.search(value):
            continue
        if entries.setdefault(key, value) != value:
            raise ValueError(f"Conflicting translations on CSV line {rows.line_num}")
    return dict(sorted(entries.items()))


# The reviewed catalog includes two localized names without CJK ideographs.
# Pin the exact key/value pairs instead of exempting all non-CJK translations.
REVIEWED_NON_CJK = {
    "e6aca2c6ea722f0ee78b227e642c7aa4ac268002a491e48088961b439063a210",
    "ac3f962890bffb0426cbf339367337dc757d71ee2b472c03ca8f87d3398e9917",
}


def validate(pairs):
    entries = {}
    for key, value in pairs:
        if not key or key != normalize(key) or key in entries:
            raise ValueError(f"Invalid or duplicate key at entry {len(entries) + 1}")
        if not isinstance(value, str) or not value.strip() or normalize(value) == key:
            raise ValueError(f"Invalid translation at entry {len(entries) + 1}")
        if not CJK.search(value) and hashlib.sha256(
            (key + "\0" + value).encode("utf-8")
        ).hexdigest() not in REVIEWED_NON_CJK:
            raise ValueError(f"Invalid translation at entry {len(entries) + 1}")
        entries[key] = value
    return entries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, help="Original UTF-8 CSV")
    parser.add_argument("--output", type=Path, help="New candidate JSON file (requires --input)")
    args = parser.parse_args()
    if args.output and not args.input:
        parser.error("--output requires --input")
    generated = None
    if args.input:
        raw = args.input.read_bytes()
        if hashlib.sha256(raw).hexdigest() != SOURCE_SHA256:
            parser.error("CSV SHA-256 does not match the pinned source")
        generated = build(raw.decode("utf-8-sig"))
        if len(generated) != 7599:
            parser.error("Historical CSV did not reproduce the original entry count")
    if args.output:
        with args.output.open("x", encoding="utf-8", newline="\n") as stream:
            json.dump(generated, stream, ensure_ascii=False, indent=2)
            stream.write("\n")
        print(f"Generated {len(generated)} entries")
        return
    bundled = json.loads(CATALOG.read_text(encoding="utf-8"), object_pairs_hook=validate)
    if not isinstance(bundled, dict) or len(bundled) != 8090 or list(bundled) != sorted(bundled):
        parser.error("Unexpected entry count, type or ordering")
    if generated is not None:
        added = len(bundled.keys() - generated.keys())
        removed = len(generated.keys() - bundled.keys())
        changed = sum(bundled[k] != generated[k] for k in bundled.keys() & generated.keys())
        print(f"Changes since import: {added} added, {removed} removed, {changed} revised")
    print(f"Validated {len(bundled)} entries")


if __name__ == "__main__":
    main()
