package dev.cptdawn.cockpit

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** The contract's folder, where the examples live. */
private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

/** The v4 Snapshot example, its feed changed by [change] when given. */
private fun snapshotV4(change: (JsonObject) -> JsonObject = { it }): Screen.Readings {
    val snapshot = Json.parseToJsonElement(File(contract, "examples/v1/cockpit-feed-v4.json").readText()).jsonObject
    val barFeed = snapshot.getValue("bar_feed").jsonObject
    val feed = change(barFeed.getValue("feed").jsonObject)
    return Screen.LinkLost.after(LinkEvent.Line(JsonObject(snapshot + ("bar_feed" to JsonObject(barFeed + ("feed" to feed)))).toString())) as Screen.Readings
}

/** The v4 Snapshot example with its feed swapped for the cockpit feed v4 example [name]. */
fun withFeedV4(name: String): Screen.Readings = snapshotV4 { Json.parseToJsonElement(File(contract, "examples/cockpit-feed-v4/$name").readText()).jsonObject }

/** The v4 Snapshot example with [count] set to [value] in its Docket's [group], as the app reads it. */
fun withFeedV4Docket(group: String, count: String, value: Int): Screen.Readings = snapshotV4 { feed ->
    val sections = feed.getValue("sections") as JsonArray
    JsonObject(
        feed + ("sections" to JsonArray(sections.map { section ->
            val s = section.jsonObject
            if (s["id"] != JsonPrimitive("docket")) section else JsonObject(s + (group to JsonObject(s.getValue(group).jsonObject + (count to JsonPrimitive(value)))))
        })),
    )
}
