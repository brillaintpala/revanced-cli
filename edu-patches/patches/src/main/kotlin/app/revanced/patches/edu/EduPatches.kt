package app.revanced.patches.edu

import app.revanced.patcher.patch.resourcePatch
import org.w3c.dom.Element

private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
private const val NEW_LABEL = "YouTube ReVanced Edu"

/**
 * Renames the patched YouTube application so educational builds are
 * immediately recognizable on a device ("YouTube ReVanced Edu").
 *
 * Works whether the manifest declares the label as a literal string or as a
 * resource reference (`@string/...`): the manifest is updated in the first
 * case; in the second the referenced string (falling back to the conventional
 * `app_name`) is rewritten in the default `res/values/strings.xml`.
 */
@Suppress("unused")
val eduBrandingPatch = resourcePatch(
    name = "Educational branding",
    description = "Renames the app to \"YouTube ReVanced Edu\" so educational builds are recognizable.",
) {
    compatibleWith("com.google.android.youtube")

    execute {
        var renamed = false
        var stringName: String? = null

        // 1) Inspect the application label in the manifest.
        document("AndroidManifest.xml").use { document ->
            val application = document.getElementsByTagName("application").item(0) as? Element
                ?: error("YouTube manifest has no <application> element")
            val label = application.getAttributeNS(ANDROID_NS, "label")
            when {
                label.isEmpty() -> Unit // No label declared; nothing to follow.
                label.startsWith("@string/") -> stringName = label.removePrefix("@string/")
                label.startsWith("@") -> Unit // Other resource type; handled by app_name fallback.
                else -> {
                    // Literal label — replace it directly.
                    application.setAttributeNS(ANDROID_NS, "android:label", NEW_LABEL)
                    renamed = true
                }
            }
        }

        // 2) Rewrite the referenced (or conventional) string resource.
        val target = stringName ?: "app_name"
        if (get("res/values/strings.xml").exists()) {
            document("res/values/strings.xml").use { document ->
                val nodes = document.getElementsByTagName("string")
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    if (element.getAttribute("name") == target) {
                        element.textContent = NEW_LABEL
                        renamed = true
                    }
                }
            }
        }

        if (!renamed) {
            error(
                "Could not locate the application label to rename " +
                    "(manifest label and res/values/strings.xml '$target' both unusable)",
            )
        }
    }
}
