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

/** What each Command's id starts with, before its number in the order sent. */
private const val ID_PREFIX = "c"

/** How long a Control flashes after a failed or missing answer. */
const val FLASH_MILLIS = 700L

/** The fan bays' Control: both bays set the one Fan mode, so they share it. */
const val FAN_CONTROL = "fans"

/** The sound deck's volume slider, for the PC's default output. */
const val VOLUME_CONTROL = "volume"

/** The sound deck's speaker icon, which mutes the PC's default output. */
const val OUTPUT_MUTE_CONTROL = "output-mute"

/** The sound deck's camera switch, which turns the PC's camera off for real, or on. */
const val CAMERA_CONTROL = "camera"

/** The sound deck's track area: a tap plays or pauses, a swipe skips. */
const val PLAYBACK_CONTROL = "playback"

/** The sound deck's mic switch, which mutes every capture source at once. */
const val MIC_MUTE_CONTROL = "mic-mute"

/**
 * One Command of contract/command.v1.schema.json, but for the id [Controls] gives it: [name] from
 * the fixed list, with its own [members].
 */
data class Command(val name: String, val members: Map<String, JsonPrimitive> = emptyMap()) {
    fun line(id: String): String =
        JsonObject(mapOf("version" to JsonPrimitive(1), "id" to JsonPrimitive(id), "command" to JsonPrimitive(name)) + members).toString()

    companion object {
        fun fanMode(mode: FanMode) = Command("fan_mode", mapOf("mode" to JsonPrimitive(mode.name.lowercase())))

        /** The default output's volume at [percent] of full, which is the loudest: 100 is a level of 1. */
        fun volume(percent: Int) = Command("volume", mapOf("level" to JsonPrimitive(percent.coerceIn(0, 100) / 100.0)))

        fun outputMute(muted: Boolean) = Command("output_mute", mapOf("muted" to JsonPrimitive(muted)))

        fun camera(on: Boolean) = Command("camera", mapOf("on" to JsonPrimitive(on)))

        val playPause = Command("play_pause")

        val next = Command("next")

        val previous = Command("previous")

        /** Every capture source muted, or every one unmuted. */
        fun micMute(muted: Boolean) = Command("mic_mute", mapOf("muted" to JsonPrimitive(muted)))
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

/** [pending] while the Control waits, [flash] after a failed or missing answer, else what [idle] makes of the Snapshot. */
inline fun <T> ControlState.pick(pending: T, flash: T, idle: () -> T): T =
    when (this) {
        is ControlState.Pending -> pending
        is ControlState.Flash -> flash
        ControlState.Idle -> idle()
    }

/** How a Control describes itself to a test or a screen reader: "pending", "flash", or [idle]'s word for the Snapshot's state. */
inline fun ControlState.described(idle: () -> String): String = pick("pending", "flash", idle)

/**
 * Every Control's state machine: idle until touched, then pending until a Snapshot that answers
 * its Command, or a later one, shows the change (idle again), or, for a Command touched with
 * okSettles, until its ok answer (idle again), or until a failed answer or
 * [PENDING_MILLIS] without the change (a flash, then idle). A replaced or lost link drops every pending Command. The PC's Snapshots stay
 * the only truth: a Control never shows a state no Snapshot has. Used on the UI thread.
 */
class Controls(private val send: (String) -> Boolean) {
    private val states = mutableStateMapOf<String, ControlState>()
    private val shows = HashMap<String, (Screen.Readings) -> Boolean>()

    /** The pending Controls whose ok answer alone settles them. */
    private val settledByOk = HashSet<String>()
    private var sent = 0

    fun state(control: String): ControlState = states[control] ?: ControlState.Idle

    /** Every Control that is not idle. */
    fun busy(): Map<String, ControlState> = states.toMap()

    /**
     * Sends [command] for [control], whose Snapshot shows it done when [done] says so; nothing
     * while the Control is still pending. With [okSettles], its ok answer settles it too, for a
     * Command that may rightly change nothing the Snapshot shows (a skip past the last track).
     * Without a link it flashes at once.
     */
    fun touch(control: String, command: Command, okSettles: Boolean = false, done: (Screen.Readings) -> Boolean) {
        if (state(control) is ControlState.Pending) return
        steer(control, command, done)
        if (okSettles && state(control) is ControlState.Pending) settledByOk += control
    }

    /**
     * Sends [command] for [control] even while it is pending, as a drag does: the newest Command
     * takes over the wait, and only a Snapshot that shows it done, or its own failed answer,
     * settles the Control. Without a link it flashes at once.
     */
    fun steer(control: String, command: Command, done: (Screen.Readings) -> Boolean) {
        sent += 1
        val id = ID_PREFIX + sent
        if (!send(command.line(id))) {
            states[control] = ControlState.Flash(id)
            return
        }
        shows[control] = done
        settledByOk -= control
        states[control] = ControlState.Pending(id)
    }

    /** Takes in a link event, with the [screen] it led to. */
    fun after(event: LinkEvent, screen: Screen) {
        when (event) {
            // A new link replaces the last: what was sent on it is gone, unanswered.
            LinkEvent.Connected, LinkEvent.Lost -> {
                states.clear()
                shows.clear()
                settledByOk.clear()
            }
            is LinkEvent.Line -> (screen as? Screen.Readings)?.let(::heard)
        }
    }

    private fun heard(readings: Screen.Readings) {
        // The Host carries Commands out in the order sent and answers each in turn, so a Snapshot
        // answering a Command was measured after every earlier one was carried out.
        val answered = readings.answer?.id?.let(::order)
        for ((control, state) in states.toMap()) {
            if (state !is ControlState.Pending) continue
            // Only a Snapshot measured after the Command, which shows the change, settles a
            // Control: an ok answer alone does not, since something else may have changed the PC
            // back before the Host measured; nor does a Snapshot sent before the Command was
            // carried out, which may show the wanted state by chance (a drag back to where it began).
            // The exception is a Control in settledByOk (next, previous): it names no state a
            // Snapshot could show, so its ok answer settles it.
            val after = answered != null && answered >= (order(state.id) ?: Int.MAX_VALUE)
            val ok = readings.answer?.takeIf { it.id == state.id }?.ok
            when {
                ok == false -> states[control] = ControlState.Flash(state.id)
                ok == true && control in settledByOk -> states.remove(control)
                after && shows[control]?.invoke(readings) == true -> states.remove(control)
            }
        }
    }

    /** Where Command [id] stands in the order this app sent its Commands; null for an id it never gave. */
    private fun order(id: String): Int? = id.removePrefix(ID_PREFIX).takeIf { id.startsWith(ID_PREFIX) }?.toIntOrNull()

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
