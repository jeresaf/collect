#!/usr/bin/env python3
"""Verify the exact Jackson third-party license texts survive APK packaging."""
import argparse
import os
from pathlib import Path
from zipfile import ZipFile

NOTICE = "META-INF/FastDoubleParser-ThirdParty-LICENSE"
JARS = (
    ("tools.jackson.core", "jackson-core", "3.1.7"),
    ("com.fasterxml.jackson.core", "jackson-core", "2.22.3"),
)


def read_notices(cache):
    notices = []
    for group, artifact, version in JARS:
        directory = cache / group / artifact / version
        paths = sorted(directory.glob(f"*/{artifact}-{version}.jar"))
        if not paths:
            raise SystemExit(f"Missing locked dependency JAR: {group}:{artifact}:{version}")
        contents = set()
        for path in paths:
            with ZipFile(path) as jar:
                contents.add(jar.read(NOTICE))
        if len(contents) != 1 or not next(iter(contents)):
            raise SystemExit(f"Missing or conflicting license evidence for {group}:{artifact}:{version}")
        notices.append(next(iter(contents)))
    return notices


def verify_apk(path, notices):
    with ZipFile(path) as apk:
        if apk.namelist().count(NOTICE) != 1:
            raise SystemExit(f"Expected a single merged notice in {path}")
        merged = apk.read(NOTICE)
    # Check both original byte sequences, including multiplicity if identical.
    remaining = merged
    for notice in notices:
        offset = remaining.find(notice)
        if offset < 0:
            raise SystemExit(f"Original notice missing or truncated in {path}")
        remaining = remaining[:offset] + remaining[offset + len(notice):]
    print(f"Both original license texts retained: {path}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("variants", nargs="+")
    args = parser.parse_args()
    cache = Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle"))) / "caches/modules-2/files-2.1"
    notices = read_notices(cache)
    root = Path("collect_app/build/outputs/apk")
    for variant in args.variants:
        apks = sorted((root / variant).glob("*.apk"))
        if not apks:
            raise SystemExit(f"No APK produced for {variant}")
        for path in apks:
            verify_apk(path, notices)


if __name__ == "__main__":
    main()
