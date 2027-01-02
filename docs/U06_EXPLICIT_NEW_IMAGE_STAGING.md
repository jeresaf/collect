# U06-1D — Explicit new-image encrypted custody candidate

## Qualified predecessor

Backend `09f4588cccf9db97a0db1c9e6c8fb7715ee59e9a` (PR #39, runs
50367850528, 50367850858, 50367850626) and Android
`4c3fc82550490a6bf666293eb4880a3f94cc94d5` (PR #103, runs
50367854998, 50367854349, 50367854134) passed all six workflows; 14/14
connected PostgreSQL HTTPS profiles and both preparation jobs succeeded.
Job 155392546796 reported `U06_CONNECTED_NATIVE_EXACT_POSTGRES_PASS`.
The selected device suite includes ExplicitMappingAuthorizationDeviceTest.
The native content and signature gate is qualified, not media submission.

## Isolated immutable private staging

- A separate internal candidate consumes a bounded selected-image stream,
  closes it on success/failure and retains no URI or path. It never reads
  historical submissions or the ordinary image store. An independently
  trusted selection/provenance provider remains required; identical bytes
  alone cannot prove capture origin.
- Local vault work, source, target, reserved instance and actor context
  remain exact, with the existing protected attempt guard checked before
  read/write. Independently expected server project/actor, work, source/target,
  receipt, attempt, parent envelope and signature, native revision,
  image path/MIME, approval statement/key/time window and sorted scalar
  paths are length-framed into AEAD associated data.
- Full exact native decoded-target signature checks run before encryption
  and after AEAD readback before publication. The live veto and time
  check run outside the process-local component monitor. Independent
  fixture callbacks are not a current production receipt/revision provider.
- Existing Android Keystore AES-GCM stores exactly one opaque immutable
  envelope under the no-backup quarantined work vault. The sealed file is
  synced and authenticated before same-directory atomic move, only after
  acquiring the persistent work-scoped exclusive lock and verifying the
  target is absent. Busy/unsupported publication fails closed; no
  delete-first fallback or clear method. Only encrypted temp files or the
  zero-length persistent lock marker can survive interruption. No power-loss
  directory durability, hostile-writer protection or rollback is asserted.
- Recovery requires unchanged local context, exact signed inventory,
  native target and actual full decode; the published bytes must still
  match the snapshot after validation. An optional independently pinned
  ciphertext hash fails closed on absence/substitution. Identical restaging
  verifies the existing slot without replacement. A corrupt or mismatched
  publication is not repaired. No exported media bytes or operational
  editor, transfer, finalization or upload permission are returned.

## Qualification

The real API 35 device suite now extends the fixed independently signed
PNG/native-target vector with Android Keystore custody, reopen via a
recreated store, matching inventory/filename and ciphertext, idempotent
publication, expiry during verification, post-encryption late veto, over-size,
mutated image, actor/receipt/revision/manifest substitution, pinned digest,
attempt guard, corruption without repair and unpublished temp denial.
The fixture uses an independently constructed synthetic local binding,
not an authenticated production receipt or current revision provider.
Staging commit acbfca7e455a3ea85bc17900fb5694d13e91d45e passed Android
contract (50382213944) and security (50382214633). All 14 connected
profiles in 50382213954 failed at Files.createLink; job 155444510865
recorded AccessDeniedException at new image publication on API 35.
This correction uses a stable zero-length lock inode, nonblocking
exclusive FileChannel lock plus process monitor, and ATOMIC_MOVE only
for an absent target. The competing-lock denial and repeated readback
are covered by the device regression. No network/veto runs under the
lock. Full hosted requalification is pending; reopening in one
instrumentation process is not proof of process/power-loss durability.

## Remaining work

The original scalar-only receipt/checkpoint and XML-only native
serialization remain globally upload-denying; the new-image variant needs
its own authenticated current-revision and receipt admission, local selection
provenance, immutable frozen multipart package, rollback-safe backend media journal and connected
committed-media recovery qualification. Production admission stays blocked.

## U06-1E: native XML and image reference candidate

