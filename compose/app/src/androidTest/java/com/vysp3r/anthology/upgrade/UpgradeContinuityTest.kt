package com.vysp3r.anthology.upgrade

import android.content.Context
import android.os.Build
import android.util.Base64
import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Invoked only on an isolated emulator before/after a real signed in-place update. */
class UpgradeContinuityTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    private val args get()=InstrumentationRegistry.getArguments()
    private val names get()=JSONObject(String(Base64.decode(args.getString("upgrade_map"),Base64.DEFAULT)))
    private val profile="upgrade-fixture"
    private val device="upgrade-device"
    private fun enabled(mode:String) {
        assumeTrue(args.getString("upgrade_fixture")==mode)
        check(Build.HARDWARE in setOf("ranchu","goldfish")) {"Synthetic upgrade seeding is emulator-only"}
    }
    private fun call(type:String,method:String,receiver:Any?=null,vararg values:Any):Any? {
        val spec=names.getJSONObject(type)
        val klass=Class.forName(spec.getString("class"))
        val symbols=spec.getJSONArray(method).let {rows->(0 until rows.length()).map {rows.getString(it)}}
        // R8 may reorder distinct parameter types; verify the mapped symbol and
        // resolve its actual signature instead of assuming debug argument order.
        val choices=klass.declaredMethods.mapNotNull { candidate ->
            if(candidate.name !in symbols || candidate.parameterTypes.size!=values.size) return@mapNotNull null
            val unused=values.toMutableList()
            val ordered=mutableListOf<Any>()
            for(required in candidate.parameterTypes) {
                val matching=unused.withIndex().filter { required.isAssignableFrom(it.value.javaClass) }
                if(matching.size!=1) return@mapNotNull null
                ordered+=unused.removeAt(matching.single().index)
            }
            candidate to ordered.toTypedArray()
        }
        check(choices.size==1){"Fixture method signature is not uniquely retained: $type.$method"}
        val (member,ordered)=choices.single()
        member.isAccessible=true
        val instance=if(Modifier.isStatic(member.modifiers))null else receiver ?: klass.declaredFields.single {it.type==klass&&Modifier.isStatic(it.modifiers)}.apply{isAccessible=true}.get(null)
        return member.invoke(instance,*ordered)
    }
    private fun store():Any=Class.forName(names.getJSONObject("ManagedMediaStore").getString("class")).getDeclaredConstructor(Context::class.java).apply{isAccessible=true}.newInstance(context)
    private fun media(id:String)=JSONObject().put("profileId",profile).put("deviceId",device)
        .put("key","$profile|$device|$id|140|revision")
        .put("manifest",JSONObject().put("mediaId",id).put("formatId","140").put("revision","revision")
            .put("kind","audio").put("mimeType","audio/mp4").put("expectedBytes",8).put("chunkSize",4)
            .put("expectedSha256","").put("chunkHashes",JSONArray()).put("metadata",JSONObject().put("title","Synthetic upgrade download")))
    private fun part(store:Any,row:JSONObject,index:Int,bytes:ByteArray)=call("ManagedMediaStore","operation",store,"putPart",JSONObject(row.toString()).put("index",index).put("offset",0).put("last",true).put("data",Base64.encodeToString(bytes,Base64.NO_WRAP)))
    private fun assertBrowserRole(expected: Boolean) {
        if (args.getString("browser_retirement") != "1") return
        require(Build.VERSION.SDK_INT >= 29)
        val manager = context.getSystemService(android.app.role.RoleManager::class.java)
        val deadline = android.os.SystemClock.elapsedRealtime() + 5000
        while (manager.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER) != expected &&
            android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
        assertEquals("Android browser role after package replacement", expected,
            manager.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER))
    }
    @Test fun seedLegacyState() {
        enabled("seed")
        assertBrowserRole(true)
        // An enabled old installation must not retain tunnel-control authority after upgrading.
        context.getSharedPreferences("glasshaven-vpn", 0).edit().putBoolean("enabled", true)
            .putString("tunnel", "Synthetic upgrade tunnel").commit()
        call("NativeSecurity","saveGrant",null,context,JSONObject().put("profileId",profile).put("musicOwner",profile).put("videoOwner",profile).put("expiresAt",System.currentTimeMillis()+86400000))
        call("OfflineUnlock","remember",null,context,JSONObject().put("profileId",profile).put("key",Base64.encodeToString(ByteArray(32){7},Base64.NO_WRAP)).put("pinSalt",Base64.encodeToString(ByteArray(16){3},Base64.NO_WRAP)))
        val encrypted=call("NativeSecurity","encrypt",null,"synthetic protected bytes".toByteArray(),"upgrade-fixture") as ByteArray
        File(context.filesDir,"upgrade-keystore.bin").writeBytes(encrypted)
        context.getSharedPreferences("web-browser",0).edit().putBoolean("restore-tabs",false).putInt("history-days",7).putString("bookmarks","[\"https://example.invalid/upgrade\"]").commit()
        val store=store()
        val complete=media("ABCDEFGHIJK");call("ManagedMediaStore","operation",store,"begin",complete)
        part(store,complete,0,byteArrayOf(1,2,3,4));part(store,complete,1,byteArrayOf(5,6,7,8));call("ManagedMediaStore","operation",store,"complete",complete)
        val partial=media("ZYXWVUTSRQP");call("ManagedMediaStore","operation",store,"begin",partial);part(store,partial,0,byteArrayOf(1,2,3,4))
        val paused=JSONObject().put("url","https://example.invalid/upgrade").put("agent","fixture").put("destination","content://fixture/download").put("state","paused").put("created",System.currentTimeMillis()).toString().toByteArray()
        File(context.filesDir,"web-download.task").writeBytes(call("NativeSecurity","encrypt",null,paused,"web-download-v1") as ByteArray)
        File(context.filesDir,"web-download.part").writeBytes(byteArrayOf(8,9,10))
        val ready=CountDownLatch(1)
        instrumentation.runOnMainSync {
            CookieManager.getInstance().setCookie("https://home.vysp3r.com","upgrade_fixture=retained; Domain=.vysp3r.com; Path=/; Secure; HttpOnly; Max-Age=86400") {ok->assertTrue(ok);CookieManager.getInstance().flush();ready.countDown()}
        }
        assertTrue(ready.await(10,TimeUnit.SECONDS))
        assertTrue(File(context.filesDir,"managed-media.sqlite").exists())
    }
    @Test fun verifyRetainedState() {
        enabled("verify")
        assertBrowserRole(false)
        assertTrue(context.getSharedPreferences("glasshaven-vpn", 0).getBoolean("enabled", false))
        val installed = context.packageManager.getPackageInfo(context.packageName,
            android.content.pm.PackageManager.GET_ACTIVITIES or android.content.pm.PackageManager.GET_SERVICES or
                android.content.pm.PackageManager.GET_RECEIVERS or android.content.pm.PackageManager.GET_PERMISSIONS)
        assertFalse((installed.activities.orEmpty().map { it.name } + installed.services.orEmpty().map { it.name } +
            installed.receivers.orEmpty().map { it.name }).any { it.startsWith("com.vysp3r.anthology.homeguard.") })
        assertFalse(installed.services.orEmpty().any { it.name.endsWith("PasswordAutofillService") })
        assertFalse(installed.requestedPermissions.orEmpty().contains("com.wireguard.android.permission.CONTROL_TUNNELS"))
        assertFalse(installed.requestedPermissions.orEmpty().contains("android.permission.ACCESS_BACKGROUND_LOCATION"))
        val local=call("NativeSecurity","localOwner",null,context) as JSONObject
        assertEquals(profile,local.getString("profileId"))
        val unlocked=call("OfflineUnlock","restore",null,context) as JSONObject
        assertEquals(Base64.encodeToString(ByteArray(32){7},Base64.NO_WRAP),unlocked.getString("key"))
        assertEquals("synthetic protected bytes",String(call("NativeSecurity","decrypt",null,File(context.filesDir,"upgrade-keystore.bin").readBytes(),"upgrade-fixture") as ByteArray))
        val prefs=context.getSharedPreferences("web-browser",0)
        assertFalse(prefs.getBoolean("restore-tabs",true));assertEquals(7,prefs.getInt("history-days",0));assertTrue(prefs.getString("bookmarks","")!!.contains("example.invalid/upgrade"))
        val store=store();val complete=media("ABCDEFGHIJK")
        assertEquals(true,call("ManagedMediaStore","operation",store,"verify",complete))
        assertEquals(Base64.encodeToString(byteArrayOf(1,2,3,4),Base64.NO_WRAP),call("ManagedMediaStore","operation",store,"readPart",JSONObject(complete.toString()).put("index",0).put("offset",0)))
        val partial=media("ZYXWVUTSRQP")
        assertEquals("[1]",call("ManagedMediaStore","operation",store,"missingChunks",partial).toString())
        assertEquals("paused",JSONObject(String(call("NativeSecurity","decrypt",null,File(context.filesDir,"web-download.task").readBytes(),"web-download-v1") as ByteArray)).getString("state"))
        assertArrayEquals(byteArrayOf(8,9,10),File(context.filesDir,"web-download.part").readBytes())
        assertTrue(CookieManager.getInstance().getCookie("https://dav.vysp3r.com")?.contains("upgrade_fixture=retained")==true)
    }
}
