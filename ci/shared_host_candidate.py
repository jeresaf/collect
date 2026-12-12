#!/usr/bin/env python3
"""Generate a disposable C06-R6B1 host-tool candidate; reject unrelated lock changes."""
import argparse
import json
from pathlib import Path

from gradle_dependency_scope import inventory

# Exact tool scopes only; Android/JVM application classpaths are excluded.
RULES = {
    "ch.qos.logback:logback-core": ({"1.3.16"}, "1.5.34", "ktlint"),
    "ch.qos.logback:logback-classic": ({"1.3.16"}, "1.5.34", "ktlint"),
    "org.slf4j:slf4j-api": ({"2.0.7"}, "2.0.18", "ktlint"),
    "com.google.guava:guava": ({"32.0.1-jre", "33.3.1-jre", "33.4.8-jre", "33.6.0-jre"}, "33.7.2-jre", "guava-host"),
}

def permitted(config, kind):
    if kind == "ktlint":
        return config == "ktlint"
    lower = config.lower()
    return (lower in {"androidlinttool", "checkstyle"} or
            lower.startswith(("unified-test-platform-", "_agp_internal_", "ksp")))

ANCHOR = "allprojects {\n"

# Reviewed Gradle resolution evidence: run 48995546344, artifact 16624869107.
# Model only the observed Guava transitive transitions, in the same selected
# host configuration. Never force these dependencies or relax application locks.
GUAVA_TRANSITIVE = {
    "com.google.errorprone:error_prone_annotations": ({"2.23.0", "2.28.0", "2.30.0", "2.47.0"}, "2.50.0"),
    "com.google.guava:failureaccess": ({"1.0.1", "1.0.2"}, "1.0.3"),
    "com.google.j2objc:j2objc-annotations": ({"2.8", "3.0.0"}, "3.1"),
    "org.checkerframework:checker-qual": ({"3.33.0", "3.43.0"}, None),
    "org.jspecify:jspecify": ({None, "1.0.0"}, "1.0.1"),
}
JSR305_REMOVAL_SCOPES = {
    "androidLintTool", "unified-test-platform-android-device-provider-ddmlib",
    "unified-test-platform-android-test-plugin",
    "unified-test-platform-android-test-plugin-host-additional-test-output",
    "unified-test-platform-android-test-plugin-host-apk-installer",
    "unified-test-platform-android-test-plugin-host-coverage",
    "unified-test-platform-android-test-plugin-host-device-info",
    "unified-test-platform-android-test-plugin-host-logcat",
    "unified-test-platform-android-test-plugin-result-listener-gradle",
}

def direct_changes(before):
    return {key: RULES[key[1]][1] for key, version in before.items()
            if key[1] in RULES and version in RULES[key[1]][0] and permitted(key[2], RULES[key[1]][2])}

def expected_changes(before):
    result = direct_changes(before)
    for file, coordinate, config in list(result):
        if coordinate != "com.google.guava:guava":
            continue
        for dep, (old_versions, target) in GUAVA_TRANSITIVE.items():
            key = (file, dep, config)
            if before.get(key) in old_versions:
                result[key] = target
        key = (file, "com.google.code.findbugs:jsr305", config)
        if config in JSR305_REMOVAL_SCOPES and before.get(key) == "3.0.2":
            result[key] = None
    return result

def compare(before, after):
    expected = expected_changes(before)
    actual = {k for k in before.keys() | after.keys() if before.get(k) != after.get(k)}
    violations = [k for k in sorted(actual | expected.keys())
                  if k not in expected or after.get(k) != expected[k]]
    return {"expected_changes": len(expected), "actual_changes": len(actual),
            "violations": [{"key": k, "old": before.get(k), "new": after.get(k)} for k in violations]}

def self_test():
    g = ("a/gradle.lockfile", "com.google.guava:guava", "checkstyle")
    app = (*g[:2], "releaseRuntimeClasspath")
    unit = (*g[:2], "debugUnitTestRuntimeClasspath")
    log = ("a/gradle.lockfile", "ch.qos.logback:logback-core", "ktlint")
    old = {g: "33.6.0-jre", app: "31.1-android", unit: "33.4.8-jre", log: "1.3.16"}
    jspec = ("a/gradle.lockfile", "org.jspecify:jspecify", "checkstyle")
    good = {**old, g: "33.7.2-jre", log: "1.5.34", jspec: "1.0.1"}
    assert compare(old, good) == {"expected_changes": 3, "actual_changes": 3, "violations": []}
    assert compare(old, {k: v for k, v in good.items() if k != jspec})["violations"]
    assert compare(old, {**good, (*jspec[:2], "releaseRuntimeClasspath"): "1.0.1"})["violations"]
    assert compare(old, old)["violations"]
    assert compare(old, {**good, app: "33.7.2-android"})["violations"]
    assert compare(old, {**good, unit: "33.7.2-jre"})["violations"]
    assert compare(old, {**good, g: "33.7.2-android"})["violations"]
    assert compare(old, {k: v for k, v in good.items() if k != log})["violations"]
    assert compare(old, {**good, ("a", "unrelated:dep", "checkstyle"): "1"})["violations"]

def override():
    lines = ["    // C06-R6B1: scoped logging and Guava host-tool alignment.",
             "    configurations.configureEach {", "        val hostConfig = name.lowercase(java.util.Locale.ROOT)",
             "        resolutionStrategy.eachDependency {", "            when {"]
    for coordinate, (_, target, kind) in sorted(RULES.items()):
        group, artifact = coordinate.split(":")
        guard = ('hostConfig == "ktlint"' if kind == "ktlint" else
                 '(hostConfig in setOf("androidlinttool", "checkstyle") || '
                 'hostConfig.startsWith("unified-test-platform-") || '
                 'hostConfig.startsWith("_agp_internal_") || hostConfig.startsWith("ksp"))')
        lines += [f'                {guard} &&',
                  f'                    requested.group == "{group}" && requested.name == "{artifact}" -> {{',
                  f'                    useVersion("{target}")',
                  '                    because("C06-R6B1 host-tool security candidate")',
                  '                }']
    return "\n".join(lines + ["            }", "        }", "    }", "", ""])

RESOLVER = """    tasks.register("resolveC06R6B1HostLocks") {
        doLast {
            val selectedFile = rootProject.file(System.getenv("C06_R6B1_SELECTION") ?: error("Missing selection file"))
            val selected = selectedFile.readLines().map { it.split("|", limit = 2) }
                .filter { it[0] == project.path }.map { it[1] }.distinct().sorted()
            if (selected.isNotEmpty()) {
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
                        throw GradleException("C06-R6B1 unresolved dependencies in " +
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
        selected = direct_changes(before)
        if not selected or {k[1] for k in selected} != set(RULES):
            raise SystemExit("Incomplete host-tool baseline")
        (d / "baseline.json").write_text(json.dumps([[*k, v] for k, v in sorted(before.items())]))
        (d / "coordinates.txt").write_text(",".join(sorted({k[1] for k in selected})))
        projects = {(":" + str(Path(k[0]).parent).replace("/", ":") if "/" in k[0] else ":", k[2])
                    for k in selected}
        (d / "selection.txt").write_text("\n".join(f"{project}|{config}" for project, config in sorted(projects)) + "\n")
        source = build.read_text()
        if source.count(ANCHOR) != 1 or "resolveC06R6B1HostLocks" in source:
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
