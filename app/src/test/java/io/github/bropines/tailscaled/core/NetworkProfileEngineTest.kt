package io.github.bropines.tailscaled.core

import io.github.bropines.tailscaled.models.PeerData
import io.github.bropines.tailscaled.models.StatusResponse
import org.junit.Assert.*
import org.junit.Test

class NetworkProfileEngineTest {
    private val online = PeerData(id = "primary", online = true, exitNodeOption = true, tailscaleIPs = listOf("100.64.0.2"))
    private val peer = online.copy(id = "backup", tailscaleIPs = listOf("100.64.0.3"))
    private val profile = NetworkProfile(id = "profile", exits = listOf("primary", "backup"))
    private val backup = mapOf("backup" to "100.64.0.3")
    private val both = backup + ("primary" to "100.64.0.2")

    @Test fun noDecisionsFromStaleOrPartialNetmaps() {
        val status = StatusResponse(self = PeerData(online = true), peers = mapOf("key" to online))
        assertNull(reachableProfileExits(null))
        assertNull(reachableProfileExits(status.copy(self = null)))
        assertNull(reachableProfileExits(status.copy(self = PeerData(online = false))))
        assertNull(reachableProfileExits(status.copy(peers = emptyMap())))
    }

    @Test fun onlyOnlineAdvertisedExitsWithAStableIdAndAnAddressAreCandidates() {
        val peers = listOf(
            peer, online.copy(online = false), online.copy(exitNodeOption = false),
            online.copy(id = null), online.copy(tailscaleIPs = listOf("")),
        ).mapIndexed { i, p -> "key$i" to p }.toMap()
        assertEquals(backup, reachableProfileExits(StatusResponse(self = PeerData(online = true), peers = peers)))
    }

    @Test fun pingMustComeFromTheProposedExit() {
        val ip = "100.64.0.2"
        fun confirmed(raw: String) = profilePingConfirmed(ip, raw)
        assertTrue(confirmed("""{"IP":"$ip","NodeIP":"$ip","Err":"","LatencySeconds":0.001}"""))
        assertFalse(confirmed("""{"NodeIP":"100.64.0.3","LatencySeconds":1}"""))
        assertFalse(confirmed("""{"NodeIP":"$ip","Err":"timeout","LatencySeconds":1}"""))
        assertFalse(confirmed("""{"NodeIP":"$ip","LatencySeconds":0}"""))
        assertFalse(confirmed("""{"Error":"timeout"}"""))
        assertFalse(confirmed("not a reply"))
    }

    @Test fun failoverIsCancelledWhenPrimaryRecoversOrBackupChangesWhileProbing() {
        fun valid(fresh: Map<String, String>?) = profileSwitchStillValid(
            profile, ProfileReason.FAILOVER, "primary", "backup", "100.64.0.3", emptySet(), fresh,
        )
        assertTrue(valid(backup))
        assertFalse(valid(null))
        assertFalse(valid(both))
        assertFalse(valid(mapOf("backup" to "100.64.0.6")))
    }

    @Test fun noReturnIfBackupFailedWhileProbingOrPrimaryIsCoolingDown() {
        fun valid(fresh: Map<String, String>, blocked: Set<String> = emptySet()) = profileSwitchStillValid(
            profile, ProfileReason.RETURN, "backup", "primary", "100.64.0.2", blocked, fresh,
        )
        assertTrue(valid(both))
        assertFalse(valid(both, setOf("primary")))
        assertFalse(valid(both - "backup"))
    }

    @Test fun initialSelectionFollowsPriorityAndHonoursCooldown() {
        fun valid(blocked: Set<String>) = profileSwitchStillValid(
            profile, ProfileReason.SELECT, "", "backup", "100.64.0.3", blocked, both,
        )
        assertFalse(valid(emptySet()))
        assertTrue(valid(setOf("primary")))
        assertFalse(valid(setOf("primary", "backup")))
    }

