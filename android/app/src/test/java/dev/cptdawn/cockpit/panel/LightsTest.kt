package dev.cptdawn.cockpit.panel

import dev.cptdawn.cockpit.Alert
import dev.cptdawn.cockpit.BarFeed
import dev.cptdawn.cockpit.Row
import dev.cptdawn.cockpit.Section
import dev.cptdawn.cockpit.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which panel, section and row each Alert lights on the full view, and where the feed's sections go. */
class LightsTest {
    private fun section(id: String, vararg labels: String) = Section(id.replaceFirstChar { it.uppercase() }, labels.map { Row.Text(it, "x", Tone.OK) }, id = id)

    private fun feed(sections: List<Section>) = BarFeed(stale = false, chips = emptyList(), sections = sections)

    /** The cockpit feed v2's sections, in the factory's order. */
    private val v2 = listOf(
        section("systems", "docker", "stacks"),
        section("leads", "running", "waiting on owner"),
        section("queue", "waiting"),
        section("harnesses", "claude 5h", "claude weekly"),
        section("host", "memory"),
        section("lab", "slots"),
        section("ci", "OWNER/REPO", "OWNER/OTHER-REPO"),
    )

    @Test
    fun theFactoryPanelStacksLeadsQueueLabAndSystemsWithTheHostSectionAfter() {
        val places = feedPlaces(v2).mapValues { (_, sections) -> sections.map { it.value.id } }
        assertEquals(
            mapOf(Spot.HARNESSES to listOf("harnesses"), Spot.FACTORY to listOf("leads", "queue", "lab", "systems", "host"), Spot.CI to listOf("ci")),
            places,
        )
        // Each keeps its place in the feed, which the meters' glides are keyed by.
        assertEquals(listOf(1, 2, 5, 0, 4), feedPlaces(v2).getValue(Spot.FACTORY).map { it.index })
    }

    /** The cockpit feed v4's sections, in the factory's order: v3's without the Leads, the Docket kept out as the app keeps it. */
    private val v4 = listOf(
        section("systems", "docker", "stacks"),
        section("queue", "waiting", "oldest"),
        section("harnesses", "claude 5h", "claude weekly"),
        section("lab", "slots", "phones"),
        section("ci", "OWNER/REPO"),
    )

    @Test
    fun aFeedWithoutLeadsStacksQueueLabAndSystemsWithNoPlaceLeftForThem() {
        val places = feedPlaces(v4)
        assertEquals(
            mapOf(Spot.HARNESSES to listOf("harnesses"), Spot.FACTORY to listOf("queue", "lab", "systems"), Spot.CI to listOf("ci")),
            places.mapValues { (_, sections) -> sections.map { it.value.id } },
        )
        assertEquals(listOf(1, 3, 0), places.getValue(Spot.FACTORY).map { it.index })
        // Each Alert lights the section it names, by its place in this feed: no light falls on a missing Leads.
        val lit = lights(listOf(Alert(Tone.CRITICAL, "queue 40", "glance:queue"), Alert(Tone.WARN, "lab phones", "feed:lab:phones")), feed(v4))
        assertEquals(mapOf(Spot.FACTORY to Tone.CRITICAL), lit.panels)
        assertEquals(mapOf(1 to Tone.CRITICAL, 3 to Tone.WARN), lit.sections)
        assertEquals(mapOf((3 to 1) to Tone.WARN), lit.rows)
    }

    @Test
    fun theBarFeedsOwnHarnessSectionsGoToTheHarnessesPanel() {
        val v1 = listOf(section("claude", "5h"), section("factory", "lead-a"), section("ci", "runners"), section("agy", "5h"), section("codex", "5h"))
        val places = feedPlaces(v1).mapValues { (_, sections) -> sections.map { it.value.id } }
        assertEquals(mapOf(Spot.HARNESSES to listOf("claude", "agy", "codex"), Spot.FACTORY to listOf("factory"), Spot.CI to listOf("ci")), places)
    }

