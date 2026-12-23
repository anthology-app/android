package com.vysp3r.anthology

import org.junit.Assert.*
import org.junit.Test

class PublicBrowsePolicyTest {
    @Test fun unknownMetadataStaysPlayableButKnownRestrictionsDoNot() {
        assertTrue(PublicBrowsePolicy.available("UNKNOWN"))
        assertTrue(PublicBrowsePolicy.available("AVAILABLE"))
        for(value in listOf("MEMBERSHIP","PAID","UPCOMING")) assertFalse(PublicBrowsePolicy.available(value))
    }
}
