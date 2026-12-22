# The stage draws the light and motion with OpenGL ES, under a Compose window of words and touch

Up to 1.0.0 Compose drew everything on its Canvas, in two stacked passes. On the tablet that ran at about 55 frames a second with every frame late (28 ms at the median), it stalled whenever a Snapshot recomposed the view, and Android 8.1's Canvas has no real blur, so every glow was a gradient. Since 2026-12-22 a full-screen `GLSurfaceView` lies under the window. Its own thread steps the Telemetry and draws the sky, the instruments, the charts and every figure that counts. Compose keeps what it is good at: layout, fonts, still text, icons, touch and semantics. It hands each instrument to the stage as a node with the place it laid out (`Modifier.staged`), so the layout has one owner.

## Considered Options

- **Keep the Canvas and draw less.** Rejected: the frames were already late, and a corona, clouds and bloom are per-pixel work the Canvas cannot do on Android 8.1 (`RuntimeShader` needs Android 13).
- **Everything in OpenGL.** Rejected for the reason ADR 0001 gives: text and layout would become a project of their own. That rejection still stands; the stage writes only figures that change, with glyphs Android rasterised.
- **A game engine or a scene library** (Filament, libGDX). Rejected: the scene is fifteen flat shaders and no models, and an engine costs memory and start time on a tablet with 2 GB.

## Consequences

- A Snapshot that keeps the UI thread busy no longer stops the motion. The window redraws only when its words change.
- The Telemetry is written on the UI thread and stepped on the stage's, so both take its lock. It holds no Compose state: a composable that reads it needs a parameter from the Snapshot to be brought up to date.
- The display hardware composes the two layers itself, at no GPU cost, as long as there are only two of them.
- The Adreno 308 is fast enough only for what is soft at low resolution: the nebula, the corona and the bloom are drawn small and stretched, and one cheap pass covers the full screen.
- The JVM tests check the nodes the views hand over, the charts' points and the sky's rules. What the shaders draw is judged on the tablet by eye.
- When the view is black the stage draws once and rests, as the tablet may stand black for hours on its battery.
