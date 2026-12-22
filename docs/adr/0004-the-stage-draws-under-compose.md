# The stage draws the light and motion with OpenGL ES, under a Compose window of words and touch

Up to 1.0.0 Compose drew everything on its Canvas, in two stacked passes. On the tablet that ran at about 55 frames a second with every frame late (28 ms at the median), it stalled whenever a Snapshot recomposed the view, and Android 8.1's Canvas has no real blur, so every glow was a gradient. Since 2026-12-22 a full-screen `GLSurfaceView` lies under the window. Its own thread steps the Telemetry and draws the sky, the instruments, the charts and every figure that counts. Compose keeps what it is good at: layout, fonts, still text, icons, touch and semantics. It hands each instrument to the stage as a node with the place it laid out (`Modifier.staged`), so the layout has one owner.

## Considered Options

- **Keep the Canvas and draw less.** Rejected: the frames were already late, and a corona, clouds and bloom are per-pixel work the Canvas cannot do on Android 8.1 (`RuntimeShader` needs Android 13).
- **Everything in OpenGL.** Rejected for the reason ADR 0001 gives: text and layout would become a project of their own. That rejection still stands; the stage writes only figures that change, with glyphs Android rasterised.
- **A game engine or a scene library** (Filament, libGDX). Rejected: the scene is a score of flat shaders and no models, and an engine costs memory and start time on a tablet with 2 GB.
- **The sky's gas solved on the GPU.** Rejected: a flow takes a dozen small passes a step, and the GPU has about three milliseconds a frame to spare. Three of the tablet's four cores are idle, so the gas is solved on one of them.
- **The sky's gas solved in plain Kotlin.** Built first, then dropped. On 112 by 70 cells a step took 12 to 20 ms on a core that did nothing else. That was enough for thirty a second, and native code was rejected then because it would add the NDK to every build. The gas has since had to follow loud music at sixty steps a second on a much finer grid, with motes in it, and Kotlin has no way to the core's NEON unit. The cost turned out smaller than feared: only a build of the APK needs the NDK and Rust's Android target. The gate needs neither, since the crate's tests run on the PC.
- **Made-up stars on Standby.** Rejected: the real ones cost the same to draw, and they tell the hour and the season. The catalogue is 24 KB.

## Consequences

- A Snapshot that keeps the UI thread busy no longer stops the motion. The window redraws only when its words change.
- The Telemetry is written on the UI thread and stepped on the stage's, so both take its lock. It holds no Compose state: a composable that reads it needs a parameter from the Snapshot to be brought up to date.
- The display hardware composes the two layers itself, at no GPU cost, as long as there are only two of them.
- The Adreno 308 is fast enough only for what is soft at low resolution: the nebula, the corona and the bloom are drawn small and stretched, and one cheap pass covers the full screen.
- The JVM tests check the nodes the views hand over, the charts' points and the sky's rules. What the shaders draw is judged on the tablet by eye.
- The nebula is bent and lit by a real flow (`Gas`), solved in Rust (`android/gas`) up to sixty times a second on a thread of its own. The light lies on 256 by 160 cells and the flow that carries it on 128 by 80. The star's wind, the bytes in flight, a finger and the music push it. It steps only while frames come.
- A step of the gas with 3,000 motes, pushes and packing included, takes 9.3 ms at the median and 9.8 ms at the 95th percentile, measured on the tablet on 2026-12-22 with a bench that runs outside the app. With the flow on the full 256 by 160 it takes 19 ms, which is too slow for sixty a second.
- One multigrid V-cycle a step solves the gas's pressure. From a cold start it leaves the pressure of a push 7 % off the true one on the flow's grid, where the nine relaxing rounds of the Kotlin solver leave it 77 % off. On 256 by 160 cells the two leave 6 % and 91 %.
- The gas's light is kept in half floats, so a light or a push can be told to last 20 seconds at most: a slower fade would be rounded away.
- Memory's ocean is a wave surface (`Sea`): 48 columns across the glass, stepped 120 times a second on the stage's own thread, whose heights the shader reads. A change of the memory's level and the music strike it. The app reads no motion sensor: the tablet never moves on its stand, and a knock on the desk was tried and dropped, as nobody knocks there.
- The nebula and the corona are drawn by turns, each thirty times a second. Both drift too slowly to tell.
- Colours are mixed channel by channel in the stage. Compose's `lerp` goes through Oklab, and at several hundred a frame it cost more than the drawing did.
- Standby shows the stars where they stand over the PC. The PC sends its zone and no place, so the longitude follows from the zone and the latitude is fixed at 20 degrees north. The moon keeps its true phase and hours, on an arc that stays in the picture.
- The music moves the light and never flashes it. The energy goes into movement, shape and colour, and the whole screen's brightness stays about where it is. In screen recordings of a drop and of a real song on 2026-12-22, the mean brightness never swung by more than 20 of 255. A drum's ring of light runs out through the corona under three times a second, however fast the song.
- The app finds the drums, the tempo, the lulls and the drops in the Pulses itself (`Ear`), so the Host sends no more than ADR 0005 allows. The tsunami a drop sends is timed to clash on a beat where the tempo is sure, and after 1.15 s where it is not.
- The gas's light is laid on in the pass that covers the full screen, sixty times a second. In the nebula, which is drawn at thirty, a drum could show a frame late.
- Under 30 % of battery the stage draws thirty frames a second and the gas fifteen, until the battery is back at 45 %. The cable gives little more than the full picture takes.
- Android runs a fresh install interpreted, which is too slow for this. `bun run deploy` compiles the app before it starts it.
- When the view is black the stage draws once and rests, until the screen goes off (ADR 0001) or the PC is back.
