#!/usr/bin/env bash
# U06-T04C-02B process-boundary test; invoked inside the API 35 emulator job.
# Uses two separate AndroidJUnitRunner processes, no APK reinstall between them.
set -euo pipefail
APP_ID=org.jeresaf.datacollector.android
CLASS=org.odk.collect.android.recordwork.ConnectedRestartDraftBoundaryTest

# This script only provisions disposable CI emulators. Keep the screen awake
# throughout long builds and prevent launching instrumentation during a
# transient keyguard/window transition. Never bypass an Espresso assertion.
if [[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" != 1 ]]; then
  echo "::error::Connected CI requires an emulator"
  exit 1
fi
adb shell svc power stayon true
adb shell settings put system screen_off_timeout 2147483647

prepare_ui_device() {
  local attempt power windows
  adb shell input keyevent KEYCODE_WAKEUP
  adb shell wm dismiss-keyguard
  # Return to the real launcher before ActivityScenario starts the app.
  adb shell input keyevent KEYCODE_HOME
  for attempt in $(seq 1 30); do
    power="$(adb shell dumpsys power)"
    windows="$(adb shell dumpsys window)"
    if grep -Eq 'mWakefulness=Awake([[:space:]]|$)' <<<"$power" &&
       grep -Eq 'mCurrentFocus=Window\{' <<<"$windows"; then
      echo "U06_DEVICE_READY: awake, focused window present"
      return 0
    fi
    sleep 1
  done
  echo "::error::Emulator did not reach an awake focused state"
  return 1
}

# Distinguish host-side backend/TLS availability from emulator network
# and UI failures. No response body, credentials or raw logcat is exported.
host_health() {
  local phase="$1" attempt
  for attempt in $(seq 1 15); do
    if curl --fail --silent --show-error --connect-timeout 2 --max-time 5 \
      --cacert /tmp/u06-t04a-tls/ca.crt --resolve localhost:8443:127.0.0.1 \
      https://localhost:8443/actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
      echo "U06_HOST_HEALTH phase=${phase} state=UP"
      return 0
    fi
    sleep 2
  done
  echo "::error::U06_HOST_HEALTH phase=${phase} state=UNAVAILABLE"
  return 1
}

# An error diagnosis must never replace the original exit status or retry
# stateful instrumentation. This is a read-only host-side probe.
diagnose_exit() {
  local status="$?"
  if [[ "$status" != 0 ]]; then
    if curl --fail --silent --connect-timeout 2 --max-time 5 \
      --cacert /tmp/u06-t04a-tls/ca.crt --resolve localhost:8443:127.0.0.1 \
      https://localhost:8443/actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
      echo "U06_FAILURE_HOST_HEALTH state=UP"
    else
      echo "U06_FAILURE_HOST_HEALTH state=UNAVAILABLE"
    fi
    if [[ "$(docker inspect -f '{{.State.Running}}' u06-t04a-tls 2>/dev/null || true)" == true ]]; then
      echo "U06_FAILURE_TLS_CONTAINER state=RUNNING"
    else
      echo "U06_FAILURE_TLS_CONTAINER state=UNAVAILABLE"
    fi
    # The bridge's private Maven log is never retained or printed. Emit only
    # fixed stage labels and sanitized exception class/source line diagnostic.
    local native_log=/tmp/u06-native-completion-bridge/backend.log
    if [[ -s "$native_log" ]]; then
      grep -E '^U06_NATIVE_BACKEND_PHASE (START|FIXTURE_READY|PROPOSAL_VERIFIED|BOUND|DEVICE_RECOVERED)$' "$native_log" || true
      grep -E '^U06_NATIVE_BACKEND_FAILURE kind=[A-Za-z0-9_]{1,64} line=-?[0-9]+$' "$native_log" | sort -u || true
    fi
  fi
  return "$status"
}
trap diagnose_exit EXIT

# Acquire and compile before executing any stateful instrumentation. Retry
# only recognized dependency-download throttling, never test failures.
build_with_rate_limit_retry() {
  local log="$1"
  shift
  local attempt status
  for attempt in 1 2 3; do
    if ./gradlew "$@" --no-daemon --stacktrace >"$log" 2>&1; then
      return 0
    else
      status=$?
    fi
    if [[ "$attempt" == 3 ]] ||
       ! grep -Eq 'Received status code 429 from server|HTTP Status: 429|429 Too Many Requests' "$log" ||
       ! grep -Eq 'Could not (GET|HEAD|resolve|get resource)' "$log"; then
      echo "::error::Gradle build failed (attempt $attempt, exit $status)"
      if grep -Eq 'Received status code 429 from server|HTTP Status: 429|429 Too Many Requests' "$log"; then
        echo "Gradle diagnostic: HTTP 429 observed"
      fi
      # Report fixed classifications without exposing repository URLs or credentials.
      if grep -Eq 'Could not (GET|HEAD|resolve|get resource)' "$log"; then
        echo "Gradle diagnostic: dependency resolution failure observed"
      fi
      if grep -Eq '^BUILD FAILED' "$log"; then
        echo "Gradle diagnostic: build failure marker observed"
      fi
      return "$status"
    fi
    echo "Dependency acquisition throttled; retrying build only (attempt $attempt)"
    sleep "$((attempt * 30))"
  done
}

# Install both APKs before the read-only network readiness check. No
# stateful instrumentation has executed at this point.
build_with_rate_limit_retry /tmp/u06-initial-build.log \
  :collect_app:installDebug :collect_app:installDebugAndroidTest

# Discover the actual installed instrumentation component.
instrumentation="$(adb shell pm list instrumentation | tr -d '\r' |
  sed -n "s/^instrumentation:\([^ ]*\) (target=${APP_ID})$/\1/p" | head -n1)"
if [[ -z "$instrumentation" ]]; then
  echo "::error::Expected app instrumentation was not installed"
  exit 1
fi

# Host curl alone is insufficient: a healthy nginx/backend may still be
# unreachable from the emulator's 10.0.2.2 gateway. Test the actual
# application process, TLS trust and IP SAN using the existing read-only
# health test. Do not export raw test output or retry a TLS/auth/assertion
# failure. A single guest-runtime reboot is allowed strictly before any
# stateful suite, and only for a classified connection refusal.
emulator_https_preflight() {
  local output status=0
  local health_method=org.odk.collect.android.recordwork.ConnectedBackendTlsSmokeTest#emulatorCallsRealBackendWithExplicitEphemeralCaAndDefaultHostnameVerification
  output="$(adb shell am instrument -w -e class "$health_method" "$instrumentation" 2>&1)" || status=$?
  if [[ "$status" == 0 ]] && grep -Eq '^OK \(1 test\)' <<<"$output" &&
     ! grep -Eq '^FAILURES|^INSTRUMENTATION_FAILED' <<<"$output"; then
    echo "U06_EMULATOR_HTTPS_PREFLIGHT state=UP"
    return 0
  fi
  if grep -Eq '^Tests run: 1,[[:space:]]*Failures: 1' <<<"$output" &&
     grep -Fq 'java.net.ConnectException: Failed to connect to /10.0.2.2:8443' <<<"$output"; then
    echo "U06_EMULATOR_HTTPS_PREFLIGHT state=CONNECT_REFUSED"
    return 42
  fi
  echo "::error::U06_EMULATOR_HTTPS_PREFLIGHT state=OTHER_FAILURE"
  return 1
}

host_health initial-instrumentation
if emulator_https_preflight; then
  :
else
  preflight_status=$?
  if [[ "$preflight_status" != 42 ]]; then
    exit "$preflight_status"
  fi
  # Confirm that the host side is still healthy; if not, do not classify
  # this as a guest-runtime issue. Never switch endpoints or weaken TLS.
  host_health before-emulator-network-recovery
  echo "U06_EMULATOR_NETWORK_RECOVERY: single pre-stateful reboot"
  adb reboot
  timeout 180 adb wait-for-device
  boot_ready=false
  for attempt in $(seq 1 120); do
    if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] &&
       adb shell cmd package path "$APP_ID" 2>/dev/null | grep -q '^package:'; then
      boot_ready=true
      break
    fi
    sleep 2
  done
  if [[ "$boot_ready" != true ]]; then
    echo "::error::Emulator did not recover after pre-stateful network reboot"
    exit 1
  fi
  adb shell svc power stayon true
  adb shell settings put system screen_off_timeout 2147483647
  prepare_ui_device
  host_health after-emulator-network-recovery
  emulator_https_preflight
