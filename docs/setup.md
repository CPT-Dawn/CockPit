# Setting up the CockPit

From a factory-fresh tablet to a pinned, always-on desk display. The [README](../README.md) has the overview.

## Run it

1. Reserve the tablet from devlab before its USB debugging is ever on, so no agent's lease on this PC's shared devices can reach it. First make sure the devlab you run honours `reservedDevices` (Factory#212 or later; update it if not). Then, with USB debugging still off (plugged in that way the tablet is invisible to adb and so to devlab), read its adb serial from what it reports over USB: `lsusb -v` shows it as `iSerial`; the serial on its box or in its Settings is a different one. Add that serial to `reservedDevices` in devlab's machine config (`~/.config/devlab/config.json`). Only then turn USB debugging on, and before anything else check that `devlab status` doesn't list the tablet; if it does, turn USB debugging off at once and fix the config. Like every serial, it stays out of the repo.
2. Copy `packaging/host.example.toml` to `~/.config/cockpit/host.toml` and set the tablet's serial. The serial stays there, out of the repo.
3. `bun run host:install` builds the Host and starts it as the `cockpit-host` user service. It also installs, through `sudo`, the udev rule that lets your group turn the camera off and on (`packaging/70-cockpit-camera.rules.in`).
4. The APK holds one library in Rust, the sky's gas (`android/gas`), which Gradle has cargo build and the NDK's clang link. Once per PC, run `rustup target add aarch64-linux-android` and `sdkmanager "ndk;30.0.16248370"`, the version `android/app/build.gradle.kts` names.
5. `bun run deploy` builds the release APK, signs it, and installs it on the tablet by that serial. The release key lives in 1Password (item `cockpit-signing-release` in the Dev vault, fields `keystore_base64` and `password`); `dots secrets pull` writes it to `.signing.local.json`, gitignored at mode 600, from the template in `.op/pull/`. The tablet accepts updates only with the same key, so it is made once and kept.
6. `bun run provision`, once, on the freshly reset tablet after its first deploy: it makes the CockPit the device owner and starts it. From then on the CockPit pins itself in lock-task mode with no status or navigation bar, is the home screen, comes up after every reboot, and keeps its screen on while the PC is there. Without the PC the screen goes off after the 15 s that provision sets as the tablet's screen timeout, and the PC's first Snapshot switches it on again. It acts on no touch, swipe or key that reaches it. Android 8.1 still lets an edge swipe flash the bars, which the CockPit hides again at once (no app without root can stop that, and the owner accepted it on #1, since the CockPit is never touched), and it closes the power menu a long press brings up; the power button itself reaches no app, so a short press still turns the screen off, until another press or until the PC goes and comes back. To power the tablet off, run `adb shell reboot -p`. The tablet accepts a device owner only while it has no accounts, no second user and no other owner; provision stops with dpm's reason when it refuses. Running it again changes nothing. Later deploys update the app in place and keep it the owner.

A device owner cannot be removed over adb, and Android refuses to uninstall it: a factory reset (from the recovery menu) is the way back to a plain tablet.

### From a release

Each [release](https://github.com/CPT-Dawn/CockPit/releases) has the Host for x86_64 Linux with glibc 2.39 or newer. It takes the place of step 3, and needs no Rust:

```sh
gh release download --repo CPT-Dawn/CockPit --pattern 'cockpit-host-*'
sha256sum -c cockpit-host-*.sha256
tar -xzf cockpit-host-*-x86_64-linux.tar.gz && cd cockpit-host-*-x86_64-linux/
install -Dm755 -t ~/.local/bin cockpit-host
install -Dm644 -t ~/.config/systemd/user cockpit-host.service
systemctl --user daemon-reload && systemctl --user enable cockpit-host && systemctl --user restart cockpit-host
sed "s/@GROUP@/$(id -gn)/" 70-cockpit-camera.rules.in | sudo tee /etc/udev/rules.d/70-cockpit-camera.rules > /dev/null
sudo udevadm control --reload && sudo udevadm trigger --action=add --subsystem-match=usb --attr-match=bInterfaceClass=0e
```

The app is there as `cockpit-<version>-unsigned.apk`. Android installs only a signed one, so sign it first with `apksigner` from the SDK's build tools and a key of your own. A tablet that already runs the CockPit takes it only with the key it was first installed with, so step 5 is the way to update that one. [SECURITY.md](../SECURITY.md#checking-a-release) says how to check who built a download.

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
