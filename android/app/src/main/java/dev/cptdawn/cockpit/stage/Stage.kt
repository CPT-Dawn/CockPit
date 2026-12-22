package dev.cptdawn.cockpit.stage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import dev.cptdawn.cockpit.AlbumGlow
import dev.cptdawn.cockpit.Glide
import dev.cptdawn.cockpit.History
import dev.cptdawn.cockpit.Playback
import dev.cptdawn.cockpit.Pulse
import dev.cptdawn.cockpit.View

/**
 * Something the stage draws: light, motion and every figure that counts. Compose lays it out and
 * hands it over (see [staged]); the stage's own thread draws it each frame, reading what moves (a
 * [Glide], a [Playback]) under the Telemetry's lock.
 */
sealed interface Node

/** The CPU as an eclipse: a petal a core, the load's ring and the temperature on the dark disc's limb. [disc] is that disc's radius. */
class Eclipse(val cores: () -> List<Glide>, val load: Glide, val temperature: Glide, val heat: Color, val disc: Float) : Node

/** The GPU as a ringed giant inside its load's gauge. */
class Giant(val load: Glide, val tint: Color) : Node

/** Memory as an ocean inside its gauge, as high as the share in use. */
class Ocean(val level: Glide, val tint: Color) : Node

/** The [fan] of that name, turning at [degreesPerSecond]. */
class Rotor(val fan: String, val degreesPerSecond: Float, val max: Boolean, val tint: Color) : Node

/** The playing song's own world in its album's colours; its moon goes round once a song. [seed] is the song's, 0 to 1. */
class World(val glow: AlbumGlow, val playback: Playback, val seed: Float) : Node

/** The glow behind the sound deck, in the album's colours. */
class Aurora(val glow: AlbumGlow) : Node

/** A bar: a groove, and its part [from] to the level lit. The level is the [glide]'s, or [level] without one. */
class Bar(val glide: Glide? = null, val level: Float = 0f, val from: Float = 0f, val color: Color, val alpha: Float = 1f, val groove: Boolean = true, val head: Boolean = true) : Node

/** The playing track's bar and its playhead. */
class Progress(val playback: Playback) : Node

/** How far through its page's seconds a paged panel is. */
class PageBar(val seconds: Long, val color: Color) : Node

/**
 * A rounded pane, filled and edged. With a [breath] its edge breathes once in that many seconds;
 * [halo] is light round it, and it stands [outset] wider than its element at either end. [since] (seconds on the frame clock) lifts it as it arrives, and [sweep] sends a light across it then.
 */
class Pane(
    val radius: Float,
    val fill: Color = Color.Transparent,
    val edge: Color = Color.Transparent,
    val stroke: Float = 1f,
    val breath: Float = 0f,
    val halo: Float = 0f,
    val glow: Float = 0.5f,
    val since: Double? = null,
    val sweep: Boolean = false,
    val outset: Float = 0f,
) : Node

/** A slider's thumb at [level] along the node. */
class Thumb(val level: Float, val color: Color, val breath: Float = 0f) : Node

/** Words stand here on the open sky: no star shines through them. */
data object Quiet : Node

/** The quiet positive: a beacon with rings going out from it. */
class Beacon(val color: Color) : Node

/** One line of a [Chart]: a reading's history, the glide its live head rides, its colour. */
class Series(val history: History, val head: Glide, val color: Color)

/**
 * The last minutes of some readings as ribbons of light, the newest at the right where a head glides
 * in. [top] and [floor] are the values at its edges; [band] is a haze from the least to the most of its histories.
 */
class Chart(
    val series: List<Series>,
    val top: () -> Float,
    val floor: () -> Float = { 0f },
    val band: (() -> List<History>)? = null,
    val bandColor: Color = Color.Transparent,
    val fill: Boolean = true,
    val grid: Boolean = true,
    val dot: Boolean = true,
    val width: Float = 1.8f,
) : Node

/** Bytes on their way between the star and the screen's edge: [inward] into the star, thicker and faster with the [rate]. */
class Stream(val rate: Glide, val color: Color, val fromLeft: Boolean, val inward: Boolean) : Node

/** A face the stage writes in: its [font] resource, its [size] in design pixels and the [spacing] between letters, a share of it. */
data class Face(val font: Int, val size: Float, val spacing: Float = 0f)

/**
 * A figure that changes on its own: [text] is read each time it may have, and drawn on a line whose
 * baseline lies [baseline] under the node's top. Digits stand in cells of one width. With a [unit]
 * face, what follows the last space is the figure's unit, set in it and [gap] after the number.
 * With [roll] a changed character rolls in. While [moving] says no, the text stands as it was read.
 */
class Figure(
    val text: () -> CharSequence,
    val face: Face,
    val baseline: Float,
    val color: Color,
    val align: TextAlign = TextAlign.Start,
    val unit: Face? = null,
    val unitColor: Color = color,
    val gap: Float = 6f,
    val glow: Float = 0f,
    val roll: Boolean = false,
    val moving: () -> Boolean = { true },
) : Node

/** A [node] where Compose laid it out, in design pixels. */
class Placed(val node: Node, val at: Rect)

/**
 * What Compose and the stage's drawing thread share: the nodes on show, the view and its glass, and
 * the moments that send a light across the sky. Compose writes on the UI thread; the drawing thread takes a copy when it changed.
 */
class Stage {
    internal class Slot(val order: Int) {
        var node: Node? = null
        var at: Rect? = null

        /** The node in its place: the same object until either changes, so the drawing thread can keep what it built for it. */
        var placed: Placed? = null
    }

    private val slots = LinkedHashSet<Slot>()
    private var orders = 0
    private var version = 0

