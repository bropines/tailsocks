package io.github.bropines.tailscaled.ui

// Allow for a monospace system font and full-width glyphs on non-Latin launchers.
internal fun widgetLabelWidth(label: String, sp: Float): Float =
    label.sumOf { if (it.code >= 0x2e80) 100 else 65 } * sp / 100f

internal fun accountChipsThatFit(width: Float, scale: Float, fontScale: Float, names: List<String>): Int {
    var remaining = width - 52f * scale // padding and refresh
    for ((index, name) in names.take(3).withIndex()) {
        remaining -= (if (index == 0) 20f else 26f) * scale +
            widgetLabelWidth("●  $name", 12f * scale * fontScale)
        if (remaining < 0f) return index
    }
    return minOf(names.size, 3)
}
