#!/usr/bin/env bash
# Resolve the unit test runtime jars via Gradle before executing contract tests.
# Retry dependency acquisition only, never assertions or instrumentation.
set -euo pipefail

temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
cat > "$temp/preflight.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':collect_app')
    app.tasks.register('resolveU08ContractRuntime') {
        doLast {
            app.configurations.getByName('debugUnitTestRuntimeClasspath').resolve()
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
        echo "::error::Contract dependency preflight failed (attempt $attempt, exit $status)"
        if grep -Eq 'Received status code 429 from server|HTTP Status: 429|429 Too Many Requests' "$temp/gradle.log"; then
            echo "Gradle diagnostic: HTTP 429 observed"
        fi
        if grep -Eq 'Could not (GET|HEAD|resolve|get resource)' "$temp/gradle.log"; then
            echo "Gradle diagnostic: dependency resolution failure observed"
        fi
        exit "$status"
    fi
    echo "Contract dependency acquisition throttled; retrying preflight (attempt $attempt)"
    sleep "$((attempt * 30))"
done
