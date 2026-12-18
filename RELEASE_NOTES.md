# JPlateSolve Release Notes

<!-- root-toc:start -->
## Contents

- [1.0.4](#104)
<!-- root-toc:end -->

Earlier versions are described in the [README](README.md) and in the git history.

## 1.0.4

- **ASTAP retries with fixed downsampling when it finds no solution.** A blind ASTAP solve still starts with automatic downsampling (`-z 0`). When ASTAP finds no solution, and only then, the solve is retried with fixed factors: `-z 2`, then `-z 1`, then `-z 3 -s 500`. Automatic downsampling can bin a large frame so coarsely that no stars match. The hints, the deadline and the ownership of the ASTAP process are the same on every attempt, and when every attempt fails the last rejection is returned. A solve that succeeds on its first attempt is unchanged. [JP-06](README.md#jp-06-improve-blind-solve-reliability-and-remove-unused-annotations)
  - *Effect.* On ten single-CCD sessions from a large survey camera, ASTAP solved all ten. Three of them needed a retry: two solved with `-z 3 -s 500` and one with `-z 1`.
- **Builds with any JDK 21 or newer.** The build no longer requires a JDK 21 toolchain: any JDK 21 or newer builds it, and the bytecode still targets Java 21 (`--release 21`). An older JDK stops the build with a clear message. The published library is unchanged for its users.
