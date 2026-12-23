package com.vysp3r.anthology.features.media

/** Access-ordered, byte- and entry-bounded cache; callers own synchronization and authorization. */
internal class ArtworkMemoryCache<T>(private var maxBytes: Long = 8L * 1024 * 1024, private val maxEntries: Int = 64) {
    private data class Value<T>(val item: T, val bytes: Long)
    private val values = LinkedHashMap<String, Value<T>>(16, .75f, true)
    private var bytes = 0L
    fun get(key: String): T? = values[key]?.item
    fun put(key: String, value: T, size: Long) {
        values.remove(key)?.let { bytes -= it.bytes }
        if (size <= 0 || size > maxBytes) return
        values[key] = Value(value, size); bytes += size
        trim()
    }
    fun resize(limit: Long) {
        maxBytes = limit
        trim()
    }
    private fun trim() {
        while (bytes > maxBytes || values.size > maxEntries) {
            val first = values.entries.iterator(); val removed = first.next(); bytes -= removed.value.bytes; first.remove()
        }
    }
    fun clear() { values.clear(); bytes = 0 }
}
