package io.github.bropines.tailscaled.ui.theme

import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.*

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.toArgb
import io.github.bropines.tailscaled.ui.LocalCapabilities
import io.github.bropines.tailscaled.ui.LocalDeviceClass
import io.github.bropines.tailscaled.ui.LocalRemoteNoticeSlot
import io.github.bropines.tailscaled.ui.LocalTvSafeArea
import io.github.bropines.tailscaled.ui.RemoteNoticeHost
import io.github.bropines.tailscaled.ui.RemoteNoticeSlot
import io.github.bropines.tailscaled.ui.tvSafeArea
import io.github.bropines.tailscaled.ui.rememberCapabilities
import io.github.bropines.tailscaled.ui.rememberDeviceClass

// Connection status colours keep their meaning (green direct, amber relayed) across presets
// and dynamic colour, and are pulled towards the scheme's primary (Material's harmonize) so they
// belong to its palette rather than sitting on it.
internal val ColorScheme.directPath: Color
    get() = harmonized(if (surface.luminance() < 0.5f) 0xFF7BD88F else 0xFF1B7F3B)

internal val ColorScheme.relayPath: Color
    get() = harmonized(if (surface.luminance() < 0.5f) 0xFFFFCB6B else 0xFF9A6700)

private fun ColorScheme.harmonized(argb: Long): Color =
    Color(com.google.android.material.color.MaterialColors.harmonize(argb.toInt(), primary.toArgb()))

// ==========================================
// COLOR PRESETS SCHEMES DEFINITIONS (M3)
// ==========================================

// 1. DEFAULT PRESET (M3 Purple/Blue)
private val DefaultLight = lightColorScheme(
    primary = Color(0xFF6750A4),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEADDFF),
    onPrimaryContainer = Color(0xFF21005D),
    secondary = Color(0xFF625B71),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE8DEF8),
    onSecondaryContainer = Color(0xFF1D192B),
    background = Color(0xFFFEF7FF),
    surface = Color(0xFFFEF7FF)
)
private val DefaultDark = darkColorScheme(
    primary = Color(0xFFD0BCFF),
    onPrimary = Color(0xFF381E72),
    primaryContainer = Color(0xFF4F378B),
    onPrimaryContainer = Color(0xFFEADDFF),
    secondary = Color(0xFFCCC2DC),
    onSecondary = Color(0xFF332D41),
    secondaryContainer = Color(0xFF4A4458),
    onSecondaryContainer = Color(0xFFE8DEF8),
    background = Color(0xFF141218),
    surface = Color(0xFF141218)
)

// 2. LAVENDER PRESET (Soft Violet)
private val LavenderLight = lightColorScheme(
    primary = Color(0xFF704E9B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFECDCFF),
    onPrimaryContainer = Color(0xFF270057),
    secondary = Color(0xFF635B70),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEADEF7),
    onSecondaryContainer = Color(0xFF1F182A),
    background = Color(0xFFFFFBFD),
    surface = Color(0xFFFFFBFD)
)
private val LavenderDark = darkColorScheme(
    primary = Color(0xFFD6BAFF),
    onPrimary = Color(0xFF3F1B69),
    primaryContainer = Color(0xFF573581),
    onPrimaryContainer = Color(0xFFECDCFF),
    secondary = Color(0xFFCDC2DB),
    onSecondary = Color(0xFF342D40),
    secondaryContainer = Color(0xFF4B4358),
    onSecondaryContainer = Color(0xFFEADEF7),
    background = Color(0xFF1E1A22),
    surface = Color(0xFF1E1A22)
)

// 3. EMERALD PRESET (Fresh Green)
private val EmeraldLight = lightColorScheme(
    primary = Color(0xFF006B54),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF7BF8D3),
    onPrimaryContainer = Color(0xFF002017),
    secondary = Color(0xFF4B635A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCEE9DD),
    onSecondaryContainer = Color(0xFF082018),
    background = Color(0xFFF6FBF7),
    surface = Color(0xFFF6FBF7)
)
private val EmeraldDark = darkColorScheme(
    primary = Color(0xFF5CDBB8),
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF00513F),
    onPrimaryContainer = Color(0xFF7BF8D3),
    secondary = Color(0xFFB2CCBF),
    onSecondary = Color(0xFF1E352C),
    secondaryContainer = Color(0xFF354B42),
    onSecondaryContainer = Color(0xFFCEE9DD),
    background = Color(0xFF151D1A),
    surface = Color(0xFF151D1A)
)

