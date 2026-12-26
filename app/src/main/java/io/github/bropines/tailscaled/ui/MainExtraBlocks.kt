package io.github.bropines.tailscaled.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Security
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.Feature
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.TailnetReach
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Optional compact main-screen block ([io.github.bropines.tailscaled.core.MainItem.DNS_PROXY])
 * showing the local DNS proxy bind address and node MagicDNS name with quick copy.
 */
@Composable
internal fun DnsProxyCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val inPreview = LocalInspectionMode.current
    val scope = rememberCoroutineScope()

    var dnsBind by remember {
        mutableStateOf(GlobalSettings.getDnsProxyBindAddr(context).ifBlank { GlobalSettings.DEFAULT_DNS_PROXY })
    }
    var magicDnsName by remember { mutableStateOf<String?>(null) }

    LifecycleResumeEffect(Unit) {
        dnsBind = GlobalSettings.getDnsProxyBindAddr(context).ifBlank { GlobalSettings.DEFAULT_DNS_PROXY }
        val job = if (!inPreview) {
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
                    text = dnsBind,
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
            if (Feature.CLIPBOARD_ACTIONS.offered()) {
                IconButton(
                    onClick = { copyToClipboard(context, title, dnsBind, copiedMsg) },
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = stringResource(R.string.main_dns_proxy_copy_cd),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Optional compact main-screen security surface strip ([io.github.bropines.tailscaled.core.MainItem.EXPOSURE])
 * summarizing which listeners are exposed beyond loopback right now.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExposureStripCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current

    var lanEnabled by remember { mutableStateOf(GlobalSettings.isLanAccessEnabled(context)) }
    var socksHasAuth by remember {
        mutableStateOf(
            GlobalSettings.getString(context, "socks5_user", "").isNotBlank() &&
                GlobalSettings.getString(context, "socks5_pass", "").isNotBlank()
        )
    }
    var tailnetOpen by remember { mutableStateOf(TailnetReach.opened(context).isNotEmpty()) }
    var httpExposed by remember {
        mutableStateOf(
            GlobalSettings.getHttpProxyBindAddr(context).isNotBlank() &&
                (GlobalSettings.isLanAccessEnabled(context) || TailnetReach.opened(context).isNotEmpty())
        )
    }

    LifecycleResumeEffect(Unit) {
        val lan = GlobalSettings.isLanAccessEnabled(context)
        val tailnet = TailnetReach.opened(context).isNotEmpty()
        lanEnabled = lan
        socksHasAuth = GlobalSettings.getString(context, "socks5_user", "").isNotBlank() &&
            GlobalSettings.getString(context, "socks5_pass", "").isNotBlank()
        tailnetOpen = tailnet
        httpExposed = GlobalSettings.getHttpProxyBindAddr(context).isNotBlank() && (lan || tailnet)
        onPauseOrDispose { }
    }

    val lanUnauthenticated = lanEnabled && !socksHasAuth
    val anythingExposed = lanEnabled || tailnetOpen || httpExposed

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
                if (!anythingExposed) {
                    ExposurePill(
                        label = stringResource(R.string.main_exposure_local_only),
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
                    if (httpExposed) {
                        ExposurePill(
                            label = stringResource(R.string.main_exposure_http),
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            content = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                    if (lanEnabled) {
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
 * Invisible in normal use; while editing shows a subtle pill that cycles its height on tap.
 */
@Composable
internal fun SpacerBlock(
    heightDp: Int,
    editing: Boolean,
    onCycleHeight: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!editing) {
        Spacer(modifier.fillMaxWidth().height(heightDp.dp))
    } else {
        Surface(
            onClick = onCycleHeight,
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .height(heightDp.dp.coerceAtLeast(36.dp)),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.main_block_spacer_label, heightDp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
