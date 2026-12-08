# Design improvements

This file lists design, refactoring and code-quality work for JPlateSolve: changes to how the library's code is organised, not to what it does. New or changed solver functionality is in [FEATURE-REQUESTS.md](FEATURE-REQUESTS.md). The current behaviour is described in [README.md](README.md) and the development rules in [DEVELOPER.md](DEVELOPER.md).

Every item is a proposal until the maintainer decides on it. When an item is completed or closed, remove it from this file; describe implemented behaviour in README.md, and use git history for the proposal and its reviews.

**How to use the issue reviews (2026-10-24).** Before implementing an item, consider and evaluate its review comments against the current code and contracts. Record which comments are accepted, adjusted or rejected, why, and the relevant verification with the change. They are review input, not authorization to implement the proposal or automatic proof of a current bug. This was a static review; no solver processes or live uploads were run. Treat changes to cancellation, cleanup, metadata and failure behaviour as contract decisions, even when the scientific solution is unchanged.

## Pending work

A fresh review of the library (2026-10-23, about 2,300 lines of main code and 700 of tests; rechecked 2026-12-08) confirmed that its core design is right for its job: two backends behind one result type, `PlateSolveOperation` owning cancellation/deadlines/cleanup, streaming upload, and offline contract tests with a child process and loopback HTTP server. Two small items remain:

| ID | Change | Priority | Size |
|---|---|---|---|
| [JP-08](#jp-08-offline-contract-tests-and-javadoc-checks) | Re-enable Javadoc doclint and compile-check README examples | Low | Small |
| [JT-04](#shared-logging-review-jt-04) | Shared logging review across all three repositories | Medium | Review first |

### JP-08. Offline contract tests and Javadoc checks

The Java 21 target, configurable service root, `PlateSolveOperation` README examples, and offline contract tests (`PlateSolveOperationTest`, `ASTAPCancellationTest`, `ASTAPSolveResultsReaderTest`, `AstrometryCancellationTest`, `CredentialDiagnosticsTest`, `PlateSolveResultTest`, `SanitizedFitsCopyTest`) are done. Still to do:

- Re-enable doclint for public types (`build.gradle` still sets `Xdoclint:none`), fixing any remaining Javadoc tags instead of suppressing the check.
- Compile-check the operation-based `README.md` examples as part of verification so documentation stays usable by a consumer.

**Verification constraints:** verify doclint through the actual Javadoc/publication tasks without triggering live uploads; preserve credential redaction in diagnostics.

### Shared logging review (JT-04)

**Maintainer decision (2026-11-02).** Include JPlateSolve in the overall review of logging across all three repositories. The scope, review deliverables and verification are maintained once in [JT-04](../JTransient/DESIGN-IMPROVEMENTS.md#jt-04-review-logging-across-the-three-repositories).

Review `java.util.logging` `FINE` diagnostics (`AstrometryDotNet`, `ASTAPSolveResultsReader` — including minor log message typos), ASTAP subprocess output buffering (`ASTAPInterface`), failure context and integration with the caller's logging policy. Preserve quiet library defaults, credential/session redaction, cancellation and cleanup, and caller-owned logging resources. Select concrete changes after the shared review.
