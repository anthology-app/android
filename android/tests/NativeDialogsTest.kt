package com.vysp3r.anthology

import android.app.AlertDialog
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeDialogsTest {
    @Test fun dialogsInheritSecureHostBeforeShowing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch<MainActivity>(Intent(instrumentation.targetContext, MainActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                val secure = android.view.WindowManager.LayoutParams.FLAG_SECURE
                activity.window.addFlags(secure)
                val dialog = NativeDialogs.dialog(activity).setTitle("Private prompt").setPositiveButton("Done", null).create()
                assertTrue(dialog.window!!.attributes.flags and secure != 0)
                dialog.show()
                assertTrue(dialog.window!!.attributes.flags and secure != 0)
                dialog.dismiss()
            }
        }
    }

    @Test fun nativePaletteFollowsSystemAppearanceAndRejectsStaleMode() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val prior=NativeDialogs.appearance
        try {
            ActivityScenario.launch<MainActivity>(Intent(instrumentation.targetContext,MainActivity::class.java)).use { scenario ->
                for (colors in listOf(
                    NativeDialogs.Appearance(true,0xff101010.toInt(),0xfffafafa.toInt(),0xffb4ccff.toInt()),
                    NativeDialogs.Appearance(false,0xfffafafa.toInt(),0xff101010.toInt(),0xff245fa6.toInt())
                )) {
                    lateinit var dialog:AlertDialog
                    lateinit var expected:NativeDialogs.Appearance
                    scenario.onActivity { activity ->
                        NativeDialogs.appearance=colors
                        val dark = activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
                        expected = if(colors.dark == dark) colors else NativeDialogs.Appearance(dark,
                            activity.getColor(R.color.glasshaven_startup_background), activity.getColor(R.color.glasshaven_startup_text),
                            activity.getColor(R.color.glasshaven_browser_accent))
                        dialog=NativeDialogs.dialog(activity).setTitle("Appearance fixture").setMessage("Readable message").setPositiveButton("Done",null).create()
                        dialog.show()
                    }
                    instrumentation.waitForIdleSync()
                    scenario.onActivity {
                        assertEquals(expected.foreground,dialog.findViewById<android.widget.TextView>(android.R.id.message).currentTextColor)
                        assertEquals(expected.accent,dialog.getButton(AlertDialog.BUTTON_POSITIVE).currentTextColor)
                        val inset=dialog.window!!.decorView.background as android.graphics.drawable.InsetDrawable
                        val fill=inset.drawable as android.graphics.drawable.GradientDrawable
                        assertEquals(expected.background,fill.color!!.defaultColor)
                        dialog.dismiss()
                    }
                }
            }
        } finally { NativeDialogs.appearance=prior }
    }

    @Test fun stylingPreservesConsentAndCancellationHandlers() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            lateinit var dialog: AlertDialog
            var confirmed = false
            var cancelled = false
            scenario.onActivity { activity ->
                dialog = NativeDialogs.dialog(activity).setTitle("Consent")
                    .setMessage("A native consent prompt")
                    .setPositiveButton("Allow this operation", null)
                    .setNegativeButton("Cancel", null)
                    .setNeutralButton("Review Android permissions", null)
                    .setOnCancelListener { cancelled = true }.create()
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { confirmed = true }
                }
                dialog.show()
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertFalse(confirmed)
                val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                assertTrue(button.minimumHeight >= (48 * activity.resources.displayMetrics.density).toInt())
                assertTrue(dialog.window!!.attributes.width <= activity.resources.displayMetrics.widthPixels)
                for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
                    val action = dialog.getButton(which)
                    val bounds = android.graphics.Rect()
                    // On very short screens the action area scrolls; every action
                    // retains its touch size and can be brought into view.
                    action.requestRectangleOnScreen(android.graphics.Rect(0,0,action.width,action.height), true)
                    assertTrue(action.getGlobalVisibleRect(bounds))
                    assertTrue(action.height >= (48 * activity.resources.displayMetrics.density).toInt())
                }
                button.performClick()
                assertTrue(confirmed)
                assertTrue(dialog.isShowing) // Custom consent handlers retain control over dismissal.
                dialog.cancel()
                assertFalse(dialog.isShowing)
            }
            instrumentation.waitForIdleSync() // Android posts OnCancel through its Handler.
            scenario.onActivity { assertTrue(cancelled) }
        }
    }
}
