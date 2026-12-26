package io.github.bropines.tailscaled.ui

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.ui.theme.presetColorScheme
import io.github.bropines.tailscaled.ui.theme.toAmoled
import io.github.bropines.tailscaled.ui.theme.toHighContrast

private val SwatchCardShape = RoundedCornerShape(16.dp)
private val SwatchWidth = 68.dp
private val SwatchHeight = 68.dp

/**
 * Horizontal full-width row of mini-UI theme surface cards:
 * System (split light/dark), Light, Dark, AMOLED (pure black), and Contrast (high contrast).
 */
@Composable
internal fun ThemeModePreviewRow(theme: SettingsThemeChoice) {
    val activeAccent = MaterialTheme.colorScheme.primary
    val baseScheme = MaterialTheme.colorScheme
    val lightPreview = remember(theme.currentPreset, theme.currentDynamicColor) {
        presetColorScheme(theme.currentPreset, isDark = false).copy(
            primary = if (theme.currentDynamicColor) baseScheme.primary else presetColorScheme(theme.currentPreset, false).primary
        )
    }
    val darkPreview = remember(theme.currentPreset, theme.currentDynamicColor) {
        presetColorScheme(theme.currentPreset, isDark = true).copy(
            primary = if (theme.currentDynamicColor) baseScheme.primary else presetColorScheme(theme.currentPreset, true).primary
        )
    }
    val amoledPreview = remember(darkPreview) { darkPreview.toAmoled() }
    val contrastPreview = remember(darkPreview) { darkPreview.toHighContrast() }

    val activeMode = when {
        theme.currentTheme == "contrast" -> "contrast"
        theme.currentTheme == "dark" && theme.currentAmoledMode -> "amoled"
        else -> theme.currentTheme
    }

    val modes: List<Pair<String, String>> = listOf(
        "system" to stringResource(R.string.settings_theme_system),
        "light" to stringResource(R.string.settings_theme_light),
        "dark" to stringResource(R.string.settings_theme_dark),
        "amoled" to stringResource(R.string.settings_theme_amoled),
        "contrast" to stringResource(R.string.settings_theme_contrast),
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        modes.forEach { (id, label) ->
            val selected = activeMode == id
            SwatchCardContainer(
                label = label,
                selected = selected,
                accentColor = activeAccent,
                modifier = Modifier.weight(1f),
                fillWidth = true,
                onClick = {
                    when (id) {
                        "system" -> {
                            theme.onThemeChange("system")
                        }
                        "light" -> {
                            theme.onThemeChange("light")
                        }
                        "dark" -> {
                            if (theme.currentAmoledMode) theme.onAmoledModeChange(false)
                            theme.onThemeChange("dark")
                        }
                        "amoled" -> {
                            theme.onAmoledModeChange(true)
                            theme.onThemeChange("dark")
                        }
                        "contrast" -> {
                            if (theme.currentAmoledMode) theme.onAmoledModeChange(false)
                            theme.onThemeChange("contrast")
                        }
                    }
                },
            ) {
                when (id) {
                    "system" -> ThemeSplitMiniUi(light = lightPreview, dark = darkPreview)
                    "light" -> ThemeMiniUi(scheme = lightPreview, amoled = false)
                    "dark" -> ThemeMiniUi(scheme = darkPreview, amoled = false)
                    "amoled" -> ThemeMiniUi(scheme = amoledPreview, amoled = true)
                    else -> ThemeMiniUi(scheme = contrastPreview, amoled = true, contrast = true)
                }
            }
        }
    }
}

@Composable
private fun ThemeMiniUi(scheme: ColorScheme, amoled: Boolean, contrast: Boolean = false) {
    val bg = if (amoled || contrast) Color.Black else scheme.surface
    val cardColor = when {
        contrast -> Color(0xFF121212)
        amoled -> Color(0xFF141418)
        else -> scheme.surfaceContainerHigh
    }
    val cardBorder = if (contrast) BorderStroke(1.dp, Color.White.copy(alpha = 0.85f)) else null
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .padding(6.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(cardColor)
                    .then(if (cardBorder != null) Modifier.border(cardBorder, RoundedCornerShape(6.dp)) else Modifier),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(14.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(
                            when {
                                contrast -> Color(0xFF1E1E1E)
                                amoled -> Color(0xFF202026)
                                else -> scheme.surfaceVariant
                            }
                        )
                        .then(if (contrast) Modifier.border(1.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(5.dp)) else Modifier),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(14.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (contrast) Color.White else scheme.primaryContainer),
                )
            }
        }
    }
}

