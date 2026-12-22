package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.AlbumGlow
import dev.cptdawn.cockpit.CAMERA_CONTROL
import dev.cptdawn.cockpit.Camera
import dev.cptdawn.cockpit.Command
import dev.cptdawn.cockpit.ControlState
import dev.cptdawn.cockpit.LocalControls
import dev.cptdawn.cockpit.Mic
import dev.cptdawn.cockpit.OUTPUT_MUTE_CONTROL
import dev.cptdawn.cockpit.Output
import dev.cptdawn.cockpit.PLAYBACK_CONTROL
import dev.cptdawn.cockpit.Screen
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.Track
import dev.cptdawn.cockpit.VOLUME_CONTROL
import dev.cptdawn.cockpit.described
import dev.cptdawn.cockpit.stage.Aurora
import dev.cptdawn.cockpit.stage.Bar
import dev.cptdawn.cockpit.stage.Thumb
import dev.cptdawn.cockpit.stage.World
import dev.cptdawn.cockpit.stage.seedOf
import dev.cptdawn.cockpit.stage.staged
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** The track's share of the deck, its world included. */
private val TRACK_ROOM = 436.dp

/** The square the song's world turns in, its moon's orbit included: as tall as the deck. */
private val WORLD = 108.dp

/** A fingertip: the speaker icon's touch target, and the slider's height. */
private val TOUCH = 40.dp

/** The camera switch's width, as layout E gives each switch: about 62 across. */
private val SWITCH = 62.dp

/** The least time between two volume Commands of one drag: about 10 a second. */
private const val VOLUME_THROTTLE_MILLIS = 100L

/** How far a finger must travel across the track area, more across than up or down, to skip. */
private val SWIPE = 48.dp

/**
 * The sound deck along the foot of the full view (layout E): the playing track with its playback
 * bar, a divider, then the PC's default output: the speaker icon that mutes it, its name, its
 * volume and the slider that sets it, from 0 to 100 % and never louder (ADR 0002); then the mic
 * and camera switches. With nothing playing the track area says so and the Controls stay; a PC
 * without a default output gets no output Controls, one without a capture source no mic switch,
 * and one without a camera no camera switch.
 */
@Composable
fun SoundDeck(track: Track?, output: Output?, mic: Mic?, camera: Camera?, telemetry: Telemetry) {
    val title = when {
        track == null -> "Nothing playing"
        track.playing -> "Now playing"
        else -> "Paused"
    }
    TrackGlow(telemetry.glow, lit = track?.colours?.isNotEmpty() == true)
    Panel(Grid.deck, title = null) {
        Row(Modifier.fillMaxSize()) {
            TrackArea(title, track, telemetry, Modifier.width(TRACK_ROOM).fillMaxHeight())
            Box(Modifier.padding(horizontal = 18.dp, vertical = 6.dp).width(1.dp).fillMaxHeight().drawBehind { drawRect(Palette.faint) })
            OutputArea(output, Modifier.weight(1f).fillMaxHeight())
            if (mic != null) {
                Spacer(Modifier.width(18.dp))
                MicSwitch(mic)
            }
            if (camera != null) {
                Spacer(Modifier.width(14.dp))
                CameraSwitch(camera, Modifier.width(SWITCH).fillMaxHeight())
            }
        }
    }
}

/**
 * The glow behind the deck in the track's colours (see [AlbumGlow]). Always there, so it fades out
 * rather than vanishing; [lit] while the Snapshot's track has colours.
 */
@Composable
private fun TrackGlow(glow: AlbumGlow, lit: Boolean) {
    Spacer(Modifier.at(Grid.deck).testTag("albumglow").then(if (lit) auditedMark("albumglow") else Modifier).staged(remember(glow) { Aurora(glow) }))
}

/**
 * The track: its own world (see [World]), its title, artists and album, and its playback bar; a dash with nothing playing. With a
 * track it is a Control: a tap plays or pauses, a swipe left skips to the next track and a swipe
 * right goes back. With nothing playing a touch sends nothing. Pending, the title dims; a failed or
 * unanswered Command flashes it red.
 */
