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
