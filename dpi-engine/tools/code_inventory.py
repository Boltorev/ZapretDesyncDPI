#!/usr/bin/env python3
"""Line/byte inventory for the Stage-0 repo, grouped by area."""
from __future__ import annotations

from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TEXT_SUFFIXES = {".rs", ".toml", ".md", ".py", ".ps1", ".yml", ".yaml", ".cmd"}


def area(rel: Path) -> str:
    if rel.parts[0] == "crates":
        if "scenarios" in rel.parts:
            return "crates/dpi-sim/scenarios"
        if "fixtures" in rel.parts:
            return "crates/dpi-sim/fixtures"
        if "tests" in rel.parts:
            return "crates/dpi-sim/tests"
        return "crates/dpi-sim/src"
    if rel.parts[0] == "tools":
        return "tools"
    if rel.parts[0] == ".github":
        return ".github"
    return "docs/root"


def main() -> None:
    groups: dict[str, list[int]] = defaultdict(lambda: [0, 0])
    for path in ROOT.rglob("*"):
        if not path.is_file() or "target" in path.parts or ".git" in path.parts:
            continue
        rel = path.relative_to(ROOT)
        key = area(rel)
        lines = 0
        if path.suffix in TEXT_SUFFIXES:
            lines = len(path.read_text(encoding="utf-8", errors="replace").splitlines())
        groups[key][0] += lines
        groups[key][1] += path.stat().st_size
    for key, (lines, size) in sorted(groups.items()):
        print(f"{key:32} {lines:6} lines {size:10} bytes")
    print(
        f"{'TOTAL':32} {sum(v[0] for v in groups.values()):6} lines "
        f"{sum(v[1] for v in groups.values()):10} bytes"
    )


if __name__ == "__main__":
    main()
