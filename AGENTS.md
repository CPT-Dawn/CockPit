# CockPit

A desk display on a spare Android tablet: a Rust **Host** on the PC pushes **Snapshots** over a **Link** it dials through adb to a Kotlin app that renders them (ADR 0001). Read `GLOSSARY.md` and `docs/adr/` before working here.

## Public repo

- Paths in code, tests, docs and commits use `$HOME`, `~` or a temp dir. Real home directories, usernames, hostnames and the tablet's serial stay out of the repo: the serial lives only in the Host's config under `~/.config` and in devlab's machine config.

## Done

Work is done when the gate passes. `bun run gate` runs it, and `.github/workflows/ci.yml` runs the same scripts on every pull request:

- `gate:host`: in `host/`, `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings` and the Host's tests, which drive the built binary with a fake `/proc` and a fake `adb` on PATH.
- `gate:contract`: the contract checks. Every example in `contract/examples/v1` passes the v1 schema, and every one in `contract/examples/future` fails it; every example in `contract/examples/cockpit-feed-v4` passes the cockpit feed's schema, and every one in `contract/examples/cockpit-feed-v4-refused` fails it, as does every member, label and text that could name a holder, slot owner or waiter. Every example in `contract/examples/command-v1` passes the Command's v1 schema, and every one in `contract/examples/command-refused` fails it. Every example in `contract/examples/pulse-v1` passes the Pulse's v1 schema, and every one in `contract/examples/pulse-refused` fails it.
- `gate:gas`: in `android/gas/`, the Rust crate that solves the sky's gas, `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings` and its tests, on the PC. They run the plain path of the sums in `lanes.rs`; the NEON path runs only on the tablet.
- `gate:app`: the app's JVM unit tests (`./gradlew :app:testDebugUnitTest` in `android/`). They need neither the gas's library nor the NDK.
- `gate:scripts`: `bun lint --no-script --flavor=oxlint --deny-warnings scripts` (the `correctness` and `suspicious` categories, set in `.oxlintrc.json`), then `bun test scripts`: the deploy and provision scripts against a fake Gradle and a fake adb, the Host's install script (its camera udev rule) against a fake cargo, systemctl, `sudo` and `id`, and the release key script.

The gate never touches a device. What only the tablet can show (`bun run deploy`, the live demo) is checked by hand once the tablet is plugged in, inside the rules of ADR 0001.

## Releases

- Nothing to do: `security-release.yml` releases security fixes the same day and everything else weekly, and merging the release PR (`release-pr.yml` keeps it current) releases that day. A major version waits for the owner to merge that PR: never merge it for them.
- Never bump the version on `main` yourself: an untagged version there is released at once. What a user would notice goes under Unreleased in `CHANGELOG.md` and becomes the release notes.
- The app's release key never goes to GitHub: a release's APK is unsigned, and `bun run deploy` is what updates the tablet.
- `CONTRIBUTING.md`, Releases, has the undo, the dry run and the release by hand.

## Flakes

- Log every flaky failure in `docs/flakes.md`.

## Agent skills

### Issue tracker

GitHub issues on `CPT-Dawn/CockPit` through `gh`, with sub-issues and native blocked-by edges. See `docs/agents/issue-tracker.md`.

### Triage labels

The five canonical names, unchanged. See `docs/agents/triage-labels.md`.

### Domain docs

Single context: `GLOSSARY.md` and `docs/adr/` at the root. See `docs/agents/domain.md`.

<!-- gantry:begin: gantry init writes this section; edit outside it -->
## Gantry

- Agent-first: agents write, review, land and maintain the code here. The owner decides what the product does and does not read the code, so what no check proves, nobody has checked. A rule that matters is a check whose failure says the fix, and prose holds only what a check can't.
- The next agent starts cold and copies the code it finds. Keep one way to do each thing: a change moves every caller, deletes the path it replaces, and corrects the docs and comments that describe it. Keep an old path only for released builds, saved data or outside users that need it, and say which.
- Tests: take the expected value from the spec, never from what the code returns, and see each new test fail without its change. Loosening, skipping or deleting a check to get to green needs a reason from the spec, in the commit.
- Gate: `bun run gate`
- Verify: `bun run gate`
- Work is done when the gate passes. The verify is the full run: once, after review, before the push.
- Hooks: Gantry's hooks watch every tool call. A command they refuse says why: do what it says, never work around it.
- Lab: this repo declares no stacks or devices, so it takes no devlab lease.
<!-- gantry:end -->
