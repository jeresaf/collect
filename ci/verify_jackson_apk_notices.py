#!/usr/bin/env python3
"""Inventory shared Jackson notices and verify all named algorithm notices survive."""
import argparse
import fnmatch
import json
import os
from pathlib import Path
from zipfile import ZipFile

PATTERNS = ("META-INF/FastDoubleParser*-LICENSE", "META-INF/Schubfach*-LICENSE")
REQUIRED = {"META-INF/FastDoubleParser-ThirdParty-LICENSE", "META-INF/Schubfach-LICENSE"}
JARS = (
    ("tools.jackson.core", "jackson-core", "3.1.7"),
    ("com.fasterxml.jackson.core", "jackson-core", "2.22.3"),
)


def read_notices(cache):
    inventories = []
    for group, artifact, version in JARS:
        paths = sorted((cache / group / artifact / version).glob(f"*/{artifact}-{version}.jar"))
        if not paths:
            raise SystemExit(f"Missing locked dependency JAR: {group}:{artifact}:{version}")
        variants = []
        for path in paths:
            with ZipFile(path) as jar:
                variants.append({name: jar.read(name) for name in jar.namelist()
                                 if name.startswith("META-INF/") and
                                 any(term in name.upper() for term in ("LICENSE", "NOTICE"))})
        if any(v != variants[0] for v in variants):
            raise SystemExit(f"Conflicting notice evidence: {group}:{artifact}:{version}")
        inventories.append(variants[0])
    shared = set(inventories[0]) & set(inventories[1])
    selected = {name for name in shared if any(fnmatch.fnmatchcase(name, p) for p in PATTERNS)}
    if not REQUIRED <= selected:
        raise SystemExit(f"Expected shared notices missing: {REQUIRED - selected}")
    # Keep all newly shared named notices visible, even those not covered by the
    # algorithm-specific merge rule. Standard metadata has existing project rules.
    standard = {"META-INF/LICENSE", "META-INF/LICENSE.txt", "META-INF/NOTICE",
                "META-INF/NOTICE.txt", "META-INF/ASL-2.0.txt", "META-INF/LGPL-3.0.txt"}
    uncovered = shared - selected - standard
    evidence = {"jackson_2_and_3_shared_notices": sorted(shared),
                "algorithm_notices_to_merge": sorted(selected),
                "other_shared_notices_requiring_review": sorted(uncovered)}
    print(json.dumps(evidence, indent=2))
    if uncovered:
        raise SystemExit("Unreviewed shared Jackson notice resources")
    notices = {name: [v[name] for v in inventories] for name in selected}
    if any(not content for texts in notices.values() for content in texts):
        raise SystemExit("Empty original license notice")
    return notices


def verify_apk(path, notices):
    with ZipFile(path) as apk:
        for name, originals in sorted(notices.items()):
            if apk.namelist().count(name) != 1:
                raise SystemExit(f"Expected a single merged {name} in {path}")
            remaining = apk.read(name)
            for original in originals:
                offset = remaining.find(original)
                if offset < 0:
                    raise SystemExit(f"Original {name} text missing or truncated in {path}")
                remaining = remaining[:offset] + remaining[offset + len(original):]
            print(f"Both original {name} texts retained: {path}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("variants", nargs="*")
    parser.add_argument("--inventory-only", action="store_true")
    args = parser.parse_args()
    cache = Path(os.environ.get("GRADLE_USER_HOME", str(Path.home() / ".gradle"))) / "caches/modules-2/files-2.1"
    notices = read_notices(cache)
    if args.inventory_only:
        return
    if not args.variants:
        parser.error("at least one APK variant is required")
    root = Path("collect_app/build/outputs/apk")
    for variant in args.variants:
        apks = sorted((root / variant).glob("*.apk"))
        if not apks:
            raise SystemExit(f"No APK produced for {variant}")
        for path in apks:
            verify_apk(path, notices)


if __name__ == "__main__":
    main()
