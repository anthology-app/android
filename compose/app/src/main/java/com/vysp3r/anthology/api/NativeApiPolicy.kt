package com.vysp3r.anthology.api

import java.net.URLEncoder
import java.util.UUID

/** Pure transport policy: no arbitrary paths, redirects, persistent jar or write retries. */
object NativeApiPolicy {
    const val ORIGIN = "https://home.vysp3r.com"
    const val ROOT = "$ORIGIN/api/dashboard-profiles/v1/"
    const val COOKIE = "__Secure-dashboard-profile"
    private val routes = setOf("lookup", "session", "session/encryption", "session/activity", "sessions",
        "profiles", "two-factor", "bootstrap", "home", "home-pins", "bookmarks", "settings",
        "notifications", "notification-history", "calendar", "contacts", "mail", "rss", "rss/image",
        "files", "files/content", "weather", "passwords", "music", "video", "cards", "card-widgets",
        "container-usage", "capabilities", "schema", "tv/start", "tv/inspect", "tv/approve", "tv/poll", "tv/cancel")
    fun validOperationId(id: String): Boolean = try {
        UUID.fromString(id).toString() == id
    } catch (_: IllegalArgumentException) { false }
    fun url(route: String, query: Map<String, String> = emptyMap()): String {
        require(route in routes || route.startsWith("operations/") && validOperationId(route.removePrefix("operations/"))) {
            "Unknown application operation"
        }
        require(query.size <= 32 && query.all { (key, value) -> key.length in 1..80 && value.length <= 4096 })
        val encoded = query.entries.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}" }
        // The local video surface also names existing download/cache ownership; the wire app is Videos.
        val endpoint = if (route == "video") "videos" else route
        return ROOT + endpoint + if (encoded.isEmpty()) "" else "?$encoded"
    }
    fun sessionCookie(header: String?): String? = header?.split(';')?.map(String::trim)
        ?.singleOrNull { it.startsWith("$COOKIE=") }
        ?.takeIf { it.length <= 8192 && it.none { char -> char == '\r' || char == '\n' } }
    fun allowedSetCookie(value: String): Boolean {
        if (value.length > 8192 || value.any { it == '\r' || it == '\n' }) return false
        val parts = value.split(';').map(String::trim)
        if (!parts.first().startsWith("$COOKIE=")) return false
        val attributes = parts.drop(1).map { it.lowercase(java.util.Locale.ROOT) }
        return "secure" in attributes && "httponly" in attributes && "path=/" in attributes &&
            attributes.filter { it.startsWith("domain=") }.all {
                it == "domain=vysp3r.com" || it == "domain=.vysp3r.com" || it == "domain=home.vysp3r.com"
            }
    }
    fun requestLimit(route: String): Int = when (route) {
        "mail" -> 8 * 1024 * 1024
        "passwords" -> 4096
        "contacts", "profiles" -> 3 * 1024 * 1024
        else -> 512 * 1024
    }
    fun responseLimit(route: String): Int = when (route) {
        "passwords" -> 24 * 1024 * 1024
        "bootstrap", "contacts", "calendar", "mail", "rss", "rss/image", "music", "video" -> 8 * 1024 * 1024
        else -> 3 * 1024 * 1024
    }
    fun requiresOperationId(route: String, action: String): Boolean =
        route == "mail" && action == "send" || route in setOf("calendar", "contacts") && action in setOf("create", "import") ||
            route in setOf("music", "video") && action == "create-playlist"
}