fi

# ALL original tests still execute once; no live stateful test is retried.
./gradlew :collect_app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=org.odk.collect.android.recordwork.ConnectedBackendTlsSmokeTest,org.odk.collect.android.recordwork.ConnectedRecordDiscoveryTest,org.odk.collect.android.recordwork.ConnectedStaleWorkRecoveryTest,org.odk.collect.android.recordwork.ConnectedRecoveryUiDenialTest,org.odk.collect.android.recordwork.ExplicitMappingAuthorizationDeviceTest \
  --no-daemon --stacktrace

run_one() {
  local method="$1"
  local klass="${2:-$CLASS}"
  local output status=0
  output="$(adb shell am instrument -w -e class "${klass}#${method}" "$instrumentation" 2>&1)" || status=$?
  # Never dump test instrumentation output: it may contain private diagnostics.
  if [[ "$status" != 0 ]] || ! grep -Eq '^OK \(1 test\)' <<<"$output" || grep -Eq '^FAILURES|^INSTRUMENTATION_FAILED' <<<"$output"; then
    echo "::error::Android process-boundary phase ${method} did not pass (adb exit $status)"
    # Fixed diagnostic categories only; no assertion message, data, URI or logcat.
    grep -E '^INSTRUMENTATION_(STATUS_CODE|CODE): -?[0-9]+[[:space:]]*$' <<<"$output" | tr -d '\r' | sort -u || true
    grep -Eo 'java\.lang\.(AssertionError|IllegalStateException|IllegalArgumentException|SecurityException)|java\.io\.IOException|androidx\.test\.espresso\.(NoMatchingViewException|PerformException|AmbiguousViewMatcherException|AppNotIdleException|RootViewWithoutFocusException)|(ConnectedProtectedEditorRestartTest|ConnectedExplicitNewImagePinRestartTest)\.kt:[0-9]+' <<<"$output" | sort -u | head -20 || true
    # Emit only the fixed-format recovery diagnostic, not raw output.
    grep -Eo 'U06_RESTART_FAILURE phase=(CHECKPOINT|PERSISTED_PROJECT|PROJECT_RESTORE|ACTOR_SCOPE|BINDING|CIPHERTEXT|LIVE_READY|EDITOR_REOPEN|POSTCONDITIONS) kind=(AssertionError|PreparationException|ReadOnlyRecordException|IllegalStateException|IllegalArgumentException|IOException|SecurityException|OtherException)' <<<"$output" | sort -u || true
    grep -Eo 'U06_MULTIPART_FAILURE phase=(SETUP|DECRYPTED_FRAME|CAPTURE_SETUP|WRONG_DIGEST|SEND|RECEIPT|HEADERS|MULTIPART|REPLAY|REDIRECT|WRONG_RECEIPT|POSTCONDITIONS) kind=(AssertionError|IllegalArgumentException|IllegalStateException|IOException|OtherException) line=-?[0-9]+ origin=(ProtectedMultipartSubmission|ProtectedCommittedDraftStore|ProtectedFinalizedPackageFile|ProtectedSubmissionAdmission|ProtectedNativePackageBuilder|RecordWorkPreparationClient|RecordWorkReadOnlyClient|AndroidKeyStorePrivateDraftCipher|Unknown):-?[0-9]+' <<<"$output" | sort -u || true
    grep -Eo 'U06_NATIVE_POST_FAILURE phase=(SETUP|UNCONFIRMED_UI|CONFIRM_UI|POST|ACK|RECONCILE|RECONCILIATION_INSPECTION|COMPLETION_EVIDENCE|RECOVERED_RECEIPT|REPLAY|ORACLE) line=-?[0-9]+' <<<"$output" | sort -u || true
    grep -Eo 'U06_LOST_ACK_FAILURE phase=(SETUP|POST|REMOTE_COMMIT|ORACLE|UNCONFIRMED_UI|RECOVER|PRESERVE) line=-?[0-9]+' <<<"$output" | sort -u || true
    grep -Eo 'U08_BOUND_FAILURE kind=(AssertionError|IllegalArgumentException|IllegalStateException|IOException|SecurityException|OtherException) origin=[A-Za-z0-9_$]+:[A-Za-z0-9_$<>]+:-?[0-9]+ signal=(UNCLASSIFIED|U08_HTTP_STATUS [0-9]{3}|U08_RESPONSE_MEDIA_TYPE|U08_RESPONSE_CACHE_POLICY|U08_ATTEMPT_JSON_SHAPE|U08_STATUS_JSON_SHAPE)' <<<"$output" | sort -u || true
    grep -Eo 'U06_EXPLICIT_INGRESS_FAILURE phase=(FIXTURE|TLS|CONTINUE|PARTIAL|MARKER) kind=[A-Za-z0-9_]{1,64}' <<<"$output" | sort -u || true
    grep -Eo 'U06_NATIVE_DEVICE_FAILURE phase=(STAGE|FREEZE|DISPATCH|RECOVERY) kind=[A-Za-z0-9_]{1,64} line=-?[0-9]+ stage=(START|NATIVE_SCALAR|NATIVE_SERIALIZATION|DELIVERY_FRAME|CHECKPOINT|EDIT|INVENTORY)' <<<"$output" | sort -u || true
    exit 1
  fi
  echo "Android instrumentation phase ${method}: PASS"
}
if [[ -d completion-backend/backend ]]; then
  # The independent signed image vector must survive a real process boundary
  # before provisioning any live short-lived backend fixture. No real receipt
  # or upload is asserted by this historical metadata comparison.
  pin_class=org.odk.collect.android.recordwork.ConnectedExplicitNewImagePinRestartTest
  adb shell am force-stop "$APP_ID"
  run_one phaseOneRetainsExactEncryptedImageCompletionPin "$pin_class"
  adb shell run-as "$APP_ID" test -s no_backup/u06-explicit-new-image-pin-restart/restart.properties
  adb shell am force-stop "$APP_ID"
  run_one phaseTwoReconcilesHistoricalPinAfterForceStopWithoutWrites "$pin_class"
  adb shell run-as "$APP_ID" test ! -e no_backup/u06-explicit-new-image-pin-restart
  echo "U06_EXPLICIT_NEW_IMAGE_COMPLETION_PIN_PROCESS_RESTART_PASS"

  # Create the signed READY fixture only after the APKs have been installed.
  # Keep the original short grant lifetime; never mint a long-lived test grant.
  test "$(git -C completion-backend rev-parse HEAD)" = "$U08_BACKEND_SHA"
  d="${RUNNER_TEMP:?Missing runner temporary directory}/u06-completion-maven"
  test -f "$d/settings.xml"
  test -d "$d/repository"
  (
    umask 077
    mkdir /tmp/u06-completion-bridge
    cd completion-backend/backend
    set +e
    mvn -s "$d/settings.xml" -Dmaven.repo.local="$d/repository" -o -C -B -ntp \
      -Dtest=OpenRosaRealHttpPostgresIT#u06SyntheticCommittedExplicitAmendmentRecoversAfterLostAcknowledgement \
      -Du06.synthetic.device.bridge=/tmp/u06-completion-bridge -Du06.synthetic.device.upload=true test \
      > /tmp/u06-completion-bridge/backend.log 2>&1
    printf '%s\n' "$?" > /tmp/u06-completion-bridge/backend.exit
  ) </dev/null >/dev/null 2>&1 &
  for attempt in $(seq 1 300); do
    if test -s /tmp/u06-completion-bridge/fixture.json; then break; fi
    if test -f /tmp/u06-completion-bridge/backend.exit; then
      echo "::error::Synthetic pending fixture exited before device qualification"
      exit 1
    fi
    sleep 2
  done
  test -s /tmp/u06-completion-bridge/fixture.json
  echo "U06_PENDING_AMENDMENT_FIXTURE_READY"
  # Only route the exact two disposable endpoints; do not change normal TLS
  # handling or route any other application traffic to the test server.
  python3 - <<'PY'
