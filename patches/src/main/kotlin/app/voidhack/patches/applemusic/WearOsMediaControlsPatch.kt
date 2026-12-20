package app.voidhack.patches.applemusic

import app.morphe.patcher.patch.resourcePatch
import org.w3c.dom.Document
import org.w3c.dom.Element

@Suppress("unused")
val wearOsMediaControlsPatch = resourcePatch(
    name = "Fix Wear OS media controls",
    description = "Lets Apple Music recognize watch companion apps with notification access for playback controls.",
) {
    compatibleWith(appleMusicCompatibility)

    execute {
        document("AndroidManifest.xml").use { it.addWatchControllerQueries() }
    }
}

internal fun Document.addWatchControllerQueries() {
    val queries = documentElement.getElementsByTagName("queries").item(0) as? Element
        ?: createElement("queries").also { documentElement.appendChild(it) }
    val actions = queries.getElementsByTagName("action")
    val existing = (0 until actions.length).map { (actions.item(it) as Element).getAttribute("android:name") }

    // Media3 looks up the caller's package before checking notification access.
    // Some companions export only the companion service and keep their listener private.
    val services = listOf(
        "android.service.notification.NotificationListenerService",
        "android.companion.CompanionDeviceService",
    )
    for (service in services) {
        if (service in existing) continue
        val intent = createElement("intent")
        intent.appendChild(createElement("action").apply { setAttribute("android:name", service) })
        queries.appendChild(intent)
    }
}
