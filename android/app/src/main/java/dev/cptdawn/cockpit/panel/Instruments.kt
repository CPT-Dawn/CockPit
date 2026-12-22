package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Glide
import dev.cptdawn.cockpit.R
import dev.cptdawn.cockpit.Ram
import dev.cptdawn.cockpit.Readout
import dev.cptdawn.cockpit.Thresholds
import dev.cptdawn.cockpit.Tone
import dev.cptdawn.cockpit.stage.Bar
import dev.cptdawn.cockpit.stage.Eclipse
import dev.cptdawn.cockpit.stage.Face
import dev.cptdawn.cockpit.stage.Figure
import dev.cptdawn.cockpit.stage.staged
import kotlin.math.max

// The instruments. Compose gives each its place and hands it to the stage, which draws it every
// frame; nothing here draws or recomposes between Snapshots.

/** What a load's colour passes through on its way from cyan to amber: without it the ramp turns grey halfway. */
private val GOLD = Color(0xFFFFE399)

/** A load's colour: mint at rest, cyan when busy, through gold to amber, crit near full. One ramp, sampled, so no colour is built per frame. */
private val LOAD_RAMP: Array<Color> = Array(65) { i ->
    val f = i / 64f
    when {
        f < 0.55f -> lerp(Palette.mint, Palette.cyan, f / 0.55f)
        f < 0.72f -> lerp(Palette.cyan, GOLD, (f - 0.55f) / 0.17f)
        f < 0.85f -> lerp(GOLD, Palette.amber, (f - 0.72f) / 0.13f)
        else -> lerp(Palette.amber, Palette.crit, ((f - 0.85f) / 0.12f).coerceAtMost(1f))
    }
}

fun loadColor(fraction: Float): Color = LOAD_RAMP[(fraction.coerceIn(0f, 1f) * 64).toInt()]

/**
 * A temperature's tone against warning and critical thresholds, as the Host's alerts judge it
 * (host/src/alerts.rs heat), at the Host's precision: critical from the critical line, easing only
 * once 2 °C below it; a warning from the warning line, or while within 2 °C of it after any tone.
 * So the gauge turns with its alert, and a reading on the edge does not flicker.
 */
class Heat(private val warn: Double, private val critical: Double) {
    private var tone = Tone.OK

    fun tone(celsius: Double?): Tone {
        if (celsius == null) return Tone.MUTED.also { tone = Tone.OK }
        tone = when {
            celsius >= critical || (tone == Tone.CRITICAL && celsius > critical - HEAT_BAND) -> Tone.CRITICAL
            celsius >= warn || (tone != Tone.OK && celsius > warn - HEAT_BAND) -> Tone.WARN
            else -> Tone.OK
        }
        return tone
    }
}

/** How far a temperature must fall below a threshold before its tone eases, as on the Host. */
private const val HEAT_BAND = 2.0

/** The CPU gauge's heat, turning where the Host's CPU alert does. */
fun Thresholds.cpuHeat(): Heat = Heat(warn = cpuWarnCelsius, critical = cpuCriticalCelsius)

/** The GPU gauge's heat, turning where the Host's GPU alert does. */
fun Thresholds.gpuHeat(): Heat = Heat(warn = gpuWarnCelsius, critical = gpuCriticalCelsius)

/** Whether RAM is short, as the Host's RAM alert judges it: less available than its threshold of 2^30 bytes. */
fun Thresholds.ramTight(ram: Ram?): Boolean = ram != null && ram.availableBytes < ramAvailableBelowGib * 1_073_741_824.0

/** The least radius of the eclipse's dark disc. */
private const val DISC = 68f

/** How far inside the disc's limb the readout stays: clear of the temperature lit on it. */
private const val LIMB = 6f

/**
 * The CPU as a total eclipse (see [Eclipse]). [readout] sits on the dark disc and is told the radius
 * of the free circle it must stay inside: the disc grows until that circle is [room] across the radius.
 */
@Composable
fun Reactor(cores: () -> List<Glide>, load: Glide, temperature: Glide, tone: Tone, modifier: Modifier = Modifier, room: Dp = 0.dp, readout: @Composable (free: Dp) -> Unit = {}) {
    BoxWithConstraints(modifier) {
        val disc = max(DISC, room.value + LIMB)
        val heat = if (tone == Tone.OK) Palette.cyan else tone.color()
        Spacer(Modifier.fillMaxSize().staged(remember(cores, load, temperature, heat, disc) { Eclipse(cores, load, temperature, heat, disc) }))
        val free = (disc - LIMB).dp
        val (ring, audited) = auditArea(round = true)
        Spacer(Modifier.align(Alignment.Center).size(free * 2).then(audited))
        CompositionLocalProvider(LocalArea provides (ring ?: LocalArea.current)) {
            Box(Modifier.align(Alignment.Center)) { readout(free) }
        }
    }
}

