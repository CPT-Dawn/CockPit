# The stage draws the light and motion with OpenGL ES, under a Compose window of words and touch

Up to 1.0.0 Compose drew everything on its Canvas, in two stacked passes. On the tablet that ran at about 55 frames a second with every frame late (28 ms at the median), it stalled whenever a Snapshot recomposed the view, and Android 8.1's Canvas has no real blur, so every glow was a gradient. Since 2026-12-22 a full-screen `GLSurfaceView` lies under the window. Its own thread steps the Telemetry and draws the sky, the instruments, the charts and every figure that counts. Compose keeps what it is good at: layout, fonts, still text, icons, touch and semantics. It hands each instrument to the stage as a node with the place it laid out (`Modifier.staged`), so the layout has one owner.

## Considered Options

- **Keep the Canvas and draw less.** Rejected: the frames were already late, and a corona, clouds and bloom are per-pixel work the Canvas cannot do on Android 8.1 (`RuntimeShader` needs Android 13).
- **Everything in OpenGL.** Rejected for the reason ADR 0001 gives: text and layout would become a project of their own. That rejection still stands; the stage writes only figures that change, with glyphs Android rasterised.
- **A game engine or a scene library** (Filament, libGDX). Rejected: the scene is a score of flat shaders and no models, and an engine costs memory and start time on a tablet with 2 GB.
- **The sky's gas solved on the GPU.** Rejected: a flow takes a dozen small passes a step, and the GPU has about three milliseconds a frame to spare. Three of the tablet's four cores are idle, so the gas is solved there in plain Kotlin, which the JVM tests can check too.
- **The sky's gas solved in native code.** Rejected for now: a step takes 12 to 20 ms on a core that does nothing else, which is enough for thirty a second, and a native library would add the NDK to every build.
- **Made-up stars on Standby.** Rejected: the real ones cost the same to draw, and they tell the hour and the season. The catalogue is 24 KB.

## Consequences

- A Snapshot that keeps the UI thread busy no longer stops the motion. The window redraws only when its words change.
- The Telemetry is written on the UI thread and stepped on the stage's, so both take its lock. It holds no Compose state: a composable that reads it needs a parameter from the Snapshot to be brought up to date.
- The display hardware composes the two layers itself, at no GPU cost, as long as there are only two of them.
- The Adreno 308 is fast enough only for what is soft at low resolution: the nebula, the corona and the bloom are drawn small and stretched, and one cheap pass covers the full screen.
- The JVM tests check the nodes the views hand over, the charts' points and the sky's rules. What the shaders draw is judged on the tablet by eye.
- The nebula is bent and lit by a real flow (`Gas`), solved on a grid of 112 by 70 cells thirty times a second on a thread of its own. The star's wind, the bytes in flight, a finger, the music and a knock on the desk push it. It steps only while frames come.
- The nebula and the corona are drawn by turns, each thirty times a second. Both drift too slowly to tell.
- Colours are mixed channel by channel in the stage. Compose's `lerp` goes through Oklab, and at several hundred a frame it cost more than the drawing did.
- Standby shows the stars where they stand over the PC. The PC sends its zone and no place, so the longitude follows from the zone and the latitude is fixed at 20 degrees north. The moon keeps its true phase and hours, on an arc that stays in the picture.
- The music moves the light and never flashes it: a drum pushes the gas and sends a ring of light out through the corona, under three a second however fast it plays.
- Under 30 % of battery the stage draws thirty frames a second and the gas fifteen, until the battery is back at 45 %. The cable gives little more than the full picture takes.
- Android runs a fresh install interpreted, which is too slow for this. `bun run deploy` compiles the app before it starts it.
- When the view is black the stage draws once and rests, as the tablet may stand black for hours on its battery.