@Composable
private fun ThemeSplitMiniUi(light: ColorScheme, dark: ColorScheme) {
    Row(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(light.surface)
                .padding(start = 7.dp, top = 8.dp, bottom = 8.dp, end = 2.dp),
        ) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(topStart = 7.dp, bottomStart = 7.dp))
                        .background(light.surfaceContainerHigh),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(16.dp)
                        .clip(RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp))
                        .background(light.surfaceVariant),
                )
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(dark.surface)
                .padding(end = 7.dp, top = 8.dp, bottom = 8.dp, start = 2.dp),
        ) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(topEnd = 7.dp, bottomEnd = 7.dp))
                        .background(dark.surfaceContainerHigh),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(16.dp)
                        .clip(RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp))
                        .background(dark.primaryContainer),
                )
            }
        }
    }
}

/**
 * VKX-inspired horizontal row of accent palette swatch cards:
 * Dynamic (wallpaper colors, Android 12+) plus all built-in Material 3 presets.
 */
@Composable
internal fun AccentPalettePreviewRow(theme: SettingsThemeChoice) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val isDark = when (theme.currentTheme) {
        "light" -> false
        "dark", "contrast" -> true
        else -> systemDark
    }
    val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val dynamicScheme = if (dynamicSupported) {
        val base = if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        when {
            theme.currentTheme == "contrast" -> base.toHighContrast()
            theme.currentAmoledMode && isDark -> base.toAmoled()
            else -> base
        }
    } else {
        null
    }

    val presetEntries = listOf(
        "default" to stringResource(R.string.settings_preset_default),
        "lavender" to stringResource(R.string.settings_preset_lavender),
        "emerald" to stringResource(R.string.settings_preset_emerald),
        "sapphire" to stringResource(R.string.settings_preset_sapphire),
        "amber" to stringResource(R.string.settings_preset_amber),
        "monochrome" to stringResource(R.string.settings_preset_monochrome),
        "tokionight" to stringResource(R.string.settings_preset_tokionight),
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (dynamicScheme != null) {
            val selected = theme.currentDynamicColor
            AccentSwatchCard(
                label = stringResource(R.string.settings_palette_dynamic),
                scheme = dynamicScheme,
                selected = selected,
                onClick = { theme.onDynamicColorChange(true) },
            )
        }
        presetEntries.forEach { (id, label) ->
            val raw = presetColorScheme(id, isDark)
            val scheme = when {
                theme.currentTheme == "contrast" -> raw.toHighContrast()
                theme.currentAmoledMode && isDark -> raw.toAmoled()
                else -> raw
            }
            val selected = (!theme.currentDynamicColor || !dynamicSupported) && theme.currentPreset == id
            AccentSwatchCard(
                label = label,
                scheme = scheme,
                selected = selected,
                onClick = {
                    if (dynamicSupported && theme.currentDynamicColor) {
                        theme.onDynamicColorChange(false)
                    }
                    theme.onPresetChange(id)
                },
            )
        }
    }
}

@Composable
private fun AccentSwatchCard(
    label: String,
    scheme: ColorScheme,
    selected: Boolean,
    onClick: () -> Unit,
) {
    SwatchCardContainer(
        label = label,
        selected = selected,
        accentColor = scheme.primary,
        showCheckBadge = false,
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(scheme.surfaceContainerLow)
                .padding(8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(scheme.primary),
                )
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .then(
                            if (selected) {
                                Modifier.background(scheme.primary)
                            } else {
                                Modifier.border(1.5.dp, scheme.outline.copy(alpha = 0.7f), CircleShape)
                            }
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = scheme.onPrimary,
                            modifier = Modifier.size(11.dp),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape(7.dp)),
            ) {
                Box(Modifier.weight(1f).fillMaxHeight().background(scheme.primary))
                Box(Modifier.weight(1f).fillMaxHeight().background(scheme.primaryContainer))
                Box(Modifier.weight(1f).fillMaxHeight().background(scheme.secondaryContainer))
            }
        }
    }
}

@Composable
private fun SwatchCardContainer(
    label: String,
    selected: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = false,
    showCheckBadge: Boolean = true,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val tv = isTv
    val source = remember { MutableInteractionSource() }
    val borderColor by animateColorAsState(
        targetValue = if (selected) accentColor else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
        label = "swatchBorder",
    )
    Column(
        modifier = modifier
            .then(if (fillWidth) Modifier else Modifier.width(SwatchWidth))
            .tvFocusRing(source, SwatchCardShape)
            .selectable(
                selected = selected,
                interactionSource = source,
                indication = LocalIndication.current,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = if (fillWidth) Modifier.fillMaxWidth().aspectRatio(1f)
            else Modifier.size(width = SwatchWidth, height = SwatchHeight)
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = SwatchCardShape,
                color = Color.Transparent,
                border = BorderStroke(if (selected) 2.5.dp else 1.dp, borderColor),
            ) {
                content()
            }
            if (showCheckBadge && selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(accentColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().then(if (tv) Modifier.padding(top = 2.dp) else Modifier),
        )
    }
}