// 4. SAPPHIRE PRESET (Deep Blue)
private val SapphireLight = lightColorScheme(
    primary = Color(0xFF005FAF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD4E3FF),
    onPrimaryContainer = Color(0xFF001C3A),
    secondary = Color(0xFF535F70),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD7E3F7),
    onSecondaryContainer = Color(0xFF101C2B),
    background = Color(0xFFFDFCFF),
    surface = Color(0xFFFDFCFF)
)
private val SapphireDark = darkColorScheme(
    primary = Color(0xFFA5C8FF),
    onPrimary = Color(0xFF00315F),
    primaryContainer = Color(0xFF004786),
    onPrimaryContainer = Color(0xFFD4E3FF),
    secondary = Color(0xFFBDC7DC),
    onSecondary = Color(0xFF273140),
    secondaryContainer = Color(0xFF3E4758),
    onSecondaryContainer = Color(0xFFD7E3F7),
    background = Color(0xFF10141B),
    surface = Color(0xFF10141B)
)

// 5. AMBER PRESET (Warm Golden Orange)
private val AmberLight = lightColorScheme(
    primary = Color(0xFF825500),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDDB3),
    onPrimaryContainer = Color(0xFF291800),
    secondary = Color(0xFF6F5B40),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFADEBC),
    onSecondaryContainer = Color(0xFF271904),
    background = Color(0xFFFFFBF8),
    surface = Color(0xFFFFFBF8)
)
private val AmberDark = darkColorScheme(
    primary = Color(0xFFFFB951),
    onPrimary = Color(0xFF452B00),
    primaryContainer = Color(0xFF633F00),
    onPrimaryContainer = Color(0xFFFFDDB3),
    secondary = Color(0xFFDDC2A1),
    onSecondary = Color(0xFF3E2D16),
    secondaryContainer = Color(0xFF56442A),
    onSecondaryContainer = Color(0xFFFADEBC),
    background = Color(0xFF17130E),
    surface = Color(0xFF17130E)
)

// 6. MONOCHROME PRESET (Sleek Gray Minimalist)
private val MonochromeLight = lightColorScheme(
    primary = Color(0xFF1D2023),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE2E2E6),
    onPrimaryContainer = Color(0xFF1A1C1E),
    secondary = Color(0xFF5D5E62),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE1E2E6),
    onSecondaryContainer = Color(0xFF1A1C1E),
    background = Color(0xFFF9F9FB),
    surface = Color(0xFFF9F9FB)
)
private val MonochromeDark = darkColorScheme(
    primary = Color(0xFFE2E2E6),
    onPrimary = Color(0xFF2D3033),
    primaryContainer = Color(0xFF45474A),
    onPrimaryContainer = Color(0xFFE2E2E6),
    secondary = Color(0xFFC5C6CA),
    onSecondary = Color(0xFF2F3033),
    secondaryContainer = Color(0xFF46474B),
    onSecondaryContainer = Color(0xFFE1E2E6),
)

// 7. TOKIO NIGHT PRESET (VSCode/Neovim inspired deep blue-violet)
private val TokioNightLight = lightColorScheme(
    primary = Color(0xFF3854A6),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE1FF),
    onPrimaryContainer = Color(0xFF001453),
    secondary = Color(0xFF0F4B6E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCBE6FF),
    onSecondaryContainer = Color(0xFF001E30),
    background = Color(0xFFF9FAFB),
    surface = Color(0xFFF9FAFB)
)
private val TokioNightDark = darkColorScheme(
    primary = Color(0xFF7AA2F7),
    onPrimary = Color(0xFF15161E),
    primaryContainer = Color(0xFF2E3D5F),
    onPrimaryContainer = Color(0xFFDCE1FF),
    secondary = Color(0xFFB4F9F8),
    onSecondary = Color(0xFF1A1B26),
    secondaryContainer = Color(0xFF1F2335),
    onSecondaryContainer = Color(0xFFC0CAF5),
    background = Color(0xFF1A1B26),
    surface = Color(0xFF16161E)
)


