#!/usr/bin/env python3
"""Generate a fail-closed C06-R7 upgrade policy from the audited lock baseline."""
import argparse
import collections
import json
from pathlib import Path
from gradle_dependency_scope import inventory, scope

POLICY = Path("config/c06-r7-targets.tsv")
GUAVA = "com.google.guava:guava"
FAILURE = "com.google.guava:failureaccess"
RULES = {
    GUAVA: {
        **{v + "-android": "33.7.2-android" for v in ("31.1", "32.0.1", "33.0.0", "33.3.1")},
        **{v + "-jre": "33.7.2-jre" for v in ("32.0.1", "33.3.1", "33.4.8", "33.6.0")},
    },
    **{f"org.bouncycastle:{a}": {"1.81": "1.86", "1.79": "1.86"}
       for a in ("bcprov-jdk18on", "bcpkix-jdk18on", "bcutil-jdk18on")},
    "junit:junit": {"4.12": "4.13.2"},
    "org.jsoup:jsoup": {"1.12.2": "1.23.2", "1.22.2": "1.23.2"},
    **{a: {"3.1.1": "3.1.7"} for a in (
        "tools.jackson.core:jackson-core", "tools.jackson.core:jackson-databind",
        "tools.jackson.dataformat:jackson-dataformat-yaml", "tools.jackson:jackson-bom",
    )},
    "org.json:json": {"20260522": "20260719"},
}
REQUIRED = {GUAVA, "org.bouncycastle:bcprov-jdk18on", "junit:junit",
            "org.jsoup:jsoup", "tools.jackson.core:jackson-core",
            "tools.jackson.core:jackson-databind", "org.json:json"}
ANCHOR = "allprojects {\n"
OVERRIDE = """    // C06-R7: explicit audited module/configuration dependency targets.
    val c06R7Module = project.file("gradle.lockfile").relativeTo(rootDir).invariantSeparatorsPath
    val c06R7Targets = rootProject.file("config/c06-r7-targets.tsv").readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .map { it.split("\\t") }
        .filter { it[0] == c06R7Module }
        .groupBy({ it[1] }, { it[2] to it[3] })
        .mapValues { (_, entries) -> entries.toMap() }
    configurations.configureEach {
        val targets = c06R7Targets[name].orEmpty()
        if (targets.isNotEmpty()) {
            resolutionStrategy.eachDependency {
                targets["${requested.group}:${requested.name}"]?.let {
                    useVersion(it)
                    because("C06-R7 audited application security candidate")
                }
            }
        }
    }

"""
RESOLVER = """    tasks.register("resolveC06R7ApplicationLocks") {
        doLast {
            c06R7Targets.keys.sorted().forEach { configName ->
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

"""


def targets(before):
    result = {}
    for key, version in before.items():
        target = RULES.get(key[1], {}).get(version)
        if target:
            result[key] = target
    # Guava's companion must stay aligned only in the affected configurations.
    for module, component, config in list(result):
        if component == GUAVA:
            key = (module, FAILURE, config)
            if before.get(key) in {"1.0.1", "1.0.2"}:
                result[key] = "1.0.3"
    return result


def compare(before, after):
    expected = targets(before)
    changes = {k for k in before.keys() | after.keys() if before.get(k) != after.get(k)}
    rows = [{"lockfile": k[0], "component": k[1], "configuration": k[2],
             "scope": scope(k[2]), "old": before.get(k), "new": after.get(k),
             "expected": expected.get(k)} for k in sorted(changes | expected.keys())]
    violations = [r for r in rows if r["expected"] is None or r["new"] != r["expected"]]
    return {"expected_changes": len(expected), "actual_changes": len(changes),
            "by_scope": dict(sorted(collections.Counter(scope(k[2]) for k in changes).items())),
            "by_coordinate": dict(sorted(collections.Counter(k[1] for k in changes).items())),
            "changes": rows, "violations": violations}


