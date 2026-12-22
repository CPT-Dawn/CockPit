package dev.cptdawn.cockpit

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** What the app declares to Android for the kiosk: read from the manifest Gradle builds. */
class ManifestTest {
    private val main = File("src/main")
    private val manifest = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder()
        .parse(File(main, "AndroidManifest.xml"))
        .documentElement

    private fun Element.children(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun Element.attr(name: String) = getAttributeNS("http://schemas.android.com/apk/res/android", name)

    private fun component(tag: String, name: String) =
        manifest.children(tag).singleOrNull { it.attr("name") == name } ?: error("no <$tag> named $name")

    private fun Element.handles(action: String) = children("action").any { it.attr("name") == action }

    private fun Element.inCategory(category: String) = children("category").any { it.attr("name") == category }

    @Test
    fun theActivityIsTheHomeScreenAndMayPinItself() {
        val activity = component("activity", ".MainActivity")

        assertEquals("if_whitelisted", activity.attr("lockTaskMode"))
        assertEquals("singleTask", activity.attr("launchMode"))
        assertTrue(activity.handles("android.intent.action.MAIN"))
        assertTrue(activity.inCategory("android.intent.category.HOME"))
        assertTrue(activity.inCategory("android.intent.category.DEFAULT"))
    }

    @Test
    fun theAdminReceiverIsWhatProvisionNamesAsDeviceOwner() {
        val admin = component("receiver", ".AdminReceiver")

        assertEquals("android.permission.BIND_DEVICE_ADMIN", admin.attr("permission"))
        assertEquals("true", admin.attr("exported"))
        assertTrue(admin.handles("android.app.action.DEVICE_ADMIN_ENABLED"))
        val policies = admin.children("meta-data").single { it.attr("name") == "android.app.device_admin" }
        assertEquals("@xml/device_admin", policies.attr("resource"))
        assertTrue(File(main, "res/xml/device_admin.xml").isFile)
    }

    @Test
    fun theCockPitMaySwitchTheScreenOn() {
        assertTrue(manifest.children("uses-permission").any { it.attr("name") == "android.permission.WAKE_LOCK" })
    }

    @Test
    fun theCockPitStartsOnBoot() {
        val permissions = manifest.children("uses-permission").map { it.attr("name") }
        val boot = component("receiver", ".BootReceiver")

        assertTrue(permissions.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        assertEquals("true", boot.attr("exported"))
        assertTrue(boot.handles("android.intent.action.BOOT_COMPLETED"))
    }
}