    @Test
    fun eachHostReadingLightsItsOwnPanelInItsTone() {
        val lights = lights(
            listOf(
                Alert(Tone.WARN, "CPU 92 °C", "cpu"),
                Alert(Tone.CRITICAL, "GPU 91 °C", "gpu"),
                Alert(Tone.WARN, "RAM 1.3 GiB free", "ram"),
                Alert(Tone.WARN, "Disk /home 93 % full", "disk:/home"),
                Alert(Tone.WARN, "Tablet battery 46.0 °C", "tablet:battery-heat"),
            ),
            feed(v2),
        )
        assertEquals(mapOf(Spot.CPU to Tone.WARN, Spot.GPU to Tone.CRITICAL, Spot.MEMORY to Tone.WARN, Spot.DISKS to Tone.WARN, Spot.CLOCK to Tone.WARN), lights.panels)
        assertEquals(emptyMap<Int, Tone>(), lights.sections)
        assertEquals(emptyMap<Pair<Int, Int>, Tone>(), lights.rows)
    }

    @Test
    fun aFeedRowsAlertLightsItsRowItsSectionAndItsPanel() {
        val lights = lights(listOf(Alert(Tone.CRITICAL, "CI OWNER/REPO red", "feed:ci:OWNER/REPO"), Alert(Tone.CRITICAL, "Systems docker down", "feed:systems:docker")), feed(v2))
        assertEquals(mapOf(Spot.CI to Tone.CRITICAL, Spot.FACTORY to Tone.CRITICAL), lights.panels)
        assertEquals(mapOf(6 to Tone.CRITICAL, 0 to Tone.CRITICAL), lights.sections)
        assertEquals(mapOf((6 to 0) to Tone.CRITICAL, (0 to 0) to Tone.CRITICAL), lights.rows)
    }

    @Test
    fun aHarnessAlertLeavesTheHarnessesFrameTitleAndRowCalmWhileOtherSectionsStillLight() {
        val lights = lights(
            listOf(Alert(Tone.CRITICAL, "claude weekly 99%", "feed:harnesses:claude weekly"), Alert(Tone.WARN, "harnesses", "glance:harnesses"), Alert(Tone.CRITICAL, "CI red", "feed:ci:OWNER/REPO")),
            feed(v2),
        )
        // Only the row's percentage and bar turn, in its own tone; the CI row, its title and its frame still light.
        assertEquals(mapOf(Spot.CI to Tone.CRITICAL), lights.panels)
        assertEquals(mapOf(6 to Tone.CRITICAL), lights.sections)
        assertEquals(mapOf((6 to 0) to Tone.CRITICAL), lights.rows)
        // A critical harness still breathes on the screen's edge.
        assertTrue(lights(listOf(Alert(Tone.CRITICAL, "codex 5h 99%", "feed:codex:5h")), feed(listOf(section("codex", "5h")))).edge)
    }

    @Test
    fun rowsThatShareALabelAreToldApartByTheirPlaceAsTheHostNamesThem() {
        // The Host names the second "weekly" of a section feed:<id>:weekly:2, and escapes % and : in each part.
        val sections = listOf(section("leads", "5h", "weekly"), section("lab", "5h", "weekly", "weekly"), section("ci", "OWNER/RE:PO%"))
        val lights = lights(listOf(Alert(Tone.CRITICAL, "lab weekly", "feed:lab:weekly:2"), Alert(Tone.CRITICAL, "CI red", "feed:ci:OWNER/RE%3APO%25")), feed(sections))
        assertEquals(mapOf((1 to 2) to Tone.CRITICAL, (2 to 0) to Tone.CRITICAL), lights.rows)
    }

    @Test
    fun aGlanceLightsItsSectionAndPanelOrItsPanelAloneWhenNoSectionIsItsOwn() {
        val lab = lights(listOf(Alert(Tone.CRITICAL, "lab 4/4", "glance:lab")), feed(v2))
        assertEquals(mapOf(Spot.FACTORY to Tone.CRITICAL), lab.panels)
        assertEquals(mapOf(5 to Tone.CRITICAL), lab.sections)
        assertEquals(emptyMap<Pair<Int, Int>, Tone>(), lab.rows)
        // A glance whose section the feed lacks: its panel still lights.
        val queue = lights(listOf(Alert(Tone.CRITICAL, "queue 40", "glance:queue")), feed(listOf(section("leads", "running"), section("ci", "runners"))))
        assertEquals(mapOf(Spot.FACTORY to Tone.CRITICAL), queue.panels)
        assertEquals(emptyMap<Int, Tone>(), queue.sections)
    }

    @Test
    fun theWorstToneWinsAndAnUnknownSourceLightsNoPanel() {
        val lights = lights(
            listOf(Alert(Tone.CRITICAL, "lab slots 4/4", "feed:lab:slots"), Alert(Tone.WARN, "glance", "glance:lab"), Alert(Tone.WARN, "Mystery", "mystery:thing")),
            feed(v2),
        )
        assertEquals(mapOf(Spot.FACTORY to Tone.CRITICAL), lights.panels)
        assertEquals(mapOf(5 to Tone.CRITICAL), lights.sections)
    }