    private var view = View.BLACK
    private var panes: List<Rect> = emptyList()
    private var shiftX = 0
    private var shiftY = 0
    private var hour = 0f
    private var alarm = false
    private val lights = ArrayDeque<Light>()
    private val strokes = ArrayDeque<Stroke>()

    /** The music as it was last heard; null before any. The drawing thread reads it each frame. */
    @Volatile
    internal var pulse: Pulse? = null
        private set
    private var kick = 0f

    /** Which way is down, as the tablet feels it: how far its picture is turned, in radians. */
    @Volatile
    internal var tilt = 0f
        private set

    /** Whether the tablet's battery is low enough that the stage draws less, so its cable can fill it. */
    @Volatile
    var saving = false

    /** Where the first finger rests on the glass, or null for none. */
    @Volatile
    var finger: Offset? = null

    /** How hard the desk has been knocked since the drawing thread last looked. */
    private var knock = 0f

    /** A light the sky shows once: a [meteor] in its colour, or without one a ripple from where a finger touched. */
    internal class Light(val color: Color, val meteor: Boolean, val x: Float = 0f, val y: Float = 0f)

    /** A finger's way over the glass between two looks: from where to where, in how many seconds. */
    internal class Stroke(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val seconds: Float)

    /** The stage as the drawing thread sees it for a frame. */
    internal class Set(val version: Int, val nodes: List<Placed>, val view: View, val panes: List<Rect>, val shiftX: Int, val shiftY: Int, val hour: Float, val alarm: Boolean)

    internal fun slot(): Slot = synchronized(this) { Slot(orders++).also { slots += it } }

    internal fun put(slot: Slot, node: Node?, at: Rect?) = synchronized(this) {
        slot.node = node
        slot.at = at
        slot.placed = if (node != null && at != null) Placed(node, at) else null
        version++
    }.let { }

    internal fun remove(slot: Slot) = synchronized(this) {
        slots -= slot
        version++
    }.let { }

    /** Shows [view]; its nodes follow as Compose lays them out. */
    fun show(view: View) = synchronized(this) {
        if (this.view != view) {
            this.view = view
            version++
        }
    }

    /** The view's glass panes, how far the whole picture stands from home against burn-in, the [hour] of the day (0 to 24), and whether anything is critical. */
    fun set(panes: List<Rect>, shiftX: Int, shiftY: Int, hour: Float, alarm: Boolean) = synchronized(this) {
        this.panes = panes
        this.shiftX = shiftX
        this.shiftY = shiftY
        this.hour = hour
        this.alarm = alarm
        version++
    }.let { }

    /** Sends [count] shooting stars across the sky, one after another. */
    fun meteors(count: Int, color: Color) = synchronized(this) { repeat(count) { if (lights.size < MOST_LIGHTS) lights += Light(color, meteor = true) } }

    /** A ripple of light from where a finger touched. */
    fun touched(x: Float, y: Float) = synchronized(this) { if (lights.size < MOST_LIGHTS) lights += Light(Color.White, meteor = false, x, y) }.let { }

    /** A finger went from one place to another in [seconds]: it stirs the sky's gas. */
    fun stroked(x0: Float, y0: Float, x1: Float, y1: Float, seconds: Float) = synchronized(this) { if (strokes.size < MOST_STROKES) strokes += Stroke(x0, y0, x1, y1, seconds) }.let { }

    internal fun stroke(): Stroke? = synchronized(this) { strokes.removeFirstOrNull() }

    /** The music sounds like [pulse] now. */
    fun hear(pulse: Pulse) = synchronized(this) {
        this.pulse = pulse
        // Two may come between two frames, so the harder kick waits for the next.
        kick = maxOf(kick, pulse.kick)
    }

    /** The hardest kick since the last look, 0 for none. */
    internal fun kicked(): Float = synchronized(this) { kick.also { kick = 0f } }

    /** The tablet feels that down is [tilt] radians off its picture's own, and a knock of [knock], 0 for none. */
    fun feel(tilt: Float, knock: Float) = synchronized(this) {
        this.tilt = tilt
        this.knock = maxOf(this.knock, knock)
    }

    /** The knock since the last look. */
    internal fun knocked(): Float = synchronized(this) { knock.also { knock = 0f } }

    /** The stage now, or null when it is still at [seen]. */
    internal fun changed(seen: Int): Set? = synchronized(this) {
        if (version == seen) return null
        Set(version, slots.sortedBy { it.order }.mapNotNull { it.placed }, view, panes, shiftX, shiftY, hour, alarm)
    }

    /** The next light waiting: the first ripple, or the first meteor once [meteorToo]. */
    internal fun light(meteorToo: Boolean): Light? = synchronized(this) {
        val i = lights.indexOfFirst { !it.meteor || meteorToo }
        if (i < 0) null else lights.removeAt(i)
    }

    /** Every node on show, for a test. */
    fun nodes(): List<Placed> = changed(-1)!!.nodes

    private companion object {
        const val MOST_LIGHTS = 8
        const val MOST_STROKES = 40
    }
}

/** The stage the views hand their light to; null where nothing draws it (a layout test). */
val LocalStage = staticCompositionLocalOf<Stage?> { null }

/** Hands [node] to the stage, which draws it where this element lies, for as long as it is on screen. */
@Composable
fun Modifier.staged(node: Node): Modifier {
    val stage = LocalStage.current ?: return this
    val scale = LocalDensity.current.density
    val slot = remember(stage) { stage.slot() }
    SideEffect {
        if (slot.node !== node) stage.put(slot, node, slot.at)
    }
    DisposableEffect(slot) { onDispose { stage.remove(slot) } }
    return onGloballyPositioned {
        val at = Rect(it.positionInRoot() / scale, Size(it.size.width / scale, it.size.height / scale))
        if (at != slot.at) stage.put(slot, slot.node, at)
    }
}