The isolated store can now rehearse native XML serialization using only
authenticated staged-image evidence and independently expected current
scalar values. The exact ciphertext is recovered before and after native
serialization; both live signature/decode checks must pass. A fresh
JavaRosa model receives exact new/old instance identifiers, bounded text
and canonical signed-32-bit integer scalar answers, and the deterministic
image filename as one native binary question answer. Native serialization
uses an in-memory payload; no XML or image bytes leave the store.
The shared strict XML-reference profile verifies the complete ordered
template/instance structure, exact root form/version, two metadata IDs,
one filename of the signed media inventory and exact expected scalar
values. Missing/duplicate/extra elements, stale names/IDs, other
namespaces and nonempty target defaults fail closed. The evidence-only
length-framed digest binds exact XML SHA/length to the signed image inventory.
The same shared profile and independent backend reconstruction are at
backend f958bb74df2536450e6536e1dd8a7a755a232dc9, pinned by connected CI.

Independent synthetic fixture: 310 XML bytes,
SHA-256 645a44df5269f92052faffcf7cfbbb0168c0a73171d5cfaa7b7f8824bd96806a,
reference SHA-256 ae574916dcc8624be6b43b2a71b27abc6f2788f6d2e535cd63dee93ce6a5f6c5.
Local JDK21 shared reference profile 1 positive, 11 negative PASS.
API 35 tests add actual native serialization, exact joint commitment,
scalar/filename rejection, late post-serialization veto and lock denial.
No production receipt/current scalar-revision or selection provider is
installed. No frozen transport package or submission rights are added.


### Encrypted frozen native package candidate

The staged-image proof is extended to a bounded, deterministic two-part native frame: exact JavaRosa XML bytes and the one authenticated staged image, bound to the signed scope, inventory, media reference and content hashes. Native XML is passed only through a scoped in-memory callback; buffers are wiped on exit. The frame is encrypted in the private draft domain with its own associated-data binding and atomically published as an immutable, authenticated candidate. Existing ciphertext must match the independently reconstructed package exactly; corrupt or conflicting packages are denied, never silently repaired. Recovery requires an independently supplied ciphertext digest and repeats native, staged-image, signature and current authorization checks. The independent vector is 886 bytes with SHA-256 `622fb1437282de17d3b54bb907d9fa143278bb2aa1ad428cb0b13fcfb17b7957`.

Connected qualification extends the exact native device fixture to cover first publication, reopen/recovery, idempotency, mismatched values, missing and corrupt ciphertext, wrong digest and late authorization veto. Prior connected qualification had 13/14 profile jobs passing and one interrupted-upstream Gradle failure before instrumentation. The new device results are pending. The corrected backend native reconstruction passed the focused local pinned-build fixture; connected workflow pins the new backend revision.

This candidate does not send an HTTP upload or produce an authoritative server receipt; no production UI, database/media transaction, revision or capture authorization provider, or power-loss durability claim has been added.


### Protected wire commitment for the frozen candidate

Previous backend commit passed all three hosted workflows. Android contract and connected dependency preparation failed before instrumentation: Kotlin reported `ENVELOPE_OVERHEAD` must be initialized in the dependent `MAX_FROZEN_SEALED` declaration. The constant declaration order is corrected. The frozen evidence now also derives the existing protected wire commitment from the exact native XML bytes and actual approved image size/hash/name/MIME, using the independently expected server project, actor, work, source, target, attempt and reserved instance (not a local package hash). The fixture checks the independent cross-platform wire vector `7a08bfc6efdb991eade8a244aa8b657b43db9b8abd7b158d81c4cbbd83d310ec` on exact 310-byte XML and 77-byte PNG and checks the actual native serialization commitment on both freeze and authenticated recovery. This is metadata-only evidence, not a sending API, protected attempt admission or real server receipt. Both repositories require fresh CI; the connected workflow pins the new backend. Actual media acceptance, transactional completion, verified interrupted uploads and production authority remain blocked.


### Connected qualification and protected transaction candidate

Backend `fb2c509f721a31832b7340b786805b3101808d6f` passed all three workflows. Android `18af51eea5fe54d4210da3bad3f6308feb66b954` passed security and client contract, both connected preparation jobs and 13/14 connected profiles. Bound-amendment job 155635583031 passed its initial 23-test instrumentation suite including the new-image device fixtures, then failed at `graphicalFinalizationConfirmsCurrentGeneration`. Host backend and TLS remained healthy; no failing assertion was exported. Before both graphical finalization phases, prepare the existing awake/focused emulator state. On failure, emit only ADB exit status, fixed exception categories, instrumentation status codes and the known test file line, never raw instrumentation. No test is retried or skipped, and the original acceptance assertions are unchanged.

