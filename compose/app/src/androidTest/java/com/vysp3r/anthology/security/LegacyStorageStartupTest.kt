package com.vysp3r.anthology.security

import android.content.Context
import android.content.ContextWrapper
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

class LegacyStorageStartupTest {
    @Test fun localOriginReaderImportsAndRetainsDataAcrossRepeatedStartup()=runBlocking<Unit> {
        val base=ApplicationProvider.getApplicationContext<Context>()
        val name="glasshaven-migration-fixture-"+UUID.randomUUID()
        val directory=File(base.cacheDir,name).apply{mkdirs()}
        val context=object:ContextWrapper(base){
            override fun getFilesDir()=directory
            override fun getSharedPreferences(ignored:String,mode:Int)=base.getSharedPreferences(name,mode)
        }
        suspend fun document(script:String):String=withContext(Dispatchers.Main){
            val view=WebView(base)
            try {
                loadLocalMigrationDocument(view)
                withTimeout(5000){suspendCancellableCoroutine { continuation ->
                    view.evaluateJavascript(script){if(continuation.isActive)continuation.resume(it)}
                }}
            }finally{view.destroy()}
        }
        try {
            assertEquals("\"seeded\"",document("localStorage.setItem(${JSONObject.quote(name)},'synthetic-original');'seeded'"))
            LegacyStorageMigration(context).use { storage ->
                storage.importExisting()
                assertEquals("synthetic-original",storage.read("preferences",name)!!.getString("value"))
            }
            document("localStorage.setItem(${JSONObject.quote(name)},'retained-later-value');true")
            repeat(2){
                LegacyStorageMigration(context) { error("Completed startup must not initialize a WebView") }.use { storage ->
                    storage.importExisting()
                    assertEquals("synthetic-original",storage.read("preferences",name)!!.getString("value"))
                }
            }
            assertEquals("\"retained-later-value\"",document("localStorage.getItem(${JSONObject.quote(name)})"))
        }finally{
            try{document("localStorage.removeItem(${JSONObject.quote(name)});true")}
            finally{context.getSharedPreferences(name,0).edit().clear().commit();directory.deleteRecursively()}
        }
    }
}