import json, uuid
from pathlib import Path
f = json.loads(Path('/tmp/u06-completion-bridge/fixture.json').read_text())
port = f['port']
assert type(port) is int and 1024 <= port <= 65535
assert f['deviceUpload'] is True and f['requiresInterruptedIngress'] is True
assert f['project'] == '00000000-0000-0000-0000-000000000099'
assert str(uuid.UUID(f['work'])) == f['work']
p = Path('/tmp/u06-t04a-tls/nginx.conf')
s = p.read_text()
marker = 'location / {'
assert s.count(marker) == 1 and s.count('http {') == 1
# No IDs, credentials, answer bytes, query strings or URI are logged.
# Observe the incomplete request only on the exact disposable acceptance route.
s = s.replace('http {', '''http {
    log_format u06_explicit_ingress '$http_x_u06_synthetic_partial_header_bytes $status $request_length $http_content_length $upstream_status';''')
routes = ''
for route in ('acceptance', 'completion'):
    ingress = ('access_log /tmp/u06-explicit-ingress.log u06_explicit_ingress;\n'
               '        proxy_request_buffering on;' if route == 'acceptance' else '')
    routes += f'''location = /v1/projects/{f["project"]}/u06-synthetic-{route}/{f["work"]} {{
        {ingress}
        proxy_pass http://127.0.0.1:{port};
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto https;
      }}
      '''
p.write_text(s.replace(marker, routes + marker))
PY
  docker exec u06-t04a-tls nginx -t
  docker exec u06-t04a-tls nginx -s reload
  # Test-only private app file; no synthetic credentials in a command line,
  # release asset, log or artifact. Instrumentation consumes and deletes it.
  adb shell run-as "$APP_ID" mkdir -p files
  adb shell -T "run-as $APP_ID sh -c 'umask 077; cat > files/u06_completion_fixture.json'" \
    < /tmp/u06-completion-bridge/fixture.json
  adb shell run-as "$APP_ID" test -s files/u06_completion_fixture.json
  run_one realHttpsInterruptsExplicitMultipartBeforeCommit \
    org.odk.collect.android.recordwork.ConnectedExplicitCompletionTest
  adb shell run-as "$APP_ID" test -s files/u06_partial_package.sha256
  # Confirm actual body bytes arrived at the buffering ingress and that the
  # advertised full body did not. No upstream request was admitted.
  python3 - <<'PY'
import subprocess, time
rows = []
for _ in range(25):
    result = subprocess.run(['docker', 'exec', 'u06-t04a-tls', 'cat', '/tmp/u06-explicit-ingress.log'],
                            capture_output=True, text=True)
    if result.returncode == 0:
        rows = [line.split() for line in result.stdout.splitlines()
                if line.split() and line.split()[0].isdigit()]
        if rows:
            break
    time.sleep(0.2)
assert len(rows) == 1 and len(rows[0]) == 5, 'Missing or duplicate partial ingress observation'
header, status, received, declared, upstream = rows[0]
assert status in ('400', '499'), 'Incomplete ingress was not aborted'
assert upstream == '-', 'Incomplete request reached an upstream'
header, received, declared = int(header), int(received), int(declared)
assert header > 0 and declared > 2 and header < received < header + declared, 'No genuine truncated request body'
assert received - header == declared // 2, 'Observed body prefix differs from the device test'
print('U06_EXPLICIT_PARTIAL_INGRESS_PASS')
PY
  touch /tmp/u06-completion-bridge/ingress.interrupted
  # The fixture JVM checks its own PostgreSQL state and releases its
  # test-classpath-only ingress barrier. Never retry before that approval.
  for attempt in $(seq 1 60); do
    if test -f /tmp/u06-completion-bridge/retry.approved; then break; fi
    if test -f /tmp/u06-completion-bridge/backend.exit; then
      echo "::error::Synthetic pending-state oracle failed before explicit retry"
      exit 1
    fi
    sleep 0.5
  done
  test "$(cat /tmp/u06-completion-bridge/retry.approved)" = READY_UNCHANGED
  echo "U06_EXPLICIT_PENDING_STATE_UNCHANGED"
  adb shell am force-stop "$APP_ID"
  run_one realHttpsRecoversCommittedEvidenceAndRejectsWrongWireAndAccount \
    org.odk.collect.android.recordwork.ConnectedExplicitCompletionTest
  adb shell run-as "$APP_ID" test ! -e files/u06_completion_fixture.json
  adb shell run-as "$APP_ID" test ! -e files/u06_partial_package.sha256
  echo "U06_EXPLICIT_BOUND_RETRY_AFTER_RESTART_PASS"
  touch /tmp/u06-completion-bridge/device.passed
  # Preserve the previous independently-qualified interrupted-ingress case.
  # Wait for its actual PostgreSQL assertions before starting the separate
  # native-byte fixture in a fresh Testcontainers JVM/database.
  for attempt in $(seq 1 120); do
    if test -f /tmp/u06-completion-bridge/backend.exit; then break; fi
    sleep 1
  done
  test "$(cat /tmp/u06-completion-bridge/backend.exit)" = 0
  (
    umask 077
    mkdir /tmp/u06-native-completion-bridge
    cd completion-backend/backend
    set +e
    mvn -s "$d/settings.xml" -Dmaven.repo.local="$d/repository" -o -C -B -ntp \
      -Dtest=OpenRosaRealHttpPostgresIT#u06SyntheticCommittedExplicitAmendmentRecoversAfterLostAcknowledgement \
      -Du06.synthetic.device.bridge=/tmp/u06-native-completion-bridge \
      -Du06.synthetic.device.upload=true -Du06.synthetic.device.native=true test \
      > /tmp/u06-native-completion-bridge/backend.log 2>&1
    printf '%s\n' "$?" > /tmp/u06-native-completion-bridge/backend.exit
  ) </dev/null >/dev/null 2>&1 &
  native_bridge=/tmp/u06-native-completion-bridge
  for attempt in $(seq 1 600); do
    if test -s "$native_bridge/fixture.json"; then break; fi
    if test -f "$native_bridge/backend.exit"; then
      echo "::error::Native synthetic fixture exited before device staging"
      exit 1
    fi
    sleep 0.5
  done
  test -s "$native_bridge/fixture.json"
  # Only the exact disposable project/work routes enter the test classpath
  # controller; normal HTTPS endpoint and trust policy are unchanged.
  python3 - <<'PY'
