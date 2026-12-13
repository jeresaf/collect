# Post-U08 consolidation: qualification ledger

## Retained checkpoints

- U08 is merged into development in both repositories; the cleanup remains in draft PRs data-collector #40 and collect #104.
- Last confirmed fully passing cleanup pair: backend e5d703c84bcc48ecb30cd33091ad747ce5c86853 and Android a030239eb3f0ccf25a0bdc19cdf94f72b2526f03 (backend #1024, contract #35, connected #139).
- Backend candidate 9901008733cae2ee416a59ef42a01367b31843db: CI #1031 passed.
- Android 9a5c1e7b407e04fdfa81ce156d1a799322cc54ba: contract #39 failed in dependency preflight, before contract execution; connected #143 passed 12/14 profiles. Interrupted-upload failed on Espresso window focus; interrupted-upstream failed on HTTP 429 dependency acquisition.
- Connected #140 is a superseded queued rerun. New concurrency policy applies only to runs created with the policy. No cancellation of old runs is asserted.

## Current scope

C01 repository preparation complete. C02 backend, C03 Android, C04 frontend and C05 persistence consolidation implemented with individual regression evidence at earlier checkpoints. C06 production diagnostic and CORS configuration passed backend CI; full dependency vulnerability assessment and production credential enforcement remain open. C07 CI reliability remains open: targeted dependency prefetch is optional, real contract tests remain mandatory, and the 14-profile matrix retains all cases. C08 documentation is in progress. C09 latest paired qualification and U09 production readiness remain open.

## Acceptance boundaries

Do not equate successful build or individual gate results with exact-pair qualification. Retain historical failures, source pins and checksums. Physical-device and production deployment approval remain deferred. No automatic retries of stateful instrumentation or assertion failures. Never disable verification to obtain a green result.

## Connected dependency preparation

Connected #144 (Android dcfa04cf8edb8e57edab84f6270a717411147db8) completed 11/14: acknowledged, interrupted-upstream and interrupted-upload failed on HTTP 429. Contract #40 failed on the locked Robolectric runtime artifact after three prefetch attempts. The connected workflow now prepares default and opt-in Android build dependencies once, then restores only Gradle module caches into each emulator job. Cache restore is required; all 14 profiles retain their own APK builds, ephemeral CA, database, and stateful instrumentation. No APK or private state is shared. This is a candidate infrastructure change, not yet qualified. Contract runtime acquisition remains independently gated.

## Retained exact-pair qualification checkpoint

Backend 9901008733cae2ee416a59ef42a01367b31843db and Android 75b8f684ccec7c0caffc23f33c3a2587c67e4cf1 passed backend CI #1031 (814 H2, 115 PostgreSQL), Android contract #43 and connected #147 (all 14 profiles, both preparation jobs). Backend production credential candidate 0b2c367ec09036308a8640cbbca02749ce42190c passed #1033. The newer backend 6b6c91b772f3646c4c3a956a6f07c5367ac5b869 adds dependency security assessment. The connected workflow is pinned to this candidate for fresh functional qualification.

C06 remains open: npm install reported 18 vulnerabilities (5 moderate, 10 high, 3 critical); advisory-level triage and scope separation are pending. This repository adds a Gradle lockfile OSV scan. Its findings and Maven/npm findings must be reviewed separately from functional qualification. No automatic dependency upgrades or exclusions are authorized. Scans do not replace physical testing or production deployment approval.

## Boot 3.5 functional checkpoint

Backend 6b6c91b772f3646c4c3a956a6f07c5367ac5b869 and Android 261e3f58aa142d09a7f7b5e17428946a5ecbe5d7 passed backend CI #1035, contract #44 and connected #148 (14/14 on rerun). Security findings remain open. Backend 0a610bccc5e8fcd308e3d9533e0c5ee6f5f4111b passed CI #1043 (814 H2 and 115 PostgreSQL tests, existing frontend gates); includes Spring Boot 3.5.16, security library modernization, and managed-entity deletion corrections. The connected workflow is now pinned to 0a610bccc5e8fcd308e3d9533e0c5ee6f5f4111b for exact-pair qualification. The subsequent backend npm-candidate workflow change does not alter this source pin. Spring Web/MVC advisories and Gradle findings remain unresolved; no release approval or permanent emulator stability claimed.