// Amoled pure black transformation
fun ColorScheme.toAmoled(): ColorScheme {
    return this.copy(
        background = Color(0xFF000000),
        surface = Color(0xFF000000),
        surfaceContainerLowest = Color(0xFF000000)
    )
}

/** High-contrast pure black theme with crisp white text and strong outlines. */
fun ColorScheme.toHighContrast(): ColorScheme {
    return this.copy(
        background = Color(0xFF000000),
        surface = Color(0xFF000000),
        surfaceDim = Color(0xFF000000),
        surfaceBright = Color(0xFF1E1E1E),
        surfaceContainerLowest = Color(0xFF000000),
        surfaceContainerLow = Color(0xFF121212),
        surfaceContainer = Color(0xFF121212),
        surfaceContainerHigh = Color(0xFF1E1E1E),
        surfaceContainerHighest = Color(0xFF2A2A2A),
        onBackground = Color(0xFFFFFFFF),
        onSurface = Color(0xFFFFFFFF),
        onSurfaceVariant = Color(0xFFE0E0E0),
        outline = Color(0xFFFFFFFF),
        outlineVariant = Color(0xFFCCCCCC),
        primary = if (this.primary.luminance() < 0.4f) Color(0xFFFFFFFF) else this.primary,
        onPrimary = Color(0xFF000000),
    )
}

internal fun presetColorScheme(preset: String, isDark: Boolean): ColorScheme = when (preset) {
    "lavender" -> if (isDark) LavenderDark else LavenderLight
    "emerald" -> if (isDark) EmeraldDark else EmeraldLight
    "sapphire" -> if (isDark) SapphireDark else SapphireLight
    "amber" -> if (isDark) AmberDark else AmberLight
    "monochrome" -> if (isDark) MonochromeDark else MonochromeLight
    "tokionight" -> if (isDark) TokioNightDark else TokioNightLight
    else -> if (isDark) DefaultDark else DefaultLight
}

