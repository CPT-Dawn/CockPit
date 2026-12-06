# CockPit

A desk display on a spare Android tablet: a Rust **Host** on the PC pushes **Snapshots** over `adb reverse` to a Kotlin app that renders them. See `GLOSSARY.md` and `docs/adr/`.

## Layout

- `contract/`: the Snapshot schema and example documents both sides test against.
- `host/`: the Host, a Rust binary run as a systemd user service (`packaging/cockpit-host.service`).
- `android/`: the app, Kotlin and Jetpack Compose for Android 8.1 (API 27).
- `scripts/`: `bun run deploy` and `bun run host:install`.

## Run it

1. Copy `packaging/host.example.toml` to `~/.config/cockpit/host.toml` and set the tablet's serial. The serial stays there, out of the repo.
2. `bun run host:install` builds the Host and starts it as the `cockpit-host` user service.
3. `bun run deploy` builds the release APK and installs it on the tablet by that serial. The first run makes the signing key in `~/.local/share/cockpit/` (mode 600); keep it, since the tablet accepts updates only with the same key.

## Check it

`bun run gate` runs what CI runs on every pull request; see "Done" in `AGENTS.md`.
