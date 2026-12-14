package io.github.bropines.tailscaled.core

import android.content.Context
import android.content.Intent
import android.util.Log
import android.os.Build

/** Automation cannot answer a VPN permission dialog. Turning TUN off needs no consent. */
internal fun tunAutomationRefusal(enabled: Boolean, root: Boolean, consent: Boolean?): String? = when {
    !enabled -> null
    root -> "Root Mode is on. Change the mode on the device first."
    consent != true -> "Grant VPN consent on the device first."
    else -> null
}

internal fun tunAutomationRefusal(context: Context, enabled: Boolean): String? =
    if (!enabled) null else tunAutomationRefusal(true, GlobalSettings.isRootModeEnabled(context), VpnConsent.given(context))

/** Acceptance of a service command is distinct from the state the daemon eventually reaches. */
internal fun serviceCommandAccepted(send: () -> Boolean): Boolean = try {
    send()
} catch (_: IllegalStateException) {
    // Includes ForegroundServiceStartNotAllowedException on Android 12+.
    false
} catch (_: SecurityException) {
    false
}

/** ContextCompat.startForegroundService discards Android's nullable ComponentName. */
internal fun sendServiceCommand(context: Context, intent: Intent): Boolean = serviceCommandAccepted {
    val component = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
    } else {
        context.startService(intent)
    }
    component != null
}

internal const val EXTRA_AUTOMATION = "external_automation"

internal fun requestAutomationCommand(context: Context, action: String): Boolean {
    val intent = Intent(context, TailscaledService::class.java).setAction(action)
        .putExtra(EXTRA_AUTOMATION, true)
    val accepted = sendServiceCommand(context, intent)
    if (!accepted) Log.w("Automation", "Android refused the service command $action")
    return accepted
}
