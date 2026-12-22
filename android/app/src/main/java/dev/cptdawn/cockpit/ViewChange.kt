package dev.cptdawn.cockpit

/**
 * How the CockPit changes view (the full view, Standby, black, the plea to update): through black,
 * never as a cut. A black veil over the whole window falls, the next view takes the old one's
 * place behind it, backlight and shade included, and the veil rises off it. Screens that come
 * while the veil falls wait behind it, and the latest of them shows once it is down; within one
 * view every Screen shows at once. From black there is nothing to hide: the veil is put down at
 * once and only rises.
 *
 * [present] shows a Screen; [fall] lowers the veil and calls back once it is down; [drop] puts it
 * down at once; [rise] lifts it.
 */
class ViewChange(
    private val present: (Screen) -> Unit,
    private val fall: (down: () -> Unit) -> Unit,
    private val drop: () -> Unit,
    private val rise: () -> Unit,
) {
    /** The view shown now; null before the first Screen. */
    private var view: View? = null

    /** The Screen waiting behind a falling veil. */
    private var waiting: Screen? = null

    /** Whether the veil is falling, the next view waiting behind it. */
    val falling: Boolean get() = waiting != null

    fun show(next: Screen) {
        val from = view
        when {
            waiting != null -> waiting = next
            from == null || from == next.view -> {
                view = next.view
                present(next)
            }
            from == View.BLACK -> {
                drop()
                swap(next)
            }
            else -> {
                waiting = next
                fall {
                    waiting?.let {
                        waiting = null
                        swap(it)
                    }
                }
            }
        }
    }

    private fun swap(next: Screen) {
        view = next.view
        present(next)
        rise()
    }
}
