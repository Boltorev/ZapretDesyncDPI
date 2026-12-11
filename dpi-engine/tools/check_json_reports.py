#!/usr/bin/env python3
"""Fail if JSON evidence has a BOM, space-padded keys, or trailing spaces."""
from __future__ import annotations

import json
import sys
from pathlib import Path


def walk(value, path=""):
    if isinstance(value, dict):
        for key, child in value.items():
            if key != key.strip():
                raise SystemExit(f"space-padded key at {path}/{key!r}")
            walk(child, f"{path}/{key}")
    elif isinstance(value, list):
        for i, child in enumerate(value):
            walk(child, f"{path}[{i}]")


def main() -> int:
    roots = sys.argv[1:] or ["reports", "crates/dpi-sim/fixtures"]
    failures = 0
    for root in map(Path, roots):
        for path in root.rglob("*.json"):
            data = path.read_bytes()
            if data.startswith(b"\xef\xbb\xbf"):
                print(f"BOM: {path}")
                failures += 1
                data = data[3:]
            if data.startswith(b"\xff\xfe") or data.startswith(b"\xfe\xff"):
                print(f"UTF-16: {path}")
                failures += 1
                continue
            try:
                value = json.loads(data.decode("utf-8"))
            except Exception as e:
                print(f"JSON parse: {path}: {e}")
                failures += 1
                continue
            try:
                walk(value)
            except SystemExit as e:
                print(f"bad key: {path}: {e}")
                failures += 1
            for lineno, line in enumerate(data.decode("utf-8").splitlines(), 1):
                if line.rstrip() != line:
                    print(f"trailing space: {path}:{lineno}")
                    failures += 1
    print(f"checked; failures={failures}")
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
