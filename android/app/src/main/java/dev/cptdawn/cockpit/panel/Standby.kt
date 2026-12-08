package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.cptdawn.cockpit.Alert
import dev.cptdawn.cockpit.Camera
import dev.cptdawn.cockpit.Chip
import dev.cptdawn.cockpit.FanMode
import dev.cptdawn.cockpit.Presence
import dev.cptdawn.cockpit.Screen
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.Tone
import dev.cptdawn.cockpit.clockText
import dev.cptdawn.cockpit.criticalFirst
import dev.cptdawn.cockpit.dateText
import java.time.ZoneId
import java.util.Locale

/** Standby's frame rate cap: half the full view's, for a dim screen that mostly sits still. */
const val STANDBY_FPS = 30

/** Where Standby's blocks sit in the 1280x800 design space. */
private object StandbyGrid {
    val status = Area(48f, 36f, 600f, 20f)
    val clock = Area(140f, 116f, 1000f, 232f)
    val glancesHeader = Area(72f, 420f, 1136f, 18f)
    const val TILES_TOP = 450f
    const val TILE_WIDTH = 176f
    const val TILE_HEIGHT = 84f
    const val TILE_GAP = 16f
    const val ROW_GAP = 14f
    const val PER_ROW = 6
    const val MAX_TILES = 12
    const val ALERTS_BOTTOM = 772f
}

/** The glass tile of each glance, centred, six to a row, at most two rows. */
private fun tiles(count: Int): List<Area> =
    (0 until count.coerceAtMost(StandbyGrid.MAX_TILES)).chunked(StandbyGrid.PER_ROW).flatMapIndexed { row, indices ->
        val width = indices.size * StandbyGrid.TILE_WIDTH + (indices.size - 1) * StandbyGrid.TILE_GAP
        val left = (DESIGN_WIDTH - width) / 2
        val top = StandbyGrid.TILES_TOP + row * (StandbyGrid.TILE_HEIGHT + StandbyGrid.ROW_GAP)
        indices.mapIndexed { i, _ -> Area(left + i * (StandbyGrid.TILE_WIDTH + StandbyGrid.TILE_GAP), top, StandbyGrid.TILE_WIDTH, StandbyGrid.TILE_HEIGHT) }
    }

private val standbyClock = Type.clock.copy(fontSize = 176.sp, letterSpacing = (-0.04).em)
private val glanceText = Type.title.copy(fontSize = 24.sp, fontFeatureSettings = "tnum")
private val glanceGlyph = Type.feedValue.copy(fontSize = 20.sp)

/**
 * Standby, while the PC is idle or locked: the clock large, the factory's glances on glass tiles,
 * and the alerts; nothing else moves but the minutes and the alerts' breath, at most 30 times a
 * second. The window's brightness drops with it (see View).
 */
@Composable
fun StandbyView(readings: Screen.Readings, telemetry: Telemetry, zone: ZoneId = ZoneId.systemDefault()) {
    val motion = rememberMotion(telemetry, maxFps = STANDBY_FPS)
    val chips = readings.feed?.chips.orEmpty()
    val shown = if (chips.size > StandbyGrid.MAX_TILES) chips.take(StandbyGrid.MAX_TILES - 1) else chips
    val more = chips.size - shown.size
    val areas = remember(shown.size + more.coerceAtMost(1)) { tiles(shown.size + more.coerceAtMost(1)) }
    CompositionLocalProvider(LocalMotion provides motion) {
        DesignFrame(areas, accented = emptyList(), hostSeconds = readings.time.epochSecond, ambient = false) {
            Status(readings.presence, fansMax = readings.fans?.mode == FanMode.MAX, micLive = readings.sound?.mic?.recording == true, camera = readings.sound?.camera)
            StandbyClock(clockText(readings, zone), dateText(readings, zone))
            if (areas.isNotEmpty()) GlancesHeader(stale = readings.feed?.stale == true)
            shown.forEachIndexed { i, chip -> GlanceTile(chip, areas[i]) }
            if (more > 0) MoreTile(more, areas.last())
            val rows = if (areas.isEmpty()) 0 else (areas.size + StandbyGrid.PER_ROW - 1) / StandbyGrid.PER_ROW
            StandbyAlerts(readings.called, top = if (rows == 0) StandbyGrid.glancesHeader.y else areas.last().bottom + 24f, turn = pageTurn(readings.time.epochSecond))
        }
    }
}

