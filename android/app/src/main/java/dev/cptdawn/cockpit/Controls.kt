package dev.cptdawn.cockpit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** How long a Control waits for its answer before it gives up and flashes. */
const val PENDING_MILLIS = 3_000L

/** How long a Control flashes after a failed or missing answer. */
const val FLASH_MILLIS = 700L

/** The fan bays' Control: both bays set the one Fan mode, so they share it. */
const val FAN_CONTROL = "fans"

/**
 * One Command of contract/command.v1.schema.json, but for the id [Controls] gives it: [name] from
 * the fixed list, with its own [members].
 */
data class Command(val name: String, val members: Map<String, JsonPrimitive> = emptyMap()) {
    fun line(id: String): String =
        JsonObject(mapOf("version" to JsonPrimitive(1), "id" to JsonPrimitive(id), "command" to JsonPrimitive(name)) + members).toString()

    companion object {
        fun fanMode(mode: FanMode) = Command("fan_mode", mapOf("mode" to JsonPrimitive(mode.name.lowercase())))
    }
}

/** Where a Control stands between a touch and the Snapshot that settles it (see the glossary's Control). */
sealed interface ControlState {
    /** Showing the last Snapshot. */
    data object Idle : ControlState

    /** Its Command [id] is on its way: the Control waits for the PC to show it done. */
    data class Pending(val id: String) : ControlState

    /** Its Command [id] failed or went unanswered: a brief flash, then the Snapshot's state again. */
    data class Flash(val id: String) : ControlState
}

/**
 * Every Control's state machine: idle until touched, then pending until a Snapshot shows the
 * change (idle again), or until a failed answer or [PENDING_MILLIS] without the change (a flash,
 * then idle). A replaced or lost link drops every pending Command. The PC's Snapshots stay
 * the only truth: a Control never shows a state no Snapshot has. Used on the UI thread.
 */
class Controls(private val send: (String) -> Boolean) {
    private val states = mutableStateMapOf<String, ControlState>()
    private val shows = HashMap<String, (Screen.Readings) -> Boolean>()
    private var sent = 0

    fun state(control: String): ControlState = states[control] ?: ControlState.Idle

    /** Every Control that is not idle. */
    fun busy(): Map<String, ControlState> = states.toMap()

    /**
     * Sends [command] for [control], whose Snapshot shows it done when [done] says so; nothing
     * while the Control is still pending. Without a link it flashes at once.
     */
    fun touch(control: String, command: Command, done: (Screen.Readings) -> Boolean) {
        if (state(control) is ControlState.Pending) return
        sent += 1
        val id = "c" + sent
        if (!send(command.line(id))) {
            states[control] = ControlState.Flash(id)
            return
        }
        shows[control] = done
        states[control] = ControlState.Pending(id)
    }

    /** Takes in a link event, with the [screen] it led to. */
    fun after(event: LinkEvent, screen: Screen) {
        when (event) {
            // A new link replaces the last: what was sent on it is gone, unanswered.
            LinkEvent.Connected, LinkEvent.Lost -> {
                states.clear()
                shows.clear()
            }
            is LinkEvent.Line -> (screen as? Screen.Readings)?.let(::heard)
        }
    }

    private fun heard(readings: Screen.Readings) {
        for ((control, state) in states.toMap()) {
            if (state !is ControlState.Pending) continue
            // Only a Snapshot that shows the change settles a Control: an ok answer alone does
            // not, since something else may have changed the PC back before the Host measured.
            when {
                readings.answer?.takeIf { it.id == state.id }?.ok == false -> states[control] = ControlState.Flash(state.id)
                shows[control]?.invoke(readings) == true -> states.remove(control)
            }
        }
    }

    /** Gives up on [id] when it is still pending: the Control flashes. */
    fun expire(control: String, id: String) {
        if (states[control] == ControlState.Pending(id)) states[control] = ControlState.Flash(id)
    }

    /** Ends [id]'s flash. */
    fun settle(control: String, id: String) {
        if (states[control] == ControlState.Flash(id)) states.remove(control)
    }
}

/** The Controls the full view's touches go to; null where nothing may be touched. */
val LocalControls = compositionLocalOf<Controls?> { null }

/** Runs out each pending Control's wait and each flash, on the frame clock. */
@Composable
fun ControlTimers(controls: Controls) {
    for ((control, state) in controls.busy()) {
        key(control, state) {
            LaunchedEffect(Unit) {
                when (state) {
                    is ControlState.Pending -> {
                        delay(PENDING_MILLIS)
                        controls.expire(control, state.id)
                    }
                    is ControlState.Flash -> {
                        delay(FLASH_MILLIS)
                        controls.settle(control, state.id)
                    }
                    ControlState.Idle -> {}
                }
            }
        }
    }
}
