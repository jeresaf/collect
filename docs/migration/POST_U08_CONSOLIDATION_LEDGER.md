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
