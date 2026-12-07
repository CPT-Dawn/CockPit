# Flakes

Every flaky failure seen in CI or locally, newest first: the date, what failed, why, and what was done.

- 2026-12-07 · local `gate:host`, `presence` test `blacks_out_before_sleep_even_without_a_display_session`, on the #26 branch · `assert_closed` read a Snapshot the Host had sent before the sleep news. Since #26 the Host dials the app as soon as the tablet is present, so Snapshots can wait on the link before a test reads; the first read takes only the oldest. The sleep tests now call `app.catch_up()` first, which reads what is waiting. A tick that sends between `catch_up()` and the Host's handling of the sleep news can still fail it the same way (a window of milliseconds in each second); if it recurs, let `assert_closed` read through whole lines the Host sent before it closed.

- 2026-12-07 · CI "app JVM tests" on PR #27 · Gradle got HTTP 429 (Too Many Requests) from Maven Central while downloading robolectric nativeruntime-dist-compat 1.0.18. Not our code. Re-running the failed job passed. If it recurs, cache Gradle dependencies in CI (setup-gradle's cache, read-only on PRs) or add a retry.
