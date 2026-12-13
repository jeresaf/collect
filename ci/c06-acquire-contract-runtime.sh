#!/usr/bin/env bash
# Acquire only the unchanged locked Robolectric runtime; no test retries.
# Keep repository selection restricted to the observed throttled coordinate.
set -euo pipefail
evidence="${1:?evidence directory required}"
mkdir -p "$evidence"
mapfile -t versions < <(sed -n 's/^org\.robolectric:nativeruntime-dist-compat:\([^=]*\)=.*debugUnitTestRuntimeClasspath.*$/\1/p' collect_app/gradle.lockfile)
[[ "${#versions[@]}" == 1 && "${versions[0]}" =~ ^[0-9]+(\.[0-9]+)+$ ]] || {
  echo "Missing or ambiguous locked Robolectric runtime" >&2; exit 1;
}
export C06_ROBOLECTRIC_VERSION="${versions[0]}"
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
cp build.gradle.kts "$temp/original.gradle.kts"
cat > "$temp/preflight.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':collect_app')
    app.tasks.register('resolveC06ContractRuntime') {
        doLast {
            def version = System.getenv('C06_ROBOLECTRIC_VERSION')
            def artifact = app.dependencies.create("org.robolectric:nativeruntime-dist-compat:${version}@jar")
            def prefetch = app.configurations.detachedConfiguration(artifact)
            prefetch.transitive = false
            def files = prefetch.resolve()
            if (files.size() != 1 || !files.first().isFile() || files.first().length() == 0) {
                throw new GradleException('Locked runtime acquisition incomplete')
            }
        }
    }
}
GRADLE
endpoints=(https://repo.maven.apache.org/maven2/ https://repo1.maven.org/maven2/ https://maven-central.storage-download.googleapis.com/maven2/)
chmod +x gradlew
for index in "${!endpoints[@]}"; do
  attempt=$((index + 1))
  cp "$temp/original.gradle.kts" build.gradle.kts
  # Exclusive repository selection ensures this one coordinate uses the same
  # endpoint during the preflight and subsequent real regression tasks.
  C06_CENTRAL_ENDPOINT="${endpoints[index]}" python3 - <<'PY'
import os
from pathlib import Path
p = Path("build.gradle.kts")
s = p.read_text()
anchor = '    repositories {\n'
start = s.index('allprojects {')
offset = s.index(anchor, start) + len(anchor)
endpoint = os.environ["C06_CENTRAL_ENDPOINT"]
repo = f'''        exclusiveContent {{
            forRepository {{ maven {{ url = uri("{endpoint}") }} }}
            filter {{ includeModule("org.robolectric", "nativeruntime-dist-compat") }}
        }}
'''
p.write_text(s[:offset] + repo + s[offset:])
PY
  log="$evidence/robolectric-$attempt.log"
  status=0
  ./gradlew -I "$temp/preflight.gradle" :collect_app:resolveC06ContractRuntime --no-daemon --stacktrace > "$log" 2>&1 || status=$?
  if [[ "$status" == 0 ]]; then
    echo "Locked runtime acquisition passed on endpoint $attempt"
    exit 0
  fi
  if [[ "$attempt" == "${#endpoints[@]}" ]] ||
     ! grep -Eq 'Received status code 429 from server|HTTP Status: 429|429 Too Many Requests' "$log" ||
     ! grep -Eq 'Could not (GET|HEAD|resolve|get resource)' "$log"; then
    echo "::error::Locked runtime acquisition failed; inspect retained log"
    exit "$status"
  fi
  echo "Maven Central throttled; trying next official endpoint"
  sleep "$((attempt * 30))"
done
