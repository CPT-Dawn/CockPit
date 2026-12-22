package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import dev.cptdawn.cockpit.stage.Beacon
import dev.cptdawn.cockpit.stage.PANE_RADIUS
import dev.cptdawn.cockpit.stage.Pane
import dev.cptdawn.cockpit.stage.Quiet
import dev.cptdawn.cockpit.stage.staged
import java.time.ZoneId
import java.util.Locale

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
 * Standby, while the PC is idle or locked: the night side of a world, its horizon lit by a sun that
 * stands where the hour puts it (see [dev.cptdawn.cockpit.stage.sun]), under the stars and the moon as
 * they stand over the PC (see [dev.cptdawn.cockpit.stage.Firmament]). Over it all the clock, large, the
 * factory's glances on glass tiles, and the alerts. It moves at the pace of a sky, at most 30 times
 * a second, and the window's brightness drops with it (see View).
 */
@Composable
fun StandbyView(readings: Screen.Readings, telemetry: Telemetry, zone: ZoneId = ZoneId.systemDefault()) {
    val chips = readings.feed?.chips.orEmpty()
    val shown = if (chips.size > StandbyGrid.MAX_TILES) chips.take(StandbyGrid.MAX_TILES - 1) else chips
    val more = chips.size - shown.size
    val areas = remember(shown.size + more.coerceAtMost(1)) { tiles(shown.size + more.coerceAtMost(1)) }
    CompositionLocalProvider(LocalTelemetry provides telemetry) {
        DesignFrame(emptyList(), hostSeconds = readings.time.epochSecond, time = localTime(readings, zone)) {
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
    Block(StandbyGrid.status) {
        Row(Modifier.staged(Quiet), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(8.dp).staged(remember { Pane(radius = 4f, edge = Palette.mint, stroke = 8f, breath = 4.8f, halo = 10f) }))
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
                color = Palette.text.copy(alpha = 0.94f),
                glow = 0.3f,
            )
            Spacer(Modifier.height(30.dp))
            Txt(date, Type.title.copy(color = Palette.dim, fontWeight = FontWeight.Light, letterSpacing = 0.04.em), Modifier.staged(Quiet))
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
        modifier.fillMaxHeight().drawWithCache {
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
        Spacer(Modifier.fillMaxSize().staged(TILE))
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.size(7.dp).staged(remember(tone) { Pane(radius = 3.5f, edge = tone, stroke = 7f, halo = 7f) }))
                Spacer(Modifier.width(8.dp))
                Txt(chip.id.uppercase(Locale.ROOT), Type.label.copy(color = Palette.dim), shrink = true)
            }
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(chip.label, glanceGlyph.copy(color = tone.copy(alpha = 0.9f)))
                Spacer(Modifier.width(10.dp))
                Txt(withGlyphs(countingText(chip.text)), glanceText.copy(color = if (chip.tone == Tone.MUTED) Palette.dim else Palette.text), shrink = true)
            }
        }
    }
}

@Composable
private fun MoreTile(count: Int, area: Area) {
    Block(area, Alignment.Center) {
        Spacer(Modifier.fillMaxSize().staged(TILE))
        Txt("+$count more", Type.body.copy(color = Palette.muted))
    }
}

/** A tile's glass, over the world as well as the sky. */
private val TILE = Pane(radius = PANE_RADIUS, fill = Color(0xFF16232F).copy(alpha = 0.62f), edge = Palette.outline.copy(alpha = 0.26f), glow = 0f)

/** The alerts as pills, centred, as many lines as fit; all clear when there are none. */
@Composable
private fun StandbyAlerts(alerts: List<Alert>, top: Float, turn: Long) {
    val area = Area(48f, top, DESIGN_WIDTH - 96f, StandbyGrid.ALERTS_BOTTOM - top)
    Block(area, Alignment.Center) {
        if (alerts.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.size(34.dp).staged(remember { Beacon(Palette.mint) }))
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
