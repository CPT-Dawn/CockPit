# The music rides the Link as a Pulse, a second kind of line

While music plays, the Host sends the app about 30 small lines a second beside the Snapshots. Each is a Pulse: how loud the PC's own output is in eight bands, and how hard a drum hits. The tablet's picture moves with them. The Host hears the music by running `parec` on the default output's monitor, and works the nine numbers out itself. This amends ADR 0001, whose Host sent only Snapshots, at the rate it measured them.

## Considered Options

- **A field in the Snapshot.** Rejected: a Snapshot is the whole state, several kilobytes measured every 2 s. Sending it 30 times a second would load the PC and the tablet for nine numbers, and it would redraw the words each time.
- **A second connection for the Pulse.** Rejected for the reason ADR 0002 gives for Commands: one more stream to dial, drop and reconcile, for nothing the Link can't carry.
- **Sending the sound, for the tablet to analyse.** Rejected: whatever the PC plays, calls included, would leave the PC, at about 50 times the bytes.
- **The tablet's microphone, or the PC's.** Rejected: a desk display that listens to the room is not worth a dancing picture, and headphones would leave it still.
- **An FFT crate.** Rejected: the Host needs one transform of 2048 points 30 times a second, which is about 30 lines of code and well under a thousandth of a second each.

## Consequences

- No mic is ever opened. The Host names the monitor itself, and asks WirePlumber to end the capture rather than fall back to, or be moved to, another source. The Host's own capture does not show as `recording`.
- Only the nine numbers leave the Host. It holds the last 43 ms of sound in memory, and stores and logs none of it. The numbers show that something plays and its rhythm, not words or a tune anyone could play back. They do cover all the PC plays while a track plays, a call's voices included.
- `parec` runs only while a track plays, the Link is up and someone is at the PC. A capture keeps the audio device awake, so at any other time there is none.
- A Pulse is worth nothing late, so the Link keeps only the latest one waiting, behind any Snapshot. A Link that takes nothing ends on a Snapshot's write, as before.
- The Host used 0.45 % of one core while music played, measured on 2026-12-22 over 40 s with the release build, and too little to measure while it was paused. PipeWire and `parec` do their own work besides.
- An app that knows no Pulse must pass over its line, so the app that reads it ships before the Host that sends it.
