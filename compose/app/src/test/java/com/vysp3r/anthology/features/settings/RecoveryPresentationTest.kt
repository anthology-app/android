package com.vysp3r.anthology.features.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryPresentationTest {
    @Test fun partialManifestNeverImpliesAnActiveDownload() {
        assertEquals("Ready offline",downloadState(true,listOf("paused")))
        assertEquals("Incomplete",downloadState(false,emptyList()))
        assertEquals("Incomplete",downloadState(false,listOf("complete","unavailable")))
        assertEquals("Queued",downloadState(false,listOf("complete","queued")))
        assertEquals("Downloading",downloadState(false,listOf("queued","downloading")))
        assertEquals("Paused",downloadState(false,listOf("complete","cancelled")))
        assertEquals("Paused",downloadState(false,listOf("paused","complete")))
        assertEquals("Failed",downloadState(false,listOf("failed","complete")))
        assertEquals("Retry when connected",downloadState(false,listOf("complete","suspended")))
    }
    @Test fun interruptedWritesHaveAppAndActionNamesWithoutInternalRoutes() {
        assertEquals("Mail · Send message",operationTitle("mail","send"))
        assertEquals("Contacts · Import contacts",operationTitle("contacts","import"))
        assertEquals("Videos · Create playlist",operationTitle("video","create-playlist"))
        assertEquals("the affected app · Interrupted change",operationTitle("unknown/internal","opaque-action"))
    }
}
