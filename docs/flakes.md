# Flakes

Every flaky failure seen in CI or locally, newest first: the date, what failed, why, and what was done.

- 2026-12-08 · CI "app JVM tests" on PR #83 (#82), run 48079787949 · `GraphTest` and `StrokesTest` (14 tests) failed in their class fixture: Robolectric's `MavenArtifactFetcher.java:129` got an `IOException` from `HttpURLConnection`. This is the fourth failure of this artifact download. Not related to the change (#82 touched only `host/` and `contract/README.md`). The pushed flake entry reran the job. The lasting fix logged below, caching that jar where PR runs can read it, is still open.

- 2026-12-08 · local `track` test `a_status_signal_before_the_first_answer_keeps_the_track_it_brings`, on the #51 branch · the test compared the whole track's JSON, so it failed whenever the Host had read the track's album colours by the time it was checked: a race with the colour read, not with the answer. It now checks the title, that the track is not playing and that it has no position, not the colours. In the same change (#51), the fixed 300 ms sleeps that stood in for a watcher event in `host/tests/track.rs` became waits on something the test can see (`wait_until`).

- 2026-12-08 · CI "app JVM tests" on PR #72 · the Robolectric artifact download failed at `MavenArtifactFetcher.java:129`, the same class as the Maven Central 429s logged below. Not related to the change; re-running the failed job passed.

- 2026-12-08 · CI "deploy script" on PR #68 (#56), run 47952296683 · `deploy` tests failed with "beforeEach/afterEach hook timed out": the file's `beforeAll` runs `keytool -genkeypair` for its signing key, and on a slow runner keytool's JVM took longer than bun's default 5 s hook timeout. Not related to the change (#56 touched only `gate:host` in package.json); re-running the job passed. The hook now has the same 30 s allowance as `release-key.test.ts`.

- 2026-12-07 · CI "deploy script" on PR #39 (#38) · `release-key` test "stores a working release key and its password in the 1Password item" timed out at bun's default 5 s. Each test starts keytool's JVM to make and check an RSA key, which runs close to 5 s on a CI runner. The file now sets a 30 s default timeout.

- 2026-12-07 · CI "host and contract" on PR #33 (#29) · `feed` test `keeps_the_last_good_feed_and_marks_it_stale_when_factory_fails` saw the fake factory's two runs 29.992 s apart. The Host spaces runs 30 s apart from its own start time, but the fake stamps each run when its process starts, so spawn latency shifts both stamps by different amounts. The assertion now allows 100 ms for that.

- 2026-12-07 · CI "app JVM tests" on PR #33 (#29) · Maven Central's HTTP 429 again, on the same robolectric nativeruntime-dist-compat 1.0.18 jar. Second time: the Gradle cache in CI is read-only on PRs, so each run downloads afresh. Re-run the job; a lasting fix is caching that jar where PR runs can read it.

- 2026-12-07 · local `gate:host`, `presence` test `blacks_out_before_sleep_even_without_a_display_session`, on the #26 branch · `assert_closed` read a Snapshot the Host had sent before the sleep news. Since #26 the Host dials the app as soon as the tablet is present, so Snapshots can wait on the link before a test reads; the first read takes only the oldest. The sleep tests now call `app.catch_up()` first, which reads what is waiting. A tick that sends between `catch_up()` and the Host's handling of the sleep news can still fail it the same way (a window of milliseconds in each second); if it recurs, let `assert_closed` read through whole lines the Host sent before it closed.

- 2026-12-07 · CI "app JVM tests" on PR #27 · Gradle got HTTP 429 (Too Many Requests) from Maven Central while downloading robolectric nativeruntime-dist-compat 1.0.18. Not our code. Re-running the failed job passed. If it recurs, cache Gradle dependencies in CI (setup-gradle's cache, read-only on PRs) or add a retry.
