#!/usr/bin/env python3
"""Text evidence hygiene: strip BOM/UTF-16 and reject common CP1251 mojibake."""
from __future__ import annotations

import argparse
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
EXCLUDE = {"target", "_tmp", ".git"}
EXTS = {".md", ".txt", ".json"}
BAD = ("Рћ", "Рў", "РЃ", "РІ", "Рµ", "РЅ", "вЂ")


def files():
    for p in ROOT.rglob("*"):
        if not p.is_file() or p.suffix.lower() not in EXTS:
            continue
        if any(part in EXCLUDE for part in p.parts):
            continue
        yield p


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--fix", action="store_true")
    args = ap.parse_args()
    bad = []
    for p in files():
        raw = p.read_bytes()
        if raw.startswith(b"\xff\xfe") or raw.startswith(b"\xfe\xff"):
            if args.fix:
                p.write_text(raw.decode("utf-16"), encoding="utf-8")
            else:
                bad.append((p, "utf-16"))
            continue
        text = raw.decode("utf-8-sig", errors="replace")
        if raw.startswith(b"\xef\xbb\xbf"):
            if args.fix:
                p.write_text(text, encoding="utf-8")
            else:
                bad.append((p, "bom"))
                continue
        text = (
            text.replace("вЂ”", "—")
            .replace("вЂ“", "–")
            .replace("вЂ™", "’")
            .replace("вЂњ", "«")
            .replace("вЂќ", "»")
        )
        if args.fix and text != raw.decode("utf-8-sig", errors="replace"):
            p.write_text(text, encoding="utf-8")
        if any(m in text for m in BAD):
            bad.append((p, "mojibake"))
    for p, why in bad:
        print(f"{p}: {why}")
    print(f"checked; failures={len(bad)}")
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
