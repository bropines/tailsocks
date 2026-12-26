package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.GlobalSettings
import kotlin.math.roundToInt

/**
 * Settings card for configuring launcher widget text/icon/padding scale (80%–125%, step 5%)
 * with a live Compose preview of a compact home-screen widget strip.
 */
@Composable
internal fun WidgetScaleCard() {
    val context = LocalContext.current
    var scalePct by remember { mutableIntStateOf(GlobalSettings.getWidgetScalePct(context)) }
    val s = (scalePct.coerceIn(GlobalSettings.WIDGET_SCALE_MIN, GlobalSettings.WIDGET_SCALE_MAX) / 100f)

    SettingsCard(title = stringResource(R.string.settings_widgets_title)) {
        Text(
            text = stringResource(R.string.settings_widgets_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))

        // Live preview on a subtle wallpaper-like backdrop
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                        )
                    )
                )
                .padding(horizontal = 14.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Service bar preview
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shadowElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = (12f * s).dp,
                            vertical = (7f * s).dp,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size((8f * s).dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                                Spacer(Modifier.width((5f * s).dp))
                                Text(
                                    text = stringResource(R.string.notif_connected),
                                    fontSize = (13f * s).sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = stringResource(R.string.settings_widgets_preview_profile),
                                fontSize = (11f * s).sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        Spacer(Modifier.width((8f * s).dp))
                        Box(
                            modifier = Modifier
                                .size((34f * s).dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.PowerSettingsNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size((17f * s).dp),
                            )
                        }
                    }
                }

                // Proxy info compact preview
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shadowElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = (12f * s).dp,
                            vertical = (7f * s).dp,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy((5f * s).dp),
                            ) {
                                Text(
                                    text = "SOCKS5",
                                    fontSize = (12f * s).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                ) {
                                    Text(
                                        text = stringResource(R.string.widget_proxy_mode_local),
                                        fontSize = (10f * s).sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(
                                            horizontal = (6f * s).dp,
                                            vertical = (1.5f * s).dp,
                                        ),
                                        maxLines = 1,
                                    )
                                }
                            }
                            Text(
                                text = GlobalSettings.DEFAULT_SOCKS5,
                                fontSize = (11f * s).sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    horizontal = (8f * s).dp,
                                    vertical = (4f * s).dp,
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy((4f * s).dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size((12f * s).dp),
                                )
                                Text(
                                    text = stringResource(R.string.widget_proxy_copy_all),
                                    fontSize = (10.5f * s).sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_widgets_scale_value, scalePct),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    if (scalePct != 100) {
                        scalePct = 100
                        GlobalSettings.setWidgetScalePct(context, 100)
                    }
                },
                enabled = scalePct != 100,
            ) {
                Text("100%")
            }
        }
        Slider(
            value = scalePct.toFloat(),
            onValueChange = { raw ->
                val snapped = ((raw / GlobalSettings.WIDGET_SCALE_STEP).roundToInt() * GlobalSettings.WIDGET_SCALE_STEP)
                    .coerceIn(GlobalSettings.WIDGET_SCALE_MIN, GlobalSettings.WIDGET_SCALE_MAX)
                scalePct = snapped
            },
            onValueChangeFinished = {
                GlobalSettings.setWidgetScalePct(context, scalePct)
            },
            valueRange = GlobalSettings.WIDGET_SCALE_MIN.toFloat()..GlobalSettings.WIDGET_SCALE_MAX.toFloat(),
            steps = ((GlobalSettings.WIDGET_SCALE_MAX - GlobalSettings.WIDGET_SCALE_MIN) / GlobalSettings.WIDGET_SCALE_STEP) - 1,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
