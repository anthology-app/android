package com.vysp3r.anthology

import android.provider.DocumentsProvider
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.database.MatrixCursor
import android.os.*
import java.io.File

/** Synthetic removable provider is packaged ONLY in the instrumentation APK. */
class TestDocumentsProvider:DocumentsProvider(){
    private var mode="ready"
    private fun directory()=File(context!!.filesDir,"synthetic-sd").apply{mkdirs()}
    override fun onCreate()=true
    override fun call(method:String,arg:String?,extras:Bundle?):Bundle? { if(method=="mode"){mode=arg ?: "ready";return Bundle()};return super.call(method,arg,extras) }
    private fun accessible(write:Boolean=false){if(mode=="removed")throw java.io.FileNotFoundException();if(mode=="revoked")throw SecurityException();if(write && mode in listOf("readonly","full"))throw java.io.FileNotFoundException()}
    override fun queryRoots(projection:Array<out String>?)=MatrixCursor(arrayOf(Root.COLUMN_ROOT_ID,Root.COLUMN_DOCUMENT_ID,Root.COLUMN_TITLE,Root.COLUMN_FLAGS)).apply { addRow(arrayOf("root","root","Synthetic SD",Root.FLAG_SUPPORTS_CREATE)) }
    override fun queryDocument(id:String,projection:Array<out String>?):android.database.Cursor {
        accessible();return MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,Document.COLUMN_FLAGS)).apply{addRow(arrayOf(id,id,if(id=="root")Document.MIME_TYPE_DIR else "application/octet-stream",Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_DIR_SUPPORTS_CREATE))}
    }
    override fun queryChildDocuments(parent:String,projection:Array<out String>?,sortOrder:String?)=MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME)).apply{accessible();directory().listFiles()?.forEach{addRow(arrayOf(it.name,it.name))}}
    override fun createDocument(parent:String,mime:String,name:String):String{accessible(true);require(parent=="root" && name.matches(Regex("[a-zA-Z0-9.-]+")));val file=File(directory(),name);check(file.createNewFile());return name}
    override fun isChildDocument(parentDocumentId:String,documentId:String)=parentDocumentId=="root" && !documentId.contains('/')
    override fun deleteDocument(id:String){accessible(true);require(id!="root" && !id.contains('/'));File(directory(),id).delete()}
    override fun openDocument(id:String,requestedMode:String,signal:CancellationSignal?):ParcelFileDescriptor{accessible(requestedMode.contains('w'));require(id!="root" && !id.contains('/'));return ParcelFileDescriptor.open(File(directory(),id),ParcelFileDescriptor.parseMode(requestedMode))}
}
