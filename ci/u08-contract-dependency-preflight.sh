#!/usr/bin/env bash
# Warm the cache for a known throttled runtime jar before executing contract tests.
# Retry dependency acquisition only, never assertions or instrumentation.
set -euo pipefail

temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
# Prefetch only the external artifact observed failing with HTTP 429.
# Read its version from the application's existing dependency lock.
mapfile -t versions < <(sed -n 's/^org\.robolectric:nativeruntime-dist-compat:\([^=]*\)=.*debugUnitTestRuntimeClasspath.*$/\1/p' collect_app/gradle.lockfile)
if [[ "${#versions[@]}" != 1 ]] || [[ ! "${versions[0]}" =~ ^[0-9]+(\.[0-9]+)+$ ]]; then
    echo "::warning::Optional Robolectric prefetch unavailable; running normal contract tests"
    exit 0
fi
export U08_ROBOLECTRIC_RUNTIME_VERSION="${versions[0]}"
cat > "$temp/preflight.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':collect_app')
    app.tasks.register('resolveU08ContractRuntime') {
        doLast {
            def version = System.getenv('U08_ROBOLECTRIC_RUNTIME_VERSION')
            def artifact = app.dependencies.create("org.robolectric:nativeruntime-dist-compat:${version}@jar")
            def prefetch = app.configurations.detachedConfiguration(artifact)
            prefetch.transitive = false
            prefetch.resolve()
        }
    }
}
GRADLE

chmod +x gradlew
for attempt in 1 2 3; do
    if ./gradlew -I "$temp/preflight.gradle" :collect_app:resolveU08ContractRuntime \
            --no-daemon --stacktrace > "$temp/gradle.log" 2>&1; then
        echo "Contract runtime dependency acquisition passed"
        exit 0
    else
        status=$?
    fi
    if [[ "$attempt" == 3 ]] ||
        ! grep -Eq 'Received status code 429 from server|HTTP Status: 429|429 Too Many Requests' "$temp/gradle.log" ||
        ! grep -Eq 'Could not (GET|HEAD|resolve|get resource)' "$temp/gradle.log"; then
        echo "::warning::Optional contract prefetch failed (attempt $attempt, exit $status)"
        if grep -Eq 'Received status code 429 from server|HTTP Status: 429|429 Too Many Requests' "$temp/gradle.log"; then
            echo "Gradle diagnostic: HTTP 429 observed"
        fi
        if grep -Eq 'Could not (GET|HEAD|resolve|get resource)' "$temp/gradle.log"; then
            echo "Gradle diagnostic: dependency resolution failure observed"
        fi
        # The real Gradle test tasks remain mandatory and authoritative.
        exit 0
    fi
    echo "Contract dependency acquisition throttled; retrying preflight (attempt $attempt)"
    sleep "$((attempt * 30))"
done
