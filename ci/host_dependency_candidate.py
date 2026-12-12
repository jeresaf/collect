#!/usr/bin/env python3
"""Generate a disposable C06-R6A host-tool candidate; reject unrelated lock changes."""
import argparse
import json
from pathlib import Path

from gradle_dependency_scope import inventory

LINT_UTP = {"androidLintTool", "unified-test-platform-android-test-plugin-result-listener-gradle"}
RULES = {
    "org.apache.commons:commons-lang3": ({"3.8.1", "3.16.0"}, "3.18.0", LINT_UTP | {"checkstyle"}),
    "org.apache.httpcomponents:httpclient": ({"4.5.6"}, "4.5.13", LINT_UTP),
    "org.codehaus.plexus:plexus-utils": ({"3.3.0"}, "3.6.1", {"checkstyle"}),
}
ANCHOR = "allprojects {\n"

def expected_changes(before):
    return {key: RULES[key[1]][1] for key, version in before.items()
            if key[1] in RULES and version in RULES[key[1]][0] and key[2] in RULES[key[1]][2]}

def compare(before, after):
    expected = expected_changes(before)
    actual = {k for k in before.keys() | after.keys() if before.get(k) != after.get(k)}
    violations = [k for k in sorted(actual | expected.keys())
                  if k not in expected or after.get(k) != expected[k]]
    return {"expected_changes": len(expected), "actual_changes": len(actual),
            "violations": [{"key": k, "old": before.get(k), "new": after.get(k)} for k in violations]}

def self_test():
    k = ("a/gradle.lockfile", "org.apache.commons:commons-lang3", "checkstyle")
    r = (*k[:2], "releaseRuntimeClasspath")
    old = {k: "3.8.1", r: "3.8.1"}
    assert compare(old, {**old, k: "3.18.0"}) == {"expected_changes": 1, "actual_changes": 1, "violations": []}
    assert compare(old, old)["violations"]
    assert compare(old, {k: "3.18.0", r: "3.18.0"})["violations"]
    assert compare(old, {r: old[r]})["violations"]
    assert compare(old, {**old, k: "3.20.0"})["violations"]
    assert compare(old, {**old, k: "3.18.0", ("a", "unrelated:dep", "checkstyle"): "1"})["violations"]
    assert not expected_changes({("a", "junit:junit", "releaseRuntimeClasspath"): "4.12"})

def override():
    lines = ["    // C06-R6A: narrowly scoped host-tool security alignment.",
             "    configurations.configureEach {", "        val hostConfig = name",
             "        resolutionStrategy.eachDependency {", "            when {"]
    for coordinate, (_, target, configs) in sorted(RULES.items()):
        group, artifact = coordinate.split(":")
        allowed = ", ".join(json.dumps(c) for c in sorted(configs))
        lines += [f'                hostConfig in setOf({allowed}) &&',
                  f'                    requested.group == "{group}" && requested.name == "{artifact}" -> {{',
                  f'                    useVersion("{target}")',
                  '                    because("C06-R6A host-tool security candidate")',
                  '                }']
    return "\n".join(lines + ["            }", "        }", "    }", "", ""])

RESOLVER = """    tasks.register("resolveC06R6AHostLocks") {
        doLast {
            val lock = project.file("gradle.lockfile")
            if (lock.isFile) {
                val selected = lock.readLines().filter { line ->
                    line.startsWith("org.apache.commons:commons-lang3:3.8.1=") ||
                    line.startsWith("org.apache.commons:commons-lang3:3.16.0=") ||
                    line.startsWith("org.apache.httpcomponents:httpclient:4.5.6=") ||
                    line.startsWith("org.codehaus.plexus:plexus-utils:3.3.0=")
                }.flatMap { it.substringAfter("=").split(",") }.filter {
                    it in setOf("androidLintTool", "checkstyle",
                        "unified-test-platform-android-test-plugin-result-listener-gradle")
                }.distinct().sorted()
                selected.forEach { configName ->
                    val config = configurations.getByName(configName)
                    check(config.isCanBeResolved) { "Non-resolvable configuration: $configName" }
                    val unresolved = config.incoming.resolutionResult.allDependencies
                        .filterIsInstance<org.gradle.api.artifacts.result.UnresolvedDependencyResult>()
                    if (unresolved.isNotEmpty()) {
                        unresolved.forEach { dependency ->
                            logger.error("Unresolved dependency in " + project.path + ":" +
                                configName + ": " + dependency.requested.displayName,
                                dependency.failure)
                        }
                        throw GradleException("C06-R6A unresolved dependencies in " +
                            project.path + ":" + configName, unresolved.first().failure)
                    }
                }
            }
        }
    }

"""

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["prepare", "verify", "integrated", "self-test"])
    parser.add_argument("--evidence", type=Path)
    parser.add_argument("--baseline-root", type=Path)
    args = parser.parse_args()
    self_test()
    if args.mode == "self-test":
        return
    if args.evidence is None:
        parser.error("--evidence is required")
    d = args.evidence
    d.mkdir(parents=True, exist_ok=True)
    build = Path("build.gradle.kts")
    if args.mode == "integrated":
        if args.baseline_root is None or not args.baseline_root.is_dir():
            parser.error("--baseline-root must identify the pinned pre-R6A checkout")
        before = inventory(args.baseline_root)
        prefix = args.baseline_root.relative_to(Path(".")).as_posix() + "/"
        after = {k: v for k, v in inventory(Path(".")).items() if not k[0].startswith(prefix)}
        result = compare(before, after)
        (d / "comparison.json").write_text(json.dumps(result, indent=2))
        print(json.dumps(result, indent=2))
        if not result["expected_changes"] or result["violations"]:
            raise SystemExit("Incomplete or out-of-scope integrated host upgrade")
        original = (args.baseline_root / "build.gradle.kts").read_text()
        if original.count(ANCHOR) != 1 or build.read_text() != original.replace(ANCHOR, ANCHOR + override()):
            raise SystemExit("Unexpected integrated host build configuration")
        return
    if args.mode == "prepare":
        before = inventory(Path("."))
        selected = expected_changes(before)
        if not selected or {k[1] for k in selected} != set(RULES):
            raise SystemExit("Incomplete host-tool baseline")
        (d / "baseline.json").write_text(json.dumps([[*k, v] for k, v in sorted(before.items())]))
        (d / "coordinates.txt").write_text(",".join(sorted({k[1] for k in selected})))
        source = build.read_text()
        if source.count(ANCHOR) != 1 or "resolveC06R6AHostLocks" in source:
            raise SystemExit("Unexpected build script")
        candidate = source.replace(ANCHOR, ANCHOR + override())
        (d / "candidate-build.gradle.kts").write_text(candidate)
        build.write_text(source.replace(ANCHOR, ANCHOR + override() + RESOLVER))
    else:
        before = {tuple(row[:3]): row[3] for row in json.loads((d / "baseline.json").read_text())}
        result = compare(before, inventory(Path(".")))
        (d / "comparison.json").write_text(json.dumps(result, indent=2))
        print(json.dumps(result, indent=2))
        if not result["expected_changes"] or result["violations"]:
            raise SystemExit("Incomplete or out-of-scope host-tool candidate")
        build.write_text((d / "candidate-build.gradle.kts").read_text())

if __name__ == "__main__":
    main()