import json, uuid
from pathlib import Path
f = json.loads(Path('/tmp/u06-native-completion-bridge/fixture.json').read_text())
assert f['mode'] == 'NATIVE_XML_ONLY'
assert type(f['port']) is int and 1024 <= f['port'] <= 65535
assert f['project'] == '00000000-0000-0000-0000-000000000099'
assert str(uuid.UUID(f['work'])) == f['work']
p = Path('/tmp/u06-t04a-tls/nginx.conf')
s = p.read_text()
marker = 'location / {'
assert s.count(marker) == 1
routes = ''
for route in ('acceptance', 'completion'):
    routes += f'''location = /v1/projects/{f["project"]}/u06-synthetic-{route}/{f["work"]} {{
        proxy_pass http://127.0.0.1:{f["port"]};
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto https;
      }}
      '''
p.write_text(s.replace(marker, routes + marker))
PY
  docker exec u06-t04a-tls nginx -t
  docker exec u06-t04a-tls nginx -s reload
  # Private no-backup bridge files. Only fixture metadata and independently
  # computed byte inventory leave the device; never raw native XML or answers.
  adb shell run-as "$APP_ID" mkdir -p no_backup
  adb shell -T "run-as $APP_ID sh -c 'umask 077; cat > no_backup/u06_native_fixture.json'" \
    < "$native_bridge/fixture.json"
  native_class=org.odk.collect.android.recordwork.ConnectedNativeExplicitPackageTest
  adb shell am force-stop "$APP_ID"
  run_one nativePhaseOneStageAndProposeInventory "$native_class"
  (umask 077; adb exec-out run-as "$APP_ID" cat no_backup/u06_native_proposal.json > "$native_bridge/proposal.pending")
  test -s "$native_bridge/proposal.pending"
  test "$(wc -c < "$native_bridge/proposal.pending")" -le 4096
  mv "$native_bridge/proposal.pending" "$native_bridge/proposal.json"
  for attempt in $(seq 1 100); do
    if test -s "$native_bridge/approval.json"; then break; fi
    if test -f "$native_bridge/backend.exit"; then
      echo "::error::Native synthetic commitment binding failed"
      exit 1
    fi
    sleep 0.2
  done
  test -s "$native_bridge/approval.json"
  echo "U06_NATIVE_INDEPENDENT_WIRE_BOUND"
  adb shell -T "run-as $APP_ID sh -c 'umask 077; cat > no_backup/u06_native_approval.json'" \
    < "$native_bridge/approval.json"
  adb shell am force-stop "$APP_ID"
  run_one nativePhaseTwoFreezeBoundWorkingPackage "$native_class"
  adb shell am force-stop "$APP_ID"
  run_one nativePhaseThreeDispatchExactlyOnceAfterRestart "$native_class"
  adb shell am force-stop "$APP_ID"
  run_one nativePhaseFourRecoverCommittedPackageWithoutResending "$native_class"
  for name in fixture.json approval.json proposal.json retained.json dispatch.json; do
    adb shell run-as "$APP_ID" test ! -e "no_backup/u06_native_$name"
  done
  touch "$native_bridge/device.passed"
  for attempt in $(seq 1 120); do
    if test -f "$native_bridge/backend.exit"; then break; fi
    sleep 1
  done
  test "$(cat "$native_bridge/backend.exit")" = 0
  grep -q '^U06_NATIVE_POSTGRES_EXACT_PACKAGE_COMPLETION_PASS' "$native_bridge/backend.log"
  echo "U06_CONNECTED_NATIVE_ENCRYPTED_PACKAGE_COMPLETION_PASS"
fi
run_one phaseOneWriteOnlyEncryptedNoBackupCiphertext
# An actual process stop, not reconstructing an object in the same JVM.
adb shell am force-stop "$APP_ID"
run_one phaseTwoAfterForceStopPreservesAnswersOnLiveConflict
echo "U06-T04C-02B: separate instrumentation processes, private ciphertext preserved; server 409 enforced."

# A third, separate test process runs only after the earlier read-only,
# admission, encrypted-restart and stale-conflict tests have finished.
# This prevents a newly-created follow-up from changing their expected lists.
run_one independentFollowUpIsCreatedOnceAndOriginalRevisionRemainsImmutable \
  org.odk.collect.android.recordwork.ConnectedFollowUpSubmissionTest
echo "U06-T04C-03A: real Android HTTPS follow-up upload + replay guard: PASS"

# Real ODK first-launch project configuration uses the full CollectTestRule
# device/reset lifecycle. It must run from a fresh application state in an
# independent instrumentation process, not be mixed into the earlier live-API
# probe suite. The preceding tests have already verified and cleaned their
# synthetic private draft and confirmed the backend's durable postconditions
# are checked in the next workflow step.
# The security regression above MUST run with normal Android trust and
# verify our disposable CA is rejected by the production-default policy.
# Only after it succeeds do we temporarily trust CI's ephemeral CA in a
# rebuilt debug APK, so the actual browser Activity can fetch the HTTPS
# fixture using its own project settings. Never modify the release policy.
mkdir -p collect_app/src/debug/res/xml collect_app/src/debug/res/raw
cp /tmp/u06-t04a-tls/ca.crt collect_app/src/debug/res/raw/u06_ci_ephemeral_ca.pem
cat >collect_app/src/debug/res/xml/network_security_config.xml <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
  <base-config cleartextTrafficPermitted="true">
    <trust-anchors>
      <certificates src="@raw/isrgrootx1"/>
      <certificates src="system"/>
      <certificates src="@raw/u06_ci_ephemeral_ca"/>
    </trust-anchors>
  </base-config>
</network-security-config>
XML
test ! -e collect_app/src/main/res/raw/u06_ci_ephemeral_ca.pem
bound_property=()
if [[ "${U06_ACK_PROFILE:-acknowledged}" == bound-* ]]; then
  bound_property=(-PCOLLECT_PROTECTED_BOUND_SUBMISSIONS=true)
fi
if [[ "${U06_ACK_PROFILE:-acknowledged}" == bound-amendment* ]]; then
  bound_property+=(-PCOLLECT_PROTECTED_AMENDMENTS=true)
