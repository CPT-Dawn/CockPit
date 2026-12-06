package dev.cptdawn.cockpit.prototype

// Throwaway (CockPit#6): the layout prototypes the owner picks from. Delete this package
// once the pick is recorded on the issue.

/** The candidate layouts, named for how they feel. */
enum class Layout { BRIDGE, HORIZON, CONSOLE }

/** The full view, or Standby: clock, glances and alerts only, dimmed. */
enum class View { FULL, STANDBY }

/** What a prototype build shows. */
sealed interface Showing {
    data class One(val layout: Layout, val view: View) : Showing

    /** Every layout in turn, full and then Standby, [TOUR_STOP_MILLIS] each. */
    data object Tour : Showing
}

const val TOUR_STOP_MILLIS = 20_000L

/**
 * What to show for the launch extras `prototype` and `view`: null in an ordinary build,
 * the tour when no known layout is named.
 */
fun showing(prototypesBuilt: Boolean, prototype: String?, view: String?): Showing? {
    if (!prototypesBuilt) return null
    val layout = Layout.entries.firstOrNull { it.name.equals(prototype, ignoreCase = true) } ?: return Showing.Tour
    return Showing.One(layout, if (view.equals("standby", ignoreCase = true)) View.STANDBY else View.FULL)
}

private val tour = Layout.entries.flatMap { layout -> View.entries.map { Showing.One(layout, it) } }

/** The tour's stop [elapsedMillis] after it began. */
fun tourStop(elapsedMillis: Long): Showing.One = tour[((elapsedMillis / TOUR_STOP_MILLIS) % tour.size).toInt()]
