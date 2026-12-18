package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.core.CardState
import io.github.bropines.tailscaled.core.LoginProblem
import io.github.bropines.tailscaled.core.liveStatusOf
import io.github.bropines.tailscaled.core.loginProblem
import io.github.bropines.tailscaled.models.HealthWarning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignInTest {
    @Test
    fun theLinkIsShownWithoutItsScheme() {
        assertEquals("login.tailscale.com/a/1a2b3c4d5e6f7", signInLinkText("https://login.tailscale.com/a/1a2b3c4d5e6f7"))
        // A server of one's own, as Headscale prints it — plain http on a home network included.
        assertEquals(
            "hs.example.net/register/hskey-authreq-AbCd",
            signInLinkText("https://hs.example.net/register/hskey-authreq-AbCd")
        )
        assertEquals("192.168.1.5:8080/register/x", signInLinkText("http://192.168.1.5:8080/register/x"))
        // Nothing to cut: shown as it came.
        assertEquals("login.tailscale.com/a/1", signInLinkText("login.tailscale.com/a/1"))
    }

    @Test
    fun theServerIsTheLinksHost() {
        assertEquals("login.tailscale.com", signInServer("https://login.tailscale.com/a/1a2b3c4d5e6f7"))
        assertEquals("hs.example.net", signInServer("https://hs.example.net:8443/register/hskey-authreq-AbCd"))
        assertEquals("192.168.1.5", signInServer("http://192.168.1.5:8080/register/x"))
    }

    private fun warning(text: String, code: String = "login-state") = HealthWarning(code = code, text = text)

    @Test
    fun registrationFailuresAreNotKeyRefusals() {
        val prefix = "You are logged out. The last login error was: "
        for ((message, cause) in listOf(
            "register request: http 401: Unauthorized" to LoginProblem.HTTP_401,
            "register request: http 401: key expired" to LoginProblem.HTTP_401,
            "register request: http 503: upstream timeout" to LoginProblem.UNKNOWN,
            "register request: context deadline exceeded" to LoginProblem.NETWORK,
            "dial tcp: lookup server: no such host" to LoginProblem.NETWORK,
            "dial tcp: connection refused" to LoginProblem.NETWORK,
            "unexpected reply with 401" to LoginProblem.UNKNOWN,
        )) {
            val w = warning(prefix + message)
            assertEquals(cause, w.loginProblem())
            assertNull(keyRefusal(listOf(w), hasKey = true))
            if (cause != LoginProblem.UNKNOWN)
                assertEquals(CardState.DEGRADED, liveStatusOf("NeedsLogin", listOf(w), 0, false).state)
        }
        assertNull(keyRefusal(listOf(warning(prefix + "key expired", "other")), hasKey = true))
        assertEquals(CardState.NEEDS_LOGIN, liveStatusOf("NeedsLogin", emptyList(), 0, false).state)
    }

    /** The daemon's own words, as `tailscale status` printed them for a key the server refused. */
    @Test
    fun aRefusedKeyIsReadFromTheDaemonsLoggedOutWarning() {
        val refused = keyRefusal(
            listOf(warning("You are logged out. The last login error was: invalid pre auth key")),
            hasKey = true
        )
        assertEquals(KeyRefusal("invalid pre auth key"), refused)
    }

    @Test
    fun onlyTheFirstLineOfTheReasonIsKeptAndItsFullStop() {
        val refused = keyRefusal(listOf(warning("You are logged out. The last login error was: key expired.\nLog in again.")), hasKey = true)
        assertEquals("key expired", refused?.reason)
    }

    @Test
    fun aSignInThatWasNeverTriedWithAKeyHasNoRefusal() {
        assertNull(keyRefusal(listOf(warning("You are logged out. The last login error was: invalid pre auth key")), hasKey = false))
    }

    @Test
    fun withoutAnErrorFromTheDaemonThereIsNothingToSay() {
        assertNull(keyRefusal(emptyList(), hasKey = true))
        assertNull(keyRefusal(listOf(warning("You are logged out. Log in again.")), hasKey = true))
        assertNull(keyRefusal(listOf(warning("Tailscale could not connect to the relay", code = "no-derp-home")), hasKey = true))
    }

    @Test
    fun aLinkThatNamesNoServerHasNone() {
        assertNull(signInServer(null))
        assertNull(signInServer(""))
        assertNull(signInServer("not a link"))
        assertNull(signInServer("login.tailscale.com/a/1"))
    }
}
