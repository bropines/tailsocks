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

internal data class TransferWidgetLayout(val heading: Boolean, val rows: Int, val button: Float, val line: Float)

// The host may subtract its own padding from the requested height. Reserve a receipt
// before adding a heading, so the smallest history widget still serves its purpose.
internal fun transferWidgetLayout(height: Float, font: Float, send: Boolean): TransferWidgetLayout {
    val available = (height - 12f).coerceAtLeast(0f)
    val line = 23f * font
    val button = (34f * font).coerceAtMost(available).coerceAtLeast(20f)
    val title = 21f * font + 5f
    val heading = available >= button + title + (if (send) 0f else line)
    val space = available - button - (if (heading) title else 0f)
    return TransferWidgetLayout(heading, if (send) 0 else (space / line).toInt().coerceIn(0, 5), button, line)
}
