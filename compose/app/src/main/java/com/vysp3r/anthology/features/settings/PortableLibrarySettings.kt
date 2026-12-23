package com.vysp3r.anthology.features.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.local.LocalLibrary
import com.vysp3r.anthology.ui.RequestStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** User-selected documents only. Import is an additive, fully validated transaction. */
@Composable
fun PortableLibrarySettings(importOnly: Boolean = false, onImported: () -> Unit = {}) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val owner=NativeSecurity.localOwner(context)?.optString("profileId").orEmpty()
    var includeHistory by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    fun stillOwns()=owner.isNotBlank() && NativeSecurity.localOwner(context)?.optString("profileId")==owner
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri!=null && stillOwns()) scope.launch {
            busy=true
            try {
                withContext(Dispatchers.IO) {
                    check(stillOwns())
                    val data=LocalLibrary(context).use { it.exportBackup(includeHistory) }
                    check(stillOwns())
                    context.contentResolver.openOutputStream(uri,"wt")?.use { it.write(data.toByteArray(Charsets.UTF_8)) } ?: error("Document unavailable")
                }
                status="Library exported. Media files and device pairing are excluded."
            } catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(_:Exception) { status="Export failed. Choose a writable document and try again." }
            finally { busy=false }
        }
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null && stillOwns()) scope.launch {
            busy=true
            try {
                val count=withContext(Dispatchers.IO) {
                    val bytes=context.contentResolver.openInputStream(uri)?.use { input ->
                        val output=java.io.ByteArrayOutputStream(); val buffer=ByteArray(8192)
                        while(true) { val read=input.read(buffer); if(read<0) break; check(output.size()+read<=16*1024*1024) { "Backup too large" }; output.write(buffer,0,read) }; output.toByteArray()
                    } ?: error("Document unavailable")
                    val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    val data=decoder.decode(ByteBuffer.wrap(bytes)).toString()
                    check(stillOwns())
                    LocalLibrary(context).use { it.importBackup(data) }
                }
                onImported()
                status="Library imported ($count new records). Existing playlists, downloads and device pairing were retained."
            } catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(e:Exception) { status=if(e.message=="Unsupported backup setting") "This backup has unsupported settings. Your library is unchanged." else "Import failed. The document must be a valid Anthology library backup. Existing library data was retained." }
            finally { busy=false }
        }
    }
    Column {
        if (!importOnly) SettingsDestination("backup-history","Include history in exports","Optional listening history and playback positions.",checked=includeHistory,enabled=!busy) { includeHistory=!includeHistory }
        if (!importOnly) SettingsDestination("library-export","Export library","Portable Anthology Desktop-compatible JSON. Excludes media, pairing secrets and download folders.",enabled=!busy && owner.isNotBlank()) { try { export.launch("anthology-library.json") } catch (_: android.content.ActivityNotFoundException) { status="No document picker is installed on this device." } }
        SettingsDestination("library-import","Import library","Merge a portable backup. Existing data wins; imported edits may sync only under your existing sharing controls.",enabled=!busy && owner.isNotBlank()) { try { import.launch(arrayOf("application/json","text/plain","application/octet-stream")) } catch (_: android.content.ActivityNotFoundException) { status="No document picker is installed on this device." } }
        if(busy) Text("Working on library document…")
        if(status.isNotBlank()) RequestStatus(status)
    }
}
