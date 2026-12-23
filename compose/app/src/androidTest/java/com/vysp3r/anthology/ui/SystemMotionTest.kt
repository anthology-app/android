package com.vysp3r.anthology.ui

import android.provider.Settings
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class SystemMotionTest {
    @get:Rule val compose = createComposeRule()
    @Test fun systemRemoveAnimationsUpdatesLocalMotionPolicyWithoutRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val resolver = instrumentation.targetContext.contentResolver
        val original = Settings.Global.getString(resolver, Settings.Global.ANIMATOR_DURATION_SCALE)?.toFloatOrNull()
        fun set(value: Float?) {
            val command = if (value == null) "settings delete global animator_duration_scale" else "settings put global animator_duration_scale $value"
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
        }
        val reduced = AtomicBoolean(false)
        try {
            set(1f)
            compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
                val current = LocalReducedMotion.current
                SideEffect { reduced.set(current) }
            } }
            compose.waitUntil(5000) { !reduced.get() }
            set(0f)
            compose.waitUntil(5000) { reduced.get() }
            set(1f)
            compose.waitUntil(5000) { !reduced.get() }
        } finally { set(original) }
    }
}
