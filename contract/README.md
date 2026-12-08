# The Snapshot contract

The Host sends Snapshots to the app; this folder is what both sides agree on, and both test against it.

## Wire

- The app listens on `127.0.0.1:47800` on the tablet. The Host dials it through the adb server (see below), so the PC listens on no port. The Host keeps one link; the app takes a newer link in place of the one before.
- The Host writes one Snapshot per line: UTF-8 JSON, ended by `\n`. Each Snapshot is complete in itself, so a reader that misses one loses nothing.
- The app writes Commands up the same link, one per line (see Commands below, and ADR 0002). The Host reads Commands only from the link it dialed, so a process that pushes the Host's link out reaches only the app, never the Host.
- The Host sends at its `cadence_ms` (every 2 s by default) while the tablet is present and the PC is in use, and nothing while the tablet is absent. News the Host hears rather than measures (a change of presence, of the bar feed or its staleness, or of the track) goes out at once in use too, without waiting for the beat, and the next beat then comes a full cadence after it; what it measures (the PC's backlight, the alerts) changes by the next beat at the latest, since every Snapshot carries fresh readings. While the PC is idle or locked (Standby) it sends only on news: a change of presence, of the bar feed or its staleness, of the track, of the PC's backlight, or of the alerts (one arising, clearing or changing tone: not a reading that moves within its alert, for which it measures every 5 s); a link the Host has just dialled gets one Snapshot at once.
- The Host sends its first Snapshot only once logind has said whether the user's session is locked and the Host listens for logind's sleep news, or logind failed to answer, however long its answers take together (each one comes within the Host's patience or counts as a failure), and once Wayland has said whether the PC is idle, or failed to, or 15 s have passed. So a Host that starts beside a locked PC never calls it active, and, unless logind fails to let it, the app hears nothing from the Host before the Host listens for sleep.
- Before the PC sleeps the Host closes the app's link, so the app goes black, and dials it again once the PC has woken; it dials nothing while the PC sleeps. It holds a logind delay lock on sleep for this, when logind grants one, and lets it go once it has shut its end of the link and of any dial under way. adb carries that close to the tablet on its own time, as it does for every link: a dial adb had already passed to the tablet may reach the app and end at once, with no Snapshot on it. Without one (logind refused it; the Host asks again each time the PC wakes) the Host still closes the link when logind says the PC is about to sleep, but the PC may sleep first; the link then drops with the USB link.

## Versions

- `snapshot.v1.schema.json` is version 1 (JSON Schema 2020-12). A Snapshot carries its version in `version`.
- Readers ignore fields they do not know, so v1 may gain optional fields without a new version. A change that would mislead an old reader (a field removed, renamed, or given a new meaning) is a new version.
- A reader shows "update the app" for any version it does not know.

## Readings

- `system` holds the PC's readings; the schema describes each. Every reading is optional: the Host leaves out what it cannot read, and a PC without an NVIDIA GPU sends no `gpu`.
- The CPU's loads (`cpu.load_percent`, `cpu.core_load_percent`) and the disk and network rates (`*_bytes_per_second`) compare two of the Host's samples, so the first Snapshot after the Host starts measuring may lack them, and so does a Snapshot in which a counter went backwards or a link or device appeared or vanished by name since the last. The Host matches links and devices by name only: a link replaced by another of the same name whose counters happen to be higher gives one wrong rate. The GPU's `load_percent` comes from the GPU itself.

## The backlight

- `system.backlight_fraction` is the PC's display backlight from 0 to 1: `brightness` over `max_brightness` of a device under `/sys/class/backlight`, which `brightnessctl` sets. With several devices the Host takes a `firmware` one over a `platform` one over a `raw` one, as the kernel's ABI advises, and the first by name among equals. A PC without one sends none, and so does one whose device cannot be read or has a maximum of 0 (the Host logs that once).
- The app follows it: its window brightness is 20 % + 80 % of the fraction, linear and unrounded, so the PC's 0 % gives 20 % (its 1 % 20.8 %), 50 % gives 60 % and 100 % gives 100 %; the app hands that value to the window as it is, as a float, and Android sets its backlight in its own steps; the backlight never goes below 20 % while it follows. Standby's backlight takes a third of that level, down to 20 %, and its black shade takes off the rest, at most half, so a dimmer PC never gets a brighter Standby; below the PC's 12.5 % Standby rests at its darkest, a tenth of full light. A Snapshot without the field leaves the tablet at its own brightness, as before.
- A change shows within one Snapshot: in use by the next beat at the latest, in Standby as news (the Host measures every 5 s there).

## The clock

- The tablet's own clock is not to be trusted (it may never have been set), so the app never reads it. Its clock and date run from each Snapshot's `generated_at`, kept going between Snapshots on the tablet's monotonic clock, and read in the PC's zone from `utc_offset_seconds`.

## Presence

- `presence` says whether someone is at the PC: `locked` while logind says the user's graphical session is locked (its `Lock` and `Unlock` signals and its `LockedHint`), else `idle` while Wayland's ext-idle-notify says the seat has had no input for the Host's `idle_minutes` (5 by default), else `active`. Only logind's own signals about the user's display session count, and the Host follows that session as logind moves it. Without logind the PC counts as unlocked and awake; without a compositor that offers ext-idle-notify, as in use. The Host tries a lost source again every 10 s.
- The app shows the full view while `active` and Standby while `idle` or `locked`. A Snapshot without `presence`, or with a value the app does not know, reads as `active`.

## The bar feed

- The Host runs `factory cockpit --json` while the tablet is present, at most once every 30 s, and ends a run that takes longer than its `feed_timeout_seconds` (30 by default). It never starts a run while one runs.
- `bar_feed.feed` is the factory's document as it printed it, with only the whitespace between tokens taken out: same keys, same order, same numbers. The factory owns its shape; the app reads chips (`glance`) and `sections` of version 1, which `factory bar` printed, and of version 2 (below), and ignores what it does not know: a row of an unknown `kind` is skipped, and an unknown or missing tone reads as muted.
- A run that fails, times out or prints no JSON object leaves the last good feed in place with `bar_feed.stale` set; the next good run clears it. Until a run has succeeded there is no `bar_feed`.
- A meter row's `until` is when its usage window resets; the app counts down to it in hours and minutes (`62h 14m`, rounded up), once a minute on its own clock.

## The cockpit feed, version 2

- `cockpit-feed.v2.schema.json` is the factory's feed of version 2 (JSON Schema 2020-12), which `factory cockpit --json` prints and the Host relays as `bar_feed.feed`. CockPit owns this contract; Factory pins a copy of the schema for its tests, so a change here is a contract change on both sides.
- It is built for the owner's glance: what is up or down, how loaded the PC is, each harness's quota, and the work in counts. It keeps version 1's shape, glance chips and sections of text and meter rows, so the app can render it as it does version 1.
- Its sections are Systems, Leads, Queue, Harnesses, Host, Lab and CI, each exactly once; the app shows them in the order given. There is at most one chip per section, with the section's `id`, and a section that is fine shows only as its chip's tone.
- A system that is up has no row. A Systems row is a system `down` or `unknown`, never in the `ok` tone, or the `stacks` while not all of them are up: a meter below 1 whose text counts those up out of the total (`3/4 up`), the two counts differing.
- It names no holder, slot owner or waiter, and the schema leaves no place for one. Every object is closed (no member the schema does not name: no `url`, `tooltip` or `note`). Every section's `title` is fixed, and a chip's `label` is one Nerd Font glyph, a single character of a Unicode Private Use Area. Every row's `label` comes from its section's own set: Systems names a system, Harnesses a harness and its window, CI a watched repo as `owner/name`, and Leads, Queue, Host and Lab one of their fixed words. Every text the app shows has one fixed form for its chip, row or error, made of figures and fixed words, so no free word fits: a chip's text has its section's form (such as `3 running` or `1 red`), a row's its label's (Leads and Queue counts and the oldest wait's age, Harnesses and the CPU a percentage, memory in GiB, Lab `2/4 active` and `1/2 ready`, CI `green`, `red` or `unknown`), and a section's `error` names a system down or unreachable, or says `read failed`. The schema spells out each form. A new member, label or form is a contract change.
- A section that could not be read carries an `error`, such as `daemon down`. If it still shows rows, they are the last known ones, and it carries `stale_since` too; `stale_since` comes only with an `error`. With the daemon down the feed is still a valid document whose Systems row `daemon` is `down`.

## Fans

- `fans` is the PC's cooling as Linuwu-Sense shows it. The Host reads the `fan_speed` file of its Predator Sense (else Nitro Sense) folder, `/sys/module/linuwu_sense/drivers/platform:acer-wmi/acer-wmi/predator_sense/fan_speed` under the configured root, for each Snapshot: `0,0` is `auto`, `100,100` (every fan at 100 or more) is `max`, and any other setting leaves `mode` out. Each fan's speed comes from the hwmon chip named `acer`: `fan1_input` is the CPU's, `fan2_input` the GPU's.
- The mode follows whoever set it (the CockPit, Arch-Sense, a reboot): a change the Host reads is news, sent at once in Standby too.
- A PC without a `fan_speed` file sends no `fans`, and the app offers no fan Control.

## Commands, version 1

- `command.v1.schema.json` is version 1 of the Command (JSON Schema 2020-12): what the app sends up the link to ask the Host for something. Each line is one Command of at most 1024 bytes, its newline included: `version`, an `id` the app chooses, and one `command` from a fixed list with only its own members: `fan_mode` {`mode`: `auto` or `max`}, `volume` {`level` from 0 to 1}, `output_mute` {`muted`}, `mic_mute` {`muted`}, `camera` {`on`}, `play_pause`, `next` and `previous`.
- The Host refuses anything else (an unknown command or version, a value out of range, a member the command does not take, a line that is no JSON object or is too long) and never runs anything a Command names. It carries out a Command it takes, then measures and sends a Snapshot at once, in Standby too: a Command counts as news. That Snapshot's `answer` holds the Command's `id` and `ok`, or `ok` false and a short `error`; later Snapshots repeat it until the next Command. A new link starts with no `answer`.
- Commands are carried out one at a time, in the order sent, each with a Snapshot of its own that no later Snapshot replaces before it is written. Numbers are read exactly, as the schema compares them (`1.0` is version 1, `1.0000000000000001` is not). At most 64 Commands wait their turn; one sent past that goes unanswered, and its Control flashes back.
- `fan_mode` writes `0,0` (auto) or `100,100` (max) to `fan_speed`; a PC without it answers `no fan control`. The other commands answer `not supported yet` until the Host learns them.
- The app shows a touched Control as pending until a Snapshot shows the change; an ok answer alone settles nothing. A failed answer, or no change within about 3 s, flashes the Control back to the Snapshot's state. A link that is replaced or lost drops every pending Command.

## Alerts

- `alerts` lists what the CockPit calls out, judged on each sample against the `[alerts]` table of the Host's config: the CPU's temperature from `cpu_warn_celsius` (warn, 90 by default) and `cpu_critical_celsius` (critical, 95); the GPU's from `gpu_warn_celsius` (80) and `gpu_critical_celsius` (90); RAM when less than `ram_available_below_gb` (2, in units of 2^30 bytes) is available; each disk more than `disk_full_above_percent` (90) full, counted as df does (used over used and available). A temperature's alert eases only 2 °C below its threshold, as the panel's tones do, so a reading at the line never flickers; RAM and disks clear as soon as they are back within their threshold.
- Each Snapshot carries in `thresholds` the six values the Host judged its alerts with, its config's or the defaults, so the app's gauges colour by the same lines as the alerts.
- Each bar-feed glance and row whose tone is `critical` is a critical alert too, for as long as the feed (stale or not) carries it. Each item alerts once: every critical row on its own, and a critical glance only while no row of its section (the one with its `id`) is critical, since such a row already calls the item out.
- Critical alerts come first, then warnings; within a tone they keep the order they arose in, so the app's pills never reshuffle. `source` names what raised an alert and stays the same while it lasts, with one exception: feed items that share a name (two rows of one label in one section) are told apart by their place among those items, so when an earlier one leaves the feed, the later ones take its name and the one after. The schema gives the forms.
- The app adds the tablet's own alerts (its battery above 45 °C, a warning that clears once it is back at 45 °C; or in poor health, critical): the Host never sees them.

## The playing track

- The Host follows MPRIS media players on the session bus by their signals (players coming and going, their `PropertiesChanged` and `Seeked`). `track` is a playing player's track, else a paused one's, players taken in bus-name order; with no player, or none playing or paused, there is no `track`.
- Where the track has got to: a player never announces its `Position` as it runs on, so the Host asks the player whose track it sends, and no other, where it is: its `Position` and `Rate` when its track comes to be the one sent, when that track, its status or rate changes, and on its `Seeked`; its `Position` alone at each beat while it plays, unless it has yet to answer the last question, whose answer is as new. That one read at the beat is its only polling, and the beat comes only while the tablet is present and the PC in use. `position_ms` is that position run on to the Snapshot's `generated_at` at `rate` while playing, held while paused, within `length_ms`. `length_ms` is the track's `mpris:length`, 1 for a recording shorter than a millisecond, and left out when the player gives none, or 0, as a live stream does. A player without `Position` sends neither `position_ms` nor `rate`, and neither does a new track until its player has said where it is.
- A position read again on its course goes out with the next beat; a seek the player signals, however short, or a position more than a second off its course is news, sent at once like a new track. The app runs the position on between Snapshots on its monotonic clock; each Snapshot that finds the bar off its position, by a seek of any size, a new track or the drift of the two clocks, moves it there quickly over a few tenths of a second, never in one frame. That drift, read again at every beat, is tens of milliseconds, less than a pixel of the bar, so its correction never shows as a jump.

## Examples

- `examples/v1/`: every file passes the v1 schema, and the app shows readings for it. `full.json` carries every field the schema defines, its alerts the bar feed's two critical items. `stale-feed.json` carries a stale bar feed with chips, rows and tones the app does not know. `unknown-fields.json` carries fields v1 does not define. `standby.json` is `full.json` with the PC locked and the fans on Max. `full.json` carries `fans` and a failed `answer`; `readings-missing.json` is a PC without fan control. `full.json`'s track is a recording, with a position, length and rate; `track-live.json`'s a live stream, with a position and no length; `track-no-position.json`'s a player that gives no position. `cockpit-feed.json` is `full.json` relaying `cockpit-feed-v2/full.json` as its bar feed, its alerts that feed's two critical rows.
- `examples/command-v1/`: every file passes the Command v1 schema, one at least for each command.
- `examples/command-refused/`: every file fails it: an unknown command, an unknown version, a value out of range, a stray member, no id.
- `examples/future/`: every file carries another version, fails the v1 schema, and makes the app ask for an update.
- `examples/cockpit-feed-v2/`: every file passes the cockpit feed's v2 schema. `full.json` carries every section, a system that is down, a stale section and every member the schema defines; `daemon-down.json` is a feed with the daemon down: its Systems row `daemon` is `down` and every other section carries the `error` and no rows.

`host/tests/contract.rs` checks the examples against their schemas, and that the v2 feed's schema refuses every member, label and text that could name a holder, slot owner or waiter; `android/app/src/test/.../ScreenTest.kt` feeds each v1 and future Snapshot example to the app's state function and its feed, view and standby tests show `v1/cockpit-feed.json` (the v2 feed as the Host relays it); the Host's tests check every Snapshot it sends against the v1 schema.

## How the Host finds the tablet

The Host runs one long-lived `adb track-devices` and parses its output: each message is 4 hex digits of length followed by the whole device list, one `SERIAL<TAB>STATE` line per device. The tablet counts as present while its serial is listed in state `device`. It never addresses any other serial. Tests replace `adb` with `host/tests/support/fake-adb` on PATH.

## How the Host dials the app

On each arrival the Host opens the link through the adb server, as `adb forward` does inside, but with no listening socket on the PC: it connects to the server (on localhost, at `ANDROID_ADB_SERVER_PORT` or 5037, as adb itself does) and sends two requests of adb's smart-socket protocol, each 4 hex digits of length then the request: `host:transport:<serial>`, then `tcp:47800`. Each is answered `OKAY`, or `FAIL` with a reason; after the second `OKAY` the stream reaches the app's port. A `FAIL` of `closed` means the app is not listening. The Host dials again as soon as the link drops (the app restarted, or the adb server did), though never sooner than a second after its last dial, then each second until the app answers; while the tablet is absent or the PC sleeps it dials nothing. Before its first dial on each arrival, the Host removes a leftover `adb reverse` of `tcp:47800` (`host:transport:<serial>`, then `reverse:killforward:tcp:47800`), which an older Host set up: adbd's listener for it holds the app's port on the tablet, so every dial would reach adbd instead of the app. It logs the removal when there was one, and looks again with each dial until the tablet answers. Tests replace the server with `host/tests/support/adb_server.rs`.