@Composable
private fun TrackArea(heading: String, track: Track?, telemetry: Telemetry, modifier: Modifier) {
    val controls = LocalControls.current
    val state = controls?.state(PLAYBACK_CONTROL) ?: ControlState.Idle
    // Read when the finger lifts, so a Snapshot that comes during a gesture does not end it.
    val current by rememberUpdatedState(track)
    val touch = if (controls != null) {
        Modifier.pointerInput(controls) {
            awaitEachGesture {
                val down = awaitFirstDown()
                var last = down.position
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    last = change.position
                    if (!change.pressed) break
                }
                val touched = current ?: return@awaitEachGesture
                val (dx, dy) = last - down.position
                val command = when {
                    abs(dx) >= SWIPE.toPx() && abs(dx) > abs(dy) -> if (dx < 0) Command.next else Command.previous
                    abs(dx) < viewConfiguration.touchSlop && abs(dy) < viewConfiguration.touchSlop -> Command.playPause
                    else -> return@awaitEachGesture
                }
                // A skip past the end of a list may change nothing the Snapshot shows: its ok answer settles it.
                controls.touch(PLAYBACK_CONTROL, command, okSettles = command != Command.playPause) { readings -> shows(command, touched, readings) }
            }
        }
    } else {
        Modifier
    }
    val described = state.described {
        when {
            track == null -> "nothing"
            track.playing -> "playing"
            else -> "paused"
        }
    }
    val titleColor = if (track == null) Palette.muted else state.tint(Palette.dim) { Palette.text }
    Row(modifier.testTag("track").semantics { stateDescription = described }.then(touch), verticalAlignment = Alignment.CenterVertically) {
        val seed = track?.let { seedOf(it.title, it.artists) } ?: QUIET_SEED
        Spacer(Modifier.size(WORLD).staged(remember(telemetry, seed) { World(telemetry.glow, telemetry.playback, seed) }))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Txt(heading.uppercase(Locale.ROOT), Type.label.copy(color = if (track?.playing == true) Palette.mint.copy(alpha = 0.9f) else Palette.muted))
            Spacer(Modifier.weight(1f))
            NameTxt(track?.title ?: "—", Type.title.copy(color = titleColor))
            Spacer(Modifier.height(3.dp))
            val by = listOfNotNull(track?.artists?.joinToString(", ")?.ifEmpty { null }, track?.album).joinToString("  ·  ")
            NameTxt(by.ifEmpty { if (track == null) "The PC's players are quiet" else "Unknown artist" }, Type.body)
            Spacer(Modifier.weight(1f))
            PlaybackBar(telemetry.playback, track, Modifier.fillMaxWidth().height(14.dp))
        }
    }
}

/** The world that hangs in the deck while nothing plays. */
private const val QUIET_SEED = 0.42f

/**
 * Whether [readings] show [command], sent while [touched] played, done. Any of them is done once
 * the track area shows another track, or none: the Host follows another player once the touched
 * one pauses while another plays, or quits. Otherwise a play or pause flips whether it plays, and a
 * skip either way shows the same track from further back, as a player that goes back to the start
 * of its track does.
 */
private fun shows(command: Command, touched: Track, readings: Screen.Readings): Boolean {
    val now = readings.track ?: return true
    val same = now.title == touched.title && now.artists == touched.artists && now.album == touched.album && now.lengthMs == touched.lengthMs
    if (!same) return true
    if (command == Command.playPause) return now.playing != touched.playing
    return now.positionMs != null && touched.positionMs != null && now.positionMs < touched.positionMs
}

