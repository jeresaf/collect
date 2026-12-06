#!/usr/bin/env bash
# Warm dependency files only. Per-profile CA, APKs, databases and test state
# are never shared. Keep failure handling restricted to dependency acquisition.
set -euo pipefail
chmod +x gradlew
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT

build() {
  local attempt status
  for attempt in 1 2 3; do
    if ./gradlew "$@" --no-daemon --stacktrace > "$temp/build.log" 2>&1; then
      echo "Dependency preparation build passed"
      return 0
    else
      status=$?
    fi
    if [[ "$attempt" == 3 ]] ||
       ! grep -Eq 'Received status code 429 from server|HTTP Status: 429|429 Too Many Requests' "$temp/build.log" ||
       ! grep -Eq 'Could not (GET|HEAD|resolve|get resource)' "$temp/build.log"; then
      echo "::error::Dependency preparation failed (attempt $attempt, exit $status)"
      if grep -Eq 'Received status code 429 from server|HTTP Status: 429|429 Too Many Requests' "$temp/build.log"; then
        echo "Gradle diagnostic: HTTP 429 observed"
      fi
      if grep -Eq 'Could not (GET|HEAD|resolve|get resource)' "$temp/build.log"; then
        echo "Gradle diagnostic: dependency resolution failure observed"
      fi
      return "$status"
    fi
    echo "Dependency acquisition throttled; retrying preparation (attempt $attempt)"
    sleep "$((attempt * 60))"
  done
}
build :collect_app:assembleDebug :collect_app:assembleDebugAndroidTest
build :collect_app:assembleDebug -PCOLLECT_PROTECTED_BOUND_SUBMISSIONS=true
build :collect_app:assembleDebug -PCOLLECT_PROTECTED_BOUND_SUBMISSIONS=true -PCOLLECT_PROTECTED_AMENDMENTS=true

# assembleDebugAndroidTest does not resolve the host-side Unified Test Platform
# runtime. Warm its actual locked configurations without starting an emulator.
cat > "$temp/utp.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':collect_app')
    app.tasks.register('resolveU08ConnectedHostRuntime') {
        doLast {
            def names = new TreeSet<String>()
            app.file('gradle.lockfile').eachLine { line ->
                if (line.contains('=')) {
                    line.substring(line.indexOf('=') + 1).split(',').each { name ->
                        if (name.startsWith('unified-test-platform-')) names.add(name)
                    }
                }
            }
            if (!names.contains('unified-test-platform-android-test-plugin-host-additional-test-output')) {
                throw new GradleException('Expected locked connected host runtime missing')
            }
            names.each { name ->
                def configuration = app.configurations.getByName(name)
                if (!configuration.canBeResolved) {
                    throw new GradleException('Locked connected host runtime is not resolvable: ' + name)
                }
                configuration.resolve()
            }
            println('Prepared locked connected host configurations: ' + names.size())
        }
    }
}
GRADLE
build -I "$temp/utp.gradle" :collect_app:resolveU08ConnectedHostRuntime
