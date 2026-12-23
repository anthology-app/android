package com.vysp3r.anthology.features.media

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import com.vysp3r.anthology.MusicArtwork
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.security.LegacyStorageMigration
import com.vysp3r.anthology.security.OfflineSnapshots
import org.json.JSONObject

internal data class SavedCollectionArtwork(val bitmap: Bitmap, val savedAt: Long)

/** Small encrypted covers share offline authorization, quota, rekey and explicit cleanup. */
internal class CollectionArtworkCache(private val context: Context, private val profileId: String) {
    private fun key(item: MediaEntry): String {
        require(item.type in setOf("album", "playlist"))
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${item.type}:${item.id}".toByteArray()).joinToString("") { "%02x".format(it) }
        return "native:music-artwork:$hash"
    }
    fun read(item: MediaEntry): SavedCollectionArtwork? = OfflineSnapshots(context).use { snapshots ->
        val record = snapshots.read(profileId, key(item), includeSavedAt = true) ?: return null
        val encoded = record.getString("jpeg")
        require(encoded.length <= 87384)
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        try {
            require(bytes.size in 1..65536)
            MusicArtwork.decode(bytes)?.let { SavedCollectionArtwork(it, record.optLong("_nativeSavedAt")) }
        } finally { bytes.fill(0) }
    }
    fun write(item: MediaEntry, bitmap: Bitmap, epoch: Long, active: () -> Boolean) {
        val bytes = MusicArtwork.encode(bitmap)
        try {
            synchronized(NativeSecurity) {
                if (!active() || epoch != LegacyStorageMigration.artworkEpoch()) return
                OfflineSnapshots(context).use { it.write(profileId, key(item),
                    JSONObject().put("jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP))) }
            }
        } finally { bytes.fill(0) }
    }
}
