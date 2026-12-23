package com.vysp3r.anthology.api

import org.json.JSONArray
import org.json.JSONObject
import com.vysp3r.anthology.local.SubscriptionFeedStore
import java.util.UUID

/** Loaded uploads survive durable-cache eviction for this visit, bounded independently. */
internal class SubscriptionFeedSession(val generation: Long) {
    val id: String = UUID.randomUUID().toString()
    var sequence: Long = 0
    private val rows = linkedMapOf<String, JSONObject>()
    private val progress=linkedMapOf<String,SubscriptionFeedStore.Checkpoint>()

    fun checkpoints(): Map<String,SubscriptionFeedStore.Checkpoint> = progress.toMap()
    fun advanced(channel: SubscriptionFeedStore.Channel, page: JSONObject) {
        val key=channel.id+":"+channel.follow
        if(!page.optBoolean("snapshotSafe",true)) { progress.remove(key); return }
        val cursor=page.optString("providerCursor").takeIf { it.isNotBlank() && it!="null" }
        progress[key]=SubscriptionFeedStore.Checkpoint(cursor,channel.pages+1,cursor==null)
    }
    fun failed(channel: SubscriptionFeedStore.Channel) { progress.remove(channel.id+":"+channel.follow) }

    fun merge(incoming: JSONArray, memberships: Set<String>) {
        for (index in 0 until incoming.length()) {
            val value=JSONObject(incoming.getJSONObject(index).toString())
            val key=value.getString("id")
            val owners=(sources(rows[key]) + sources(value)).filter { it in memberships }.toSet()
            if(owners.isNotEmpty()) rows[key]=value.put("subscriptionSources",JSONArray(owners.toList()))
        }
        rows.entries.removeAll { sources(it.value).none { owner -> owner in memberships } }
        progress.keys.retainAll(memberships)
        val retained=rows.values.sortedWith(compareByDescending<JSONObject> { it.optLong("publishedAt") }.thenBy { it.optString("id") }).take(MAX_ITEMS)
        rows.clear(); retained.forEach { rows[it.getString("id")]=it }
    }

    fun response(base: JSONObject): JSONObject {
        val more=base.optBoolean("subscriptionRefreshPending") || (rows.size<MAX_ITEMS && !base.optBoolean("complete"))
        sequence++
        return base.put("items",JSONArray(rows.values.toList())).put("complete",!more)
            .put("continuation",if(more) "local-subscriptions:$id:$sequence" else JSONObject.NULL)
    }

    private fun sources(value: JSONObject?): Set<String> = value?.optJSONArray("subscriptionSources")?.let { array ->
        (0 until array.length()).map { array.getString(it) }.toSet()
    } ?: emptySet()

    companion object { const val MAX_ITEMS=2000 }
}