fi
build_with_rate_limit_retry /tmp/u06-ui-debug-install.log :collect_app:installDebug "${bound_property[@]}" || {
  echo "::error::Ephemeral-CA debug APK rebuild/install failed"
  tail -n 60 /tmp/u06-ui-debug-install.log
  exit 1
}
# The crash profiles and previous instrumentation leave device/window
# state behind even after pm clear. Reset the Android runtime once before
# the independent UI suite, without resetting PostgreSQL or skipping tests.
# This is a disposable emulator; do not apply to a physical device.
adb reboot
timeout 180 adb wait-for-device
boot_ready=false
for attempt in $(seq 1 120); do
  if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] &&
     adb shell cmd package path "$APP_ID" 2>/dev/null | grep -q '^package:'; then
    boot_ready=true
    break
  fi
  sleep 2
done
if [[ "$boot_ready" != true ]]; then
  echo "::error::Android runtime did not recover after UI isolation reboot"
  exit 1
fi
adb shell svc power stayon true
adb shell settings put system screen_off_timeout 2147483647
prepare_ui_device
echo "U06_UI_ISOLATION_REBOOT_COMPLETE"
# The existing AndroidTest APK remains installed. A clean app profile
# avoids carrying stale authenticated context into first-launch UI tests.
adb shell pm clear "$APP_ID" >/dev/null
# Run each first-launch UI test in its own instrumentation process.
# Report only method names and counts; no private runner details.
ui_class=org.odk.collect.android.recordwork.ConfiguredRecordPreparationUiTest
for method in \
  historicalRecordOffersIndependentVisitButNeverAmendment \
  currentRevisionShowsAmendmentChoiceWithoutPreauthorizingSubmission \
  genuineBackendRecordSelectionOpensRealPreparationActivity \
  realBrowserActivityFetchesServerRowsAndOpensHistoricalPrepareActivity \
  supersededRecordCanReviewAuthorizedFollowUpTargetsWithoutCreatingWork \
  confirmedSecondVisitCreatesExactlyOneReadyWorkWithoutSubmittingObservation \
  serverReadyFollowUpWithoutLocalApprovalCannotOpenProtectedEditor \
  reviewedFollowUpStagesOnlyAfterEveryTargetFieldAndExplicitApproval \
  approvedScalarFollowUpOpensAndSavesNewAnswersWithoutUploadRights
do
  ui_output_file="/tmp/u06-ui-${method}.txt"
  adb shell am force-stop "$APP_ID"
  adb shell pm clear "$APP_ID" >/dev/null
  prepare_ui_device
  host_health first-launch-ui
  # Fresh synthetic diagnostic window; no raw logcat is exported.
  adb logcat -c
  adb shell am instrument -w -e class "${ui_class}#${method}" \
    "$instrumentation" >"$ui_output_file" 2>&1 || true
  # One fresh-process recovery ONLY for the first, read-only historical UI
  # test, and ONLY when the original failure proves launch lost window focus
  # before the test body. Never retry a stateful test or an assertion failure.
  if [[ "$method" == historicalRecordOffersIndependentVisitButNeverAmendment ]] &&
     grep -Eq '^FAILURES|^INSTRUMENTATION_FAILED' "$ui_output_file"; then
    startup_log="/tmp/u06-ui-startup-focus.txt"
    adb logcat -d -v brief -s U06_UI_PHASE:I >"$startup_log" 2>&1 || true
    if grep -q 'ESPRESSO_ORIGINAL_FAILURE .*RootViewWithoutFocusException' "$startup_log" &&
       ! grep -q 'HISTORICAL_TEST_ENTER' "$startup_log" &&
       ! grep -q 'HISTORICAL_TEST_ENTER' "$ui_output_file" &&
       grep -q 'FirstLaunchPage.assertOnPage' "$ui_output_file"; then
      echo "U06_PRE_BODY_FOCUS_RECOVERY: original launch failure retained; one fresh process"
      cp "$ui_output_file" "/tmp/u06-ui-${method}-original.txt"
      adb shell am force-stop "$APP_ID"
      adb shell pm clear "$APP_ID" >/dev/null
      prepare_ui_device
      host_health first-launch-ui-recovery
      adb logcat -c
      adb shell am instrument -w -e class "${ui_class}#${method}" \
        "$instrumentation" >"$ui_output_file" 2>&1 || true
    fi
    rm -f "$startup_log"
  fi
  if ! grep -Eq '^OK \(1 test\)' "$ui_output_file" ||
     grep -Eq '^FAILURES|^INSTRUMENTATION_FAILED' "$ui_output_file"; then
    echo "::error::Isolated Android first-launch UI method FAILED: ${method}"
    # Emit only exception type and Android/Espresso/application stack methods.
    # Do not print assertion messages containing server response bodies or
    # connection/credential values; raw output stays local to the runner.
    grep -E '^FAILURES|^INSTRUMENTATION_FAILED|^Tests run:|^Time:|^java[.]lang[.](AssertionError|RuntimeException|IllegalStateException)|^androidx[.]test[.]espresso[.][A-Za-z.]+Exception|^[[:space:]]+at (org[.]odk[.]collect[.]android[.]recordwork[.]|androidx[.]test[.]espresso[.]|androidx[.]test[.]core[.]app[.])' "$ui_output_file" | tail -n 35 || true
    # Capture only allowlisted phase tokens and exception/stack identities.
    # This test class disables only optional failure screenshots; retain
    # original exception identities and fixed phase tokens, never raw logs.
    adb logcat -d -v brief -s U06_UI_PHASE:I AndroidRuntime:E StrictMode:V TestRunner:I \
      > /tmp/u06-first-launch-logcat.txt 2>&1 || true
    python3 - "$ui_output_file" /tmp/u06-first-launch-logcat.txt <<'PY'
import re, sys
from pathlib import Path
phase = re.compile(r"\b(?:HISTORICAL_(?:TEST_ENTER|PROJECT_CONFIGURED|ACTIVITY_LAUNCHED|INITIAL_ASSERTIONS_PASSED|ACTIVITY_RECREATED|RECREATED_ASSERTIONS_PASSED)|CONFIG_(?:OPEN_MANUAL|INPUT_URL|INPUT_USERNAME|INPUT_PASSWORD|ADD_PROJECT|PROJECT_ADDED)|UI_DIAGNOSTICS_INSTALLED|ESPRESSO_ORIGINAL_FAILURE)\b")
exception = re.compile(r"\b(?:android\.os\.strictmode\.[A-Za-z]+Violation|androidx\.test\.espresso\.[A-Za-z.]+(?:Exception|Error)|java\.lang\.(?:AssertionError|RuntimeException|IllegalStateException|IllegalArgumentException|NullPointerException)|org\.junit\.ComparisonFailure)\b")
diagnostic = re.compile(r"\b(?:ESPRESSO_ORIGINAL_FAILURE [\w.$]+|REGISTERED_IDLER org\.odk\.collect\.[\w.$]+|TRACKED_TASK_COUNT [0-9]+)\b")
stack = re.compile(r"\bat ((?:org\.odk\.collect\.(?:android\.(?:recordwork|support)|testshared)|androidx\.test\.(?:espresso|core\.app)|android\.os\.StrictMode)[\w.$]+)\(([\w.$]+\.kt|[\w.$]+\.java):([0-9]+)\)")
for file in sys.argv[1:]:
    output = []
    for line in Path(file).read_text(errors="replace").splitlines():
        if "U06_UI_PHASE" in line:
            output.extend("U06_UI_PHASE " + x.group(0) for x in phase.finditer(line))
            output.extend("U06_UI_DIAGNOSTIC " + x.group(0) for x in diagnostic.finditer(line))
        output.extend("U06_UI_EXCEPTION " + x.group(0) for x in exception.finditer(line))
        output.extend("U06_UI_STACK " + ":".join(x.groups()) for x in stack.finditer(line))
    for item in dict.fromkeys(output):
        print(item)
