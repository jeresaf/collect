#!/usr/bin/env python3
"""Inventory Gradle locked coordinates by configuration; never suppress findings."""
import argparse
import collections
import json
from pathlib import Path

BC = {"org.bouncycastle:bcprov-jdk18on", "org.bouncycastle:bcpkix-jdk18on",
      "org.bouncycastle:bcutil-jdk18on"}


def scope(name):
    n = name.lower()
    if (n.startswith("unified-test-platform-") or n.startswith("_agp_internal_")
            or n.startswith("ksp") or n in {"androidlinttool", "checkstyle", "pmd"}
            or "lintchecksclasspath" in n):
        return "host_tool"
    if "androidtest" in n:
        return "device_test"
    if "unittest" in n or n in {"testcompileclasspath", "testruntimeclasspath"}:
        return "jvm_test"
    if "release" in n and n.endswith("runtimeclasspath"):
        return "release_runtime"
    if "release" in n and n.endswith("compileclasspath"):
        return "release_compile"
    if n == "runtimeclasspath" or n == "compileclasspath":
        return "main_classpath"
    if "debug" in n and n.endswith(("runtimeclasspath", "compileclasspath")):
        return "debug_classpath"
    return "unclassified"


def inventory(root):
    result = {}
    paths = sorted(p for p in root.rglob("gradle.lockfile")
                   if not {".git", ".gradle", "build"}.intersection(p.relative_to(root).parts))
    if not paths:
        raise ValueError("No Gradle lockfiles found")
    for path in paths:
        module = path.relative_to(root).as_posix()
        for line_no, raw in enumerate(path.read_text().splitlines(), 1):
            line = raw.strip()
            if not line or line.startswith("#") or line.startswith("empty="):
                continue
            coordinate, sep, configs = line.partition("=")
            parts = coordinate.split(":")
            if not sep or len(parts) != 3 or not all(parts) or not configs:
                raise ValueError(f"{module}:{line_no}: malformed lock entry")
            group, artifact, version = parts
            for config in configs.split(","):
                if not config:
                    raise ValueError(f"{module}:{line_no}: empty configuration")
                key = (module, group + ":" + artifact, config)
                if key in result:
                    raise ValueError(f"Duplicate lock entry: {key}")
                result[key] = version
    return result


def allowed_bc_config(name):
    n = name.lower()
    return (n.startswith("unified-test-platform-") or n == "androidlinttool"
            or "unittest" in n or n in {"testcompileclasspath", "testruntimeclasspath"})


def report(entries):
    counts = collections.Counter()
    rows = []
    for (module, component, config), version in sorted(entries.items()):
        kind = scope(config)
        counts[kind] += 1
        rows.append({"lockfile": module, "component": component, "version": version,
                     "configuration": config, "scope": kind})
    return {"configuration_entries": len(rows), "scope_counts": dict(sorted(counts.items())),
            "unique_coordinates": len({(r["component"], r["version"]) for r in rows}),
            "entries": rows}


def compare(before, after):
    changes = []
    violations = []
    for key in sorted(before.keys() | after.keys()):
        old, new = before.get(key), after.get(key)
        if old == new:
            continue
        module, component, config = key
        row = {"lockfile": module, "component": component, "configuration": config,
               "scope": scope(config), "old": old, "new": new}
        changes.append(row)
        if component not in BC or not allowed_bc_config(config) or new != "1.86":
            violations.append(row)
    return {"changes": changes, "violations": violations}


def self_test():
    assert scope("odkCollectReleaseRuntimeClasspath") == "release_runtime"
    assert scope("releaseCompileClasspath") == "release_compile"
    assert scope("runtimeClasspath") == "main_classpath"
    assert scope("debugAndroidTestRuntimeClasspath") == "device_test"
    assert scope("debugUnitTestRuntimeClasspath") == "jvm_test"
    assert scope("unified-test-platform-core") == "host_tool"
    assert scope("androidLintTool") == "host_tool"
    assert scope("unknownCustomConfig") == "unclassified"
    key = ("a/gradle.lockfile", "org.bouncycastle:bcprov-jdk18on", "debugUnitTestRuntimeClasspath")
    release = (key[0], key[1], "releaseRuntimeClasspath")
    assert not compare({key: "1.81"}, {key: "1.86"})["violations"]
    assert compare({release: "1.81"}, {release: "1.86"})["violations"]
    assert compare({key: "1.81"}, {key: "1.85"})["violations"]
    assert compare({key: "1.81"}, {})["violations"]
    import tempfile
    with tempfile.TemporaryDirectory() as temp:
        p = Path(temp) / "gradle.lockfile"
        p.write_text("# test\norg.bouncycastle:bcprov-jdk18on:1.81=debugUnitTestRuntimeClasspath\nempty=other\n")
        assert inventory(Path(temp)) == {("gradle.lockfile", key[1], key[2]): "1.81"}
        p.write_text("broken\n")
        try:
            inventory(Path(temp))
        except ValueError:
            pass
        else:
            raise AssertionError("Malformed lockfile accepted")
    print("Lock scope self-tests passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--output", type=Path)
    parser.add_argument("--baseline", type=Path, help="Baseline JSON inventory; validate targeted BC update")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        if args.output is None:
            return
    if args.output is None:
        parser.error("--output is required for inventory")
    entries = inventory(args.root)
    data = report(entries)
    if args.baseline:
        original = json.loads(args.baseline.read_text())
        before = {(r["lockfile"], r["component"], r["configuration"]): r["version"]
                  for r in original["entries"]}
        data["candidate_comparison"] = compare(before, entries)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(data, indent=2, sort_keys=True) + "\n")
    print(json.dumps({k: v for k, v in data.items() if k not in {"entries", "candidate_comparison"}}, sort_keys=True))
    if args.baseline:
        diff = data["candidate_comparison"]
        print(f"Candidate changes: {len(diff['changes'])}; violations: {len(diff['violations'])}")
        if not diff["changes"] or diff["violations"]:
            raise SystemExit("Candidate is empty or changed unexpected locked configurations")


if __name__ == "__main__":
    main()
