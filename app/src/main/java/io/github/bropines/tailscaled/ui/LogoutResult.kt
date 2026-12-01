package io.github.bropines.tailscaled.ui

/** What the bridge's `Logout` (appctr/logout.go) answered. */
internal sealed interface LogoutResult {
    data object Done : LogoutResult

    /** This device is signed out; the server has not confirmed it and may still list the device. */
    data object Unconfirmed : LogoutResult

    /** The session is still there. */
    data class Failed(val reason: String) : LogoutResult

    companion object {
        fun of(answer: String): LogoutResult = when {
            answer == "OK" -> Done
            answer.startsWith("Unconfirmed: ") -> Unconfirmed
            else -> Failed(answer.removePrefix("Error: ").trim())
        }
    }
}
