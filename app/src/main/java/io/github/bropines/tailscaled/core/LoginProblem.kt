package io.github.bropines.tailscaled.core

import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.models.HealthWarning

/** Only classify the registration warning. A 401 from a peer or remote management is unrelated. */
internal enum class LoginProblem(val title: Int, val detail: Int) {
    HTTP_401(R.string.health_registration_401, R.string.health_registration_401_detail),
    NETWORK(R.string.health_registration_network, R.string.health_registration_network_detail),
    KEY(R.string.health_registration_key, R.string.health_registration_key_detail),
    UNKNOWN(R.string.health_login, R.string.health_registration_unknown_detail)
}

private val httpStatus = Regex("""^(?:register request: )?http (\d{3})(?:\s|:|$)""", RegexOption.IGNORE_CASE)
private val keyFailure = Regex(
    """^(?:invalid (?:pre[- ]?)?auth(?:entication)? ?key|(?:pre[- ]?auth ?|auth ?|node )?key (?:is )?(?:invalid|expired|revoked|already used|not found|has expired))$""",
    RegexOption.IGNORE_CASE
)

internal fun HealthWarning.loginErrorLine(): String? {
    if (code != "login-state") return null
    return text.substringAfter("The last login error was:", "").lineSequence().first().trim().trimEnd('.').trim().ifEmpty { null }
}

internal fun HealthWarning.loginProblem(): LoginProblem {
    val line = loginErrorLine() ?: return LoginProblem.UNKNOWN
    val status = httpStatus.find(line)?.groupValues?.get(1)
    if (status == "401") return LoginProblem.HTTP_401
    if (status != null) return LoginProblem.UNKNOWN
    if (keyFailure.matches(line)) return LoginProblem.KEY
    if (listOf("timeout", "deadline exceeded", "no such host", "network is unreachable",
            "connection refused", "connection reset", "tls handshake", "no route to host")
            .any { line.contains(it, ignoreCase = true) }) return LoginProblem.NETWORK
    return LoginProblem.UNKNOWN
}
