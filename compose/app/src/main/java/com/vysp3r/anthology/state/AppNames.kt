package com.vysp3r.anthology.state

/** Normalize discovery and saved shortcuts from older clients without losing their targets. */
fun canonicalAppId(id: String): String = when (id) {
    "youtube" -> "videos"
    "youtube-music" -> "music"
    else -> id
}