/** The one bar every instrument and feed row shares: its groove, its toned fill and the bright head it moves by. */
@Composable
fun MeterBar(glide: Glide, color: Color, modifier: Modifier = Modifier) {
    Spacer(modifier.staged(remember(glide, color) { Bar(glide, color = color) }))
}

/** Measures figures the stage writes, so Compose can give each its place: digits stand in cells of one width. */
class Glyphs(private val measurer: TextMeasurer, private val style: TextStyle) {
    private val cache = HashMap<Char, TextLayoutResult>()

    fun of(c: Char): TextLayoutResult = cache.getOrPut(c) { measurer.measure(c.toString(), style) }

    /** The cell every digit takes: the widest digit's advance. */
    val cell: Float by lazy { (0..9).maxOf { of('0' + it).size.width }.toFloat() }

    val height: Float get() = of('0').size.height.toFloat()

    /** The baseline, measured from a line's top. */
    val baseline: Float get() = of('0').firstBaseline

    /** The font size in px. */
    val em: Float by lazy { with(of('0').layoutInput.density) { style.fontSize.toPx() } }

    /** Where the digits' ink starts below a line's top, and how tall it is: figures sit in a box with no empty line above or below. */
    val inkTop: Float by lazy { of('0').firstBaseline - 0.75f * em }
    val inkHeight: Float by lazy { 0.78f * em }

    /** The baseline, measured from the ink's top. */
    val inkBaseline: Float get() = of('0').firstBaseline - inkTop

    fun width(text: String): Float = text.sumOf { (if (it.isDigit()) cell else of(it).size.width.toFloat()).toDouble() }.toFloat()
}

@Composable
fun rememberGlyphs(style: TextStyle): Glyphs {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(style, density) { Glyphs(measurer, style) }
}

/** The stage's face for this style: the same font at the same size. */
fun TextStyle.face(): Face {
    val medium = (fontWeight ?: FontWeight.Normal) >= FontWeight.Medium
    val font = when (fontFamily) {
        Faces.display -> if (medium) R.font.space_grotesk_medium else R.font.space_grotesk_light
        Faces.mono -> if (medium) R.font.jetbrains_mono_medium else R.font.jetbrains_mono_regular
        else -> if (medium) R.font.inter_medium else R.font.inter_regular
    }
    return Face(font, fontSize.value, if (letterSpacing.isEm) letterSpacing.value else 0f)
}

/** A readout as one line of text: its number, then its unit after a space. */
fun Readout.text(): String = if (unit.isEmpty()) number else "$number $unit"

/**
 * A number that counts from its old value to its new one as its [glide] eases, its unit set in
 * [unitStyle]. [format] writes the glide's value; at rest, or while the reading is unknown, it
 * shows [shown], the Snapshot's own readout, which is also what a test's audit reads. It takes the
 * room [template] needs, so the layout never moves.
 */
@Composable
fun Counter(
    glide: Glide,
    shown: Readout,
    format: (Float) -> Readout,
    template: Readout,
    style: TextStyle,
    unitStyle: TextStyle = Type.unit,
    modifier: Modifier = Modifier,
    color: Color = style.color,
    unitColor: Color = unitStyle.color,
    align: TextAlign = TextAlign.Start,
    glow: Float = 0f,
) {
    val digits = rememberGlyphs(style)
    val units = rememberGlyphs(unitStyle)
    fun widthOf(r: Readout) = digits.width(r.number) + if (r.unit.isEmpty()) 0f else units.width(" " + r.unit)
    val room = widthOf(template)
    val density = LocalDensity.current
    val known = !shown.number.startsWith("--")
    val figure = remember(glide, shown, style, unitStyle, color, unitColor, align, density) {
        Figure(
            text = { if (known && glide.moving) format(glide.value).text() else shown.text() },
            face = style.face(),
            baseline = digits.baseline / density.density,
            color = color,
            align = align,
            unit = unitStyle.face(),
            unitColor = unitColor,
            gap = units.width(" ") / density.density,
            glow = glow,
            moving = { known && glide.moving },
        )
    }
    Spacer(
        with(density) { modifier.size(room.toDp(), digits.height.toDp()) }
            .then(auditedText(shown.text(), overflows = widthOf(shown) > room + 1))
            .staged(figure),
    )
}

/** Text the stage writes and rolls like an odometer as it changes: the clock. */
@Composable
fun Rolling(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = style.color, glow: Float = 0.35f) {
    val glyphs = rememberGlyphs(style)
    val density = LocalDensity.current
    val figure = remember(text, style, color, density) { Figure({ text }, style.face(), glyphs.inkBaseline / density.density, color, glow = glow, roll = true) }
    Spacer(modifier.staged(figure))
}
