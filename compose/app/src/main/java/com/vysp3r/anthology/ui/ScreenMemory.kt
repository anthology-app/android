package com.vysp3r.anthology.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

/** Navigation-only memory. Owned by the current authenticated composition, never a Bundle or disk. */
class ScreenMemoryKey<T : Any>

class ScreenMemory {
    private val values = mutableMapOf<Any, Any>()
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> value(key: String, create: () -> T): T = values.getOrPut(key, create) as T
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> value(key: ScreenMemoryKey<T>, create: () -> T): T = values.getOrPut(key, create) as T
}

/** Identity keys bind a retained feature state to its type, without string-key collisions. */
@Composable
fun <T : Any> rememberScreenValue(key: ScreenMemoryKey<T>, create: () -> T): T {
    val memory = LocalScreenMemory.current
    return remember(memory, key) { memory?.value(key, create) ?: create() }
}
val LocalScreenMemory = staticCompositionLocalOf<ScreenMemory?> { null }

/** Only retain data/state objects here; never Activities, jobs, dialogs, credentials or callbacks. */
@Composable
fun <T : Any> rememberScreenValue(key: String, create: () -> T): T {
    val memory = LocalScreenMemory.current
    return remember(memory, key) { memory?.value(key, create) ?: create() }
}
