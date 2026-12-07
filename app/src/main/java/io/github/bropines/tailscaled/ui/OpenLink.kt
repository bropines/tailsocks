package io.github.bropines.tailscaled.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.Feature
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.tryStartActivity
import io.github.bropines.tailscaled.ui.theme.findActivity

/*
 * A link on a device with nowhere to open it. A row of the credits, the licences or the issue
 * report opens a page in the browser; a television has none as often as not, and OK on such a
 * row did nothing. Where no browser answers, the row shows its address instead — large, and as a
 * QR code for the phone in the viewer's hand, the way a peer's address is shown (PeerShow.kt).
 */

/** An address to read instead of open: [title] says whose it is. */
internal class ShownLink(val title: String, val url: String)

/*
 * Where a page opens is a setting (Appearance → Open links): a sheet over the app — the
 * browser's own partial Custom Tab, half the screen, pulled up to full or swiped away to come
 * back (the way Seenly opens results) — a full Custom Tab, or the browser app. Either tab is
 * the person's own browser with its sign-ins, which the app never sees. Each falls back to the
 * next: a browser without partial tabs (they need Chrome 107 or one like it) opens the full tab,
 * one without Custom Tabs the plain way, and a device with no browser shows the address.
 */

/** What a row that links to a web page does: [open] it, or [show] where it is. */
internal class LinkOpener(
    private val context: Context,
    private val browser: Boolean,
    private val onShow: (ShownLink) -> Unit,
) {
    /**
     * Opens [url] where the setting says, and shows it, named [title], where nothing can.
     * True when it was opened, which is when the screen it was opened from may be left.
     */
    fun open(url: String, title: String): Boolean {
        if (browser) {
            val uri = Uri.parse(url)
            val mode = GlobalSettings.getLinkOpening(context)
            val tabBrowser = if (mode == "browser") null else LoginBrowser.on(context)
            if (tabBrowser != null) {
                val activity = context.findActivity()
                if (mode == "sheet" && activity != null && openSheet(activity, uri, tabBrowser)) return true
                if (openTab(activity, uri, tabBrowser)) return true
            }
            if (context.tryStartActivity(Intent(Intent.ACTION_VIEW, uri))) return true
        }
        show(url, title)
        return false
    }

    /**
     * The partial tab. Started for a result, which is what lets a browser show a tab of less
     * than the whole screen without a session bound first; a browser that does not do partial
     * tabs opens it full, which is still the right page.
     */
    private fun openSheet(activity: Activity, uri: Uri, pkg: String): Boolean = runCatching {
        val height = (activity.resources.displayMetrics.heightPixels * SHEET_FRACTION).toInt()
        val tab = CustomTabsIntent.Builder()
            .setInitialActivityHeightPx(height, CustomTabsIntent.ACTIVITY_HEIGHT_ADJUSTABLE)
            .setToolbarCornerRadiusDp(16) // the most Custom Tabs accepts
            .setShowTitle(true)
            .build()
        tab.intent.setPackage(pkg)
        tab.intent.data = uri
        @Suppress("DEPRECATION") // a partial tab has to be started for a result
        activity.startActivityForResult(tab.intent, PARTIAL_TAB_REQUEST)
        coverWhileOpen(activity)
    }.isSuccess

    /**
     * A scrim over the app while the partial tab is open, as under every other sheet here. A
     * partial tab passes a touch above it through to the app, so a tap meant to put the page
     * away pressed whatever was under the finger; on the scrim it closes the tab instead
     * (finishActivity: we started it), and the app is never touched. Taken away when the app is
     * back in front — the tab swiped away, closed or, for a browser that opened it full, left.
     */
    private fun coverWhileOpen(activity: Activity) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        val owner = activity as? LifecycleOwner ?: return
        val scrim = View(activity).apply {
            setBackgroundColor(Color.argb(0x52, 0, 0, 0))
            alpha = 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { activity.finishActivity(PARTIAL_TAB_REQUEST) }
        }
        decor.addView(scrim, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        scrim.animate().alpha(1f).setDuration(200).start()
        owner.lifecycle.addObserver(object : LifecycleEventObserver {
            // An observer added to a resumed screen is handed ON_RESUME at once, before the tab
            // is even up: only a resume after the tab paused the screen counts.
            private var paused = false
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_PAUSE) paused = true
                if (!(event == Lifecycle.Event.ON_RESUME && paused) && event != Lifecycle.Event.ON_DESTROY) return
                source.lifecycle.removeObserver(this)
                scrim.setOnClickListener(null)
                scrim.isClickable = false
                scrim.animate().alpha(0f).setDuration(150).withEndAction { decor.removeView(scrim) }.start()
            }
        })
    }

    private fun openTab(activity: Activity?, uri: Uri, pkg: String): Boolean = runCatching {
        val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
        tab.intent.setPackage(pkg)
        if (activity == null) tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        tab.launchUrl(activity ?: context, uri)
    }.isSuccess

    private companion object {
        /** Of the screen's height, as in Seenly: the page, with the app still in sight above it. */
        const val SHEET_FRACTION = 0.68
        const val PARTIAL_TAB_REQUEST = 7101
    }

    /** The address, whether or not a browser could open it. */
    fun show(url: String, title: String) = onShow(ShownLink(title, url))
}

/**
 * A [LinkOpener] and the dialog it shows an address in. Called where the strings of a window of
 * its own are resolved — the parent composition, not a dialog's slot (see wrapContextWithLocale).
 * The browser is asked of the system, so a television with one installed opens links as a phone
 * does; a launch that finds no handler shows the address too.
 */
@Composable
internal fun rememberLinkOpener(): LinkOpener {
    val context = LocalContext.current
    val browser = Feature.BROWSER.offered()
    val strings = rememberShownValueStrings()
    val label = stringResource(R.string.link_address)
    var shown by remember { mutableStateOf<ShownLink?>(null) }
    shown?.let { link ->
        ValueDialog(
            title = link.title,
            values = listOf(ShownValue(label, link.url, qr = true)),
            strings = strings,
            onDismiss = { shown = null },
        )
    }
    return remember(context, browser) { LinkOpener(context, browser) { shown = it } }
}
