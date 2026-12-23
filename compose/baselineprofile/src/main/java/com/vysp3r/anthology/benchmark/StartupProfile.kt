package com.vysp3r.anthology.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Capture the account-free device-library startup and tab navigation. */
@RunWith(AndroidJUnit4::class)
class StartupProfile {
    @get:Rule val profile = BaselineProfileRule()
    @Test fun localLibraryStartup() = profile.collect(
        packageName = "com.vysp3r.anthology",
        includeInStartupProfile = true,
    ) {
        pressHome()
        // API 36 can omit legacy gfxinfo completion records. UI readiness is checked below.
        device.executeShellCommand("am start -W -n com.vysp3r.anthology/.MainActivity")
        assertTrue(device.wait(Until.hasObject(By.text("No liked songs yet")), 60000))
        device.findObject(By.text("Videos"))?.click()
        device.waitForIdle()
        device.findObject(By.text("Music"))?.click()
        device.waitForIdle()
    }
}

/** Run on the same isolated image/device for each signed release; no gain inferred. */
@RunWith(AndroidJUnit4::class)
class StartupMeasurement {
    @get:Rule val benchmark = MacrobenchmarkRule()
    @Test fun coldStartup() = benchmark.measureRepeated(
        packageName = "com.vysp3r.anthology",
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.None(),
        startupMode = StartupMode.COLD,
        iterations = 5,
        setupBlock = { pressHome() },
    ) { startActivityAndWait() }
}
