#!/usr/bin/env python3
"""Build the GitHub Release body from docs/releases/release-notes-<version>.md plus verification steps."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
EXPECTED_CERT_SHA256 = "2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--version", required=True)
    parser.add_argument("--repo", default="Boltorev/ZapretDesyncDPI")
    parser.add_argument("--out", required=True)
    args = parser.parse_args()

    notes_path = ROOT / "docs" / "releases" / f"release-notes-{args.version}.md"
    if not notes_path.is_file():
        # Fallback for older tags where notes still lived in the repo root.
        notes_path = ROOT / f"release-notes-{args.version}.md"
    if not notes_path.is_file():
        print(f"ERROR: missing release notes for {args.version}", file=sys.stderr)
        sys.exit(1)

    notes = notes_path.read_text(encoding="utf-8").replace("\r\n", "\n")
    lines = notes.splitlines()
    # GitHub already renders the release title above the body; drop a duplicate H1.
    if lines and lines[0].startswith("# "):
        lines = lines[1:]
        while lines and not lines[0].strip():
            lines.pop(0)
    body = "\n".join(lines).rstrip()

    version = args.version
    apk = f"ZapretDesyncDPI-{version}-universal.apk"
    verification = f"""

## Проверка

```sh
sha256sum -c SHA256SUMS.txt
gh attestation verify {apk} --repo {args.repo}
apksigner verify --print-certs {apk}
```

Ожидаемый SHA-256 отпечаток сертификата APK:

`{EXPECTED_CERT_SHA256}`
"""
    Path(args.out).write_text(body + verification, encoding="utf-8", newline="\n")
    print(f"Wrote {args.out}")


if __name__ == "__main__":
    main()