@Composable
fun TailSocksTheme(
    appTheme: String? = null,
    themePreset: String? = null,
    dynamicColorEnabled: Boolean? = null,
    amoledModeEnabled: Boolean? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current

    // Reactive Compose states initialized with current preferences
    var resolvedTheme by remember { mutableStateOf(GlobalSettings.getAppTheme(context)) }
    var resolvedPreset by remember { mutableStateOf(GlobalSettings.getThemePreset(context)) }
    var resolvedDynamic by remember { mutableStateOf(GlobalSettings.isDynamicColorEnabled(context)) }
    var resolvedAmoled by remember { mutableStateOf(GlobalSettings.getBoolean(context, "amoled_mode", false)) }
    var resolvedLang by remember { mutableStateOf(GlobalSettings.getString(context, "app_locale", "sys")) }
 
 
    // Shared preferences listener to instantly trigger updates on back press / background screens
    DisposableEffect(context) {
        val sharedPrefs = context.getSharedPreferences("tailsocks_global", Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                "app_theme" -> resolvedTheme = GlobalSettings.getAppTheme(context)
                "theme_preset" -> resolvedPreset = GlobalSettings.getThemePreset(context)
                "dynamic_color" -> resolvedDynamic = GlobalSettings.isDynamicColorEnabled(context)
                "amoled_mode" -> resolvedAmoled = GlobalSettings.getBoolean(context, "amoled_mode", false)
                "app_locale" -> resolvedLang = GlobalSettings.getString(context, "app_locale", "sys")
            }
        }
        sharedPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            sharedPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    // Explicit values — Settings passes them so a change shows at once — win
    // outright and from the first frame. They used to be copied into the
    // resolved state from a LaunchedEffect, which runs after that frame: every
    // screen opened with explicit values drew one frame in the stored theme
    // and then switched.
    val actualAppTheme = appTheme ?: resolvedTheme
    val actualPreset = themePreset ?: resolvedPreset
    val actualDynamic = dynamicColorEnabled ?: resolvedDynamic
    val actualAmoled = amoledModeEnabled ?: resolvedAmoled

    // Determine dark mode
    val systemDark = isSystemInDarkTheme()
    val isContrast = actualAppTheme == "contrast"
    val isDark = when (actualAppTheme) {
        "light" -> false
        "dark", "contrast" -> true
        else -> systemDark
    }

    // Determine basic color scheme
    var colorScheme = when {
        actualDynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        else -> presetColorScheme(actualPreset, isDark)
    }

    // Apply High Contrast or AMOLED pure black adjustments when active
    if (isContrast) {
        colorScheme = colorScheme.toHighContrast()
    } else if (actualAmoled && isDark) {
        colorScheme = colorScheme.toAmoled()
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        @Suppress("DEPRECATION")
        SideEffect {
            val window = view.context.findActivity()?.window
            if (window != null) {
                window.statusBarColor = colorScheme.background.toArgb()
                window.navigationBarColor = colorScheme.background.toArgb()
                
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.isAppearanceLightStatusBars = !isDark
                insetsController.isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    val currentLang = resolvedLang
    val localeContext = remember(context, currentLang) {
        if (currentLang == "sys") {
            context
        } else {
            val locale = java.util.Locale.forLanguageTag(currentLang)
            java.util.Locale.setDefault(locale)
            val config = android.content.res.Configuration(context.resources.configuration)
            config.setLocale(locale)
            val configContext = context.createConfigurationContext(config)
            LocaleContextWrapper(configContext, context)
        }
    }

    val registryOwner = remember(context) {
        var ctx = context
        while (ctx is ContextWrapper) {
            if (ctx is androidx.activity.result.ActivityResultRegistryOwner) {
                return@remember ctx
            }
            ctx = ctx.baseContext
        }
        null
    }

    val config = remember(localeContext) { localeContext.resources.configuration }

    // Read here, from the activity's own context and configuration, before the
    // locale wrapper replaces them below.
    val device = rememberDeviceClass()

    if (registryOwner != null) {
        CompositionLocalProvider(
            LocalContext provides localeContext,
            androidx.compose.ui.platform.LocalConfiguration provides config,
            androidx.activity.compose.LocalActivityResultRegistryOwner provides registryOwner
        ) {
            MaterialTheme(
                colorScheme = colorScheme,
                shapes = AppShapes,
                content = { DeviceFrame(device, content) }
            )
        }
    } else {
        CompositionLocalProvider(
            LocalContext provides localeContext,
            androidx.compose.ui.platform.LocalConfiguration provides config
        ) {
            MaterialTheme(
                colorScheme = colorScheme,
                shapes = AppShapes,
                content = { DeviceFrame(device, content) }
            )
        }
    }
}

/**
 * What a screen is given for the device it is on (ui/DeviceClass.kt): the
 * class itself, for everything below to read, and on a television the two
 * things every screen there needs — a focus the eye can find, and a margin
 * from the edges of a set that may cut them off.
 *
 * The focus is Material's own: its ripple draws an inset ring in place of the
 * 10% tint, which reaches every button, chip, switch and clickable row at once.
 * The safe area is laid in the theme's background, which is what the top bars
 * are drawn on, so the margin does not read as a frame. A see-through activity
 * — the share sheet, a notification's confirmation — is left see-through.
 *
 * On a handheld there is no box at all, not an empty one: the theme has never
 * put a layout node of its own around a screen, and content written for the
 * parent's scope — a `weight` in a Row of two themes — counts on that. The
 * price is that switching the interface rebuilds the screen instead of
 * re-laying it out, which a setting changed once can afford.
 */
@Composable
private fun DeviceFrame(device: DeviceClass, content: @Composable () -> Unit) {
    val tv = device == DeviceClass.TV
    val view = LocalView.current
    val framed = tv && remember(view) { !view.context.isWindowTranslucent() }
    // A television's own 48 × 27dp, or 7.5% of a window that is smaller: a phone with the
    // TV interface turned on. Handed down for the sheets and dialogs, which pad themselves.
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val safeArea = remember(window, density) { with(density) { tvSafeArea(window.width.toDp(), window.height.toDp()) } }
    // The bar a paired device's line is said in (ui/RemoteNoticeBar.kt): one for the screen,
    // whose sheets and dialogs find it through the slot. A theme inside a theme leaves it to
    // the outer one.
    val outerSlot = LocalRemoteNoticeSlot.current
    val noticeSlot = outerSlot ?: remember { RemoteNoticeSlot() }
    CompositionLocalProvider(
        LocalDeviceClass provides device,
        LocalCapabilities provides if (tv) rememberCapabilities() else LocalCapabilities.current,
        LocalRippleThemeConfiguration provides
            if (tv) RippleDefaults.InsetFocusRingThemeConfiguration else LocalRippleThemeConfiguration.current,
        LocalTvSafeArea provides safeArea,
        LocalRemoteNoticeSlot provides noticeSlot,
    ) {
        if (framed) {
            // The window's constraints are handed on, so a screen fills the safe
            // area the way it filled the window.
            Box(
                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(safeArea),
                propagateMinConstraints = true
            ) { content() }
        } else {
            content()
        }
        // Beside the screen, not around it — there is still no layout node of the theme's
        // around a handheld's screen: nothing here while there is nothing to say, and while
        // the bar is up a layer that the root of a screen lays over its content.
        if (outerSlot == null) RemoteNoticeHost()
    }
}

/** Whether the activity's window shows what is behind it (`windowIsTranslucent`). */
private fun Context.isWindowTranslucent(): Boolean {
    val activity = findActivity() ?: return false
    val attrs = activity.theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
    return try { attrs.getBoolean(0, false) } finally { attrs.recycle() }
}

class LocaleContextWrapper(base: Context, private val activityContext: Context) : ContextWrapper(base),
    androidx.lifecycle.LifecycleOwner,
    androidx.lifecycle.ViewModelStoreOwner,
    androidx.savedstate.SavedStateRegistryOwner,
    androidx.activity.result.ActivityResultRegistryOwner {

    /** The activity this wrapper stands in for: its base is a configuration context, not the activity. */
    val hostActivity: android.app.Activity? get() = activity

    private val activity: android.app.Activity? by lazy {
        var ctx = activityContext
        while (ctx is ContextWrapper) {
            if (ctx is android.app.Activity) {
                return@lazy ctx
            }
            ctx = ctx.baseContext
        }
        null
    }

    override fun startActivity(intent: Intent?) {
        activityContext.startActivity(intent)
    }

    override fun startActivity(intent: Intent?, options: Bundle?) {
        activityContext.startActivity(intent, options)
    }

    override val lifecycle: androidx.lifecycle.Lifecycle
        get() = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle 
            ?: (activityContext as androidx.lifecycle.LifecycleOwner).lifecycle

    override val viewModelStore: androidx.lifecycle.ViewModelStore
        get() = (activity as? androidx.lifecycle.ViewModelStoreOwner)?.viewModelStore 
            ?: (activityContext as androidx.lifecycle.ViewModelStoreOwner).viewModelStore

    override val savedStateRegistry: androidx.savedstate.SavedStateRegistry
        get() = (activity as? androidx.savedstate.SavedStateRegistryOwner)?.savedStateRegistry 
            ?: (activityContext as androidx.savedstate.SavedStateRegistryOwner).savedStateRegistry

    override val activityResultRegistry: androidx.activity.result.ActivityResultRegistry
        get() = (activity as? androidx.activity.result.ActivityResultRegistryOwner)?.activityResultRegistry 
            ?: (activityContext as androidx.activity.result.ActivityResultRegistryOwner).activityResultRegistry
}

fun Context.findActivity(): android.app.Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is android.app.Activity) {
            return ctx
        }
        // TailSocksTheme's LocalContext: its base chain ends at a configuration context, never
        // at the activity, which it keeps aside — follow that instead.
        if (ctx is LocaleContextWrapper) return ctx.hostActivity
        ctx = ctx.baseContext
    }
    return null
}
