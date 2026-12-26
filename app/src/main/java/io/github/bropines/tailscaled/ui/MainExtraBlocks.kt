package io.github.bropines.tailscaled.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Rect
import kotlin.math.roundToInt
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.Feature
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.Exposure
import io.github.bropines.tailscaled.core.ExposureFacts
import io.github.bropines.tailscaled.core.ExposureItem
import io.github.bropines.tailscaled.core.ExposureReach
import io.github.bropines.tailscaled.core.ExposureRead
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Optional compact main-screen block ([io.github.bropines.tailscaled.core.MainItem.DNS_PROXY])
 * showing the local DNS proxy bind address and node MagicDNS name with quick copy.
 */
@Composable
internal fun DnsProxyCard(modifier: Modifier, state: String) {
    val context = LocalContext.current
    val inPreview = LocalInspectionMode.current
    val scope = rememberCoroutineScope()

    var dnsBind by remember {
        mutableStateOf(localEndpoint(GlobalSettings.getDnsProxyBindAddr(context)).orEmpty())
    }
    var magicDnsName by remember { mutableStateOf<String?>(null) }

    LifecycleResumeEffect(state) {
        dnsBind = localEndpoint(GlobalSettings.getDnsProxyBindAddr(context)).orEmpty()
        magicDnsName = null
        val job = if (!inPreview && dnsBind.isNotEmpty()) {
            scope.launch {
                val name = withContext(Dispatchers.IO) {
                    runCatching { appctr.Appctr.getSelfDNSName() }
                        .getOrNull()
                        ?.trim()
                        ?.trimEnd('.')
                        ?.takeIf { it.isNotEmpty() }
                }
                magicDnsName = name
            }
        } else null
        onPauseOrDispose { job?.cancel() }
    }

    val title = stringResource(R.string.main_block_dns_proxy)
    val copiedMsg = stringResource(R.string.main_dns_proxy_copied, dnsBind)

    Card(
        onClick = { context.startActivity(Intent(context, DnsActivity::class.java)) },
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Dns,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = dnsBind.ifEmpty { stringResource(R.string.settings_control_proxy_disabled) },
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                magicDnsName?.let { name ->
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (dnsBind.isNotEmpty() && Feature.CLIPBOARD_ACTIONS.offered()) {
                CopyIconButton(stringResource(R.string.main_dns_proxy_copy_cd), { copyToClipboard(context, title, dnsBind, copiedMsg) })
            }
        }
    }
}

internal data class ProxyExposure(
    val lan: Boolean, val tailnet: Boolean, val http: Boolean, val dns: Boolean, val unguardedLan: Boolean,
)

internal fun proxyExposure(facts: ExposureFacts): ProxyExposure {
    val proxies = setOf(ExposureItem.SOCKS5, ExposureItem.HTTP_PROXY, ExposureItem.DNS_PROXY)
    val rows = Exposure.rows(facts).filter { it.item in proxies && it.on && it.effective.isNotEmpty() }
    return ProxyExposure(
        lan = rows.any { ExposureReach.LAN in it.effective },
        tailnet = rows.any { ExposureReach.TAILNET in it.effective },
        http = rows.any { it.item == ExposureItem.HTTP_PROXY },
        dns = rows.any { it.item == ExposureItem.DNS_PROXY },
        unguardedLan = rows.any { it.guarded == false && ExposureReach.LAN in it.effective },
    )
}

/**
 * Optional compact main-screen security surface strip ([io.github.bropines.tailscaled.core.MainItem.EXPOSURE])
 * summarizing which listeners are exposed beyond loopback right now.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExposureStripCard(modifier: Modifier, running: Boolean) {
    val context = LocalContext.current

    val scope = rememberCoroutineScope()
    var exposure by remember(running) { mutableStateOf<ProxyExposure?>(null) }
    LifecycleResumeEffect(running) {
        val job = if (running) scope.launch {
            exposure = withContext(Dispatchers.IO) { proxyExposure(ExposureRead.dashboardProxies(context)) }
        } else null
        onPauseOrDispose { job?.cancel() }
    }
    val lanEnabled = exposure?.lan == true
    val tailnetOpen = exposure?.tailnet == true
    val lanUnauthenticated = exposure?.unguardedLan == true

    Card(
        onClick = {
            context.startActivity(
                Intent(context, SettingsActivity::class.java)
                    .putExtra(SettingsActivity.EXTRA_OPEN_SECTION, "proxies")
            )
        },
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (lanUnauthenticated) Icons.Default.Warning else Icons.Default.Security,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (lanUnauthenticated) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!lanEnabled && !tailnetOpen) {
                    ExposurePill(
                        label = when {
                            !running -> stringResource(R.string.status_stopped)
                            exposure == null -> "…"
                            else -> stringResource(R.string.main_exposure_local_only)
                        },
                        container = MaterialTheme.colorScheme.surfaceContainerHighest,
                        content = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    if (lanEnabled) {
                        ExposurePill(
                            label = stringResource(R.string.main_exposure_lan),
                            container = if (lanUnauthenticated) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                            content = if (lanUnauthenticated) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                            warn = lanUnauthenticated,
                        )
                    }
                    if (tailnetOpen) {
                        ExposurePill(
                            label = stringResource(R.string.main_exposure_tailnet),
                            container = MaterialTheme.colorScheme.primaryContainer,
                            content = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    if (exposure?.http == true) {
                        ExposurePill(
                            label = stringResource(R.string.main_exposure_http),
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            content = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                    if (exposure?.dns == true) {
                        ExposurePill(
                            label = stringResource(R.string.main_exposure_dns),
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            content = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExposurePill(
    label: String,
    container: Color,
    content: Color,
    warn: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = container,
        border = if (warn) BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)) else null,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = content,
            maxLines = 1,
        )
    }
}

/**
 * Optional empty vertical spacer block ([io.github.bropines.tailscaled.core.MainItem.SPACER]).
 * Invisible in normal use; while editing shows a pill with a draggable bottom handle to resize
 * smoothly between [GlobalSettings.MAIN_SPACER_MIN] and [GlobalSettings.MAIN_SPACER_MAX] dp,
 * while still cycling presets when tapped.
 */
