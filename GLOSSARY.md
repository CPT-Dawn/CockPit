# CockPit

A desk display: a spare Android tablet, always plugged into the PC, that shows the PC's and the factory's state at a glance. It replaces the Zenith status bar on this PC.

## Language

**CockPit**:
The display-only dashboard the tablet shows, and the tablet while it serves as one. It shows; it is never touched or clicked.
_Avoid_: bar, cockpit popover (Zenith's), dashboard app

**Tablet**:
The one Android device dedicated to the CockPit, never lent to the lab.
_Avoid_: phone, device (those are the lab's)

**Host**:
The one service on the PC that measures the system, relays the factory's bar feed, and pushes both to the tablet.
_Avoid_: server, agent, daemon, backend

**Snapshot**:
One message from the Host: the state the CockPit shows, complete in itself, so a missed one costs nothing.
_Avoid_: update, event, payload, frame

**Link**:
The one connection between the Host and the app, which carries the Snapshots. The Host dials it through adb to the app, which listens on the tablet's loopback; the PC listens on no port for it.
_Avoid_: tunnel, socket

**Alert**:
A reading the CockPit calls out in its tone colour, on the full view and on Standby: a critical bar-feed item, a Host threshold crossed, or the tablet's own battery running hot or unhealthy.
_Avoid_: warning, notification, alarm

**Standby**:
The dim view the CockPit shows while the PC is idle or locked: clock, glances and alerts only.
_Avoid_: screensaver, sleep mode, idle screen
