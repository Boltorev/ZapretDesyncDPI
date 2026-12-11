#!/usr/bin/env python3
"""Expand the single-primitive oracle table from all zapret-log sections."""
import json
import re
import sys
from pathlib import Path

ROOT = Path(sys.argv[1] if len(sys.argv) > 1 else ".")
OUT = Path(sys.argv[2] if len(sys.argv) > 2 else "baseline/oracle-table.json")
MAP = {"DESYNC_SPLIT": "split", "DESYNC_OOB": "oob",
       "DESYNC_DISORDER": "disorder", "DESYNC_FAKE": "fake",
       "DESYNC_TLSREC": "tlsrec"}


def iter_lines(path: Path):
    text = path.read_text(encoding="utf-8", errors="replace").splitlines()
    if path.name.startswith("zapret-log"):
        start = None
        for i, line in enumerate(text):
            if "=== ciadpi.log" in line:
                start = i + 1
            elif start is not None and line.startswith("=== "):
                yield text[start:i]
                start = None
        if start is not None:
            yield text[start:]
    else:
        yield text


rows = []
files = sorted(ROOT.rglob("zapret-log*.txt")) + sorted(ROOT.rglob("ciadpi.log"))
for path in files:
    for section in iter_lines(path):
        host = offset = None
        for line in section:
            s = line.strip()
            m = re.match(r"host: (.*?) \((\d+)\)", s)
            if m:
                host, offset = m.group(1), int(m.group(2))
                continue
            m = re.match(r"split: pos=0-(\d+) \((\d+)\), m: (\w+)", s)
            if not m or host is None:
                continue
            kind = MAP.get(m.group(3))
            if not kind:
                continue
            pos = int(m.group(1))
            delta = pos - offset
            if delta < 0:
                continue
            rows.append({"log": path.name, "host": host, "sni_offset": offset,
                         "primitive": kind, "pos": pos, "delta": delta})

# Keep the existing 842-row corpus and append only new tuples.
old = []
if OUT.exists():
    try:
        old = json.loads(OUT.read_text(encoding="utf-8")).get("rows", [])
    except Exception:
        old = []
key = lambda r: (r.get("host"), r.get("sni_offset"), r.get("primitive"), r.get("delta"))
seen = {key(r) for r in old}
added = 0
for r in rows:
    k = key(r)
    if k not in seen:
        seen.add(k)
        old.append(r)
        added += 1
OUT.write_text(json.dumps({"rows": old}, indent=2) + "\n", encoding="utf-8")
print(f"files={len(files)} parsed={len(rows)} added={added} total={len(old)}")