@Composable
internal fun SpacerBlock(
    heightDp: Int,
    editing: Boolean,
    onCycleHeight: () -> Unit,
    modifier: Modifier = Modifier,
    onSetHeight: (Int) -> Unit = {},
) {
    if (!editing) {
        Spacer(modifier.fillMaxWidth().height(heightDp.dp))
    } else {
        val density = LocalDensity.current
        val haptics = LocalHapticFeedback.current
        var dragging by remember { mutableStateOf(false) }
        var dragStartDp by remember { mutableFloatStateOf(heightDp.toFloat()) }
        var dragDeltaPx by remember { mutableFloatStateOf(0f) }
        val currentHeightDp by rememberUpdatedState(heightDp)
        val currentOnCycleHeight by rememberUpdatedState(onCycleHeight)
        val currentOnSetHeight by rememberUpdatedState(onSetHeight)

        val shownHeightDp = if (dragging) {
            (dragStartDp + with(density) { dragDeltaPx.toDp().value })
                .roundToInt()
                .coerceIn(GlobalSettings.MAIN_SPACER_MIN, GlobalSettings.MAIN_SPACER_MAX)
        } else {
            heightDp.coerceIn(GlobalSettings.MAIN_SPACER_MIN, GlobalSettings.MAIN_SPACER_MAX)
        }

        val colors = MaterialTheme.colorScheme
        val fillColor = if (dragging) colors.primaryContainer.copy(alpha = 0.24f) else colors.surfaceContainerHighest.copy(alpha = 0.25f)
        val hatchColor = if (dragging) colors.primary.copy(alpha = 0.24f) else colors.outlineVariant.copy(alpha = 0.35f)
        val borderColor = if (dragging) colors.primary else colors.outlineVariant.copy(alpha = 0.85f)

        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(shownHeightDp.dp)
                .drawBehind {
                    val radiusPx = minOf(12.dp.toPx(), size.height / 2f)
                    val corner = CornerRadius(radiusPx, radiusPx)
                    val rectPath = Path().apply {
                        addRoundRect(RoundRect(Rect(Offset.Zero, size), corner))
                    }
                    drawRoundRect(color = fillColor, cornerRadius = corner)
                    clipPath(rectPath) {
                        val step = 10.dp.toPx()
                        val stroke = 1.dp.toPx()
                        var x = -size.height
                        while (x < size.width + size.height) {
                            drawLine(
                                color = hatchColor,
                                start = Offset(x, size.height),
                                end = Offset(x + size.height, 0f),
                                strokeWidth = stroke,
                            )
                            x += step
                        }
                    }
                    drawRoundRect(
                        color = borderColor,
                        cornerRadius = corner,
                        style = Stroke(
                            width = (if (dragging) 1.5.dp else 1.dp).toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
                        ),
                    )
                    if (dragging) {
                        val guideStroke = 1.5.dp.toPx()
                        drawLine(colors.primary, Offset(radiusPx, 0f), Offset(size.width - radiusPx, 0f), guideStroke)
                        drawLine(colors.primary, Offset(radiusPx, size.height), Offset(size.width - radiusPx, size.height), guideStroke)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // Floating M3 capsule centered on the spacer; zero layout height so the spacer
            // keeps its exact WYSIWYG height down to 8 dp.
            Surface(
                shape = CircleShape,
                color = colors.surfaceContainerHigh,
                shadowElevation = if (dragging) 4.dp else 1.dp,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (dragging) colors.primary else colors.outlineVariant.copy(alpha = 0.75f),
                ),
                modifier = Modifier.layout { measurable, constraints ->
                    val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = Constraints.Infinity))
                    layout(p.width, 0) { p.placeRelative(0, -p.height / 2) }
                },
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 3.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Default.DragHandle,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = colors.onSurfaceVariant,
                    )
                    Text(
                        text = "$shownHeightDp dp",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        color = if (dragging) colors.primary else colors.onSurface,
                        maxLines = 1,
                    )
                    Surface(
                        shape = CircleShape,
                        color = if (dragging) colors.primary else colors.primaryContainer,
                        contentColor = if (dragging) colors.onPrimary else colors.onPrimaryContainer,
                        modifier = Modifier
                            .size(width = 34.dp, height = 24.dp)
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    down.consume()
                                    dragStartDp = currentHeightDp.toFloat()
                                    dragDeltaPx = 0f
                                    dragging = true
                                    var moved = false
                                    var lastSent = currentHeightDp
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) {
                                            change.consume()
                                            break
                                        }
                                        val dy = change.position.y - change.previousPosition.y
                                        dragDeltaPx += dy
                                        if (kotlin.math.abs(dragDeltaPx) > viewConfiguration.touchSlop) moved = true
                                        change.consume()
                                        if (!moved) continue
                                        val next = (dragStartDp + dragDeltaPx / density.density)
                                            .roundToInt()
                                            .coerceIn(GlobalSettings.MAIN_SPACER_MIN, GlobalSettings.MAIN_SPACER_MAX)
                                        if (next != lastSent) {
                                            lastSent = next
                                            if (next % 8 == 0) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                            currentOnSetHeight(next)
                                        }
                                    }
                                    dragging = false
                                    if (!moved) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        currentOnCycleHeight()
                                    }
                                }
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.UnfoldMore, contentDescription = null, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }
        }
    }
}
