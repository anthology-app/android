package com.vysp3r.anthology

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** System artwork comes from public provider thumbnails and the local cache. */
object MusicArtwork {
    fun relay(value:String):String? = value.takeIf(PublicArtwork::allowed)
    fun decode(bytes:ByteArray):Bitmap? {
        require(bytes.size in 1..1048576)
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
        var sample=1
        while(maxOf(bounds.outWidth,bounds.outHeight)/sample>512) sample*=2
        return BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply { inSampleSize=sample })
    }
    fun encode(bitmap:Bitmap):ByteArray {
        val scale=minOf(1.0,192.0/maxOf(bitmap.width,bitmap.height))
        val small=Bitmap.createScaledBitmap(bitmap,maxOf(1,(bitmap.width*scale).toInt()),maxOf(1,(bitmap.height*scale).toInt()),true)
        return try {
            val output=ByteArrayOutputStream()
            check(small.compress(Bitmap.CompressFormat.JPEG,80,output))
            output.toByteArray().also { require(it.size in 1..65536) }
        } finally { if(small!==bitmap) small.recycle() }
    }
    private fun fetch(context:Context,profile:String,url:String):Bitmap? {
        if (NativeSecurity.localOwner(context)?.optString("profileId") != profile) return null
        val address = relay(url) ?: return null
        return decode(PublicArtwork.bytes(address))
    }
    fun load(context:Context,profile:String,mediaId:String,url:String):Bitmap? {
        require(mediaId.matches(Regex("[A-Za-z0-9_-]{11}")))
        try { fetch(context,profile,url)?.let { return it } } catch(_:Exception) { }
        if(Thread.currentThread().isInterrupted) return null
        val value=NativeMusicApi.action(context,profile,JSONObject().put("action","artwork").put("mediaId",mediaId))
        val recovered=value.optJSONArray("artwork")?.optJSONObject(0) ?: return null
        if(recovered.optString("id")!=mediaId) return null
        return fetch(context,profile,recovered.optString("artwork"))
    }
}
