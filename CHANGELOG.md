# Changelog

What changes for whoever runs the CockPit, newest first. Versions follow [Semantic Versioning](https://semver.org).

## Unreleased

## [1.1.2] - 2027-01-01

- A release now has the Host as a download for x86_64 Linux, and the app as an unsigned APK, with checksums and GitHub's build attestation. [How to install them](https://github.com/CPT-Dawn/CockPit/blob/main/docs/setup.md#from-a-release).
- The app is built with the 2027 versions of its libraries and of the NDK.

## [1.1.1] - 2027-01-01

An automatic security release. Nothing to change in your setup.

### Security

- zbus moves to 6.12.0 (RUSTSEC-2026-0752: A deadlock can stop a D-Bus service from answering calls).

## [1.1.0] - 2026-12-31

The sky moves with the PC and the music, and the zbus security advisory is closed. The feed stays at version 4.

To build the app you now need the Rust target `aarch64-linux-android` and the NDK that [docs/setup.md](docs/setup.md) names. The Host now runs `gantry` where it ran `factory`, so install Gantry 2.0.0 with it.

### New

- The gauges give way to a drawn sky: the CPU is an eclipse, memory an ocean, the GPU a giant planet, and each song a planet of its own.
- The sky is filled with simulated gas. The CPU, GPU, memory, network and disks give it off as they work, and the fans draw it in as hard as they really turn.
- The Host reads the beat of the music that plays, without the microphone, and the sky moves to it.
- A finger resting on the screen pulls the gas towards it.
- The tablet's screen sleeps and wakes with the PC.
- A CI row says when only security checks failed on main, and when main is still being checked.

### Changed

- The screen dims down to 15 %. The limit was 20 %.
- The app no longer looks for knocks on the tablet.

### Fixed

- A low tablet battery raises an alert. An empty battery was drawn green and full.

### Security

- zbus moves to 6.11.1 for RUSTSEC-2026-0724 and RUSTSEC-2026-0740, where one D-Bus message could cut the Host off from the bus.

## [1.0.0] - 2026-12-22

The first tagged release. The tablet reads one feed from the factory, version 4, and nothing older: the schemas, examples and code for versions 2 and 3 are gone.

- The Host relays a feed of another version unchanged and still raises its alerts. The app shows the rest of the Snapshot without it.
- The gate checks the feed schema against its examples, and Factory pins the same file.

[1.1.2]: https://github.com/CPT-Dawn/CockPit/releases/tag/v1.1.2
[1.1.1]: https://github.com/CPT-Dawn/CockPit/releases/tag/v1.1.1
[1.1.0]: https://github.com/CPT-Dawn/CockPit/releases/tag/v1.1.0
[1.0.0]: https://github.com/CPT-Dawn/CockPit/releases/tag/v1.0.0
