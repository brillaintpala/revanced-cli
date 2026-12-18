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
    // Stage 2 of the pipeline runs on the official base, whose package
    // "Custom branding" has already renamed to app.revanced.android.youtube.
    compatibleWith("com.google.android.youtube", "app.revanced.android.youtube")

    execute {
        var renamed = false
        // Strings to rewrite: the conventional app_name plus whatever the
        // manifest label actually references.
        val stringTargets = mutableSetOf("app_name")

        // 1) Manifest label. The patcher's DOM parser is NOT namespace-aware,
        //    so the attribute shows up as nodeName "android:label" (localName
        //    and getAttributeNS are unreliable here).
        document("AndroidManifest.xml").use { document ->
            val application = document.getElementsByTagName("application").item(0) as? Element
                ?: error("YouTube manifest has no <application> element")
            val attrs = application.attributes
            var label: String? = null
            for (i in 0 until attrs.length) {
                val attr = attrs.item(i)
                val n = attr.nodeName
                if (n == "label" || n.endsWith(":label")) {
                    label = attr.nodeValue
                    break
                }
            }
            when {
                label.isNullOrEmpty() -> Unit // No label declared; string fallback below.
                label.startsWith("@string/") -> {
                    // String reference — rewrite both the manifest (literal
                    // wins over any later string-level edit) and the string.
                    stringTargets += label.removePrefix("@string/")
                    application.setAttribute("android:label", NEW_LABEL)
                    renamed = true
                }
                label.startsWith("@") -> {
                    // Numeric resource id (the decoded manifest keeps @0x… ids).
                    // A literal label overrides whatever that resource resolves to.
                    application.setAttribute("android:label", NEW_LABEL)
                    renamed = true
                }
                else -> {
                    // Literal label — replace it directly.
                    application.setAttribute("android:label", NEW_LABEL)
                    renamed = true
                }
            }
        }

        // 2) Rewrite every candidate string resource in the default values.
        if (get("res/values/strings.xml").exists()) {
            document("res/values/strings.xml").use { document ->
                val nodes = document.getElementsByTagName("string")
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    if (element.getAttribute("name") in stringTargets) {
                        element.textContent = NEW_LABEL
                        renamed = true
                    }
                }
            }
        }

        // 3) String-level belt and braces: rewrite default strings whose value
        //    is exactly the stock label or ReVanced's branding (covers the case
        //    where the official branding patch edits the string after us).
        if (get("res/values/strings.xml").exists()) {
            document("res/values/strings.xml").use { document ->
                val nodes = document.getElementsByTagName("string")
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as? Element ?: continue
                    val v = element.textContent?.trim()
                    if (v == "YouTube" || v == "YouTube ReVanced") {
                        element.textContent = NEW_LABEL
                        renamed = true
                    } else if (element.getAttribute("name") in stringTargets) {
                        element.textContent = NEW_LABEL
                        renamed = true
                    }
                }
            }
        }

        if (!renamed) {
            error(
                "Could not locate the application label to rename " +
                    "(manifest label and res/values/strings.xml $stringTargets both unusable)",
            )
        }
    }
}
