package dev.cptdawn.cockpit

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** The contract's folder, where the examples live. */
private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

/** The v3 Snapshot example with its feed swapped for the cockpit feed v3 example [name]. */
fun withFeedV3(name: String): Screen.Readings {
    val snapshot = Json.parseToJsonElement(File(contract, "examples/v1/cockpit-feed-v3.json").readText()).jsonObject
    val feed = Json.parseToJsonElement(File(contract, "examples/cockpit-feed-v3/$name").readText())
    val barFeed = JsonObject(snapshot.getValue("bar_feed").jsonObject + ("feed" to feed))
    return Screen.LinkLost.after(LinkEvent.Line(JsonObject(snapshot + ("bar_feed" to barFeed)).toString())) as Screen.Readings
}
