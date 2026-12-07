# Flakes

Every flaky failure seen in CI or locally, newest first: the date, what failed, why, and what was done.

- 2026-12-07 · CI "app JVM tests" on PR #27 · Gradle got HTTP 429 (Too Many Requests) from Maven Central while downloading robolectric nativeruntime-dist-compat 1.0.18. Not our code. Re-running the failed job passed. If it recurs, cache Gradle dependencies in CI (setup-gradle's cache, read-only on PRs) or add a retry.
