package com.vysp3r.anthology.features.media

import org.junit.Assert.*
import org.junit.Test

class DiscoveryPolicyTest {
    @Test fun followedAndFavoriteSignalsImproveRankWithoutAnAccount() {
        val pool = listOf(DiscoveryCandidate("unrelated", setOf("other")),
            DiscoveryCandidate("favorite", setOf("artist"), liked = true),
            DiscoveryCandidate("followed", setOf("follow"), followed = true))
        assertEquals(listOf("followed", "favorite", "unrelated"), rankDiscovery(pool))
    }
    @Test fun recommendationsReserveDiscoveryAndAvoidRepeatedCreators() {
        val pool = (1..6).map { DiscoveryCandidate("favorite$it", setOf("same"), liked = true) } +
            listOf(DiscoveryCandidate("discovery", setOf("new")), DiscoveryCandidate("other", setOf("other"), saved = true))
        val ranked = rankDiscovery(pool, 6)
        assertEquals("other", ranked[1])
        assertEquals("discovery", ranked[2])
        assertEquals(ranked.size, ranked.toSet().size)
    }
    @Test fun replayAffinityIsCappedAndRecentListeningLeavesRoomForOtherItems() {
        val replay = DiscoveryCandidate("repeat", emptySet(), plays = 1_000_000)
        assertEquals(DiscoveryCandidate("repeat", emptySet(), plays = 5).score, replay.score, 0.0)
        assertEquals(replay.score, replay.copy(plays = Long.MAX_VALUE).score, 0.0)
        val recent = replay.copy(daysSincePlay = .1)
        assertTrue(recent.score < replay.score)
        assertTrue(replay.copy(affinity = 1000.0).score - replay.score <= 20)
    }
    @Test fun rankingIsBoundedDeterministicAndStableForTies() {
        assertEquals(listOf("a", "b"), rankDiscovery(listOf(DiscoveryCandidate("b", emptySet()), DiscoveryCandidate("a", emptySet()))))
        assertEquals(30, rankDiscovery((0..600).map { DiscoveryCandidate(it.toString(), emptySet()) }).size)
    }
}
