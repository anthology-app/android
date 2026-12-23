package com.vysp3r.anthology

import android.app.ActivityManager
import android.content.Context

/** Process budgets depend on the device, never on the current window size. */
internal enum class MediaMemoryBudget(val artworkBytes: Long, val videoBytes: Int) {
    Constrained(2L shl 20, 8 shl 20),
    Standard(8L shl 20, 32 shl 20);

    companion object {
        fun select(lowRam: Boolean, heapMiB: Int, ramBytes: Long): MediaMemoryBudget =
            if (lowRam || heapMiB <= 128 || ramBytes in 1..(2L shl 30)) Constrained else Standard

        fun forDevice(context: Context): MediaMemoryBudget {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return Constrained
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            return select(manager.isLowRamDevice, manager.memoryClass, info.totalMem)
        }
    }
}
