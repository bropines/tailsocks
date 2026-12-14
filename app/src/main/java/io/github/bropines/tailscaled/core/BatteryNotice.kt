package io.github.bropines.tailscaled.core

/** A Doze exemption and Android's explicit background restriction are separate settings.
 * On Android 9+ leave Doze advice in onboarding and Permissions. On older releases
 * the exemption is the only signal we have. A failed read must not undo a dismissal. */
internal enum class BatteryNotice { RESTRICTED, DOZE }

internal data class BatteryBanner(val notice: BatteryNotice?, val clearDismissal: Boolean = false)

internal fun batteryBanner(
    supportsBackgroundRestriction: Boolean,
    backgroundRestricted: Boolean?,
    dozeExempt: Boolean?,
    dismissed: String?,
): BatteryBanner {
    val reason = if (supportsBackgroundRestriction) BatteryNotice.RESTRICTED else BatteryNotice.DOZE
    val needsAttention = if (supportsBackgroundRestriction) backgroundRestricted else dozeExempt?.not()
    return when (needsAttention) {
        null -> BatteryBanner(null)
        false -> BatteryBanner(null, clearDismissal = dismissed != null)
        true -> BatteryBanner(reason.takeUnless { it.name == dismissed })
    }
}
