#!/usr/bin/env python3
"""Generate and validate a disposable, host-only Netty upgrade candidate."""
import argparse
import json
from pathlib import Path

from gradle_dependency_scope import inventory

VERSION = "4.1.137.Final"
OLD = {"4.1.93.Final", "4.1.110.Final"}
CONFIGS = {"unified-test-platform-core",
           "unified-test-platform-android-test-plugin-host-emulator-control"}
FAMILY = {"io.netty:" + name for name in (
    "netty-buffer", "netty-codec", "netty-codec-http", "netty-codec-http2",
    "netty-codec-socks", "netty-common", "netty-handler", "netty-handler-proxy",
    "netty-resolver", "netty-transport", "netty-transport-native-unix-common",
)}
ANCHOR = "allprojects {\n"
OVERRIDE = """    // C06-R5: candidate alignment for UTP host tools only.
    configurations.configureEach {
        if (name in setOf("unified-test-platform-core",
                "unified-test-platform-android-test-plugin-host-emulator-control")) {
            resolutionStrategy.eachDependency {
                if (requested.group == "io.netty" &&
                    requested.name in setOf("netty-buffer", "netty-codec",
                        "netty-codec-http", "netty-codec-http2", "netty-codec-socks",
                        "netty-common", "netty-handler", "netty-handler-proxy",
                        "netty-resolver", "netty-transport",
                        "netty-transport-native-unix-common")) {
                    useVersion("4.1.137.Final")
                    because("C06-R5 UTP host-only security candidate")
                }
            }
        }
    }

"""
RESOLVER = """    tasks.register("resolveC06R5NettyLocks") {
        doLast {
            val lock = project.file("gradle.lockfile")
            if (lock.isFile) {
                val selected = lock.readLines()
                    .filter { it.startsWith("io.netty:") &&
                        it.substringBefore("=").substringAfterLast(":") in
                            setOf("4.1.93.Final", "4.1.110.Final") }
                    .flatMap { it.substringAfter("=").split(",") }
                    .filter { it in setOf("unified-test-platform-core",
                        "unified-test-platform-android-test-plugin-host-emulator-control") }
                    .distinct().sorted()
                selected.forEach { configName ->
                    val config = configurations.getByName(configName)
                    check(config.isCanBeResolved) { "Non-resolvable configuration: $configName" }
                    val unresolved = config.incoming.resolutionResult.allDependencies
                        .filterIsInstance<org.gradle.api.artifacts.result.UnresolvedDependencyResult>()
                    check(unresolved.isEmpty()) {
                        unresolved.joinToString("; ") { it.failure.message ?: it.requested.toString() }
                    }
                }
            }
        }
    }

"""


def target(key, old):
    _, component, config = key
    return component in FAMILY and config in CONFIGS and old in OLD


def compare(before, after):
    expected = {k: VERSION for k, v in before.items() if target(k, v)}
    changes = {k for k in before.keys() | after.keys() if before.get(k) != after.get(k)}
    violations = [k for k in sorted(changes | expected.keys())
                  if k not in expected or after.get(k) != VERSION]
    return {"expected_changes": len(expected), "actual_changes": len(changes),
            "violations": [{"lockfile": k[0], "component": k[1], "configuration": k[2],
                            "old": before.get(k), "new": after.get(k)} for k in violations]}


def self_test():
    key = ("app/gradle.lockfile", "io.netty:netty-handler", "unified-test-platform-core")
    release = (*key[:2], "releaseRuntimeClasspath")
    old = {key: "4.1.93.Final", release: "4.1.93.Final"}
    assert compare(old, {**old, key: VERSION}) == {
        "expected_changes": 1, "actual_changes": 1, "violations": []}
    assert compare(old, old)["violations"]
    assert compare(old, {key: VERSION, release: VERSION})["violations"]
    assert compare(old, {release: old[release]})["violations"]
    assert compare(old, {**old, key: VERSION, ("a", "io.netty:netty-new", key[2]): VERSION})["violations"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["prepare", "verify", "integrated"])
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--baseline-root", type=Path)
    args = parser.parse_args()
    self_test()
    d = args.evidence
    d.mkdir(parents=True, exist_ok=True)
    if args.mode == "integrated":
        if args.baseline_root is None or not args.baseline_root.is_dir():
            parser.error("--baseline-root must identify the pinned pre-Netty checkout")
        before = inventory(args.baseline_root)
        # The nested baseline checkout must not enter the current inventory.
        prefix = args.baseline_root.relative_to(Path(".")).as_posix() + "/"
        after = {k: v for k, v in inventory(Path(".")).items() if not k[0].startswith(prefix)}
        result = compare(before, after)
        (d / "comparison.json").write_text(json.dumps(result, indent=2))
        print(json.dumps(result, indent=2))
        if not result["expected_changes"] or result["violations"]:
            raise SystemExit("Incomplete or out-of-scope integrated Netty upgrade")
        original = (args.baseline_root / "build.gradle.kts").read_text()
        if original.count(ANCHOR) != 1 or Path("build.gradle.kts").read_text() != original.replace(ANCHOR, ANCHOR + OVERRIDE):
            raise SystemExit("Unexpected integrated Gradle build configuration")
        return
    if args.mode == "prepare":
        before = inventory(Path("."))
        selected = {k for k, v in before.items() if target(k, v)}
        if not selected:
            raise SystemExit("No matching Netty host entries")
        (d / "baseline.json").write_text(json.dumps([[*k, v] for k, v in sorted(before.items())]))
        (d / "coordinates.txt").write_text(",".join(sorted({k[1] for k in selected})))
        p = Path("build.gradle.kts")
        source = p.read_text()
        if source.count(ANCHOR) != 1 or "resolveC06R5NettyLocks" in source:
            raise SystemExit("Unexpected build script")
        candidate = source.replace(ANCHOR, ANCHOR + OVERRIDE)
        (d / "candidate-build.gradle.kts").write_text(candidate)
        p.write_text(source.replace(ANCHOR, ANCHOR + OVERRIDE + RESOLVER))
        print(f"Selected {len(selected)} locked host configuration entries")
    else:
        before = {tuple(row[:3]): row[3] for row in json.loads((d / "baseline.json").read_text())}
        result = compare(before, inventory(Path(".")))
        (d / "comparison.json").write_text(json.dumps(result, indent=2))
        print(json.dumps(result, indent=2))
        if not result["expected_changes"] or result["violations"]:
            raise SystemExit("Incomplete or out-of-scope Netty candidate")
        Path("build.gradle.kts").write_text((d / "candidate-build.gradle.kts").read_text())


if __name__ == "__main__":
    main()