PY
    rm -f /tmp/u06-first-launch-logcat.txt
    exit 1
  fi
  echo "Android first-launch UI method PASS: ${method}"
done
echo "U06-T04D-04A: nine independently isolated Android UI tests PASS"

# Preserve the ninth method's actual saved work and configured project.
# Separate instrumentation invocation after force-stop, without pm clear.
adb shell am force-stop "$APP_ID"
run_one actualEditorRecoversSavedAnswerAfterForceStop \
  org.odk.collect.android.recordwork.ConnectedProtectedEditorRestartTest
echo "U06-T04E-03B: actual protected editor reopened saved answer after force-stop; unchanged ciphertext and READY work."

# Add the conditional target only after all earlier V1/V2 and force-stop
# gates, so their catalogs and preservation assumptions stay identical.
PGPASSWORD=synthetic-ci-only psql -v ON_ERROR_STOP=1 -h 127.0.0.1 \
  -U odk_user -d odk_platform -f ci/u06-t04e03c4-conditional-form.sql
adb shell pm clear "$APP_ID" >/dev/null
run_one reviewedConditionalFollowUpValidatesNativeRelevanceAndCalculations "$ui_class"
echo "U06-T04E-03C4: reviewed conditional target native validation PASS."

# Qualify a repeat-only media form after all existing target catalog gates.
PGPASSWORD=synthetic-ci-only psql -v ON_ERROR_STOP=1 -h 127.0.0.1 \
  -U odk_user -d odk_platform -f ci/u06-t04e03c5c-repeat-image-form.sql
adb shell pm clear "$APP_ID" >/dev/null
run_one reviewedRepeatImagesRetainUuidAcrossArchiveAndOrdinalChange "$ui_class"
echo "U06-T04E-03C5C: repeat UUID image association and ordinal compaction PASS."

# No pm clear, APK reinstall or project recreation between these two phases.
adb shell am force-stop "$APP_ID"
run_one combinedRepeatDraftRecoversAfterForceStop \
  org.odk.collect.android.recordwork.ConnectedProtectedEditorRestartTest
echo "U06-T04E-03C6B: combined repeat answers and images recovered after force-stop; ciphertext and READY work unchanged."

# Seed V5 only after repeat-only force-stop recovery completes.
PGPASSWORD=synthetic-ci-only psql -v ON_ERROR_STOP=1 -h 127.0.0.1 \
  -U odk_user -d odk_platform -f ci/u06-t04e03c6c-mixed-form.sql
adb shell pm clear "$APP_ID" >/dev/null
run_one reviewedMixedDraftRebuildsDirectAndRepeatAnswersAndImages "$ui_class"
echo "U06-T04E-03C6C: direct and repeat scalars and binary references rebuilt together PASS."

# D2: terminate the app within the validated-candidate hook, before pointer publication.
# Never print raw instrumentation output. The next phase requires an actual
# durable pre-kill checkpoint, distinct PID and an abandoned candidate.
adb shell am force-stop "$APP_ID"
restart_class=org.odk.collect.android.recordwork.ConnectedProtectedEditorRestartTest
interrupted="$(timeout 120s adb shell am instrument -w -e class "${restart_class}#terminateProcessBeforeCombinedPublication" "$instrumentation" 2>&1)" || true
if grep -Eq '^OK \(1 test\)|^FAILURES' <<<"$interrupted" || ! grep -Eqi 'Process crashed|INSTRUMENTATION_CODE: 0' <<<"$interrupted"; then
  echo "::error::Expected instrumentation process termination was not observed"
  exit 1
fi
adb shell am force-stop "$APP_ID"
run_one recoverCommittedDraftAndAbandonedCandidateAfterProcessDeath "$restart_class"
echo "U06-T04E-03C6D2: real interrupted publication recovered previous checkpoint, removed marked candidate and retried successfully."

# D3 graphical qualification on the same persisted V5 work after D2 recovery.
adb shell am force-stop "$APP_ID"
run_one mixedChildEditorsSaveAndPublishGraphically "$restart_class"
adb shell am force-stop "$APP_ID"
run_one mixedGraphicalEditorReopensAfterForceStop "$restart_class"
echo "U06-T04E-03C6D3: mixed child UI saves, checkpoint publication and graphical process recovery PASS."

# Competing worker publication and stale working text CAS gate.
adb shell am force-stop "$APP_ID"
run_one competingCheckpointPublicationsRejectStaleWorkingState "$restart_class"
echo "U06-T04E-03C6D3: competing publication and stale working text rejection PASS."

# Finalization eligibility only; no serialization, native Instance or upload.
adb shell am force-stop "$APP_ID"
run_one finalizationEligibilityRequiresCompleteCurrentCommittedNativeModel "$restart_class"
echo "U06-T04E-04A: strict native completeness, current generation and reserved instance identity eligibility PASS."
echo "U06-T04E-04B: native in-memory XML serialization and independent exact-tree validation PASS."
echo "U06-T04E-04C: native attachment filenames, authenticated bytes and exact package reconciliation PASS."

# Finalized envelope publication and real process restart, no pm clear.
adb shell am force-stop "$APP_ID"
run_one persistFinalizedPackageAndRejectCorruption "$restart_class"
adb shell am force-stop "$APP_ID"
run_one finalizedPackageRecoversAfterForceStop "$restart_class"
echo "U06-T04E-04D: encrypted finalized package publication, corruption rejection and actual force-stop recovery PASS."

# Graphical finalize/check/cancel/confirm and actual restarted UI status.
adb shell am force-stop "$APP_ID"
prepare_ui_device
run_one graphicalFinalizationConfirmsCurrentGeneration "$restart_class"
adb shell am force-stop "$APP_ID"
prepare_ui_device
run_one graphicalFinalizedStatusRecoversAfterForceStop "$restart_class"
echo "U06-T04E-04E: graphical finalization confirmation, unsaved/dirty denial and restarted finalized status PASS."

# Fresh authenticated admission only: do not POST the finalized observation.
adb shell am force-stop "$APP_ID"
run_one finalizedSubmissionAdmissionBindsCurrentReadyWorkWithoutSending "$restart_class"
echo "U06-T04E-05A: current finalized package submission admission, stale/corrupt denial and no transmission PASS."

# Captured HTTPS multipart transport only; no actual backend POST yet.
adb shell am force-stop "$APP_ID"
run_one finalizedMultipartUsesExactPersistedBytesWithoutRealPost "$restart_class"
echo "U06-T04E-05B: authenticated finalized multipart bytes, receipt and redirect/duplicate attempt denial PASS."

