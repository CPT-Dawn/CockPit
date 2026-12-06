# The tablet renders everything; the PC only sends snapshots over adb reverse

The CockPit runs as a native Android app on the tablet, which draws every gauge and animation on its own GPU. The PC runs one small host service that measures the system, relays the factory's bar feed unchanged, and pushes the result to the app as small JSON snapshots through `adb reverse`, so both ends listen only on localhost and no port opens on the network. The tablet is a spare Lenovo TB-X304L (Snapdragon 425, 2 GB RAM, Android 8.1) that does nothing else, so its resources are spent freely; the PC's are not.

## Considered Options

- **A custom OS on the tablet** (postmarketOS or bare Linux). Rejected: support for this model is uncertain, bring-up takes weeks, and most such ports lose GPU acceleration, which the animations need.
- **The PC renders and streams the screen** (scrcpy, VNC). Rejected: the PC pays for every frame, which breaks the rule that the CockPit must not load the PC.
- **A WebView app with a TypeScript UI.** Rejected: Android 8.1's WebView is frozen on an old Chromium, takes 150–250 MB of the tablet's 2 GB, and stutters on glow effects on an Adreno 308.
- **Rust with raw OpenGL ES on the tablet.** Rejected: text and layout would become a project of their own.

## Consequences

- The app is Kotlin with Jetpack Compose, drawing on Canvas; it runs as the device owner in lock-task mode, starts on boot and keeps the screen on.
- The tablet stays plugged in by USB with adb on, so the lab (devlab) must be told to leave it alone: it is a reserved device in the machine's devlab config, never leased, prepared or probed.
- The PC sends data at the rate it is measured (system stats about once a second, the bar feed as the factory refreshes it); smooth motion between samples is the app's job.
- The factory stays the only measurer of factory data (Factory ADR 0001); the host only relays its bar feed.
