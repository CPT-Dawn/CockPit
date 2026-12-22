package dev.cptdawn.cockpit

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** The contract's folder, where the examples live. */
internal val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

/** The full Snapshot example with its feed changed by [change], as the app reads it. */
private fun withFeedChanged(change: (JsonObject) -> JsonObject): Screen.Readings {
    val snapshot = Json.parseToJsonElement(File(contract, "examples/v1/full.json").readText()).jsonObject
    val barFeed = snapshot.getValue("bar_feed").jsonObject
    val feed = change(barFeed.getValue("feed").jsonObject)
    return Screen.LinkLost.after(LinkEvent.Line(JsonObject(snapshot + ("bar_feed" to JsonObject(barFeed + ("feed" to feed)))).toString())) as Screen.Readings
}

/** The full Snapshot example with its feed swapped for the feed example [name]. */
fun withFeed(name: String): Screen.Readings = withFeedChanged { Json.parseToJsonElement(File(contract, "examples/cockpit-feed-v4/$name").readText()).jsonObject }

/** The full Snapshot example with [member] of its feed's section [id] set to [value], given as JSON. */
fun withFeedSection(id: String, member: String, value: String): Screen.Readings = withFeedChanged { feed ->
    val sections = feed.getValue("sections") as JsonArray
    JsonObject(
        feed + ("sections" to JsonArray(sections.map { section ->
            if (section.jsonObject["id"] != JsonPrimitive(id)) section else JsonObject(section.jsonObject + (member to Json.parseToJsonElement(value)))
        })),
    )
}
