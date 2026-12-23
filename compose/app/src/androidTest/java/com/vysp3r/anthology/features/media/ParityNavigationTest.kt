package com.vysp3r.anthology.features.media

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.vysp3r.anthology.PublicLinks
import com.vysp3r.anthology.features.sharing.ShareDestination
import com.vysp3r.anthology.features.sharing.SharedEntry
import com.vysp3r.anthology.ui.AppLayout
import com.vysp3r.anthology.ui.AnthologyTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ParityNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun discoveryCardsAndActionsAreReachableOnPhoneTabletAndTv() {
        val layout = mutableStateOf(AppLayout.Phone)
        var opened = 0; var actions = 0
        val item = MediaDocuments.entry(JSONObject().put("id", "abcdefghijk").put("title", "Synthetic favorite").put("artist", "Synthetic artist").put("type", "song"))!!
        compose.setContent {
            val width = when (layout.value) { AppLayout.Phone -> 400f; AppLayout.Tablet -> 840f; else -> 960f }
            val pixels = LocalConfiguration.current.screenWidthDp * LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(pixels / width)) {
                AnthologyTheme(layout = layout.value) { Box(Modifier.size(width.dp, 600.dp)) {
                    DiscoveryShelves(listOf(DiscoveryShelf("quick", "Quick picks", listOf(item))), { opened++ }, { actions++ }) { _, modifier -> Surface(modifier) {} }
                } }
            }
        }
        listOf(AppLayout.Phone, AppLayout.Tablet, AppLayout.Tv).forEach { current ->
            compose.runOnIdle { layout.value = current }
            compose.onNodeWithText("Quick picks").assertIsDisplayed()
            compose.onNodeWithText("Synthetic favorite").assertIsDisplayed().performClick()
            val menu = compose.onNodeWithContentDescription("Actions for Synthetic favorite")
            menu.assertIsDisplayed().assertHasClickAction()
            if (current == AppLayout.Tv) {
                menu.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                menu.performKeyInput { pressKey(Key.DirectionCenter) }
            } else menu.performClick()
        }
        compose.runOnIdle { assertEquals(3, opened); assertEquals(3, actions) }
    }
    @Test fun incomingCollectionsAliasesAndTimestampsRemainExplicitDestinations() {
        val layout = mutableStateOf(AppLayout.Phone)
        val text = mutableStateOf("https://www.youtube.com/playlist?list=PLsynthetic&si=tracking")
        var opened: Triple<String, String?, JSONObject?>? = null
        compose.setContent {
            val width = when (layout.value) { AppLayout.Phone -> 400f; AppLayout.Tablet -> 840f; else -> 960f }
            val pixels = LocalConfiguration.current.screenWidthDp * LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(pixels / width)) {
                AnthologyTheme(layout = layout.value) { Box(Modifier.size(width.dp, 600.dp)) {
                    ShareDestination(SharedEntry(text.value, "fixture"), "Synthetic", false, {}, { mode, id, payload -> opened = Triple(mode, id, payload) })
                } }
            }
        }
        listOf(AppLayout.Phone, AppLayout.Tablet, AppLayout.Tv).forEach { current ->
            compose.runOnIdle { layout.value = current; opened = null }
            val button = compose.onNodeWithText("Open in Videos").assertIsDisplayed()
            if (current == AppLayout.Tv) {
                button.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                button.performKeyInput { pressKey(Key.DirectionCenter) }
            } else button.performClick()
            compose.runOnIdle {
                val target = PublicLinks.parse(requireNotNull(opened?.third?.getString("publicLink")))
                assertEquals("playlist", target.kind); assertEquals("PLsynthetic", target.id)
                assertNull(opened?.second)
            }
        }
        compose.runOnIdle { text.value = "https://music.youtube.com/browse/MPREsynthetic" }
        compose.onNodeWithText("Open in Videos").assertDoesNotExist()
        compose.onNodeWithText("Open in Music").assertIsDisplayed()
        compose.runOnIdle { text.value = "https://youtu.be/abcdefghijk?t=1m23s&si=tracking" }
        compose.onNodeWithText("Open in Videos").performClick()
        compose.runOnIdle {
            assertEquals(83L, PublicLinks.parse(requireNotNull(opened?.third?.getString("publicLink"))).startSeconds)
        }
    }
    @Test fun androidViewAndShareIntentsNormalizeWithoutRetainingTracking() {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/@synthetic/playlists?si=tracking"))
        val target = PublicLinks.parse(requireNotNull(SharedEntry.from(view, "fixture")).text)
        assertEquals("@synthetic", target.id); assertTrue(target.needsResolution)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Synthetic title\nhttps://youtu.be/abcdefghijk?t=12&si=tracking")
        val entry = requireNotNull(SharedEntry.from(send, "fixture"))
        assertFalse(entry.text.contains("tracking")); assertFalse(entry.text.contains("Synthetic"))
        assertEquals(12L, PublicLinks.parse(entry.text).startSeconds)
        assertThrows(IllegalArgumentException::class.java) { SharedEntry.from(Intent(Intent.ACTION_VIEW, Uri.parse("file:///private/library")), "fixture") }
        assertThrows(IllegalArgumentException::class.java) { SharedEntry.from(Intent(Intent.ACTION_VIEW, Uri.parse("https://youtube.com/shorts/abcdefghijk")), "fixture") }
    }
}
