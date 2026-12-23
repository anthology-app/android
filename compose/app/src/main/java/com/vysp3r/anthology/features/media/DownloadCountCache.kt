package com.vysp3r.anthology.features.media

/** One navigation-owned count; invalidated by storage writes or the displayed Liked set. */
internal class DownloadCountCache {
    private var revision = -1L
    private var ids: Set<String>? = null
    private var count = 0
    @Synchronized fun get(revision: Long, ids: Set<String>): Int? =
        count.takeIf { this.revision == revision && this.ids == ids }
    @Synchronized fun put(revision: Long, ids: Set<String>, count: Int) {
        this.revision = revision; this.ids = ids.toSet(); this.count = count
    }
}

internal fun likedDownloadPollMillis(status: String?, failed: Boolean): Long =
    if (!failed && status in setOf("queued", "syncing", "removing")) 5_000L else 30_000L