/** The default output's Controls: the speaker icon, its name and volume over the slider. */
@Composable
private fun OutputArea(output: Output?, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        if (output == null) {
            Txt("No output", Type.body.copy(color = Palette.muted))
            return@Column
        }
        val controls = LocalControls.current
        val volume = controls?.state(VOLUME_CONTROL) ?: ControlState.Idle
        // The drag under way, and the level it last asked for: the slider follows the finger, then
        // shows what it asked for until a Snapshot settles it.
        var dragging by remember { mutableStateOf(false) }
        var wanted by remember { mutableIntStateOf(0) }
        val real = (output.volume * 100).roundToInt()
        val shown = if (dragging || volume is ControlState.Pending) wanted else real
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Speaker(output.muted)
            Spacer(Modifier.width(10.dp))
            NameTxt(output.name, Type.body.copy(color = Palette.text), Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            LiveText("$shown%", Type.value.copy(color = if (output.muted) Palette.muted else Palette.text), template = "100%", end = true)
        }
        val touch = if (controls != null) {
            Modifier.pointerInput(controls) {
                fun percentAt(x: Float) = (x / size.width * 100).roundToInt().coerceIn(0, 100)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var sent = -1
                    var sentAt = 0L
                    fun send(percent: Int, at: Long) {
                        sent = percent
                        sentAt = at
                        controls.steer(VOLUME_CONTROL, Command.volume(percent)) { readings ->
                            readings.sound?.output?.let { (it.volume * 100).roundToInt() == percent } == true
                        }
                    }
                    dragging = true
                    wanted = percentAt(down.position.x)
                    send(wanted, down.uptimeMillis)
                    down.consume()
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        wanted = percentAt(change.position.x)
                        change.consume()
                        if (!change.pressed) {
                            // Where the finger lifts is always sent, however soon after the last.
                            if (wanted != sent) send(wanted, change.uptimeMillis)
                            break
                        }
                        if (wanted != sent && change.uptimeMillis - sentAt >= VOLUME_THROTTLE_MILLIS) send(wanted, change.uptimeMillis)
                    }
                    dragging = false
                }
            }
        } else {
            Modifier
        }
        val described = volume.described { "$shown%" }
        Slider(
            shown / 100f,
            muted = output.muted,
            state = volume,
            Modifier.fillMaxWidth().height(TOUCH).testTag("volume").semantics { stateDescription = described }.then(touch),
        )
    }
}

/**
 * The volume slider: a groove, the level's fill and its thumb. Muted, the fill dims; pending, it
 * is muted and its thumb breathes; a failed or unanswered Command flashes it red.
 */
@Composable
private fun Slider(level: Float, muted: Boolean, state: ControlState, modifier: Modifier) {
    val color = state.tint(Palette.dim) { if (muted) Palette.muted else Palette.mint }
    val pending = state is ControlState.Pending
    Box(modifier, contentAlignment = Alignment.Center) {
        Spacer(Modifier.fillMaxWidth().height(5.dp).staged(remember(level, color) { Bar(level = level, color = color, alpha = 0.9f, head = false) }))
        Spacer(Modifier.fillMaxSize().staged(remember(level, color, pending) { Thumb(level, color, breath = if (pending) 1.2f else 0f) }))
    }
}

/**
 * The speaker icon: a tap mutes the output, or unmutes it. Waves while it sounds, a cross while
 * muted; muted and breathing while pending, red while it flashes.
 */
