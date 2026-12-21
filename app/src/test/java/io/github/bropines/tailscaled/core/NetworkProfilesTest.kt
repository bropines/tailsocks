package io.github.bropines.tailscaled.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkProfilesTest {
    private val any = NetworkProfile("any")
    private val wifi = NetworkProfile("wifi", transport = ProfileTransport.WIFI)
    private val home = wifi.copy(id = "home", ssid = "Home", exits = listOf("A", "B", "C"))
    private val mobile = NetworkProfile("mobile", transport = ProfileTransport.MOBILE)
    private val ethernet = NetworkProfile("wired", transport = ProfileTransport.ETHERNET)
    private val rules = NetworkProfiles(true, entries = listOf(any, wifi, mobile, home, ethernet))
    private val link = NetworkLink(ProfileTransport.WIFI, "Home")
    private val policy = ProfileFailover()
    private val failure = ProfileFailover.FAILURE_GRACE_MS
    private val recovery = ProfileFailover.RETURN_GRACE_MS

    @Test fun handoverResetsPendingFailureAndReevaluatesThePreferredExit() {
        val cell = mobile.copy(exits = listOf("D", "B"))
        val config = NetworkProfiles(true, entries = listOf(home, cell))
        val active = requireNotNull(config.match(link))
        assertEquals(ProfileReason.WAIT_FAILURE, policy.evaluate(active, "A", setOf("B"), 0).reason)

        // NetworkProfileEngine resets the policy on each new network observation.
        policy.reset()
        val roaming = requireNotNull(config.match(NetworkLink(ProfileTransport.MOBILE)))
        assertEquals("D", policy.evaluate(roaming, "A", setOf("D", "B"), failure).targetId)
        assertEquals(ProfileReason.WAIT_FAILURE, policy.evaluate(roaming, "D", setOf("B"), failure + 1).reason)
        assertEquals("B", policy.evaluate(roaming, "D", setOf("B"), 2 * failure + 1).targetId)

        policy.reset()
        val back = requireNotNull(config.match(link))
        val online = setOf("A", "B", "D")
        val now = 3 * failure
        assertEquals(ProfileReason.WAIT_RETURN, policy.evaluate(back, "B", online, now).reason)
        assertNull(policy.evaluate(back, "B", online, now + recovery - 1).targetId)
        assertEquals("A", policy.evaluate(back, "B", online, now + recovery).targetId)
    }

    @Test fun defaultsAndMissingLinkCannotEnableAutomation() {
        assertFalse(NetworkProfiles().enabled)
        assertNull(rules.copy(enabled = false, pinned = home.id).match(link))
        assertNull(rules.match(null))
        assertNull(NetworkProfiles(enabled = true).match(link))
    }

    @Test fun specificityWinsThenListOrder() {
        val alternate = home.copy(id = "also-home")
        val ordered = rules.copy(entries = rules.entries + alternate)
        assertEquals(home, ordered.match(link))
        assertEquals(alternate, ordered.without(home.id).match(link))
        assertEquals(wifi, rules.match(link.copy(ssid = "home")))
        assertEquals(wifi, rules.match(link.copy(ssid = "Home ")))
        assertEquals(mobile, rules.match(NetworkLink(ProfileTransport.MOBILE, "Home")))
        assertEquals(ethernet, rules.match(NetworkLink(ProfileTransport.ETHERNET)))
        assertEquals(any, rules.without(mobile.id).match(NetworkLink(ProfileTransport.MOBILE)))
        assertEquals(any, rules.match(NetworkLink(ProfileTransport.ANY)))
    }

    @Test fun hiddenSsidCannotMatchNamedProfile() {
        val unknown = home.copy(ssid = "<unknown ssid>")
        val specific = rules.copy(entries = listOf(unknown, home))
        for (ssid in listOf(null, "", "<unknown ssid>")) {
            assertNull(specific.match(link.copy(ssid = ssid)))
            assertEquals(wifi, rules.match(link.copy(ssid = ssid)))
        }
    }

    @Test fun missingOrDeletedPinCannotFallThroughToAnotherRule() {
        val pinned = rules.copy(pinned = mobile.id)
        assertEquals(mobile, pinned.match(link))
        assertNull(rules.copy(pinned = "removed").match(link))
        assertTrue(pinned.without(home.id).enabled)
        val unpinned = pinned.without(mobile.id)
        assertFalse(unpinned.enabled)
        assertNull(unpinned.pinned)
        assertNull(unpinned.match(link))
        assertFalse(NetworkProfiles(true, entries = listOf(home)).without(home.id).enabled)
    }

    @Test fun serializationPreservesPinAndOrderedTrustedNodes() {
        val config = rules.copy(pinned = home.id, entries = listOf(home.copy(autoReturn = false), mobile))
        val encoded = AppJson.encodeToString(NetworkProfiles.serializer(), config)
        assertEquals(config, AppJson.decodeFromString(NetworkProfiles.serializer(), encoded))
        assertEquals(NetworkProfiles(), AppJson.decodeFromString(NetworkProfiles.serializer(), "{}"))
    }

    @Test fun firstEligibleExitInProfileOrderWinsRegardlessOfPeerOrder() {
        val available = setOf("unlisted", "C", "B")
        for (current in listOf(null, "", "unlisted")) {
            assertEquals(ProfileDecision(ProfileReason.SELECT, "B"), policy.evaluate(home, current, available, 0))
        }
    }

    @Test fun neverProposesDirectModeOrAnUnlistedBackup() {
        for (online in listOf(emptySet(), setOf("", " ", "unlisted"))) {
            val invalid = home.copy(exits = listOf("", " ", "A"))
            assertEquals(ProfileDecision(ProfileReason.NO_CANDIDATE), policy.evaluate(invalid, "A", online, 0))
            assertEquals(ProfileDecision(ProfileReason.NO_CANDIDATE), policy.evaluate(invalid, "A", online, failure))
        }
    }

    @Test fun waitForConfirmedFailureAndUseAnExitOnlineAtDecisionTime() {
        assertEquals(ProfileDecision(ProfileReason.WAIT_FAILURE, retryInMs = failure),
            policy.evaluate(home, "A", setOf("B", "C"), 0))
        assertEquals(ProfileDecision(ProfileReason.WAIT_FAILURE, retryInMs = 1),
            policy.evaluate(home, "A", setOf("B"), failure - 1))
        assertEquals(ProfileDecision(ProfileReason.FAILOVER, "C"), policy.evaluate(home, "A", setOf("C"), failure))
    }

    @Test fun healthySampleAndLossOfCandidatesEachCancelFailureTiming() {
        val backup = setOf("B")
        policy.evaluate(home, "A", backup, 0)
        assertEquals(ProfileDecision(ProfileReason.STAY), policy.evaluate(home, "A", setOf("A"), 1))
        assertEquals(failure, policy.evaluate(home, "A", backup, failure).retryInMs)
        assertEquals(ProfileReason.NO_CANDIDATE, policy.evaluate(home, "A", emptySet(), failure + 1).reason)
        assertEquals(failure, policy.evaluate(home, "A", backup, 2 * failure).retryInMs)
    }

    @Test fun requireSustainedRecoveryOfTheSamePreferredExit() {
        val all = setOf("A", "B", "C")
        assertTrue(recovery > failure)
        assertEquals(ProfileDecision(ProfileReason.WAIT_RETURN, retryInMs = recovery),
            policy.evaluate(home, "C", setOf("B", "C"), 0))
        assertEquals(recovery, policy.evaluate(home, "C", all, recovery).retryInMs)
        assertEquals(1L, policy.evaluate(home, "C", all, 2 * recovery - 1).retryInMs)
        assertEquals(ProfileDecision(ProfileReason.RETURN, "A"), policy.evaluate(home, "C", all, 2 * recovery))
    }

    @Test fun timerIsNotSharedBetweenFailoverAndRecovery() {
        val all = setOf("A", "B")
        policy.evaluate(home, "B", all, 0)
        assertEquals(failure, policy.evaluate(home, "B", setOf("A"), recovery).retryInMs)
        assertEquals(recovery, policy.evaluate(home, "B", all, recovery + failure).retryInMs)
    }

    @Test fun disablingReturnStillAllowsEmergencyFailover() {
        val rule = home.copy(autoReturn = false)
        val available = setOf("A")
        assertEquals(ProfileReason.STAY, policy.evaluate(rule, "B", available + "B", 0).reason)
        assertEquals(failure, policy.evaluate(rule, "B", available, 1).retryInMs)
        assertEquals(ProfileDecision(ProfileReason.FAILOVER, "A"), policy.evaluate(rule, "B", available, 1 + failure))
    }

    @Test fun resetOrChangedInputStartsFreshGrace() {
        val backup = setOf("C")
        val modified = home.copy(exits = listOf("A", "C", "B"))
        policy.evaluate(home, "A", backup, 0)
        policy.reset()
        assertEquals(failure, policy.evaluate(home, "A", backup, failure).retryInMs)
        assertEquals(failure, policy.evaluate(modified, "A", backup, 2 * failure).retryInMs)
        assertEquals(failure, policy.evaluate(modified, "B", backup, 3 * failure).retryInMs)
        assertEquals(failure, policy.evaluate(modified, "B", backup, 0).retryInMs)
    }
}
