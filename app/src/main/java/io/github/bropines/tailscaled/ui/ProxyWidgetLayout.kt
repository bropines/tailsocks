package io.github.bropines.tailscaled.ui

/** Space reserved for actions is independent of the width of the address column. */
internal data class ProxyWidgetLayout(
    val rows: Int,
    val caption: Boolean,
    val chips: Boolean,
    val copyIcon: Boolean,
    val share: Boolean,
    val refresh: Boolean,
    val shortAddress: Boolean,
    val buttonScale: Float,
    val labelScale: Float,
    val inset: Float,
)

/**
 * The launcher can supply a very wide single row or a narrow, tall rectangle.
 * Budget the toggle first, then address, copy, sharing and finally refresh.
 * On a second row the copy and sharing controls have the whole width.
 */
internal fun proxyWidgetLayout(
    width: Float,
    height: Float,
    scale: Float,
    fontScale: Float,
    model: ProxyWidgetModel,
): ProxyWidgetLayout {
    val textScale = scale * fontScale.coerceAtLeast(1f)
    val inset = if (width < 180f) 6f else 10f
    val space = width - 2 * inset
    val button = minOf(32f * scale, height - 4f).coerceAtLeast(1f)
    val toggle = if (model.showToggle) button else 0f
    val line = 20f * textScale
    val row = maxOf(button, line)
    val rows = when {
        height >= 2 * row + line + 16f -> 3
        height >= 2 * row + 10f -> 2
        else -> 1
    }
    val separate = rows > 1
    // A monospace 12sp character occupies about 7.2dp. Long IPv6 addresses
    // may still need ellipsis, but should not push the actions off the card.
    val address = model.hostPort.length.coerceIn(12, 21) * 7.5f * textScale
    val spare = space - toggle - address - 4f
    val actions = if (separate) space else maxOf(spare, minOf(button, space - toggle - 56f))
    val characters = model.copyIpLabel.length + model.copyPortLabel.length + model.copyAllLabel.length
    val chipWidth = (3 * 16 + 2 * 4) * scale + characters * 7.5f * textScale
    // Keep the five original controls together on a 4×1 bar. The launcher
    // reports the inner width, which can be smaller than the visible surface.
    val font = fontScale.coerceAtLeast(1f)
    val natural = maxOf(98f, model.hostPort.length * 7.3f) * font +
        44f + characters * 7.1f * font + 2 * 28f + 4f
    val fitted = minOf(scale, (width - 12f - toggle) / natural)
    if (!separate && model.available && fitted >= .75f && height >= fitted * 31f * font + 4f) {
        return ProxyWidgetLayout(
            rows = 1, caption = true, chips = true, copyIcon = false,
            share = true, refresh = false, shortAddress = false,
            buttonScale = scale, labelScale = scale, inset = 10f * scale,
        )
    }
    val chips = model.available && actions >= chipWidth && row >= line + 6f * scale
    val copyIcon = model.available && !chips && actions >= button
    val used = when {
        chips -> chipWidth
        copyIcon -> button
        else -> 0f
    }
    val share = model.available && actions >= used + 2 * button
    val extra = if (separate) space - toggle - 80f else spare - used - (if (share) 2 * button else 0f)
    val refresh = extra >= button || (!model.available && !model.showToggle)
    val remaining = space - toggle - (if (refresh) button else 0f) -
        (if (separate) 0f else used + (if (share) 2 * button else 0f))
    return ProxyWidgetLayout(
        rows = rows,
        caption = rows < 3 && height - (if (separate) row + 6f else 0f) >= 34f * textScale + 4f,
        chips = chips,
        copyIcon = copyIcon,
        share = share,
        refresh = refresh,
        shortAddress = rows < 3 && remaining < address && remaining < 110f * textScale,
        buttonScale = button / 32f,
        labelScale = scale,
        inset = inset,
    )
}