# All independent profiles use the same real finalized work and database
# preflight. The baseline preserves every existing acknowledged regression.
export PGPASSWORD=synthetic-ci-only
python3 ci/u06-t04e05c-native-postflight.py before /tmp/u06-native-history.json
adb shell am force-stop "$APP_ID"
run_bound_fault() {
  # Reserve/bind under normal TLS, then arm the proxy for the exact work AND attempt.
  run_one boundAttemptPreparesAndPersistsAcrossForceStop "$restart_class"
  adb shell am force-stop "$APP_ID"
  work="$(adb exec-out run-as "$APP_ID" cat no_backup/u06-publication-restart.properties | tr -d '\r' | sed -n 's/^work=//p')"
  attempt="$(adb exec-out run-as "$APP_ID" cat no_backup/u06-publication-restart.properties | tr -d '\r' | sed -n 's/^boundAttempt=//p')"
  [[ "$work" =~ ^[0-9a-f-]{36}$ && "$attempt" =~ ^[0-9a-f-]{36}$ ]]
  mode="$1"
  event=/tmp/u08-bound-fault-event.json
  rm -f "$event" "${event%.json}.tmp"
  docker stop u06-t04a-tls >/dev/null
  python3 ci/u06-t04e06c4-lost-ack-proxy.py "$work" "$event" "$mode" "$attempt" >/tmp/u08-bound-proxy.log 2>&1 &
  proxy_pid=$!
  restore_bound_tls() {
    kill "$proxy_pid" >/dev/null 2>&1 || true
    wait "$proxy_pid" 2>/dev/null || true
    docker start u06-t04a-tls >/dev/null
  }
  trap restore_bound_tls EXIT
  for i in $(seq 1 20); do
    kill -0 "$proxy_pid"
    if curl --fail --silent --cacert /tmp/u06-t04a-tls/ca.crt --resolve localhost:8443:127.0.0.1 https://localhost:8443/actuator/health | grep -q '"status":"UP"'; then break; fi
    sleep 1
  done
  curl --fail --silent --cacert /tmp/u06-t04a-tls/ca.crt --resolve localhost:8443:127.0.0.1 https://localhost:8443/actuator/health | grep -q '"status":"UP"'
  if [[ "$mode" != lost-response ]]; then
    python3 ci/u06-t04e06d1-no-commit-oracle.py before /tmp/u08-bound-no-commit.json
  fi
  run_one boundAttemptTransmissionInterruptedOrAcknowledgementLost "$restart_class"
  adb shell am force-stop "$APP_ID"
  if [[ "$mode" == lost-response ]]; then
    run_one boundAttemptRecoversLostAcknowledgementWithoutPost "$restart_class"
    adb shell am force-stop "$APP_ID"
    run_one boundReceiptReopensAfterForceStop "$restart_class"
  else
    python3 ci/u06-t04e06d1-no-commit-oracle.py after /tmp/u08-bound-no-commit.json
    run_one boundAttemptRemainsAdmissibleAfterInterruptedTransmission "$restart_class"
    adb shell am force-stop "$APP_ID"
    run_one boundAttemptRemainsAdmissibleAfterInterruptedTransmission "$restart_class"
    python3 ci/u06-t04e06d1-no-commit-oracle.py after /tmp/u08-bound-no-commit.json
  fi
  python3 - "$event" "$mode" <<'PY'
import json, sys
from pathlib import Path
expected = {"posts": 1, "forwarded": 1, "upstream201": 1, "dropped": 1}
if sys.argv[2] == "interrupted-upload":
    expected.update(forwarded=0, upstream201=0, partial=1)
elif sys.argv[2] == "interrupted-upstream":
    expected.update(upstream201=0, partial=1, upstream_rejected=1)
assert json.loads(Path(sys.argv[1]).read_text()) == expected, "Bound fault counters mismatch"
PY
  restore_bound_tls
  trap - EXIT
  for i in $(seq 1 20); do
    if curl --fail --silent --cacert /tmp/u06-t04a-tls/ca.crt --resolve localhost:8443:127.0.0.1 https://localhost:8443/actuator/health | grep -q '"status":"UP"'; then break; fi
    sleep 1
  done
  curl --fail --silent --cacert /tmp/u06-t04a-tls/ca.crt --resolve localhost:8443:127.0.0.1 https://localhost:8443/actuator/health | grep -q '"status":"UP"'
  if [[ "$mode" != lost-response ]]; then
    # Only an explicit invocation after status verification may retry.
    adb shell am force-stop "$APP_ID"
    run_one boundAttemptSendsExactPackageAndRecoversReceipt "$restart_class"
    adb shell am force-stop "$APP_ID"
    run_one boundReceiptReopensAfterForceStop "$restart_class"
  fi
}

source ci/u08-bound-server-crash.sh

case "${U06_ACK_PROFILE:-acknowledged}" in
bound-acknowledged|bound-amendment*)
  run_one boundAttemptPreparesAndPersistsAcrossForceStop "$restart_class"
  adb shell am force-stop "$APP_ID"
  run_one boundAttemptSendsExactPackageAndRecoversReceipt "$restart_class"
  adb exec-out run-as "$APP_ID" cat no_backup/u06-native-submission-oracle.json > /tmp/u06-native-submission-oracle.json
  python3 ci/u06-t04e05c-native-postflight.py after /tmp/u06-native-history.json /tmp/u06-native-submission-oracle.json
  adb shell am force-stop "$APP_ID"
  run_one boundReceiptReopensAfterForceStop "$restart_class"
  python3 ci/u06-t04e05c-native-postflight.py after /tmp/u06-native-history.json /tmp/u06-native-submission-oracle.json
  echo "U08 bound submission, exact persisted bytes, receipt and restart PASS."
  if [[ "$U06_ACK_PROFILE" == bound-amendment* ]]; then
    python3 ci/u08-amendment-postflight.py before /tmp/u08-amendment-history.json
    adb shell am force-stop "$APP_ID"
    run_one stageAndFinalizeProtectedAmendment "$restart_class"
    adb shell am force-stop "$APP_ID"
    if [[ "$U06_ACK_PROFILE" == bound-amendment ]]; then
      run_one boundAttemptPreparesAndPersistsAcrossForceStop "$restart_class"
      adb shell am force-stop "$APP_ID"
      run_one boundAttemptSendsExactPackageAndRecoversReceipt "$restart_class"
    elif [[ "$U06_ACK_PROFILE" == bound-amendment-server-crash ]]; then
      run_bound_server_crash
    else
      run_bound_fault "${U06_ACK_PROFILE#bound-amendment-}"
    fi
    adb exec-out run-as "$APP_ID" cat no_backup/u06-native-submission-oracle.json > /tmp/u08-amendment-oracle.json
    python3 ci/u08-amendment-postflight.py after /tmp/u08-amendment-history.json /tmp/u08-amendment-oracle.json
    adb shell am force-stop "$APP_ID"
    docker stop u06-t04a-tls >/dev/null
    trap 'docker start u06-t04a-tls >/dev/null' EXIT
    run_one amendmentReceiptRetainedWhileDisconnected "$restart_class"
    docker start u06-t04a-tls >/dev/null
    trap - EXIT
    for i in $(seq 1 20); do
      if curl --fail --silent --cacert /tmp/u06-t04a-tls/ca.crt --resolve localhost:8443:127.0.0.1 https://localhost:8443/actuator/health | grep -q '"status":"UP"'; then break; fi
      sleep 1
    done
    curl --fail --silent --cacert /tmp/u06-t04a-tls/ca.crt --resolve localhost:8443:127.0.0.1 https://localhost:8443/actuator/health | grep -q '"status":"UP"'
    adb shell am force-stop "$APP_ID"
    run_one boundReceiptReopensAfterForceStop "$restart_class"
    python3 ci/u08-amendment-postflight.py after /tmp/u08-amendment-history.json /tmp/u08-amendment-oracle.json
    echo "U08 connected amendment and offline retained receipt qualification PASS."
  fi
  ;;
