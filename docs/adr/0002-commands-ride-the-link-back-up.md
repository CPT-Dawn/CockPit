# Commands ride the Link back up to the Host

The CockPit takes touch on its full view, and each Control sends a Command to the Host over the same Link that carries the Snapshots: the Host dialed it, so it reads Commands only from the stream it opened, and the PC still listens on no port. The Host carries out the Command and sends a Snapshot at once; the app shows a Control as pending until a Snapshot reports the PC's real state, which stays the only truth. This amends ADR 0001, whose Link carried Snapshots one way and whose CockPit was never touched.

## Considered Options

- **The Host polls the app through `adb shell`** for queued Commands. Rejected: a process start per poll costs the PC, and a tap waits for the next poll.
- **A second connection for Commands.** Rejected: one more stream to dial, drop and reconcile, for nothing the Link can't carry.
- **The app trusts its own Control state** (optimistic switches). Rejected: a mute made on the PC, or a Command that failed, would leave the tablet lying.

## Consequences

- Standby takes no touch, so nobody at the desk can turn on the camera or the mic while the PC is idle or locked.
- What a Command can reach is a fixed list the Host knows (Fan mode, output volume and mute, mic mute, camera on or off, play or pause and skip); the app can ask for nothing else.
- A process that pushes the Host's Link out (ADR 0001) reaches only the app, never the Host, so it can't send Commands.
- The camera switch needs one loosened permission: a udev rule lets the owner's group write the camera's USB `authorized` file, and nothing else.