/** A block of Standby whose texts must stay inside [area]. */
@Composable
private fun Block(area: Area, alignment: Alignment = Alignment.TopStart, content: @Composable BoxScope.() -> Unit) {
    val (audit, audited) = auditArea()
    Box(Modifier.at(area).then(audited), contentAlignment = alignment) {
        CompositionLocalProvider(LocalArea provides audit) { content() }
    }
}

/** Why the CockPit stands by, with a slow beacon so a dim screen still reads as alive. */
@Composable
private fun Status(presence: Presence, fansMax: Boolean, micLive: Boolean, camera: Camera?) {
    val motion = LocalMotion.current
    Block(StandbyGrid.status) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(
                Modifier.size(8.dp).live {
                    onDrawBehind {
                        val c = Offset(size.width / 2, size.height / 2)
                        drawCircle(Palette.mint.copy(alpha = 0.18f + 0.22f * motion.breathe(4.8)), size.minDimension / 2, c)
                        drawCircle(Palette.mint.copy(alpha = 0.85f), size.minDimension / 4, c)
                    }
                },
            )
            Spacer(Modifier.width(10.dp))
            Txt("STANDBY", Type.label.copy(color = Palette.mint.copy(alpha = 0.9f)))
            Txt("  ·  ", Type.label.copy(color = Palette.faint))
            Txt(if (presence == Presence.LOCKED) "PC LOCKED" else "PC IDLE", Type.label.copy(color = Palette.muted))
            if (fansMax) {
                Spacer(Modifier.width(14.dp))
                MaxFanIcon(Modifier.size(14.dp).semantics { contentDescription = "Fans on Max" })
            }
            if (micLive) {
                Spacer(Modifier.width(14.dp))
                LiveMicIcon(Modifier.size(14.dp).semantics { contentDescription = "Mic live" })
            }
            if (camera != null && (camera.on || camera.inUse)) {
                Spacer(Modifier.width(14.dp))
                CameraIcon(camera.inUse, Modifier.size(14.dp).semantics { contentDescription = if (camera.inUse) "Camera in use" else "Camera on" })
            }
        }
    }
}

/** The time large, hours and minutes, the date under it. */
@Composable
private fun StandbyClock(time: String, date: String) {
    Block(StandbyGrid.clock, Alignment.TopCenter) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val density = LocalDensity.current
            val big = rememberGlyphs(standbyClock)
            Rolling(
                time,
                standbyClock,
                with(density) { Modifier.size(big.width("00:00").toDp(), big.inkHeight.toDp()) }.then(auditedText(time)),
                color = Palette.text.copy(alpha = 0.92f),
                alpha = { i -> if (i == 2) 0.6f else 1f },
            )
            Spacer(Modifier.height(30.dp))
            Txt(date, Type.title.copy(color = Palette.dim, fontWeight = FontWeight.Light, letterSpacing = 0.04.em))
        }
    }
}

/** The glances' caption over a hairline that fades out to both sides, and the feed's staleness. */
@Composable
private fun GlancesHeader(stale: Boolean) {
    Block(StandbyGrid.glancesHeader) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Hairline(Modifier.weight(1f), fadesTo = Alignment.Start)
            Spacer(Modifier.width(16.dp))
            Txt("FACTORY GLANCES", Type.label.copy(color = Palette.muted))
            if (stale) Txt("  ·  STALE", Type.label.copy(color = Palette.amber))
            Spacer(Modifier.width(16.dp))
            Hairline(Modifier.weight(1f), fadesTo = Alignment.End)
        }
    }
}

/** A 1 dp rule that fades out towards one end. */
@Composable
private fun Hairline(modifier: Modifier, fadesTo: Alignment.Horizontal) {
    Spacer(
        modifier.fillMaxHeight().still {
            val lit = Palette.outline.copy(alpha = 0.2f)
            val line = Brush.horizontalGradient(if (fadesTo == Alignment.Start) listOf(Color.Transparent, lit) else listOf(lit, Color.Transparent))
            onDrawBehind { drawLine(line, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx()) }
        },
    )
}

