package com.vysp3r.anthology.features.sharing

import android.content.Intent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.vysp3r.anthology.PublicLinks
import com.vysp3r.anthology.PublicLinkTarget
import com.vysp3r.anthology.ui.*
import org.json.JSONObject

data class SharedEntry(val text: String, val owner: String?) {
    companion object {
        fun from(intent: Intent?, owner: String?): SharedEntry? {
            val text = when {
                intent?.action == Intent.ACTION_SEND && intent.type == "text/plain" -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
                intent?.action == Intent.ACTION_VIEW -> intent.dataString.orEmpty()
                else -> return null
            }
            require(text.length <= 200000) { "Share a public YouTube or YouTube Music link." }
            val target = requireNotNull(sharedPublicTarget(text)) { "Share a supported public YouTube or YouTube Music link." }
            // Retain normalized identity/timestamp only; shared prose and tracking data are transient.
            return SharedEntry(PublicLinks.canonicalInput(target), owner)
        }
    }
}

internal fun sharedPublicTarget(text: String): PublicLinkTarget? {
    if (text.length > 200000) return null
    runCatching { PublicLinks.parse(text) }.getOrNull()?.let { return it }
    val link = Regex("https?://[^\\s<>]+").find(text)?.value?.trimEnd('.', ',', ';', '!', ')', ']') ?: return null
    return runCatching { PublicLinks.parse(link) }.getOrNull()
}

/** Kept for callers that specifically need a playable recording rather than a browse destination. */
internal fun sharedMediaLink(text: String): Pair<String, String>? = sharedPublicTarget(text)
    ?.takeIf { it.kind in setOf("video", "song") }?.let { it.mode to it.id }

@Composable fun ShareDestination(entry: SharedEntry, username: String, offline: Boolean, onCancel: () -> Unit,
    onOpen: (String, String?, JSONObject?) -> Unit) {
    val target = remember(entry) { sharedPublicTarget(entry.text) }
    AppScreen("Open shared media", onCancel) {
        Text("Open this public link in your local library.")
        if (target != null) {
            fun open(mode: String) {
                val kind = when (target.kind) { "artist", "channel" -> if (mode == "music") "artist" else "channel"; "song", "video" -> if (mode == "music") "song" else "video"; else -> target.kind }
                val normalized = target.copy(mode = mode, kind = kind)
                onOpen(mode, target.id.takeIf { kind in setOf("video", "song") },
                    JSONObject().put("publicLink", PublicLinks.canonicalInput(normalized)))
            }
            FocusAction("Open in Music", { open("music") }, enabled = !offline)
            if (target.kind != "album") FocusAction("Open in Videos", { open("video") }, enabled = !offline)
        } else Text("This link is unavailable or unsupported.")
        if (offline) Text("Shared links need an online media connection.")
    }
}