@Composable
private fun Speaker(muted: Boolean) {
    val controls = LocalControls.current
    val state = controls?.state(OUTPUT_MUTE_CONTROL) ?: ControlState.Idle
    val described = state.described { if (muted) "muted" else "on" }
    val touch = if (controls != null) {
        Modifier.clickable(remember { MutableInteractionSource() }, indication = null) {
            controls.touch(OUTPUT_MUTE_CONTROL, Command.outputMute(!muted)) { it.sound?.output?.muted == !muted }
        }
    } else {
        Modifier
    }
    val color = state.tint(Palette.muted) { if (muted) Palette.amber else Palette.dim }
    Box(
        Modifier
            .size(TOUCH)
            .testTag("speaker")
            .semantics { stateDescription = described }
            .then(auditedMark(if (muted) "speaker:muted" else "speaker:on"))
            .then(touch)
            .drawWithCache {
                val body = Path()
                onDrawBehind {
                    val u = size.minDimension / 24f
                    val cy = size.height / 2
                    val left = size.width / 2 - 9 * u
                    body.reset()
                    body.moveTo(left, cy - 3 * u)
                    body.lineTo(left + 4 * u, cy - 3 * u)
                    body.lineTo(left + 9 * u, cy - 7 * u)
                    body.lineTo(left + 9 * u, cy + 7 * u)
                    body.lineTo(left + 4 * u, cy + 3 * u)
                    body.lineTo(left, cy + 3 * u)
                    body.close()
                    drawPath(body, color)
                    val stroke = Stroke(1.6f * u, cap = StrokeCap.Round)
                    if (muted) {
                        val x = left + 13 * u
                        drawLine(color, Offset(x, cy - 4 * u), Offset(x + 6 * u, cy + 4 * u), 1.6f * u, StrokeCap.Round)
                        drawLine(color, Offset(x, cy + 4 * u), Offset(x + 6 * u, cy - 4 * u), 1.6f * u, StrokeCap.Round)
                    } else {
                        for ((i, r) in listOf(4f, 8f).withIndex()) {
                            drawArc(color.copy(alpha = 1f - 0.3f * i), -45f, 90f, false, Offset(left + 9 * u - r * u, cy - r * u), Size(2 * r * u, 2 * r * u), style = stroke)
                        }
                    }
                }
            },
    )
}

/**
 * The camera switch: a tap turns the camera off for real, or on. It glows red and reads LIVE while
 * some app holds a video device open; off, its camera is crossed out. Pending, it dims and its
 * edge breathes; a failed or unanswered Command flashes it red.
 */
@Composable
private fun CameraSwitch(camera: Camera, modifier: Modifier) {
    val controls = LocalControls.current
    val state = controls?.state(CAMERA_CONTROL) ?: ControlState.Idle
    val live = camera.on && camera.inUse
    val described = state.described { if (live) "live" else if (camera.on) "on" else "off" }
    val touch = if (controls != null) {
        Modifier.clickable(remember { MutableInteractionSource() }, indication = null) {
            controls.touch(CAMERA_CONTROL, Command.camera(!camera.on)) { it.sound?.camera?.on == !camera.on }
        }
    } else {
        Modifier
    }
    val color = state.tint(Palette.muted) { if (live) Palette.crit else if (camera.on) Palette.dim else Palette.muted }
    Column(
        modifier
            .testTag("camera")
            .semantics { stateDescription = described }
            .then(auditedMark(if (live) "camera:live" else if (camera.on) "camera:on" else "camera:off"))
            .then(touch)
            .staged(switchPane(color, live = live, pending = state is ControlState.Pending, off = !camera.on)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(TOUCH).drawBehind { drawCamera(color, crossed = !camera.on) })
        Txt(if (live) "LIVE" else if (camera.on) "ON" else "OFF", Type.label.copy(color = color))
    }
}

/** Standby's small camera icon, shown while the camera is on: red while some app holds it. */
@Composable
fun CameraIcon(inUse: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.drawBehind { drawCamera(if (inUse) Palette.crit else Palette.amber, crossed = false) })
}

/** A camera glyph filling the square it is drawn in: a body with its lens, and a slash when [crossed] out. */
private fun DrawScope.drawCamera(color: Color, crossed: Boolean) {
    val u = size.minDimension / 24f
    val cx = size.width / 2
    val cy = size.height / 2
    val stroke = Stroke(1.6f * u)
    drawRoundRect(color, Offset(cx - 10 * u, cy - 6 * u), Size(15 * u, 12 * u), CornerRadius(2.5f * u), style = stroke)
    drawCircle(color, 3 * u, Offset(cx - 2.5f * u, cy), style = stroke)
    val lens = Path().apply {
        moveTo(cx + 6 * u, cy - 2 * u)
        lineTo(cx + 10 * u, cy - 5 * u)
        lineTo(cx + 10 * u, cy + 5 * u)
        lineTo(cx + 6 * u, cy + 2 * u)
        close()
    }
    drawPath(lens, color)
    if (crossed) drawLine(color, Offset(cx - 10 * u, cy - 9 * u), Offset(cx + 10 * u, cy + 9 * u), 1.6f * u, StrokeCap.Round)
}
