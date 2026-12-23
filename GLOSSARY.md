# CockPit

A desk display: a spare Android tablet, always plugged into the PC, that shows the PC's and the factory's state at a glance. It replaces the Zenith status bar on this PC.

## Language

**CockPit**:
The dashboard the tablet shows, and the tablet while it serves as one. It shows the PC's and the factory's state, and on the full view it takes touch for a few Controls.
_Avoid_: bar, cockpit popover (Zenith's), dashboard app

**Tablet**:
The one Android device dedicated to the CockPit, never lent to the lab.
_Avoid_: phone, device (those are the lab's)

**Host**:
The one service on the PC that measures the system, relays the factory's bar feed, pushes both to the tablet, and carries out the Commands the tablet sends.
_Avoid_: server, agent, daemon, backend

**Snapshot**:
One message from the Host: the state the CockPit shows, complete in itself, so a missed one costs nothing.
_Avoid_: update, event, payload, frame

**Pulse**:
One line of seventeen numbers from the Host, about 30 a second while music plays: how loud the PC's own output is in eight bands, how hard a drum hits, and where each band lies between left and right. The tablet's picture moves with it. It holds nothing else of the sound, and a missed one costs nothing.
_Avoid_: beat (the Host's cadence), spectrum, audio stream, visualiser data

**Link**:
The one connection between the Host and the app, which carries Snapshots and Pulses down and Commands up. The Host dials it through adb to the app, which listens on the tablet's loopback; the PC listens on no port for it.
_Avoid_: tunnel, socket

**Alert**:
A reading the CockPit calls out in its tone colour: on the full view as a glow on the thing it is about, on Standby in words. It is a critical bar-feed item, a Host threshold crossed, or the tablet's own battery running low, hot or unhealthy.
_Avoid_: warning, notification, alarm

**Windshield**:
The top band of the full view, open sky with no glass over it: the eclipse (the CPU) in the middle, Memory's ocean and the GPU's giant beside it, and the network's and disks' streams at the edges. The glass panels under it are the **console**.
_Avoid_: header, top bar, hero section

**Stage**:
What draws the light, the motion and every figure that counts, with OpenGL ES on a thread of its own, under the window that holds the words and takes the touch.
_Avoid_: canvas, renderer (one class in it), background

**Gas**:
What the full view's sky is made of: a flow solved on the tablet, which the **Vents**, a finger and the music push and light, and which the **Drains** clear.
_Avoid_: fluid, smoke, particles

**Vent**:
A place the PC's work turns to gas at: the star for the CPU, the ringed giant for the GPU, the ocean for memory, and the two streams for the network and the disks. The harder one works, the more of the sky is its gas.
_Avoid_: emitter, source, spawner

**Drain**:
A fan as the gas meets it: it draws the gas in from all over the sky, as hard as the real fan turns, and swallows it.
_Avoid_: sink, exhaust, vacuum

**Mote**:
A speck that rides the gas a little late. Some always wander the full view's sky, and the music throws more.
_Avoid_: particle, spark, dust

**Tsunami**:
The great wave a drop in the music sends through the gas: a wall from each side of the screen, which clash over the star on a beat. A **roller** is one lower wall that a hard drum sends across.
_Avoid_: wave (Memory's ocean has those), flood

**Firmament**:
The real sky over the PC that Standby shows: the stars, the constellations and the moon where they stand at the hour.
_Avoid_: starfield (the full view's stars, which the ship flies past), background

**Standby**:
The dim view the CockPit shows while the PC is idle or locked: clock, glances and alerts only, over a planet's edge and the firmament. It takes no touch.
_Avoid_: screensaver, sleep mode, idle screen

**Command**:
One message from the app to the Host asking it to change one setting on the PC. The Snapshots that follow show whether it took.
_Avoid_: request, action, event, input

**Control**:
An instrument on the full view that takes touch and sends a Command: the fan rotors, the volume slider, the mic and camera switches, and Now Playing.
_Avoid_: button, widget, toggle

**Fan mode**:
How the PC drives its two fans: Auto, the firmware's own curve, or Max, both fans at full speed. The PC has no other.
_Avoid_: fan profile, thermal profile (the platform's power profile is a different setting)

**Docket**:
The open issues and pull requests across the owner's repos, counted in three parts: Yours (to triage, to build, to review), Agents' (waiting) and Parked (waiting on someone else's answer).
_Avoid_: queue (the factory's waiting claims), backlog, inbox, board