/** One glance on its glass tile: its tone's dot and what it watches, then its glyph and text. */
@Composable
private fun GlanceTile(chip: Chip, area: Area) {
    val tone = chip.tone.color()
    Block(area) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(
                    Modifier.size(7.dp).still {
                        onDrawBehind {
                            drawCircle(tone.copy(alpha = 0.25f), size.minDimension / 2 + 2.dp.toPx())
                            drawCircle(tone)
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                Txt(chip.id.uppercase(Locale.ROOT), Type.label.copy(color = Palette.dim), shrink = true)
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(chip.label, glanceGlyph.copy(color = tone.copy(alpha = 0.9f)))
                Spacer(Modifier.width(10.dp))
                GlanceText(chip.text, glanceText.copy(color = if (chip.tone == Tone.MUTED) Palette.dim else Palette.text))
            }
        }
    }
}

/** Between one icon-number pair of a glance's text and the next, and between an icon and its number. */
private val PAIR_GAP = 12.dp
private val ICON_GAP = 4.dp

/**
 * A glance's text. One that carries icons ("1/1 \uDB82\uDD89 0 \uDB80\uDDBC 3", the Lab's) sets each icon
 * by its ink, at the size of the glance's own icon, a little way before its number, and its
 * icon-number pairs evenly apart; a row too wide for its tile steps down to 80 % of its size.
 */
@Composable
private fun GlanceText(text: String, style: TextStyle) {
    val pieces = glyphPieces(text)
    if (pieces.none(::isGlyph)) {
        Txt(withGlyphs(countingText(text)), style, shrink = true)
        return
    }
    BoxWithConstraints {
        val measurer = rememberTextMeasurer()
        val fonts = LocalFontFamilyResolver.current
        val density = LocalDensity.current
        val room = constraints.maxWidth
        fun styles(k: Float) = style.copy(fontSize = style.fontSize * k) to style.copy(fontSize = glanceGlyph.fontSize * k)
        fun widthAt(k: Float): Float {
            val (words, icons) = styles(k)
            val gaps = pieces.indices.drop(1).sumOf { i -> (if (isGlyph(pieces[i])) PAIR_GAP else ICON_GAP).value.toDouble() }.toFloat()
            return pieces.sumOf { piece ->
                if (isGlyph(piece)) glyphInk(piece, with(density) { icons.fontSize.toPx() }, fonts).width().toDouble()
                else measurer.measure(piece, words).size.width.toDouble()
            }.toFloat() + with(density) { gaps.dp.toPx() } * k
        }
        val k = remember(pieces, style, room) { listOf(1f, 0.95f, 0.9f, 0.85f, 0.8f).firstOrNull { widthAt(it) <= room } ?: 0.8f }
        val (words, icons) = styles(k)
        Row(verticalAlignment = Alignment.CenterVertically) {
            pieces.forEachIndexed { i, piece ->
                if (i > 0) Spacer(Modifier.width((if (isGlyph(piece)) PAIR_GAP else ICON_GAP) * k))
                if (isGlyph(piece)) Glyph(piece, icons) else Txt(countingText(piece), words)
            }
        }
    }
}

@Composable
private fun MoreTile(count: Int, area: Area) {
    Block(area, Alignment.Center) { Txt("+$count more", Type.body.copy(color = Palette.muted)) }
}

/** The alerts as pills, centred, as many lines as fit; all clear when there are none. */
@Composable
private fun StandbyAlerts(alerts: List<Alert>, top: Float, turn: Long) {
    val area = Area(48f, top, DESIGN_WIDTH - 96f, StandbyGrid.ALERTS_BOTTOM - top)
    Block(area, Alignment.Center) {
        if (alerts.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AllClear(Modifier.size(34.dp))
                Spacer(Modifier.width(12.dp))
                Txt("ALL CLEAR", Type.reading.copy(color = Palette.mint.copy(alpha = 0.85f), letterSpacing = Type.label.letterSpacing))
            }
        } else {
            val ordered = alerts.criticalFirst()
            // As many 30 dp lines, 10 dp apart, as the room below the glances holds.
            val lines = ((area.height + 10f) / 40f).toInt().coerceAtLeast(1)
            val paging = rememberAlertPaging(ordered, area.width, lines, gap = 10f, turn = turn, inlineMarker = true)
            AlertStrip(ordered, paging, room = area.width, lines = lines, gap = 10f, inlineMarker = true, alignment = Alignment.CenterHorizontally)
        }
    }
}
