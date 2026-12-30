#!/usr/bin/env python3
"""Validate release version fields and the optional git tag.

Usage:
  python3 scripts/check-release-version.py [--tag vX.Y.Z]

Without --tag, GITHUB_REF_TYPE/GITHUB_REF_NAME are used when available.
The script writes version, version_code and tag to $GITHUB_OUTPUT if set.
"""

from __future__ import annotations

import argparse
import os
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SEMVER_RE = re.compile(r"^(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*))?$")
TAG_RE = re.compile(r"^v(\d+\.\d+\.\d+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?)$")


def fail(message: str) -> None:
    print(f"ERROR: {message}", file=sys.stderr)
    sys.exit(1)


def read(rel: str) -> str:
    path = ROOT / rel
    if not path.is_file():
        fail(f"required file is missing: {rel}")
    return path.read_text(encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--tag", default=None, help="git tag to verify (e.g. v2.3.1)")
    args = parser.parse_args()

    tag = args.tag
    if tag is None:
        ref_type = os.environ.get("GITHUB_REF_TYPE", "")
        ref_name = os.environ.get("GITHUB_REF_NAME", "")
        if ref_type == "tag" and ref_name:
            tag = ref_name

    gradle = read("app/build.gradle")
    m_name = re.search(r"\bversionName\s+['\"]([^'\"]+)['\"]", gradle)
    m_code = re.search(r"\bversionCode\s+(\d+)", gradle)
    if not m_name or not m_code:
        fail("could not find versionName/versionCode in app/build.gradle")
    app_version = m_name.group(1)
    app_code = int(m_code.group(1))

    semver = SEMVER_RE.fullmatch(app_version)
    if not semver:
        fail(f"app/build.gradle versionName is not X.Y.Z[-prerelease]: {app_version!r}")
    major, minor, patch = (int(x) for x in semver.groups()[:3])
    expected_code = major * 100 + minor * 10 + patch
    if app_code != expected_code:
        fail(
            f"versionCode {app_code} does not match versionName {app_version} "
            f"(expected {expected_code} by the X.Y.Z -> X*100+Y*10+Z scheme)"
        )

    cargo = read("desktop/Cargo.toml")
    pkg_match = re.search(r"(?ms)^\[package\]\s*(.*?)(?=^\[|\Z)", cargo)
    if not pkg_match:
        fail("missing [package] in desktop/Cargo.toml")
    m_cargo = re.search(r'^version\s*=\s*"([^"]+)"', pkg_match.group(1), re.M)
    if not m_cargo:
        fail("missing package version in desktop/Cargo.toml")
    cargo_version = m_cargo.group(1)

    app_rs = read("desktop/src/app.rs")
    m_const = re.search(r'pub\s+const\s+APP_VERSION\s*:\s*&str\s*=\s*"([^"]+)"', app_rs)
    if not m_const:
        fail("missing APP_VERSION constant in desktop/src/app.rs")
    desktop_const_version = m_const.group(1)

    errors = []
    if cargo_version != app_version:
        errors.append(
            f"desktop/Cargo.toml version {cargo_version!r} != app/build.gradle versionName {app_version!r}"
        )
    if desktop_const_version != app_version:
        errors.append(
            f"desktop/src/app.rs APP_VERSION {desktop_const_version!r} != app/build.gradle versionName {app_version!r}"
        )

    resolved_tag = f"v{app_version}"
    if tag is not None:
        m_tag = TAG_RE.fullmatch(tag)
        if not m_tag:
            errors.append(f"release tag must look like vX.Y.Z, got {tag!r}")
        elif m_tag.group(1) != app_version:
            errors.append(
                f"release tag {tag!r} does not match app versionName {app_version!r}"
            )
        else:
            resolved_tag = tag

    if errors:
        for error in errors:
            print(f"ERROR: {error}", file=sys.stderr)
        print(
            f"Version files: app={app_version} ({app_code}), "
            f"desktop Cargo={cargo_version}, desktop APP_VERSION={desktop_const_version}",
            file=sys.stderr,
        )
        sys.exit(1)

    print(f"Version OK: app={app_version} (versionCode {app_code}), desktop={cargo_version}")
    print(f"Tag: {resolved_tag}")

    output = os.environ.get("GITHUB_OUTPUT")
    if output:
        with open(output, "a", encoding="utf-8") as fh:
            fh.write(f"version={app_version}\n")
            fh.write(f"version_code={app_code}\n")
            fh.write(f"tag={resolved_tag}\n")


if __name__ == "__main__":
    main()