    @Test
    fun theScreenEdgeLightsOnlyWhileSomeAlertIsCritical() {
        assertFalse(lights(emptyList(), feed(v2)).edge)
        assertFalse(lights(listOf(Alert(Tone.WARN, "CPU 92 °C", "cpu"), Alert(Tone.WARN, "RAM", "ram")), feed(v2)).edge)
        assertTrue(lights(listOf(Alert(Tone.WARN, "CPU 92 °C", "cpu"), Alert(Tone.CRITICAL, "GPU 91 °C", "gpu")), feed(v2)).edge)
        // A critical Alert with no panel of its own still lights the edge.
        assertTrue(lights(listOf(Alert(Tone.CRITICAL, "Mystery", "mystery:thing")), feed(v2)).edge)
    }

    @Test
    fun theScreenEdgeBreathesSlowlyAndFaintlyNeverStrobingNorHoldingStill() {
        // Sixty seconds at sixty frames a second.
        val levels = List(3_600) { edgeGlow(it / 60.0) }
        assertTrue("faint: at most a quarter strength, ${levels.max()}", levels.max() <= 0.25f)
        assertTrue("never dark, so it never flashes on: ${levels.min()}", levels.min() > 0f)
        assertTrue("it breathes rather than burning in place", levels.max() - levels.min() >= 0.05f)
        // Slow: no more than one breath in five seconds, and no step a frame could flash.
        val peaks = (1 until levels.lastIndex).count { levels[it] > levels[it - 1] && levels[it] >= levels[it + 1] }
        assertTrue("$peaks breaths a minute", peaks <= 12)
        assertTrue("no jump between frames", (1 until levels.size).all { kotlin.math.abs(levels[it] - levels[it - 1]) < 0.01f })
    }

    @Test
    fun aPanelTallerThanItsRoomPagesUnderItsHeaderAgainAndLosesNoRow() {
        val ci = Section("CI", List(30) { Row.Text("OWNER/REPO-$it", "red", Tone.CRITICAL) }, id = "ci")
        // 264 dp hold fifteen 17 dp rows; a paged panel gives one to its page marker.
        val pages = feedPages(listOf(IndexedValue(6, ci)))
        assertEquals(listOf(13, 13, 4), pages.map { page -> page.sumOf { it.rows.size } })
        assertEquals((0 until 30).toList(), pages.flatten().flatMap { b -> b.rows.indices.map { b.first + it } })
        assertEquals(listOf(false, true, true), pages.map { it.single().continued })
        assertEquals(listOf(6, 6, 6), pages.map { it.single().index })
        // Fifteen lines (a header and fourteen rows) fit whole, on one page.
        val fourteen = Section("CI", List(14) { Row.Text("r$it", "red", Tone.CRITICAL) })
        assertEquals(listOf(14), feedPages(listOf(IndexedValue(0, fourteen))).map { page -> page.sumOf { it.rows.size } })
        // Rows that wrap take their lines: three-line rows, four to a page under the header.
        val wrapped = object : FeedFit() {
            override fun row(row: Row) = Lines(label = 2, value = 1)
        }
        assertEquals(listOf(4, 4, 4, 2), feedPages(listOf(IndexedValue(0, fourteen)), fit = wrapped).map { page -> page.sumOf { it.rows.size } })
        // A row too tall for what a long header leaves goes on the next page, under the header again.
        val noted = Section("Lab", List(2) { Row.Text("r$it", "x", Tone.OK) }, note = "a long note", error = "a long error")
        val tall = object : FeedFit() {
            override fun row(row: Row) = Lines(label = 10, value = 2)

            override fun note(text: String) = 3
        }
        val notedPages = feedPages(listOf(IndexedValue(0, noted)), stale = true, fit = tall)
        assertEquals(listOf(listOf(0), listOf(1), listOf(1)), notedPages.map { page -> page.map { it.rows.size } })
        assertEquals(listOf(false, true, true), notedPages.map { it.single().continued })
        // A stale feed's panels give a row to its notice, and then the fourteen rows page.
        assertEquals(listOf(12, 2), feedPages(listOf(IndexedValue(0, fourteen)), stale = true).map { page -> page.sumOf { it.rows.size } })
    }
}
