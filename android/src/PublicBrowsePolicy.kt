package com.vysp3r.anthology

/** Unknown availability is playable until the provider says otherwise; no title heuristics. */
internal object PublicBrowsePolicy {
    fun available(value: String) = value in setOf("UNKNOWN", "AVAILABLE")
}
