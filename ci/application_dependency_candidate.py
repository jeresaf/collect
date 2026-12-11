#!/usr/bin/env python3
"""Generate a fail-closed C06-R7 upgrade policy from the audited lock baseline."""
import argparse
import base64
import re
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
RESOLVER = """    // Qualification only: validate the full seeded graph against strict locking.
    if (c06R7Targets.isNotEmpty()) {
        dependencyLocking {
            lockMode.set(org.gradle.api.artifacts.dsl.LockMode.STRICT)
        }
    }
    tasks.register("resolveC06R7ApplicationLocks") {
        doLast {
            var failures = 0
            c06R7Targets.keys.sorted().forEach { configName ->
                try {
                    val config = configurations.getByName(configName)
                    check(config.isCanBeResolved) { "Non-resolvable configuration: $configName" }
                    val unresolved = config.incoming.resolutionResult.allDependencies
                        .filterIsInstance<org.gradle.api.artifacts.result.UnresolvedDependencyResult>()
                    check(unresolved.isEmpty()) {
                        unresolved.joinToString("\\n") {
                            generateSequence<Throwable>(it.failure) { cause -> cause.cause }
                                .joinToString(" -> ") { cause -> cause.message ?: cause.javaClass.name }
                        }
                    }
                    println("C06_R7_GRAPH|PASS|$c06R7Module|$configName|")
                } catch (failure: Exception) {
                    failures++
                    val message = generateSequence<Throwable>(failure) { it.cause }
                        .joinToString("\\n") { it.message ?: it.javaClass.name }
                    val encoded = java.util.Base64.getEncoder()
                        .encodeToString(message.toByteArray(Charsets.UTF_8))
                    println("C06_R7_GRAPH|FAIL|$c06R7Module|$configName|$encoded")
                }
            }
            check(failures == 0) { "${project.path}: $failures strict graph failures; inspect retained diagnostic report" }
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


RECONCILIATION = Path("config/c06-r7-transitive-reconciliation.tsv")
RECONCILIATION_COUNTS = {
    ("remove", "org.checkerframework:checker-qual", "3.43.0"): 418,
    ("remove", "com.google.code.findbugs:jsr305", "3.0.2"): 407,
    ("add", "org.jspecify:jspecify", "1.0.1"): 560,
    ("remove", "org.checkerframework:checker-qual", "3.33.0"): 163,
    ("remove", "org.checkerframework:checker-qual", "3.12.0"): 67,
    ("remove", "org.checkerframework:checker-qual", "3.41.0"): 3,
}


def reconcile(before, direct, rows, required_counts):
    """Accept only exact reviewed preimages in the directly targeted configurations."""
    changes = dict(direct)
    direct_configs = {(m, c) for m, _, c in direct}
    counts = collections.Counter()
    for line in rows:
        if not line or line.startswith("#"):
            continue
        module, config, operation, component, version = line.split("\t")
        key = (module, component, config)
        rule = (operation, component, version)
        if rule not in required_counts or (module, config) not in direct_configs or key in changes:
            raise ValueError(f"Unexpected or duplicate reconciliation: {line}")
        if operation == "remove" and before.get(key) == version:
            changes[key] = None
        elif operation == "add" and key not in before:
            changes[key] = version
        else:
            raise ValueError(f"Reconciliation preimage mismatch: {line}")
        counts[rule] += 1
    if dict(counts) != required_counts:
        raise ValueError(f"Reconciliation counts differ: {counts}")
    return changes


def approved_changes(before):
    direct = targets(before)
    if len(direct) != 1942 or len({(m, c) for m, _, c in direct}) != 899:
        raise ValueError("Audited baseline scope changed")
    result = reconcile(before, direct, RECONCILIATION.read_text().splitlines(), RECONCILIATION_COUNTS)
    if len(result) != 3560:
        raise ValueError("Unexpected total approved changes")
    return result


def apply_changes(before, expected):
    wanted = dict(before)
    for key, value in expected.items():
        if value is None:
            del wanted[key]
        else:
            wanted[key] = value
    return wanted


def seed_locks(root, before, expected):
    """Rewrite only approved entries, including explicitly reviewed additions/removals."""
    if inventory(root) != before:
        raise ValueError("Lock seed baseline mismatch")
    wanted = apply_changes(before, expected)
    for module in sorted({k[0] for k in expected}):
        path = root / module
        lines = path.read_text().splitlines()
        grouped = collections.defaultdict(set)
        headers = [line for line in lines if not line or line.startswith("#")]
        empty = [line for line in lines if line.startswith("empty=")]
        for (m, component, config), version in wanted.items():
            if m == module:
                grouped[(component, version)].add(config)
        body = [f"{component}:{version}=" + ",".join(sorted(configs))
                for (component, version), configs in sorted(grouped.items())]
        path.write_text("\n".join(headers + body + empty) + "\n")
    if inventory(root) != wanted:
        raise SystemExit("Candidate seed does not match exact approved lock entries")


def compare(before, after, expected=None):
    expected = targets(before) if expected is None else expected
    changes = {k for k in before.keys() | after.keys() if before.get(k) != after.get(k)}
    rows = [{"lockfile": k[0], "component": k[1], "configuration": k[2],
             "scope": scope(k[2]), "old": before.get(k), "new": after.get(k),
             "expected": expected.get(k), "approved": k in expected}
            for k in sorted(changes | expected.keys())]
    violations = [r for r in rows if not r["approved"] or r["new"] != r["expected"]]
    return {"expected_changes": len(expected), "actual_changes": len(changes),
            "by_scope": dict(sorted(collections.Counter(scope(k[2]) for k in changes).items())),
            "by_coordinate": dict(sorted(collections.Counter(k[1] for k in changes).items())),
            "changes": rows, "violations": violations}


def graph_report(before, log):
    """Account for every targeted configuration, including missing or duplicate outcomes."""
    expected = {(m, c) for m, _, c in targets(before)}
    seen = {}
    duplicates = []
    malformed = []
    for line in log.splitlines():
        if not line.startswith("C06_R7_GRAPH|"):
            continue
        try:
            _, status, module, config, encoded = line.split("|", 4)
            key = (module, config)
            if status not in {"PASS", "FAIL"}:
                raise ValueError("Unknown outcome")
            message = base64.b64decode(encoded, validate=True).decode("utf-8")
            if (status == "PASS" and message) or (status == "FAIL" and not message):
                raise ValueError("Invalid diagnostic payload")
            if key in seen:
                duplicates.append(key)
            seen[key] = (status, message)
        except (ValueError, UnicodeError) as exc:
            malformed.append(str(exc))
    failures = [{"lockfile": m, "configuration": c, "diagnostic": message}
                for (m, c), (status, message) in sorted(seen.items()) if status == "FAIL"]
    mismatches = collections.Counter()
    for row in failures:
        for kind, coordinate in set(re.findall(
                r"(Did not resolve|Resolved) '([^']+)'", row["diagnostic"])):
            mismatches[(kind, coordinate)] += 1
    return {
        "expected_configurations": len(expected),
        "observed_configurations": len(seen),
        "passed": sum(status == "PASS" for status, _ in seen.values()),
        "failed": len(failures),
        "missing": sorted(expected - seen.keys()),
        "unexpected": sorted(seen.keys() - expected),
        "duplicates": sorted(duplicates),
        "malformed": malformed,
        "lock_mismatches": [{"kind": k, "coordinate": c, "configurations": n}
                            for (k, c), n in sorted(mismatches.items())],
        "failures": failures,
    }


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
    import tempfile
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        (root / "app").mkdir()
        lock = root / "app/gradle.lockfile"
        lock.write_text("# retained header\ncom.google.guava:guava:31.1-android=debugCompileClasspath,releaseRuntimeClasspath\ncom.google.guava:guava:33.7.2-android=debugRuntimeClasspath\nother:dependency:1=releaseRuntimeClasspath\nempty=other\n")
        original = inventory(root)
        expected = targets(original)
        seed_locks(root, original, expected)
        assert inventory(root) == {**original, **expected}
        assert "33.7.2-android=debugCompileClasspath,debugRuntimeClasspath,releaseRuntimeClasspath" in lock.read_text()
        assert lock.read_text().endswith("empty=other\n")
    failure = base64.b64encode(b"Did not resolve 'example:old:1'").decode()
    report = graph_report(before,
                          f"C06_R7_GRAPH|FAIL|{a[0]}|{a[2]}|{failure}\n"
                          f"C06_R7_GRAPH|PASS|{j[0]}|{j[2]}|")
    assert report["expected_configurations"] == 2 and report["failed"] == 1
    assert not report["missing"] and not report["duplicates"]
    assert report["lock_mismatches"][0]["coordinate"] == "example:old:1"
    assert graph_report(before, "")["missing"]
    old_annotation = (a[0], "org.checkerframework:checker-qual", a[2])
    new_annotation = (a[0], "org.jspecify:jspecify", a[2])
    annotated = {**before, old_annotation: "3.43.0"}
    test_rows = [
        "\t".join((a[0], a[2], "remove", old_annotation[1], "3.43.0")),
        "\t".join((a[0], a[2], "add", new_annotation[1], "1.0.1")),
    ]
    test_counts = {("remove", old_annotation[1], "3.43.0"): 1,
                   ("add", new_annotation[1], "1.0.1"): 1}
    approved = reconcile(annotated, targets(annotated), test_rows, test_counts)
    changed = apply_changes(annotated, approved)
    assert old_annotation not in changed and changed[new_annotation] == "1.0.1"
    assert not compare(annotated, changed, approved)["violations"]
    assert compare(annotated, {**changed, old_annotation: "3.43.0"}, approved)["violations"]
    assert compare(annotated, {k: v for k, v in changed.items() if k != other}, approved)["violations"]
    for bad_rows in (test_rows + test_rows[:1], test_rows[:1],
                     [test_rows[0].replace("3.43.0", "3.12.0"), test_rows[1]]):
        try:
            reconcile(annotated, targets(annotated), bad_rows, test_counts)
        except ValueError:
            pass
        else:
            raise AssertionError("Invalid reconciliation accepted")
    print("C06-R7 policy, lock-seed, graph-report and reconciliation self-tests passed")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("mode", choices=["prepare", "seed", "report", "verify", "self-test"])
    p.add_argument("--evidence", type=Path)
    p.add_argument("--log", type=Path)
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
        approved = approved_changes(before)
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
        print(f"Selected {len(expected)} direct upgrades plus {len(approved) - len(expected)} reviewed transitive adjustments")
    elif args.mode == "report":
        if args.log is None:
            p.error("--log required for graph report")
        before = {tuple(r[:3]): r[3] for r in json.loads((d / "baseline.json").read_text())}
        result = graph_report(before, args.log.read_text())
        (d / "graph-report.json").write_text(json.dumps(result, indent=2))
        print(json.dumps({k: v for k, v in result.items() if k != "failures"}, indent=2))
        if any(result[k] for k in ("failed", "missing", "unexpected", "duplicates", "malformed")):
            raise SystemExit("Strict graph qualification incomplete or failed")
    elif args.mode == "seed":
        before = {tuple(r[:3]): r[3] for r in json.loads((d / "baseline.json").read_text())}
        seed_locks(Path("."), before, approved_changes(before))
        print("Exact candidate lock seed validated; strict Gradle resolution still required")
    else:
        before = {tuple(r[:3]): r[3] for r in json.loads((d / "baseline.json").read_text())}
        result = compare(before, inventory(Path(".")), approved_changes(before))
        (d / "comparison.json").write_text(json.dumps(result, indent=2))
        print(json.dumps({k: v for k, v in result.items() if k not in {"changes", "violations"}}, indent=2))
        print(f"Scope violations: {len(result['violations'])}")
        if not result["expected_changes"] or result["violations"]:
            print(json.dumps(result["violations"][:30], indent=2))
            raise SystemExit("Candidate requires graph review; no unexpected changes accepted")
        build.write_text((d / "candidate-build.gradle.kts").read_text())


if __name__ == "__main__":
    main()
