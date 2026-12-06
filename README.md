# CockPit

A desk display on a spare Android tablet: a Rust **Host** on the PC pushes **Snapshots** over `adb reverse` to a Kotlin app that renders them. See `GLOSSARY.md` and `docs/adr/`.

## Layout

- `contract/`: the Snapshot schema and example documents both sides test against.
- `host/`: the Host, a Rust binary run as a systemd user service (`packaging/cockpit-host.service`).
- `android/`: the app, Kotlin and Jetpack Compose for Android 8.1 (API 27).
- `scripts/`: `bun run deploy`, `bun run provision` and `bun run host:install`.

## Run it

1. Copy `packaging/host.example.toml` to `~/.config/cockpit/host.toml` and set the tablet's serial. The serial stays there, out of the repo.
2. `bun run host:install` builds the Host and starts it as the `cockpit-host` user service.
3. `bun run deploy` builds the release APK, signs it, and installs it on the tablet by that serial. The release key lives in 1Password (item `cockpit-signing-release` in the Dev vault, fields `keystore_base64` and `password`); `dots secrets pull` writes it to `.signing.local.json`, gitignored at mode 600, from the template in `.op/pull/`. The tablet accepts updates only with the same key, so it is made once and kept.
4. `bun run provision`, once, on the freshly reset tablet after its first deploy: it makes the CockPit the device owner and starts it. From then on the CockPit pins itself in lock-task mode with no status or navigation bar, is the home screen, comes up after every reboot, and keeps the screen from timing out while plugged in. It acts on no touch, swipe or key that reaches it. Android 8.1 still lets an edge swipe flash the bars, which the CockPit hides again at once, and it closes the power menu a long press brings up; the power button itself reaches no app, so a short press still turns the screen off (another turns it back on). To power the tablet off, run `adb shell reboot -p`. The tablet accepts a device owner only while it has no accounts, no second user and no other owner; provision stops with dpm's reason when it refuses. Running it again changes nothing. Later deploys update the app in place and keep it the owner.

A device owner cannot be removed over adb, and Android refuses to uninstall it: a factory reset (from the recovery menu) is the way back to a plain tablet.

### Making the release key (owner, once)

Nothing below prints the key or its password: keytool asks for the password, and the encoded key goes to the clipboard.

```sh
keytool -genkeypair -keystore "$XDG_RUNTIME_DIR/cockpit.p12" -storetype PKCS12 -alias cockpit \
  -keyalg RSA -keysize 4096 -validity 36500 -dname CN=CockPit
base64 -w0 "$XDG_RUNTIME_DIR/cockpit.p12" | wl-copy   # paste into the item's keystore_base64 field
wl-copy --clear
rm "$XDG_RUNTIME_DIR/cockpit.p12"
```

Store the password you gave keytool in the item's `password` field, then run `dots secrets pull`.

## Check it

`bun run gate` runs what CI runs on every pull request; see "Done" in `AGENTS.md`.
