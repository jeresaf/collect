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
  synced and authenticated before atomic no-replace same-directory hard-link
  publication. Unsupported publication fails closed; there is no replacing
  rename, delete-first fallback or clear method. Only encrypted pending
  files can survive interruption. No power-loss directory durability,
  cross-process vault isolation or rollback protection is asserted.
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
Hosted qualification of this commit is pending; do not infer power-loss
durability from reopening a store in one instrumentation process.

## Remaining work

The original scalar-only receipt/checkpoint and XML-only native
serialization remain globally upload-denying; the new-image variant needs
its own authenticated current-revision and receipt admission, local selection
provenance, native XML plus exact image-reference binding, immutable frozen
multipart package, rollback-safe backend media journal and connected
committed-media recovery qualification. Production admission stays blocked.