def self_test():
    a = ("app/gradle.lockfile", GUAVA, "releaseRuntimeClasspath")
    j = ("app/gradle.lockfile", GUAVA, "debugUnitTestRuntimeClasspath")
    f = (a[0], FAILURE, a[2])
    other = ("app/gradle.lockfile", "other:dependency", a[2])
    before = {a: "31.1-android", j: "33.6.0-jre", f: "1.0.1", other: "1"}
    good = {**before, a: "33.7.2-android", j: "33.7.2-jre", f: "1.0.3"}
    assert not compare(before, good)["violations"]
    assert compare(before, before)["violations"]
    assert compare(before, {**good, j: "33.7.2-android"})["violations"]
    assert compare(before, {**good, other: "2"})["violations"]
    assert compare(before, {**good, ("app/gradle.lockfile", "new:dep", a[2]): "1"})["violations"]
    assert compare(before, {k: v for k, v in good.items() if k != a})["violations"]
    assert not targets({f: "1.0.1"})
    assert not targets({a: "33.7.2-android"})
    print("C06-R7 policy self-tests passed")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("mode", choices=["prepare", "verify", "self-test"])
    p.add_argument("--evidence", type=Path)
    args = p.parse_args()
    self_test()
    if args.mode == "self-test":
        return
    if args.evidence is None:
        p.error("--evidence required")
    d = args.evidence
    d.mkdir(parents=True, exist_ok=True)
    build = Path("build.gradle.kts")
    if args.mode == "prepare":
        before = inventory(Path("."))
        expected = targets(before)
        if not REQUIRED.issubset({k[1] for k in expected}):
            raise SystemExit("Missing audited application dependency")
        (d / "baseline.json").write_text(json.dumps([[*k, v] for k, v in sorted(before.items())]))
        (d / "coordinates.txt").write_text(",".join(sorted({k[1] for k in expected})))
        if POLICY.exists():
            raise SystemExit("Candidate policy already exists")
        POLICY.write_text("# lockfile\\tconfiguration\\tcoordinate\\tversion\n" +
                          "".join("\t".join((m, c, a, v)) + "\n"
                                  for (m, a, c), v in sorted(expected.items())))
        source = build.read_text()
        if source.count(ANCHOR) != 1 or "c06R7Targets" in source:
            raise SystemExit("Unexpected build script")
        (d / "candidate-build.gradle.kts").write_text(source.replace(ANCHOR, ANCHOR + OVERRIDE))
        build.write_text(source.replace(ANCHOR, ANCHOR + OVERRIDE + RESOLVER))
        catalog = Path("gradle/libs.versions.toml")
        s = catalog.read_text()
        for old, new in [
            ('json = { module = "org.json:json", version = "20260522" }',
             'json = { module = "org.json:json", version = "20260719" }'),
            ('jsoup = { group = "org.jsoup", name = "jsoup", version = "1.22.2" }',
             'jsoup = { group = "org.jsoup", name = "jsoup", version = "1.23.2" }'),
        ]:
            if s.count(old) != 1:
                raise SystemExit("Unexpected version catalog")
            s = s.replace(old, new)
        catalog.write_text(s)
        print(f"Selected {len(expected)} configuration-level upgrades")
    else:
        before = {tuple(r[:3]): r[3] for r in json.loads((d / "baseline.json").read_text())}
        result = compare(before, inventory(Path(".")))
        (d / "comparison.json").write_text(json.dumps(result, indent=2))
        print(json.dumps({k: v for k, v in result.items() if k not in {"changes", "violations"}}, indent=2))
        print(f"Scope violations: {len(result['violations'])}")
        if not result["expected_changes"] or result["violations"]:
            print(json.dumps(result["violations"][:30], indent=2))
            raise SystemExit("Candidate requires graph review; no unexpected changes accepted")
        build.write_text((d / "candidate-build.gradle.kts").read_text())


if __name__ == "__main__":
    main()
