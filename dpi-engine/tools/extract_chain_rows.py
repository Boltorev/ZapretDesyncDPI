#!/usr/bin/env python3
"""Extract split+disorder chain rows from ciadpi.log and zapret-log tails."""
import json
import re
import sys
from pathlib import Path


def sections(path: Path):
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


def rows_from(lines, source: str):
    host = offset = None
    for line in lines:
        m = re.match(r"host: (.*?) \((\d+)\)", line.strip())
        if m:
            host, offset = m.group(1), int(m.group(2))
        if "DESYNC_DISORDER" in line and host is not None:
            m = re.search(r"pos=(\d+)-(\d+) \((\d+)\)", line)
            if m and int(m.group(3)) == 0:
                yield {"log": source, "host": host, "sni_offset": offset}


def main() -> int:
    root = Path(sys.argv[1] if len(sys.argv) > 1 else ".")
    out = Path(sys.argv[2] if len(sys.argv) > 2 else "baseline/ciadpi-chain-rows.json")
    files = sorted(root.rglob("ciadpi.log")) + sorted(root.rglob("zapret-log*.txt"))
    rows = []
    for path in files:
        for section in sections(path):
            rows.extend(rows_from(section, str(path)))
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(
        json.dumps(
            {
                "schema": 1,
                "logs": [str(p) for p in files],
                "log_count": len(files),
                "rows": rows,
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    print(f"logs={len(files)} chain_rows={len(rows)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