acknowledged)
  run_one actualFinalizedMultipartCreatesIndependentLinkedObservation "$restart_class"
  adb exec-out run-as "$APP_ID" cat no_backup/u06-native-submission-oracle.json > /tmp/u06-native-submission-oracle.json
  python3 ci/u06-t04e05c-native-postflight.py after /tmp/u06-native-history.json /tmp/u06-native-submission-oracle.json
  adb shell am force-stop "$APP_ID"
  run_one submittedReceiptRecoversAfterForceStopAndRejectsCorruption "$restart_class"
  echo "U06-T04E-05C: actual Android HTTPS finalized submission and independent PostgreSQL exact-byte/link verification PASS."
  echo "U06-T04E-05D: authenticated durable submitted receipt, actual restart, corruption and edit/replay denial PASS."
  echo "U06-T04E-05E: explicit graphical submission, unsaved/cancel/partial-attempt denial, real acknowledged POST and read-only restarted submitted status PASS."
  echo "U06-T04E-06A: protected stale-session text/media/repeat/checkpoint editing denial, partial/receipt/symlink marker preservation and real graphical submission PASS."
  echo "U06-T04E-06B: authenticated READY/linked-record inspection without receipt publication or retransmission, integrity and conflict denial PASS."
  echo "U06-T04E-06C2: authenticated completed-work evidence GET, exact identity and bounded digest inventory, malformed/redirect/READY denial PASS."
  echo "U06-T04E-06C3: exact authenticated local package and remote evidence comparison, recovered receipt publication, corruption denial and restart PASS."
  ;;
bound-server-crash)
  run_bound_server_crash
  adb exec-out run-as "$APP_ID" cat no_backup/u06-native-submission-oracle.json > /tmp/u06-native-submission-oracle.json
  python3 ci/u06-t04e05c-native-postflight.py after /tmp/u06-native-history.json /tmp/u06-native-submission-oracle.json
  ;;
bound-lost-response|bound-interrupted-upload|bound-interrupted-upstream)
  run_bound_fault "${U06_ACK_PROFILE#bound-}"
  adb exec-out run-as "$APP_ID" cat no_backup/u06-native-submission-oracle.json > /tmp/u06-native-submission-oracle.json
  python3 ci/u06-t04e05c-native-postflight.py after /tmp/u06-native-history.json /tmp/u06-native-submission-oracle.json
  echo "U08 bound fault profile $mode: exact durable submission and verified receipt PASS."
  ;;
lost-response|interrupted-upload|interrupted-upstream)
  # Replace only the disposable TLS front end, not production app/server code.
  # Arm it for the exact synthetic work ID; it refuses all other POSTs.
  work="$(adb exec-out run-as "$APP_ID" cat no_backup/u06-publication-restart.properties | tr -d '\r' | sed -n 's/^work=//p')"
  [[ "$work" =~ ^[0-9a-f-]{36}$ ]]
  event=/tmp/u06-native-lost-ack-event.json
  rm -f "$event" "${event%.json}.tmp"
  docker stop u06-t04a-tls >/dev/null
  python3 ci/u06-t04e06c4-lost-ack-proxy.py "$work" "$event" "${U06_ACK_PROFILE}" >/tmp/u06-native-lost-ack-proxy.log 2>&1 &
  proxy_pid=$!
  restore_tls() {
    kill "$proxy_pid" >/dev/null 2>&1 || true
    wait "$proxy_pid" 2>/dev/null || true
    docker start u06-t04a-tls >/dev/null || true
    rm -f "$event" "${event%.json}.tmp" /tmp/u06-native-lost-ack-proxy.log
  }
  trap restore_tls EXIT
  for i in $(seq 1 20); do
    kill -0 "$proxy_pid"
    if curl --fail --silent --cacert /tmp/u06-t04a-tls/ca.crt \
        --resolve localhost:8443:127.0.0.1 https://localhost:8443/actuator/health | grep -q '"status":"UP"'; then break; fi
    sleep 1
  done
  curl --fail --silent --cacert /tmp/u06-t04a-tls/ca.crt \
    --resolve localhost:8443:127.0.0.1 https://localhost:8443/actuator/health | grep -q '"status":"UP"'
  if [[ "${U06_ACK_PROFILE}" == interrupted-upload || "${U06_ACK_PROFILE}" == interrupted-upstream ]]; then
    python3 ci/u06-t04e06d1-no-commit-oracle.py before /tmp/u06-interrupted-baseline.json
    run_one actualFinalizedUploadInterruptedWithoutAcceptance "$restart_class"
    python3 ci/u06-t04e06d1-no-commit-oracle.py after /tmp/u06-interrupted-baseline.json
    adb shell am force-stop "$APP_ID"
    run_one inspectInterruptedUploadAfterForceStop "$restart_class"
    adb shell am force-stop "$APP_ID"
    run_one inspectInterruptedUploadAfterForceStop "$restart_class"
    python3 ci/u06-t04e06d1-no-commit-oracle.py after /tmp/u06-interrupted-baseline.json
    python3 - "$event" "${U06_ACK_PROFILE}" <<'PY'
import json, sys
from pathlib import Path
expected = {"posts": 1, "forwarded": 0, "upstream201": 0, "dropped": 1, "partial": 1}
if sys.argv[2] == "interrupted-upstream":
    expected.update(forwarded=1, upstream_rejected=1)
assert json.loads(Path(sys.argv[1]).read_text()) == expected, "Interrupted upload evidence counters mismatch"
PY
    rm -f /tmp/u06-interrupted-baseline.json
    echo "Interrupted upload profile ${U06_ACK_PROFILE}: PostgreSQL, storage, restart and no retransmission PASS."
  else
  run_one actualFinalizedPostLosesResponseWithoutPublishingReceipt "$restart_class"
  check_drop() {
    python3 - "$event" <<'PY'
import json, sys
from pathlib import Path
assert json.loads(Path(sys.argv[1]).read_text()) == {
    "posts": 1, "forwarded": 1, "upstream201": 1, "dropped": 1
}, "Expected one real upstream 201 discarded without another POST"
PY
  }
  check_drop
  adb exec-out run-as "$APP_ID" cat no_backup/u06-native-submission-oracle.json > /tmp/u06-native-submission-oracle.json
  python3 ci/u06-t04e05c-native-postflight.py after /tmp/u06-native-history.json /tmp/u06-native-submission-oracle.json
  echo "U06-T04E-06C4: server committed exact native XML/media; one upstream 201 response discarded before Android receipt."
  adb shell am force-stop "$APP_ID"
  run_one recoverActualLostAcknowledgementAfterForceStop "$restart_class"
  adb shell am force-stop "$APP_ID"
  run_one submittedReceiptRecoversAfterForceStopAndRejectsCorruption "$restart_class"
  check_drop
  python3 ci/u06-t04e05c-native-postflight.py after /tmp/u06-native-history.json /tmp/u06-native-submission-oracle.json
  echo "U06-T04E-06C4: real lost HTTP response, distinct-process exact receipt recovery, second restart and one POST only PASS."
  fi
  restore_tls
  trap - EXIT
  ;;
*)
  echo "::error::Unknown acknowledgement qualification profile"
  exit 1
  ;;
esac
