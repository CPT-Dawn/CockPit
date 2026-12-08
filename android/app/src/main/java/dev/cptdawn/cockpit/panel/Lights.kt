package dev.cptdawn.cockpit.panel

import dev.cptdawn.cockpit.Alert
import dev.cptdawn.cockpit.BarFeed
import dev.cptdawn.cockpit.Section
import dev.cptdawn.cockpit.Tone
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos

/** The full view's panels an Alert can light. */
enum class Spot { CLOCK, CPU, GPU, MEMORY, DISKS, HARNESSES, FACTORY, CI }

/** The panel the feed's section [id] shows in: CI and the harnesses have their own, the factory's other sections stack in Factory. */
fun feedSpot(id: String): Spot =
    when (id.lowercase(Locale.ROOT)) {
        "ci" -> Spot.CI
        // The cockpit feed's one section, or the bar feed's one per harness.
        "harnesses", "claude", "codex", "agy" -> Spot.HARNESSES
        else -> Spot.FACTORY
    }

/**
 * The tone of a meter's bar in the feed's section [sectionId] whose row is in [tone]: a harness's
 * usage bar keeps its calm colour and leaves the warning to its percentage; any other
 * section's bar turns with its row.
 */
fun meterBarTone(sectionId: String, tone: Tone): Tone =
    if (feedSpot(sectionId) == Spot.HARNESSES && (tone == Tone.WARN || tone == Tone.CRITICAL)) Tone.OK else tone

/** How the Factory panel stacks its sections; any other (the v2 Host section, the bar feed's own) follows in the feed's order. */
private val FACTORY_STACK = listOf("leads", "queue", "lab", "systems")

/** The feed's sections by the panel that shows them, each with its place in the feed; a panel with none is left out. */
fun feedPlaces(sections: List<Section>): Map<Spot, List<IndexedValue<Section>>> =
    sections.withIndex().groupBy { feedSpot(it.value.id) }.mapValues { (spot, placed) ->
        if (spot != Spot.FACTORY) placed else placed.sortedBy { FACTORY_STACK.indexOf(it.value.id).takeIf { i -> i >= 0 } ?: FACTORY_STACK.size }
    }

/**
 * What the Alerts light on the full view, each in the worst tone that lights it: [panels], the
 * feed's [sections] by their place in the feed, and its [rows] by section and row. The screen's
 * [edge] lights while any Alert is critical, whether or not it has a panel.
 */
data class Lights(val panels: Map<Spot, Tone>, val sections: Map<Int, Tone>, val rows: Map<Pair<Int, Int>, Tone>, val edge: Boolean)

/**
 * Where each Alert's source points (see the Snapshot schema): cpu, gpu, ram and disk:<mount> light
 * their panels, tablet:… the clock's, beside the tablet's battery; glance:<id> lights the section
 * with that id and its panel; feed:<section id>:<row label> lights its row (by the Host's name for
 * it, see [BarFeed.sources]), its section and its panel. A harness's Alert lights none of these: its
 * percentage alone turns (see [meterBarTone]). A tone the app does not know lights as a warning.
 */
fun lights(alerts: List<Alert>, feed: BarFeed?): Lights {
    val sections = feed?.sections.orEmpty()
    val rowNamed = feed?.sources.orEmpty()
    val panels = HashMap<Spot, Tone>()
    val lit = HashMap<Int, Tone>()
    val rows = HashMap<Pair<Int, Int>, Tone>()
    fun <K> HashMap<K, Tone>.light(key: K, tone: Tone) = merge(key, tone) { a, b -> if (a == Tone.CRITICAL || b == Tone.CRITICAL) Tone.CRITICAL else Tone.WARN }
    fun section(id: String, tone: Tone) {
        if (feedSpot(id) == Spot.HARNESSES) return
        panels.light(feedSpot(id), tone)
        sections.forEachIndexed { s, section -> if (section.id == id) lit.light(s, tone) }
    }
    for (alert in alerts) {
        val tone = if (alert.tone == Tone.CRITICAL) Tone.CRITICAL else Tone.WARN
        val source = alert.source
        when {
            source == "cpu" -> panels.light(Spot.CPU, tone)
            source == "gpu" -> panels.light(Spot.GPU, tone)
            source == "ram" -> panels.light(Spot.MEMORY, tone)
            source.startsWith("disk:") -> panels.light(Spot.DISKS, tone)
            source.startsWith("tablet:") -> panels.light(Spot.CLOCK, tone)
            source.startsWith("glance:") -> section(firstPart(source.removePrefix("glance:")), tone)
            source.startsWith("feed:") -> {
                val place = rowNamed[source]
                if (place == null || feedSpot(sections[place.first].id) == Spot.HARNESSES) {
                    // A row this feed no longer has: its section still lights.
                    section(firstPart(source.removePrefix("feed:")), tone)
                } else {
                    rows.light(place, tone)
                    lit.light(place.first, tone)
                    panels.light(feedSpot(sections[place.first].id), tone)
                }
            }
        }
    }
    return Lights(panels, lit, rows, edge = alerts.any { it.tone == Tone.CRITICAL })
}

/** A source's first part after its kind, unescaped. */
private fun firstPart(rest: String) = rest.substringBefore(':').replace("%3A", ":").replace("%25", "%")

/** How long the screen edge takes to breathe in and out, in seconds: slow, never a flash. */
private const val EDGE_BREATH = 8.0

/** The edge light's faintest and strongest, as an alpha of the critical red. */
private const val EDGE_LOW = 0.06f
private const val EDGE_HIGH = 0.2f

/**
 * The screen edge's light [seconds] into its breathing: a faint red rising and falling once in
 * [EDGE_BREATH] seconds, never dark (it never flashes on) and never still (it never burns in).
 */
fun edgeGlow(seconds: Double): Float = EDGE_LOW + (EDGE_HIGH - EDGE_LOW) * (0.5f - 0.5f * cos(2 * PI * seconds / EDGE_BREATH).toFloat())
