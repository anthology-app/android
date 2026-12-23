package com.vysp3r.anthology.ui

import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

private val serviceIcons = mapOf(
    "search" to "searxng.webp", "translate" to "libretranslate.webp", "sync" to "syncthing.webp",
    "dav" to "baikal.webp", "redlib" to "redlib.webp", "suwayomi" to "suwayomi.svg",
    "aiostreams" to "aiostreams.webp", "aiometadata" to "aiometadata.webp", "stremthru" to "stremthru.svg",
    "pz" to "project-zomboid.webp", "traefik" to "traefik.webp", "dns" to "adguard-home.webp",
    "wg" to "wireguard.webp", "status" to "gatus.webp", "beszel" to "beszel.webp",
)
private val bookmarkIcons = mapOf(
    "store.steampowered.com" to "bookmark-steam-store.webp", "protondb.com" to "bookmark-protondb.webp",
    "steamdb.info" to "bookmark-steamdb.svg", "howlongtobeat.com" to "bookmark-howlongtobeat.webp",
    "steamgriddb.com" to "bookmark-steamgriddb.svg", "areweanticheatyet.com" to "bookmark-are-we-anti-cheat-yet.webp",
    "robertsspaceindustries.com" to "bookmark-rsi.svg", "simkl.com" to "bookmark-simkl.webp",
    "nuvio.tv" to "bookmark-nuvio.webp", "torbox.app" to "bookmark-torbox.webp",
    "github.com" to "bookmark-github.webp", "chatgpt.com" to "bookmark-chatgpt.svg",
    "jetbrains.com" to "bookmark-jetbrains.svg", "amazon.ca" to "bookmark-amazon.svg",
    "costco.ca" to "bookmark-costco.webp", "gamefound.com" to "bookmark-gamefound.webp",
    "popeyeschicken.ca" to "bookmark-popeyes.webp", "www1.bmo.com" to "bookmark-bmo.webp",
    "thepersonal.com" to "bookmark-the-personal.webp", "cloud.oracle.com" to "bookmark-oracle-cloud.webp",
    "spaceship.com" to "bookmark-spaceship.svg", "spacemail.com" to "bookmark-spacemail.webp",
)

internal fun shortcutIconForUrl(url: String): String? {
    val host = runCatching { java.net.URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull() ?: return null
    return if (host.endsWith(".vysp3r.com")) serviceIcons[host.removeSuffix(".vysp3r.com")] else bookmarkIcons[host]
}

/** Packaged artwork only: no arbitrary URL fetches, cookies or additional cache. */
@Composable
fun ShortcutIcon(asset: String?, modifier: Modifier = Modifier) {
    val iconModifier = modifier.size(32.dp)
    val resource = bundledShortcutIcons[asset]
    if (resource == null) Icon(Icons.Default.Language, null, iconModifier, tint = MaterialTheme.colorScheme.primary)
    else {
        val darkSurface = MaterialTheme.colorScheme.surface.luminance() < .5f
        val tint = when (asset) {
            "aiostreams.webp", "arma-reforger.svg" -> if (darkSurface) Color.White else Color.Black
            "libretranslate.webp" -> if (darkSurface) Color.White else Color.Black
            else -> null
        }
        Image(painterResource(resource), null, iconModifier, colorFilter = tint?.let { ColorFilter.tint(it) })
    }
}
