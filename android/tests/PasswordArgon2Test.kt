package com.vysp3r.anthology
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PasswordArgon2Test {
    @Test fun nativeVectorsAndBounds() {
        assertTrue(PasswordArgon2.available())
        fun derive(memory:Int=65536,iterations:Int=119,lanes:Int=32,type:Int=0,key:ByteArray=ByteArray(32){7}) = PasswordArgon2Engine.deriveNative(key,ByteArray(32){11},memory,iterations,lanes,type)
            assertEquals("c42713cd0b2afdb34bb040c7099bf1260d66d660f4cb69c67fe3d799e241bc2d",derive(type=0)!!.joinToString("") { "%02x".format(it.toInt() and 255) })
            assertEquals("13daa99048dcca30fc1a3d2b190532175b9f3d9f77cee197157973bde88ffe91",derive(type=2)!!.joinToString("") { "%02x".format(it.toInt() and 255) })
            assertNull(derive(memory=262145));assertNull(derive(iterations=257));assertNull(derive(lanes=65));assertNull(derive(type=1));assertNull(derive(key=ByteArray(31)))
    }
}
