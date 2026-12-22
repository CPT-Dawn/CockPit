# The tablet renders everything; the PC only sends snapshots, over a link it dials through adb

The CockPit runs as a native Android app on the tablet, which draws every gauge and animation on its own GPU. The PC runs one small host service that measures the system, relays the factory's bar feed unchanged, and pushes the result to the app as small JSON snapshots over a link it dials through the adb server. The app listens only on the tablet's loopback, and the PC opens no listening port for it, so no port opens on the network and no process on the PC can connect in to the Host. The tablet is a spare Lenovo TB-X304L (Snapdragon 425, 2 GB RAM, Android 8.1) that does nothing else, so its resources are spent freely; the PC's are not.

## Considered Options

- **A custom OS on the tablet** (postmarketOS or bare Linux). Rejected: support for this model is uncertain, bring-up takes weeks, and most such ports lose GPU acceleration, which the animations need.
- **The PC renders and streams the screen** (scrcpy, VNC). Rejected: the PC pays for every frame, which breaks the rule that the CockPit must not load the PC.
- **A WebView app with a TypeScript UI.** Rejected: Android 8.1's WebView is frozen on an old Chromium, takes 150–250 MB of the tablet's 2 GB, and stutters on glow effects on an Adreno 308.
- **Rust with raw OpenGL ES on the tablet.** Rejected: text and layout would become a project of their own.
- **The app connects to the Host through `adb reverse`** (the first design). Rejected (#26): the Host had to listen on a localhost port, and adb's connections reach it from 127.0.0.1 like any local process's, so any process on the PC could open connections and push the tablet's link out.
- **The Host connects through `adb forward`.** Rejected: the adb server then listens on a localhost port for it, which only moves the open port.
- **A shared token** that deploy writes into the app. Rejected: the Host would still listen, and the token is one more secret to keep.

## Consequences

- The Host dials the app on each arrival of the tablet, the way `adb forward` does inside but with no listening socket: it asks the adb server for `host:transport:<serial>`, then `tcp:47800`, and the server carries that stream to the app's port on the tablet's loopback. It keeps one link and dials again as soon as it drops, though never sooner than a second after its last dial, so an app that keeps dropping it is not hammered; then each second until the app answers.
- The app takes whatever stream reaches its port, and a newer one replaces the one before. A process on the PC that uses the adb server could dial it too and push the Host's link out (the Host then dials again). That is no new exposure: adb already lets any such process shell into the tablet, install or stop the app. On the PC the link is as safe as adb itself: nothing there reaches it without adb. On the tablet, any app could connect to the loopback port directly, but the tablet runs nothing besides the CockPit. Closing either gap would take a shared token, rejected above.
- The app is Kotlin with Jetpack Compose, drawing on Canvas; it runs as the device owner in lock-task mode and starts on boot.
- The tablet's screen is on while the Host's link is up, and goes off by the tablet's own timeout once it drops. The app keeps listening behind the dark screen, and the first Snapshot switches it on. The cable decides nothing, as a USB port can give power while the PC is off. The app does not use `lockNow()`, which turns a screen off at once: it needs an admin policy, and a restart of the Host would blink the screen.
- The tablet stays plugged in by USB with adb on, so the lab (devlab) must be told to leave it alone: it is a reserved device in the machine's devlab config, never leased, prepared or probed.
- The PC sends data at the rate it is measured (system stats at the Host's cadence, every 2 s by default, the bar feed as the factory refreshes it); smooth motion between samples is the app's job.
- The factory stays the only measurer of factory data (Factory ADR 0005); the host only relays its bar feed.
