# CockPit

A desk display on a spare Android tablet: a Rust **Host** on the PC pushes **Snapshots** over a **Link** it dials through adb to a Kotlin app that renders them. See `GLOSSARY.md` and `docs/adr/`.

## Layout

- `contract/`: the Snapshot schema and example documents both sides test against.
- `host/`: the Host, a Rust binary run as a systemd user service (`packaging/cockpit-host.service`).
- `android/`: the app, Kotlin and Jetpack Compose for Android 8.1 (API 27).
- `scripts/`: `bun run deploy`, `bun run provision` and `bun run host:install`.

## Run it

1. Reserve the tablet from devlab before its USB debugging is ever on, so no agent's lease on this PC's shared devices can reach it. First make sure the devlab you run honours `reservedDevices` (Factory#212 or later; update it if not). Then, with USB debugging still off (plugged in that way the tablet is invisible to adb and so to devlab), read its adb serial from what it reports over USB: `lsusb -v` shows it as `iSerial`; the serial on its box or in its Settings is a different one. Add that serial to `reservedDevices` in devlab's machine config (`~/.config/devlab/config.json`). Only then turn USB debugging on, and before anything else check that `devlab status` doesn't list the tablet; if it does, turn USB debugging off at once and fix the config. Like every serial, it stays out of the repo.
2. Copy `packaging/host.example.toml` to `~/.config/cockpit/host.toml` and set the tablet's serial. The serial stays there, out of the repo.
3. `bun run host:install` builds the Host and starts it as the `cockpit-host` user service. It also installs, through `sudo`, the udev rule that lets your group turn the camera off and on (`packaging/70-cockpit-camera.rules.in`).
4. `bun run deploy` builds the release APK, signs it, and installs it on the tablet by that serial. The release key lives in 1Password (item `cockpit-signing-release` in the Dev vault, fields `keystore_base64` and `password`); `dots secrets pull` writes it to `.signing.local.json`, gitignored at mode 600, from the template in `.op/pull/`. The tablet accepts updates only with the same key, so it is made once and kept.
5. `bun run provision`, once, on the freshly reset tablet after its first deploy: it makes the CockPit the device owner and starts it. From then on the CockPit pins itself in lock-task mode with no status or navigation bar, is the home screen, comes up after every reboot, and keeps the screen from timing out while plugged in. It acts on no touch, swipe or key that reaches it. Android 8.1 still lets an edge swipe flash the bars, which the CockPit hides again at once (no app without root can stop that, and the owner accepted it on #1, since the CockPit is never touched), and it closes the power menu a long press brings up; the power button itself reaches no app, so a short press still turns the screen off (another turns it back on). To power the tablet off, run `adb shell reboot -p`. The tablet accepts a device owner only while it has no accounts, no second user and no other owner; provision stops with dpm's reason when it refuses. Running it again changes nothing. Later deploys update the app in place and keep it the owner.

A device owner cannot be removed over adb, and Android refuses to uninstall it: a factory reset (from the recovery menu) is the way back to a plain tablet.

### Making the release key (owner, once)

Run these from your own terminal, signed in to the 1Password CLI, with `jq` installed. Nothing below prints the key or its password, puts either on the clipboard, or passes either as a command's argument, where other processes could read it: `read -rs` takes the password without echoing it, keytool and jq read it from the environment, the key and its base64 text stay in a fresh `mktemp -d` folder (yours alone) outside every checkout, jq builds the item from them as a JSON template that `op item create -` reads on stdin, and the 1Password CLI's output goes to `/dev/null`.

```sh
keydir=$(mktemp -d)
read -rs -p 'Release key password: ' COCKPIT_STOREPASS; echo
export COCKPIT_STOREPASS
keytool -genkeypair -keystore "$keydir/cockpit.p12" -storetype PKCS12 -alias cockpit \
  -keyalg RSA -keysize 4096 -validity 36500 -dname CN=CockPit -storepass:env COCKPIT_STOREPASS
base64 -w0 "$keydir/cockpit.p12" > "$keydir/keystore.b64"
jq -n --rawfile keystore "$keydir/keystore.b64" '{
  title: "cockpit-signing-release", category: "PASSWORD", fields: [
    {id: "password", type: "CONCEALED", purpose: "PASSWORD", label: "password", value: env.COCKPIT_STOREPASS},
    {id: "keystore_base64", type: "CONCEALED", label: "keystore_base64", value: $keystore}
  ]}' | op item create --vault Dev - > /dev/null
unset COCKPIT_STOREPASS
rm -r "$keydir"
```

Then run `dots secrets pull`.

## Check it

`bun run gate` runs what CI runs on every pull request; see "Done" in `AGENTS.md`.