    @Test fun slowFailuresCannotStarveTheLastWorkingBackup() {
        val attempts = ProfileAttemptRound()
        val policy = ProfileFailover()
        val rule = NetworkProfile("travel", exits = listOf("X", "A", "B", "C"))
        val available = setOf("A", "B", "C")
        fun decision(at: Long): ProfileDecision {
            val blocked = attempts.blocked(rule, "X", available, at)
            return policy.evaluate(rule, "X", available - blocked, at)
        }
        assertEquals(ProfileReason.WAIT_FAILURE, decision(0).reason)
        assertEquals(ProfileDecision(ProfileReason.FAILOVER, "A"), decision(30_000))
        attempts.tried("A", 60_000)
        assertEquals(ProfileDecision(ProfileReason.FAILOVER, "B"), decision(75_000))
        attempts.tried("B", 105_000)
        // A's individual cooldown has ended. C must still get its turn.
        assertEquals(ProfileDecision(ProfileReason.FAILOVER, "C"), decision(120_000))
        attempts.tried("C", 150_000)
        assertEquals(ProfileReason.NO_CANDIDATE, decision(165_000).reason)
        assertEquals(ProfileReason.WAIT_FAILURE, decision(210_000).reason)
        assertEquals(ProfileDecision(ProfileReason.FAILOVER, "A"), decision(240_000))
    }

    @Test fun successfulSwitchOrPrimaryRecoveryEndsTheRound() {
        val attempts = ProfileAttemptRound()
        attempts.blocked(profile, "primary", backup.keys, 0)
        attempts.tried("backup", 1)
        assertEquals(setOf("backup"), attempts.blocked(profile, "primary", backup.keys, 2))
        assertTrue(attempts.blocked(profile, "primary", both.keys, 3).isEmpty())
        attempts.tried("backup", 4)
        assertTrue(attempts.blocked(profile, "backup", both.keys, 5).isEmpty())
    }

    @Test fun lowerPriorityNodesDoNotPreventRetryingThePrimary() {
        val attempts = ProfileAttemptRound()
        val rule = profile.copy(exits = listOf("primary", "backup", "third"))
        val all = both.keys + "third"
        attempts.blocked(rule, "backup", all, 0)
        attempts.tried("primary", 1)
        assertEquals(setOf("primary"), attempts.blocked(rule, "backup", all, 10_000))
        assertTrue(attempts.blocked(rule, "backup", all, 60_001).isEmpty())
    }

    @Test fun guardRejectsStalePauseAndRestoreAfterUserChanges() {
        fun allowed(
            selected: String, paused: String, restore: Boolean, active: String = "alice",
            profiles: Boolean = false, autoDirect: Boolean = true, manual: Boolean = false,
        ) = ExitNodeGuard.canChangePause("alice", active, "X", selected, paused, restore, manual, profiles, autoDirect)
        assertTrue(allowed("X", "", false))
        assertFalse(allowed("Y", "", false))
        assertFalse(allowed("X", "Y", false))
        assertFalse(allowed("X", "", false, active = "bob"))
        assertFalse(allowed("X", "", false, profiles = true))
        assertFalse(allowed("X", "", false, autoDirect = false))
        assertTrue(allowed("X", "", false, autoDirect = false, manual = true))
        assertTrue(allowed("", "X", true))
        assertFalse(allowed("Y", "X", true))
        assertFalse(allowed("", "", true))
        assertFalse(allowed("", "X", true, active = "bob"))
        assertFalse(allowed("", "X", true, profiles = true))
    }

    @Test fun refusedPauseLeavesTheNextGuardCheckWatchingTheOriginalExit() {
        var selected = "X"
        var paused = ""
        val result = ExitNodeApply.patchPause({ true }, { "rejected" }) {
            paused = selected
            selected = ""
        }
        assertEquals(ExitNodeApply.Result.Refused("rejected", saved = false), result)
        assertEquals(ExitNodeGuard.Step.WARN, ExitNodeGuard.step(selected, paused, false, ExitNodeGuard.OFFLINE_GRACE_MS))
    }

    @Test fun pauseOnlyCommitsAfterSuccessfulPatchWithCurrentSelection() {
        var valid = false
        var committed = false
        val commit = { committed = true }
        assertNull(ExitNodeApply.patchPause({ valid }, { error("Stale before PATCH") }, commit))
        valid = true
        assertNull(ExitNodeApply.patchPause({ valid }, { valid = false; null }, commit))
        assertFalse(committed)
        assertEquals(ExitNodeApply.Result.Applied, ExitNodeApply.patchPause({ true }, { null }, commit))
        assertTrue(committed)
    }
}
