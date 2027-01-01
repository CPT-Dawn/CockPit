<div align="center">

<img src="assets/logo.svg" width="96" alt="CockPit logo">

# CockPit

**A spare tablet, promoted to mission control.**

A desk display for one Linux PC. A small Rust Host measures the machine and [Gantry](https://github.com/CPT-Dawn/Gantry),<br>
and an old Android tablet draws all of it on its own GPU.<br>
The PC sends one line of JSON every two seconds and a short one 30 times a second while music plays, and the tablet does all the drawing.

[![Gate](https://img.shields.io/github/actions/workflow/status/CPT-Dawn/CockPit/ci.yml?branch=main&style=flat-square&label=gate)](https://github.com/CPT-Dawn/CockPit/actions/workflows/ci.yml)
[![Host](https://img.shields.io/badge/host-rust-orange?style=flat-square&logo=rust)](host)
[![App](https://img.shields.io/badge/app-kotlin%20%C2%B7%20compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](android)
[![Android](https://img.shields.io/badge/android-8.1-3DDC84?style=flat-square&logo=android&logoColor=white)](android)
[![License](https://img.shields.io/badge/license-MIT%20%2F%20Apache--2.0-blue?style=flat-square)](#licence)

[What's on it](#whats-on-the-glass) · [How it works](#how-it-works) · [Setup](docs/setup.md) · [Contract](contract/README.md) · [Glossary](GLOSSARY.md)

<img src="assets/full-view.webp" width="100%" alt="The CockPit's full view while a song plays: the CPU as an eclipse, with memory's ocean and the GPU's ringed planet beside it, network and disk streams at the edges and gas in the album's red, violet and blue swirling behind them, then the Docket, harness quotas, queue and CI panels, and the clock and sound deck at the foot">

<sub>The full view on the tablet, 1280×800, while a song plays. The numbers are made up, and so is the song.</sub>

</div>

> [!NOTE]
> **This is a personal project.** It's built for one PC, one Lenovo TB-X304L and one desk, and it's public for the free CI. If something here gives you an idea, or you spot a bug, [open an issue](https://github.com/CPT-Dawn/CockPit/issues). Just know that the roadmap is whatever annoys me next.

## What's on the glass

- **The PC.** The top of the screen is a windshield onto deep space. The CPU is a total eclipse whose corona grows with each core's load, memory is a planet filled with as much ocean as you have RAM in use, and the GPU is a ringed giant that storms when it works. Network and disk traffic streams into the star and out of it. The nebula behind them is a real flow, solved on the tablet: the star's wind blows it round the planets, and your finger stirs it. Rest a finger on the open sky and it opens a gravity well. When a reading crosses a threshold, the panel it belongs to glows in the warning colour.
- **Gantry.** The harnesses' quota windows, lab leases, any repo whose CI isn't green, and the Docket. The Docket counts every open issue and PR across my repos as mine to triage, build or review, as agents' work, or as parked. Closing one sends a shooting star across the windshield.
- **The desk.** A clock, a sound deck, and Now Playing, where every song gets a planet of its own in its album's colours. The planet's moon goes round once per song, and the whole sky dances to the music. Each drum bends it, the bass stands up in fountains, and each side answers its own speaker. When the bass comes back after a quiet part, a tsunami of the album's colours rolls in from both edges and clashes over the star on the beat.
- **Controls.** Tap the fan rotors to switch between Auto and Max, drag the volume, flip the mic and camera, skip a track. A Control shows as pending until the PC reports back, so the tablet never shows a switch the PC didn't flip.
- **Standby.** When the PC goes idle or locks, the CockPit dims to a clock, a few glances and any alerts over a planet's edge, where the sun rises and sets with the time of day. The stars, the constellations and the moon's phase are the real ones for that hour. When the PC sleeps, turns off or is unplugged, the tablet's screen goes off 15 seconds later, and it comes back on with the PC.

## Why it's built this way

- **The PC barely notices it.** The tablet renders every gauge and animation itself. The Host only measures and sends Snapshots, plus seventeen numbers 30 times a second while music plays, and when the tablet is unplugged it sends nothing. Streaming the screen would have made the PC pay for every frame. ([ADR 0001](docs/adr/0001-tablet-renders-pc-sends-snapshots.md))
- **No open ports.** The app listens on the tablet's loopback, and the Host dials in through adb, so nothing on the PC or the network has a port to knock on. Commands from the touchscreen ride back up the same Link. ([ADR 0002](docs/adr/0002-commands-ride-the-link-back-up.md))
- **It hears the music, never the room.** The Host listens to what the PC plays, never to a microphone, and only eight loudness figures, a drum hit and eight left-to-right positions leave it. ([ADR 0005](docs/adr/0005-the-music-rides-the-link-as-a-pulse.md))
- **Missing a Snapshot costs nothing.** Each Snapshot is complete in itself. If one is lost, the next one is just as good.
- **It's a kiosk.** The app is the tablet's device owner. It pins itself in lock-task mode, serves as the home screen, boots into itself, and its screen is on while the PC is.
- **The contract comes first.** Both sides test against the same JSON Schemas in [`contract/`](contract/README.md), so the Host and the app can't drift apart unnoticed.

## How it works

```mermaid
flowchart LR
    subgraph pc [PC]
        sys["/proc · /sys · logind<br/>PipeWire · MPRIS"] --> host["Host<br/><sub>Rust · systemd user service</sub>"]
        gantry["Gantry daemon<br/><sub>cockpit feed</sub>"] --> host
    end
    subgraph tablet [Tablet]
        app["CockPit app<br/><sub>Kotlin · Compose · OpenGL ES</sub>"]
    end
    host -- "Snapshots and Pulses, one JSON line each<br/>dialled through adb" --> app
    app -. "Commands<br/>(fans, volume, mic, camera, playback)" .-> host
```

| Part | Built with | Lives in |
| --- | --- | --- |
| Host | Rust, as a systemd user service | [`host/`](host) |
| App | Kotlin, Jetpack Compose and OpenGL ES 3.0 for Android 8.1 (API 27) | [`android/`](android) |
| Gas | Rust with NEON, as a library in the app: the flow the sky is made of | [`android/gas/`](android/gas) |
| Contract | JSON Schema 2020-12, with examples both sides check | [`contract/`](contract) |
| Scripts | Bun: deploy, provision, install the Host | [`scripts/`](scripts) |

## Setup

The short version: reserve the tablet from devlab, install the Host, deploy the signed APK, then provision the tablet as the device owner.

```sh
bun run host:install   # build the Host, start the cockpit-host user service
bun run deploy         # build, sign and install the release APK
bun run provision      # once, on a freshly reset tablet
```

The long version is in [docs/setup.md](docs/setup.md). Read it before the first deploy. It covers keeping the tablet away from the agents' device lab and where the signing key lives. It also explains why the only way back to a plain tablet is a factory reset.

## Checks

```sh
bun run gate
```

This runs what CI runs on every pull request: the Host's fmt, clippy and tests, which run against a fake `/proc` and a fake `adb`, then the contract checks, the gas's fmt, clippy and tests, the app's JVM unit tests, and the scripts' tests. The gate never touches a device.

## Documentation

| Page | What it covers |
| --- | --- |
| [Setup](docs/setup.md) | Reserving the tablet, the Host, deploy, provisioning, the release key |
| [Contract](contract/README.md) | The wire format, versions, and every reading a Snapshot carries |
| [Glossary](GLOSSARY.md) | Host, Snapshot, Link, Standby, Control and the rest |
| [Decisions](docs/adr/) | Why the tablet renders and the PC only sends |
| [Contributing](CONTRIBUTING.md) | The checks, and how releases go out by themselves |

## Licence

Licensed under either of [Apache License, Version 2.0](LICENSE-APACHE) or [MIT licence](LICENSE-MIT), at your option.

The fonts in [`android/fonts`](android/fonts) keep their own licences, which [its README](android/fonts/README.md) lists. The star catalogue comes from d3-celestial under the BSD licence in [`android/sky`](android/sky/README.md).