Pinned backend revision now includes the immutable qualified multipart snapshot and synthetic generic protected U08 transaction/rollback/replay fixture. Production explicit media acceptance still requires a genuinely current independent authority, committed V2 receipt binding and native connected media transmission/recovery. This revision changes CI setup and diagnostics, not production client upload permissions. New CI qualification is pending.


### Durable historical completion candidate pin and graphical confirmation

At backend `01a3e5281cd57fbf2de92ae66201f5a66ddda325`, all three exact-head
workflows passed, including real H2 and PostgreSQL transaction/rollback/replay
and completed-media reconciliation. Android predecessor
`b8b2d61a470b5551273680e169a436b2e51560a0` passed dependency security and
client contract. Connected run 52818638018 passed 13/14 profiles and both
preparation jobs. Bound-server-crash job 163510937304 passed earlier native
and graphical phases but failed at the older publication confirmation:
`ConnectedProtectedEditorRestartTest.kt:461` (dialog did not close after
coordinate gesture; host and TLS remained UP). Underlying emulator input
delivery is not proven. Use an actual visible app-owned dialog window,
exact title/message/button identity, UI-thread button activation once and
explicit dismissal before verifying unchanged persistence assertions.
No test retry, skipped assertion or production behavior change.

A separate first-write-only encrypted completion candidate pin now records
metadata from the fully qualified frozen package while approval is live.
Its AEAD binds exact local actor/vault, signed parent/image scope, receipt,
revision, staged and frozen ciphertext hashes, server form and reservation
request. Historical reconciliation requires the independently retained
pin ciphertext SHA, authenticates the pin, reopens the exact encrypted
frozen frame and staged image, recomputes inventory and wire commitments,
and compares the authenticated generic completed attempt status. It does
not rerun expired approval as a fresh grant, send, acknowledge, remove,
repair or recreate a missing pin. An identical repeat returns the original
encrypted pin digest. A changed reservation, receipt, local or ciphertext
pin fails closed, including when approval has expired. No plaintext package,
capture/approval provider, operational receipt, sender, database or route
is added.

Device regressions exercise store recreation, denied expired pin creation,
missing/corrupt markers, wrong request/receipt, exact recovery after expiry
and veto, noncompleted status, unchanged file hashes and corruption of
both frozen and staged ciphertext. No actual app force-stop for this new pin
or independently authenticated live network status is claimed by this
fixture: the status is synthetic, actual Android connected image dispatch,
actual independent V2 receipt authority and process-death qualification
remain open. Cooperating lock and atomic same-directory publication are
retained; hostile filesystem rollback or directory power-loss durability
is not qualified. The backend revision is unchanged; fresh Android CI
must pass before advancement.

### Actual process-death fixture and remaining bound confirmation gate

Exact prior Android head `99caa28ca4f8a727cba538f1d5b768f59a6c61a7`
passed dependency security, client contract and both connected preparation
jobs. Connected run 52914851018 passed 13/14 profiles, including the
previously failed bound-server-crash profile. Bound-amendment job
163824351202 failed in `boundAttemptPreparesAndPersistsAcrossForceStop`
at the old Espresso dialog click (`boundDialog:2106`). The backend and
TLS health checks remained healthy. The root cause of input delivery is
not independently established. The six cancel/confirm activations for
bound preparation, send and receipt recovery now use the already
qualified exact app-window title/message/button identity and check
dismissal before existing unchanged state/receipt assertions. No retry,
skip, direct controller call or production permission change is added.

In the existing disposable connected-completion profile, before any
short-lived live backend grant is minted, two separate instrumentation
methods stage and freeze the independently signed synthetic 77-byte PNG
and retain the authenticated completion candidate pin. The test retains
only synthetic completion metadata, file hashes and original process ID,
then the shell performs `adb shell am force-stop` and runs the second
method. It requires a different PID, exactly the original encrypted
file hashes and matching generic completion digest, despite a deliberately
expired clock and deny-all live veto. Wrong pin/receipt/request,
noncompleted status and attempts to republish under stale approval
must fail closed. The vault/lock, evidence and status bytes are checked
unchanged before deleting only the disposable fixture. No live HTTP
status, current V2 signing authority, operational receipt, media send or
directory power-loss guarantee is established by this test. Exact-head
Android CI qualification is pending; backend remains on the qualified
revision above.
