#!/usr/bin/env python3
"""C06-R6: explicit, host-only dependency alignment; fail closed on graph drift."""
import argparse
import collections
import json
from pathlib import Path
from gradle_dependency_scope import inventory

LINT = {"androidLintTool", "unified-test-platform-android-test-plugin-result-listener-gradle"}
# Coordinates, exact configuration scope, vulnerable/companion versions, target.
RULES = [
    ("org.apache.commons:commons-lang3", LINT, {"3.16.0"}, "3.18.0"),
    ("org.apache.commons:commons-lang3", {"checkstyle"}, {"3.8.1"}, "3.18.0"),
    ("org.apache.httpcomponents:httpclient", LINT, {"4.5.6"}, "4.5.14"),
    ("org.codehaus.plexus:plexus-utils", {"checkstyle"}, {"3.3.0"}, "3.6.1"),
    ("ch.qos.logback:logback-core", {"ktlint"}, {"1.3.16"}, "1.5.34"),
    ("ch.qos.logback:logback-classic", {"ktlint"}, {"1.3.16"}, "1.5.34"),
    ("org.slf4j:slf4j-api", {"ktlint"}, {"2.0.7"}, "2.0.18"),
]
ANCHOR = "allprojects {\n"


def target(key, version):
    _, component, config = key
    for coordinate, configs, old, new in RULES:
        if component == coordinate and config in configs and version in old:
            return new
    return None


def compare(before, after):
    expected = {k: v for k, old in before.items() if (v := target(k, old))}
    changes = {k for k in before.keys() | after.keys() if before.get(k) != after.get(k)}
    violations = [{"lockfile": k[0], "component": k[1], "configuration": k[2],
                   "old": before.get(k), "new": after.get(k), "expected": expected.get(k)}
                  for k in sorted(changes | expected.keys())
                  if k not in expected or after.get(k) != expected[k]]
    return {"expected_changes": len(expected), "actual_changes": len(changes),
            "changes_by_coordinate": dict(sorted(collections.Counter(k[1] for k in changes).items())),
            "violations": violations}


def self_test():
    k = ("app/gradle.lockfile", "org.apache.commons:commons-lang3", "checkstyle")
    release = (*k[:2], "releaseRuntimeClasspath")
    old = {k: "3.8.1", release: "3.8.1"}
    good = {**old, k: "3.18.0"}
    assert not compare(old, good)["violations"]
    assert compare(old, old)["violations"]
    assert compare(old, {**good, release: "3.18.0"})["violations"]
    assert compare(old, {release: old[release]})["violations"]
    assert compare(old, {**good, ("x", "unrelated:library", "checkstyle"): "1"})["violations"]
    assert target(("x", "org.apache.commons:commons-lang3", "pmd"), "3.16.0") is None
    assert target(("x", "ch.qos.logback:logback-core", "ktlint"), "1.3.16") == "1.5.34"


def kotlin_set(values):
    return "setOf(" + ", ".join(json.dumps(v) for v in sorted(values)) + ")"


def override():
    lines = ["    // C06-R6: align audited host-tool configurations only.",
             "    configurations.configureEach {",
             "        val hostConfig = name",
             "        resolutionStrategy.eachDependency {"]
    for component, configs, _, new in RULES:
        group, artifact = component.split(":")
        lines.extend([
            f'            if (hostConfig in {kotlin_set(configs)} &&',
            f'                requested.group == "{group}" && requested.name == "{artifact}") {{',
            f'                useVersion("{new}")',
            '                because("C06-R6 scoped host-tool security candidate")',
            '            }',
        ])
    return "\n".join(lines + ["        }", "    }", "", ""])


def resolver():
    configs = set().union(*(r[1] for r in RULES))
    return """    tasks.register("resolveC06R6HostLocks") {
        doLast {
            val lock = project.file("gradle.lockfile")
            if (lock.isFile) {
                val selected = lock.readLines().filter { it.contains("=") && !it.startsWith("#") }
                    .flatMap { it.substringAfter("=").split(",") }
                    .filter { it in """ + kotlin_set(configs) + """ }
                    .distinct().sorted()
                selected.forEach { configName ->
                    val config = configurations.getByName(configName)
                    check(config.isCanBeResolved) { "Non-resolvable configuration: $configName" }
                    val unresolved = config.incoming.resolutionResult.allDependencies
                        .filterIsInstance<org.gradle.api.artifacts.result.UnresolvedDependencyResult>()
                    check(unresolved.isEmpty()) {
                        unresolved.joinToString("; ") { it.failure.message ?: it.requested.toString() }
                    }
                    // Qualify actual host artifacts, not only graph metadata.
                    check(config.resolve().all { it.exists() }) { "Missing host artifact: $configName" }
                }
            }
        }
    }

"""


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("mode", choices=["prepare", "verify", "self-test"])
    p.add_argument("--evidence", type=Path)
    args = p.parse_args()
    self_test()
    if args.mode == "self-test":
        return
    if args.evidence is None:
        p.error("--evidence is required")
    d = args.evidence
    d.mkdir(parents=True, exist_ok=True)
    build = Path("build.gradle.kts")
    if args.mode == "prepare":
        before = inventory(Path("."))
        selected = {k: v for k, old in before.items() if (v := target(k, old))}
        if not selected or {k[1] for k in selected} != {r[0] for r in RULES}:
            raise SystemExit("Missing expected host-tool family")
        (d / "baseline.json").write_text(json.dumps([[*k, v] for k, v in sorted(before.items())]))
        (d / "coordinates.txt").write_text(",".join(sorted({k[1] for k in selected})))
        source = build.read_text()
        if source.count(ANCHOR) != 1 or "resolveC06R6HostLocks" in source:
            raise SystemExit("Unexpected build script")
        (d / "candidate-build.gradle.kts").write_text(source.replace(ANCHOR, ANCHOR + override()))
        build.write_text(source.replace(ANCHOR, ANCHOR + override() + resolver()))
        print(f"Selected {len(selected)} host configuration entries")
    else:
        before = {tuple(r[:3]): r[3] for r in json.loads((d / "baseline.json").read_text())}
        result = compare(before, inventory(Path(".")))
        (d / "comparison.json").write_text(json.dumps(result, indent=2))
        print(json.dumps(result, indent=2))
        if not result["expected_changes"] or result["violations"]:
            raise SystemExit("Incomplete or out-of-scope host-tool candidate")
        build.write_text((d / "candidate-build.gradle.kts").read_text())


if __name__ == "__main__":
    main()
