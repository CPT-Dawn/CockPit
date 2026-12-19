# CockPit

A desk display on a spare Android tablet: a Rust **Host** on the PC pushes **Snapshots** over a **Link** it dials through adb to a Kotlin app that renders them (ADR 0001). Read `GLOSSARY.md` and `docs/adr/` before working here.

## Public repo

- Paths in code, tests, docs and commits use `$HOME`, `~` or a temp dir. Real home directories, usernames, hostnames and the tablet's serial stay out of the repo: the serial lives only in the Host's config under `~/.config` and in devlab's machine config.

## Done

Work is done when the gate passes. `bun run gate` runs it, and `.github/workflows/gate.yml` runs the same scripts on every pull request:

- `gate:host`: in `host/`, `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings` and the Host's tests, which drive the built binary with a fake `/proc` and a fake `adb` on PATH.
- `gate:contract`: the contract checks. Every example in `contract/examples/v1` passes the v1 schema, and every one in `contract/examples/future` fails it; every example in `contract/examples/cockpit-feed-v2` passes the cockpit feed's v2 schema and every one in `contract/examples/cockpit-feed-v3` its v3 schema, which refuses every one in `contract/examples/cockpit-feed-v3-refused`, and the same for v4 in `contract/examples/cockpit-feed-v4` and `contract/examples/cockpit-feed-v4-refused`; every one of these schemas refuses every member, label and text that could name a holder, slot owner or waiter. Every example in `contract/examples/command-v1` passes the Command's v1 schema, and every one in `contract/examples/command-refused` fails it.
- `gate:app`: the app's JVM unit tests (`./gradlew :app:testDebugUnitTest` in `android/`).
- `gate:scripts`: `bun lint --no-script --flavor=oxlint --deny-warnings scripts` (the `correctness` and `suspicious` categories, set in `.oxlintrc.json`), then `bun test scripts`: the deploy and provision scripts against a fake Gradle and a fake adb, the Host's install script (its camera udev rule) against a fake cargo, systemctl, `sudo` and `id`, and the release key script.

The gate never touches a device. What only the tablet can show (`bun run deploy`, the live demo) is checked by hand once the tablet is plugged in, inside the rules of ADR 0001.

## Flakes

- Log every flaky failure in `docs/flakes.md`.

## Agent skills

### Issue tracker

GitHub issues on `CPT-Dawn/CockPit` through `gh`, with sub-issues and native blocked-by edges. See `docs/agents/issue-tracker.md`.

### Triage labels

The five canonical names, unchanged. See `docs/agents/triage-labels.md`.

### Domain docs

Single context: `GLOSSARY.md` and `docs/adr/` at the root. See `docs/agents/domain.md`.

<!-- factory:begin: factory init writes this section; edit outside it -->
## Factory

- Gate: `bun run gate`
- Verify: `bun run gate`
- Work is done when the gate passes. The verify is the full run: once, after review, before the push.
- Hooks: the factory's hooks watch every tool call. A command they refuse says why: do what it says, never work around it.
- Lab: this repo declares no stacks or devices, so it takes no devlab lease.
<!-- factory:end -->
