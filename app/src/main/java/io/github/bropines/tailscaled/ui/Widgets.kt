package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.AccountManager
import io.github.bropines.tailscaled.core.ExitNodeApply
import io.github.bropines.tailscaled.core.ExitNodeSuggestion
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.NetAddr
import io.github.bropines.tailscaled.core.ProxyState
import io.github.bropines.tailscaled.core.TailscaledService

import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.glance.Button
import androidx.glance.ButtonDefaults
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.action.actionStartActivity as actionStartIntentActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The two home-screen widgets. They draw their stored model (WidgetModels.kt) and nothing
// else: no daemon, preference or resource lookup happens inside a composition, because a
// Glance session recomposes on every update. WidgetUpdates builds and stores the models.

private val paramExitAccount = ActionParameters.Key<String>("exit_account_id")
val paramExitNodeId = ActionParameters.Key<String>("exit_node_id")
val paramExitNodeIp = ActionParameters.Key<String>("exit_node_ip")
val paramExitNodeName = ActionParameters.Key<String>("exit_node_name")
val paramTailnetIp = ActionParameters.Key<String>("tailnet_ip")
val paramCopyValue = ActionParameters.Key<String>("copy_value")
val paramCopyLabel = ActionParameters.Key<String>("copy_label")
val paramCopyMode = ActionParameters.Key<String>("copy_mode")
val paramCopyPart = ActionParameters.Key<String>("copy_part")
val paramAccountId = ActionParameters.Key<String>("account_id")
val paramAccountName = ActionParameters.Key<String>("account_name")

/** The widget's card: the launcher's background and corner radius on Android 12+, a rounded shape of ours below. */
@Composable
private fun widgetSurface(): GlanceModifier {
    val base = GlanceModifier.fillMaxSize().appWidgetBackground()
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        base.background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(android.R.dimen.system_app_widget_background_radius)
    } else {
        base.background(ImageProvider(R.drawable.widget_round_bg), colorFilter = ColorFilter.tint(GlanceTheme.colors.widgetBackground))
    }
}

@Composable
private fun toneColor(tone: WidgetTone): ColorProvider = when (tone) {
    WidgetTone.ON -> GlanceTheme.colors.primary
    WidgetTone.OFF -> GlanceTheme.colors.outline
    WidgetTone.BUSY -> GlanceTheme.colors.tertiary
    WidgetTone.WARN -> GlanceTheme.colors.error
}

/** The round toggle's fill and glyph for [tone]. */
@Composable
private fun toneFill(tone: WidgetTone): Pair<ColorProvider, ColorProvider> = when (tone) {
    WidgetTone.ON -> GlanceTheme.colors.primary to GlanceTheme.colors.onPrimary
    WidgetTone.OFF -> GlanceTheme.colors.surfaceVariant to GlanceTheme.colors.onSurfaceVariant
    WidgetTone.BUSY -> GlanceTheme.colors.tertiaryContainer to GlanceTheme.colors.onTertiaryContainer
    WidgetTone.WARN -> GlanceTheme.colors.errorContainer to GlanceTheme.colors.onErrorContainer
}

/** A compact rounded chip modifier matching the widgets' card style across API levels. */
@Composable
private fun chipSurface(fill: ColorProvider): GlanceModifier =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        GlanceModifier.background(fill).cornerRadius(8.dp)
    } else {
        GlanceModifier.background(ImageProvider(R.drawable.widget_row_bg), colorFilter = ColorFilter.tint(fill))
    }

@Composable
private fun LoadingContent() {
    Box(modifier = widgetSurface(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = GlanceTheme.colors.primary)
    }
}

private fun widgetScale(scalePct: Int): Float =
    scalePct.coerceIn(GlobalSettings.WIDGET_SCALE_MIN, GlobalSettings.WIDGET_SCALE_MAX) / 100f

/** A small icon button: the refresh in a header. */
@Composable
private fun IconAction(icon: Int, label: String, onClick: Action, tint: ColorProvider, scale: Float = 1f) {
    Box(
        modifier = GlanceModifier.size((32f * scale).dp).clickable(onClick),
        contentAlignment = Alignment.Center
    ) {
        Image(
            provider = ImageProvider(icon),
            contentDescription = label,
            modifier = GlanceModifier.size((20f * scale).dp),
            colorFilter = ColorFilter.tint(tint)
        )
    }
}

/** The power toggle as a disc, coloured by the connection's tone. */
@Composable
private fun RoundToggle(tone: WidgetTone, contentDescription: String, diameter: Int, scale: Float = 1f) {
    val (fill, glyph) = toneFill(tone)
    val d = diameter * scale
    Box(
        modifier = GlanceModifier
            .size(d.dp)
            .background(ImageProvider(R.drawable.widget_circle), colorFilter = ColorFilter.tint(fill))
            .clickable(actionRunCallback<ToggleServiceActionCallback>()),
        contentAlignment = Alignment.Center
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_widget_power),
            contentDescription = contentDescription,
            modifier = GlanceModifier.size((d / 2f).dp),
            colorFilter = ColorFilter.tint(glyph)
        )
    }
}

@Composable
private fun RoundToggle(model: ServiceWidgetModel, diameter: Int) =
    RoundToggle(model.status.tone, "${model.statusText}. ${model.toggleLabel}", diameter, widgetScale(model.scalePct))

/** A stored model, read once outside the composition: none means the widget asks for one. */
private suspend fun requestModelIfMissing(context: Context, id: GlanceId, decode: (String?) -> Any?) {
    val stored = runCatching { getAppWidgetState(context, WidgetStateDef, id)[WidgetStateKeys.MODEL] }.getOrNull()
    if (decode(stored) == null) {
        WidgetUpdates.refresh(context, force = true)
    }
}

private suspend fun toast(text: String, context: Context) = withContext(Dispatchers.Main) {
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

// ----------------------------------------------------------------
// The switch: 1×1 round toggle, 2×1/4×1 bar, 2×2 card, larger cards
// ----------------------------------------------------------------
class ServiceToggleWidget : GlanceAppWidget() {

    companion object {
        private val TINY = DpSize(48.dp, 48.dp)
        private val BAR = DpSize(110.dp, 48.dp)
        private val CARD = DpSize(110.dp, 100.dp)
        private val DETAILED = DpSize(110.dp, 150.dp)
        private val TALL = DpSize(110.dp, 190.dp)
        private val WIDE = DpSize(250.dp, 170.dp)
    }

    override val stateDefinition = WidgetStateDef
    // Each layout is drawn into whatever box the launcher has, so a breakpoint is the height
    // its content needs, not a hope: below it the next smaller layout is used.
    override val sizeMode = SizeMode.Responsive(setOf(TINY, BAR, CARD, DETAILED, TALL, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        requestModelIfMissing(context, id, ::decodeServiceModel)
        provideContent {
            val encoded = currentState(WidgetStateKeys.MODEL)
            val model = remember(encoded) { decodeServiceModel(encoded) }
            GlanceTheme {
                if (model == null) LoadingContent() else ServiceContent(model)
            }
        }
    }

    @Composable
    private fun ServiceContent(model: ServiceWidgetModel) {
        val size = LocalSize.current
        when {
            size.width < BAR.width -> ServiceTiny(model)
            size.height < CARD.height -> ServiceBar(model)
            size.width >= WIDE.width && size.height >= WIDE.height -> ServiceWide(model)
            size.height >= TALL.height -> ServiceTall(model)
            else -> ServiceCard(model, details = size.height >= DETAILED.height)
        }
    }

    @Composable
    private fun ServiceTiny(model: ServiceWidgetModel) {
        Box(
            modifier = GlanceModifier.fillMaxSize().appWidgetBackground(),
            contentAlignment = Alignment.Center
        ) {
            RoundToggle(model, diameter = 48)
        }
    }

    @Composable
    private fun ServiceBar(model: ServiceWidgetModel) {
        val s = widgetScale(model.scalePct)
        Row(
            modifier = widgetSurface()
                .padding(horizontal = (12f * s).dp, vertical = (6f * s).dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                StatusLine(model, 14)
                Text(
                    text = model.profile,
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = (12f * s).sp),
                    maxLines = 1
                )
            }
            Spacer(GlanceModifier.width((8f * s).dp))
            RoundToggle(model, diameter = 36)
        }
    }

    /** A small card: the state, the profile, with room the details, and the button. */
    @Composable
    private fun ServiceCard(model: ServiceWidgetModel, details: Boolean) {
        val s = widgetScale(model.scalePct)
        Column(
            modifier = widgetSurface()
                .padding(horizontal = (14f * s).dp, vertical = (12f * s).dp)
                .clickable(actionStartActivity<MainActivity>())
        ) {
            StatusLine(model, 18)
            Text(
                text = model.profile,
                style = TextStyle(color = GlanceTheme.colors.primary, fontSize = (13f * s).sp, fontWeight = FontWeight.Medium),
                maxLines = 1
            )
            if (details && (model.exitLabel.isNotEmpty() || model.tailnetIp.isNotEmpty())) {
                Spacer(GlanceModifier.defaultWeight())
                Details(model)
            }
            Spacer(GlanceModifier.defaultWeight())
            ToggleButton(model, height = 40)
        }
    }

    /**
     * A 2×2 and taller: the state large, the profile under it, the details in the middle and a
     * tall button; what is left over is shared between the groups rather than pooled in one gap.
     */
    @Composable
    private fun ServiceTall(model: ServiceWidgetModel) {
        val s = widgetScale(model.scalePct)
        Column(
            modifier = widgetSurface()
                .padding(horizontal = (16f * s).dp, vertical = (14f * s).dp)
                .clickable(actionStartActivity<MainActivity>())
        ) {
            BrandRow(model)
            Spacer(GlanceModifier.defaultWeight())
            StatusLine(model, 22)
            Text(
                text = model.profile,
                style = TextStyle(color = GlanceTheme.colors.primary, fontSize = (14f * s).sp, fontWeight = FontWeight.Medium),
                maxLines = 1
            )
            if (model.exitLabel.isNotEmpty() || model.tailnetIp.isNotEmpty()) {
                Spacer(GlanceModifier.defaultWeight())
                Details(model)
            }
            Spacer(GlanceModifier.defaultWeight())
            ToggleButton(model, height = 48)
        }
    }

    /** A wide card: the same story on the left, the round toggle large on the right. */
    @Composable
    private fun ServiceWide(model: ServiceWidgetModel) {
        val s = widgetScale(model.scalePct)
        Row(
            modifier = widgetSurface()
                .padding(horizontal = (18f * s).dp, vertical = (16f * s).dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Column(modifier = GlanceModifier.defaultWeight().fillMaxHeight()) {
                BrandRow(model)
                Spacer(GlanceModifier.defaultWeight())
                StatusLine(model, 24)
                Text(
                    text = model.profile,
                    style = TextStyle(color = GlanceTheme.colors.primary, fontSize = (15f * s).sp, fontWeight = FontWeight.Medium),
                    maxLines = 1
                )
                Spacer(GlanceModifier.defaultWeight())
                Details(model)
            }
            Spacer(GlanceModifier.width((16f * s).dp))
            RoundToggle(model, diameter = 72)
        }
    }

    /** "TailSocks" and the refresh button, quiet, above the state. */
    @Composable
    private fun BrandRow(model: ServiceWidgetModel) {
        val s = widgetScale(model.scalePct)
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
            Text(
                text = "TailSocks",
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = (13f * s).sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight()
            )
            IconAction(
                R.drawable.ic_widget_refresh, model.refreshLabel,
                actionRunCallback<RefreshAllActionCallback>(), GlanceTheme.colors.onSurfaceVariant,
                scale = s
            )
        }
    }

    /** The exit node and the tailnet address (tap to copy), when there are any. */
    @Composable
    private fun Details(model: ServiceWidgetModel) {
        val s = widgetScale(model.scalePct)
        Column {
            if (model.exitLabel.isNotEmpty()) {
                Text(
                    text = model.exitLabel,
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (14f * s).sp),
                    maxLines = 1
                )
            }
            if (model.tailnetIp.isNotEmpty()) {
                Row(
                    modifier = GlanceModifier.padding(top = (2f * s).dp).clickable(
                        actionRunCallback<CopyTailnetIpActionCallback>(actionParametersOf(paramTailnetIp to model.tailnetIp))
                    ),
                    verticalAlignment = Alignment.Vertical.CenterVertically
                ) {
                    Text(
                        text = model.tailnetIp,
                        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = (14f * s).sp, fontFamily = FontFamily.Monospace),
                        maxLines = 1
                    )
                    Spacer(GlanceModifier.width((6f * s).dp))
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_copy),
                        contentDescription = model.copyLabel,
                        modifier = GlanceModifier.size((16f * s).dp),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant)
                    )
                }
            }
        }
    }

    @Composable
    private fun ToggleButton(model: ServiceWidgetModel, height: Int) {
        val s = widgetScale(model.scalePct)
        Button(
            text = model.toggleLabel,
            onClick = actionRunCallback<ToggleServiceActionCallback>(),
            colors = ButtonDefaults.buttonColors(
                backgroundColor = if (model.on) GlanceTheme.colors.error else GlanceTheme.colors.primary,
                contentColor = if (model.on) GlanceTheme.colors.onError else GlanceTheme.colors.onPrimary
            ),
            style = TextStyle(fontSize = (16f * s).sp, fontWeight = FontWeight.Medium),
            modifier = GlanceModifier.fillMaxWidth().height((height * s).dp),
            maxLines = 1
        )
    }

    /** The coloured dot and the state, at [sizeSp]. */
    @Composable
    private fun StatusLine(model: ServiceWidgetModel, sizeSp: Int) {
        val s = widgetScale(model.scalePct)
        Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
            Text(text = "●", style = TextStyle(color = toneColor(model.status.tone), fontSize = (sizeSp * 2f / 3f * s).sp))
            Spacer(GlanceModifier.width((sizeSp / 3f * s).dp))
            Text(
                text = model.statusText,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = (sizeSp * s).sp,
                    fontWeight = if (sizeSp >= 18) FontWeight.Bold else FontWeight.Medium
                ),
                maxLines = 1
            )
        }
    }
}

/**
 * The system's update — the widget placed, the 30-minute period, a locale change — repaints
 * from what the app knows without asking the daemon. Glance's own onUpdate would redraw the
 * stored model as it is, stale after a reboot or a killed process.
 */
class ServiceToggleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ServiceToggleWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        WidgetUpdates.repaintFromSystem(this, context)
}

// ----------------------------------------------------------------
// The exit node: a scrolling list under a fixed header
// ----------------------------------------------------------------
class ExitNodeToggleWidget : GlanceAppWidget() {

    private companion object {
        const val ID_DIRECT = 1L
        const val ID_BEST = 2L
        /** Node rows sit above the two fixed ones, whatever their ID hashes to. */
        const val ID_NODES = 0x1_0000_0000L
    }

    override val stateDefinition = WidgetStateDef
    // The list scrolls and fills whatever height the launcher gives it, so the layout does
    // not depend on the size the launcher reports — HyperOS scales widgets, and a row count
    // worked out from the reported size left one node and a dead band in a 2×2.
    override val sizeMode = SizeMode.Single

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        requestModelIfMissing(context, id, ::decodeExitModel)
        provideContent {
            val encoded = currentState(WidgetStateKeys.MODEL)
            val model = remember(encoded) { decodeExitModel(encoded) }
            GlanceTheme {
                if (model == null) LoadingContent() else ExitContent(model)
            }
        }
    }

    @Composable
    private fun ExitContent(model: ExitWidgetModel) {
        val s = widgetScale(model.scalePct)
        Column(
            modifier = widgetSurface()
                .padding(start = (12f * s).dp, end = (12f * s).dp, top = (10f * s).dp, bottom = (6f * s).dp)
                .clickable(actionStartActivity<MainActivity>())
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(start = (4f * s).dp, bottom = (8f * s).dp),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = model.title,
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (16f * s).sp, fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                    Text(
                        text = model.subtitle,
                        style = TextStyle(
                            color = if (model.active) GlanceTheme.colors.primary else GlanceTheme.colors.outline,
                            fontSize = (13f * s).sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                }
                IconAction(
                    R.drawable.ic_widget_refresh, model.refreshLabel,
                    actionRunCallback<RefreshAllActionCallback>(), GlanceTheme.colors.onSurfaceVariant,
                    scale = s
                )
            }

            LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                item(ID_DIRECT) {
                    ExitRowView(
                        title = "${if (model.active) "○" else "●"}  ${model.directLabel}",
                        detail = null,
                        selected = !model.active,
                        dimmed = false,
                        scale = s,
                        onClick = selectAction(model.accountId, "", "", "")
                    )
                }
                if (model.bestLabel.isNotEmpty()) {
                    item(ID_BEST) {
                        ExitRowView("★  ${model.bestLabel}", null, selected = false, dimmed = false, scale = s,
                            onClick = actionRunCallback<SelectBestExitNodeActionCallback>(actionParametersOf(paramExitAccount to model.accountId)))
                    }
                }
                items(model.rows, itemId = { ID_NODES + it.id.hashCode() }) { row ->
                    ExitRowView(
                        title = "${if (row.selected) "●" else "○"}  ${row.name}",
                        detail = if (row.online == false) "${row.ip} · ${model.offlineLabel}" else row.ip,
                        selected = row.selected,
                        dimmed = row.online == false,
                        scale = s,
                        onClick = selectAction(model.accountId, row.id, row.ip, row.name)
                    )
                }
                if (model.rows.isEmpty()) {
                    item(ID_NODES - 1) {
                        Text(
                            text = model.emptyText,
                            style = TextStyle(color = GlanceTheme.colors.outline, fontSize = (13f * s).sp),
                            modifier = GlanceModifier.padding(horizontal = (4f * s).dp, vertical = (8f * s).dp),
                            maxLines = 2
                        )
                    }
                }
            }
        }
    }

    private fun selectAction(accountId: String, id: String, ip: String, name: String): Action =
        actionRunCallback<SelectExitNodeActionCallback>(
            actionParametersOf(paramExitAccount to accountId, paramExitNodeId to id, paramExitNodeIp to ip, paramExitNodeName to name)
        )

    /** One row: a rounded tile, its name and, for a node, its address under it. */
    @Composable
    private fun ExitRowView(title: String, detail: String?, selected: Boolean, dimmed: Boolean, scale: Float, onClick: Action) {
        val fill = when {
            selected -> GlanceTheme.colors.primary
            dimmed -> GlanceTheme.colors.surfaceVariant
            else -> GlanceTheme.colors.secondaryContainer
        }
        val ink = when {
            selected -> GlanceTheme.colors.onPrimary
            dimmed -> GlanceTheme.colors.outline
            else -> GlanceTheme.colors.onSecondaryContainer
        }
        val tile = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            GlanceModifier.background(fill).cornerRadius(12.dp)
        } else {
            GlanceModifier.background(ImageProvider(R.drawable.widget_row_bg), colorFilter = ColorFilter.tint(fill))
        }
        // The gap under each row is padding of its own item: a lazy list has no spacing.
        Box(modifier = GlanceModifier.fillMaxWidth().padding(bottom = (6f * scale).dp)) {
            Column(
                modifier = tile.fillMaxWidth()
                    .height(((if (detail == null) 44f else 54f) * scale).dp)
                    .padding(horizontal = (14f * scale).dp)
                    .clickable(onClick),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Text(
                    text = title,
                    style = TextStyle(color = ink, fontSize = (15f * scale).sp, fontWeight = FontWeight.Medium),
                    maxLines = 1
                )
                if (detail != null) {
                    Text(
                        text = detail,
                        style = TextStyle(color = ink, fontSize = (12f * scale).sp),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/** See [ServiceToggleWidgetReceiver]. */
class ExitNodeToggleWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ExitNodeToggleWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        WidgetUpdates.repaintFromSystem(this, context)
}

// ----------------------------------------------------------------
// Proxy info: compact 2×1, 4×1 bar, and taller 4×2 card
// ----------------------------------------------------------------
class ProxyInfoWidget : GlanceAppWidget() {

    companion object {
        private val COMPACT = DpSize(110.dp, 40.dp)
        private val BAR = DpSize(180.dp, 40.dp)
        private val TALL = DpSize(180.dp, 100.dp)
    }

    override val stateDefinition = WidgetStateDef
    override val sizeMode = SizeMode.Responsive(setOf(COMPACT, BAR, TALL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val fallback = runCatching {
            val socks5 = GlobalSettings.getString(context, "socks5", GlobalSettings.DEFAULT_SOCKS5)
            val endpoint = resolveProxyEndpoint(ProxyWidgetMode.LOCAL, socks5, false, null, "", false)
            ProxyWidgetModel(
                mode = ProxyWidgetMode.LOCAL,
                modeBadge = context.getString(R.string.widget_proxy_mode_local),
                title = context.getString(R.string.widget_proxy_title),
                ip = endpoint.ip,
                port = endpoint.port,
                hostPort = endpoint.hostPort,
                available = endpoint.available,
                copyIpLabel = context.getString(R.string.widget_proxy_copy_ip),
                copyPortLabel = context.getString(R.string.widget_proxy_copy_port),
                copyAllLabel = context.getString(R.string.widget_proxy_copy_all),
                copyLinkLabel = context.getString(R.string.widget_proxy_copy_link),
                qrLabel = context.getString(R.string.widget_proxy_show_qr),
                refreshLabel = context.getString(R.string.widget_refresh),
            )
        }.getOrNull()
        requestModelIfMissing(context, id, ::decodeProxyModel)
        provideContent {
            val encoded = currentState(WidgetStateKeys.MODEL)
            val model = remember(encoded) { decodeProxyModel(encoded) } ?: fallback
            GlanceTheme {
                if (model == null) LoadingContent() else ProxyContent(model)
            }
        }
    }

    @Composable
    private fun ProxyContent(model: ProxyWidgetModel) {
        val size = LocalSize.current
        when {
            size.height >= TALL.height -> ProxyTall(model)
            size.width >= BAR.width -> ProxyBar(model)
            else -> ProxyCompact(model)
        }
    }

    @Composable
    private fun ModeBadge(text: String, scale: Float) {
        Text(
            text = text,
            style = TextStyle(
                color = GlanceTheme.colors.onSecondaryContainer,
                fontSize = (10f * scale).sp,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1,
            modifier = chipSurface(GlanceTheme.colors.secondaryContainer)
                .padding(horizontal = (6f * scale).dp, vertical = (2f * scale).dp)
        )
    }

    @Composable
    private fun CopyChip(label: String, value: String, mode: ProxyWidgetMode, part: String, enabled: Boolean, scale: Float) {
        val fill = if (enabled) GlanceTheme.colors.secondaryContainer else GlanceTheme.colors.surfaceVariant
        val ink = if (enabled) GlanceTheme.colors.onSecondaryContainer else GlanceTheme.colors.outline
        val base = chipSurface(fill).padding(horizontal = (8f * scale).dp, vertical = (4f * scale).dp)
        val mod = if (enabled) {
            base.clickable(
                actionRunCallback<CopyTextActionCallback>(
                    actionParametersOf(
                        paramCopyValue to value,
                        paramCopyLabel to label,
                        paramCopyMode to mode.name,
                        paramCopyPart to part
                    )
                )
            )
        } else {
            base
        }
        Text(
            text = label,
            style = TextStyle(color = ink, fontSize = (11f * scale).sp, fontWeight = FontWeight.Medium),
            maxLines = 1,
            modifier = mod
        )
    }

    /** 2×1 compact: badge, address or muted error, and copy IP:Port + refresh. */
    @Composable
    private fun ProxyCompact(model: ProxyWidgetModel) {
        val s = widgetScale(model.scalePct)
        Row(
            modifier = widgetSurface()
                .padding(horizontal = (10f * s).dp, vertical = (6f * s).dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
                    Text(
                        text = model.title,
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (12f * s).sp, fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                    Spacer(GlanceModifier.width((4f * s).dp))
                    ModeBadge(model.modeBadge, s)
                }
                Text(
                    text = if (model.available) model.hostPort else model.emptyText,
                    style = TextStyle(
                        color = if (model.available) GlanceTheme.colors.onSurfaceVariant else GlanceTheme.colors.outline,
                        fontSize = (11f * s).sp,
                        fontFamily = if (model.available) FontFamily.Monospace else null
                    ),
                    maxLines = 1
                )
            }
            if (model.showToggle) {
                Spacer(GlanceModifier.width((4f * s).dp))
                RoundToggle(model.status.tone, "${model.statusText}. ${model.toggleLabel}", diameter = 30, scale = s)
            } else if (model.available) {
                Spacer(GlanceModifier.width((4f * s).dp))
                IconAction(
                    R.drawable.ic_widget_copy,
                    model.copyAllLabel,
                    actionRunCallback<CopyTextActionCallback>(
                        actionParametersOf(
                            paramCopyValue to model.hostPort,
                            paramCopyLabel to model.copyAllLabel,
                            paramCopyMode to model.mode.name,
                            paramCopyPart to "all"
                        )
                    ),
                    GlanceTheme.colors.primary,
                    scale = s
                )
            } else {
                IconAction(
                    R.drawable.ic_widget_refresh,
                    model.refreshLabel,
                    actionRunCallback<RefreshAllActionCallback>(),
                    GlanceTheme.colors.onSurfaceVariant,
                    scale = s
                )
            }
        }
    }

    /** 4×1 bar: title + badge + IP:Port on the left, copy chips + refresh (+ optional toggle) on the right. */
    @Composable
    private fun ProxyBar(model: ProxyWidgetModel) {
        val s = widgetScale(model.scalePct)
        Row(
            modifier = widgetSurface()
                .padding(horizontal = (12f * s).dp, vertical = (6f * s).dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
                    Text(
                        text = model.title,
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (13f * s).sp, fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                    Spacer(GlanceModifier.width((6f * s).dp))
                    ModeBadge(model.modeBadge, s)
                }
                Text(
                    text = if (model.available) model.hostPort else model.emptyText,
                    style = TextStyle(
                        color = if (model.available) GlanceTheme.colors.onSurfaceVariant else GlanceTheme.colors.outline,
                        fontSize = (12f * s).sp,
                        fontFamily = if (model.available) FontFamily.Monospace else null
                    ),
                    maxLines = 1
                )
            }
            Spacer(GlanceModifier.width((6f * s).dp))
            if (model.available) {
                CopyChip(model.copyIpLabel, model.ip, model.mode, "ip", enabled = true, scale = s)
                Spacer(GlanceModifier.width((4f * s).dp))
                CopyChip(model.copyPortLabel, model.port, model.mode, "port", enabled = true, scale = s)
                Spacer(GlanceModifier.width((4f * s).dp))
                CopyChip(model.copyAllLabel, model.hostPort, model.mode, "all", enabled = true, scale = s)
                Spacer(GlanceModifier.width((2f * s).dp))
                IconAction(
                    R.drawable.ic_widget_link,
                    model.copyLinkLabel,
                    actionRunCallback<CopySagerLinkActionCallback>(
                        actionParametersOf(
                            paramCopyValue to model.hostPort,
                            paramCopyLabel to model.copyLinkLabel,
                            paramCopyMode to model.mode.name,
                        )
                    ),
                    GlanceTheme.colors.primary,
                    scale = s
                )
                IconAction(
                    R.drawable.ic_widget_qr,
                    model.qrLabel,
                    actionStartIntentActivity(
                        ProxyQrActivity.createIntent(androidx.glance.LocalContext.current, model.mode, model.ip)
                    ),
                    GlanceTheme.colors.primary,
                    scale = s
                )
            }
            IconAction(
                R.drawable.ic_widget_refresh,
                model.refreshLabel,
                actionRunCallback<RefreshAllActionCallback>(),
                GlanceTheme.colors.onSurfaceVariant,
                scale = s
            )
            if (model.showToggle) {
                Spacer(GlanceModifier.width((2f * s).dp))
                RoundToggle(model.status.tone, "${model.statusText}. ${model.toggleLabel}", diameter = 32, scale = s)
            }
        }
    }

    /** Taller card: header with badge + refresh (+ optional toggle), prominent address, full copy chip row. */
    @Composable
    private fun ProxyTall(model: ProxyWidgetModel) {
        val s = widgetScale(model.scalePct)
        Column(
            modifier = widgetSurface()
                .padding(horizontal = (14f * s).dp, vertical = (12f * s).dp)
                .clickable(actionStartActivity<MainActivity>())
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                Row(modifier = GlanceModifier.defaultWeight(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                    Text(
                        text = model.title,
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (15f * s).sp, fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                    Spacer(GlanceModifier.width((6f * s).dp))
                    ModeBadge(model.modeBadge, s)
                }
                IconAction(
                    R.drawable.ic_widget_refresh,
                    model.refreshLabel,
                    actionRunCallback<RefreshAllActionCallback>(),
                    GlanceTheme.colors.onSurfaceVariant,
                    scale = s
                )
                if (model.showToggle) {
                    Spacer(GlanceModifier.width((4f * s).dp))
                    RoundToggle(model.status.tone, "${model.statusText}. ${model.toggleLabel}", diameter = 34, scale = s)
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            Text(
                text = if (model.available) model.hostPort else model.emptyText,
                style = TextStyle(
                    color = if (model.available) GlanceTheme.colors.onSurface else GlanceTheme.colors.outline,
                    fontSize = (if (model.available) 16f else 13f).let { it * s }.sp,
                    fontWeight = if (model.available) FontWeight.Medium else FontWeight.Normal,
                    fontFamily = if (model.available) FontFamily.Monospace else null
                ),
                maxLines = 2
            )
            if (model.showToggle) {
                Row(
                    modifier = GlanceModifier.padding(top = (2f * s).dp),
                    verticalAlignment = Alignment.Vertical.CenterVertically
                ) {
                    Text(text = "●", style = TextStyle(color = toneColor(model.status.tone), fontSize = (9f * s).sp))
                    Spacer(GlanceModifier.width((4f * s).dp))
                    Text(
                        text = model.statusText,
                        style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = (12f * s).sp),
                        maxLines = 1
                    )
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                CopyChip(model.copyIpLabel, model.ip, model.mode, "ip", enabled = model.available, scale = s)
                Spacer(GlanceModifier.width((6f * s).dp))
                CopyChip(model.copyPortLabel, model.port, model.mode, "port", enabled = model.available, scale = s)
                Spacer(GlanceModifier.width((6f * s).dp))
                CopyChip(model.copyAllLabel, model.hostPort, model.mode, "all", enabled = model.available, scale = s)
                Spacer(GlanceModifier.defaultWeight())
                if (model.available) {
                    IconAction(
                        R.drawable.ic_widget_link,
                        model.copyLinkLabel,
                        actionRunCallback<CopySagerLinkActionCallback>(
                            actionParametersOf(
                                paramCopyValue to model.hostPort,
                                paramCopyLabel to model.copyLinkLabel,
                                paramCopyMode to model.mode.name,
                            )
                        ),
                        GlanceTheme.colors.primary,
                        scale = s
                    )
                    IconAction(
                        R.drawable.ic_widget_qr,
                        model.qrLabel,
                        actionStartIntentActivity(
                            ProxyQrActivity.createIntent(androidx.glance.LocalContext.current, model.mode, model.ip)
                        ),
                        GlanceTheme.colors.primary,
                        scale = s
                    )
                }
            }
        }
    }
}

/** See [ServiceToggleWidgetReceiver]. */
class ProxyInfoWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ProxyInfoWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        WidgetUpdates.repaintFromSystem(this, context)
}

// ----------------------------------------------------------------
// Mesh pulse: 2×1 or 4×1 tailnet health summary
// ----------------------------------------------------------------
class MeshPulseWidget : GlanceAppWidget() {

    companion object {
        private val COMPACT = DpSize(110.dp, 40.dp)
        private val WIDE = DpSize(180.dp, 40.dp)
    }

    override val stateDefinition = WidgetStateDef
    override val sizeMode = SizeMode.Responsive(setOf(COMPACT, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val fallback = PulseWidgetModel(
            title = context.getString(R.string.widget_pulse_title),
            statusText = context.getString(R.string.status_stopped),
            refreshLabel = context.getString(R.string.widget_refresh),
            copyLabel = context.getString(R.string.widget_copy_ip),
        )
        requestModelIfMissing(context, id, ::decodePulseModel)
        provideContent {
            val encoded = currentState(WidgetStateKeys.MODEL)
            val model = remember(encoded) { decodePulseModel(encoded) } ?: fallback
            GlanceTheme {
                PulseContent(model)
            }
        }
    }

    @Composable
    private fun PulseContent(model: PulseWidgetModel) {
        val s = widgetScale(model.scalePct)
        val wide = LocalSize.current.width >= WIDE.width
        val summary = listOf(model.peersText, model.relayLabel).filter { it.isNotEmpty() }.joinToString(" · ")
        Row(
            modifier = widgetSurface()
                .padding(horizontal = (12f * s).dp, vertical = (6f * s).dp)
                .clickable(actionStartActivity<TailnetMapActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Text(text = "●", style = TextStyle(color = toneColor(model.status.tone), fontSize = (12f * s).sp))
            Spacer(GlanceModifier.width((8f * s).dp))
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = if (wide) model.title else (model.peersText.ifEmpty { model.statusText }),
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (13f * s).sp, fontWeight = FontWeight.Bold),
                    maxLines = 1
                )
                Text(
                    text = if (wide) summary.ifEmpty { model.statusText } else (model.relayLabel.ifEmpty { model.tailnetIp }),
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = (11f * s).sp),
                    maxLines = 1
                )
            }
            if (wide && model.tailnetIp.isNotEmpty()) {
                Spacer(GlanceModifier.width((6f * s).dp))
                Row(
                    modifier = chipSurface(GlanceTheme.colors.secondaryContainer)
                        .padding(horizontal = (8f * s).dp, vertical = (4f * s).dp)
                        .clickable(
                            actionRunCallback<CopyTailnetIpActionCallback>(
                                actionParametersOf(paramTailnetIp to model.tailnetIp)
                            )
                        ),
                    verticalAlignment = Alignment.Vertical.CenterVertically
                ) {
                    Text(
                        text = model.tailnetIp,
                        style = TextStyle(
                            color = GlanceTheme.colors.onSecondaryContainer,
                            fontSize = (11f * s).sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                    Spacer(GlanceModifier.width((4f * s).dp))
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_copy),
                        contentDescription = model.copyLabel,
                        modifier = GlanceModifier.size((14f * s).dp),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer)
                    )
                }
            }
            IconAction(
                R.drawable.ic_widget_refresh,
                model.refreshLabel,
                actionRunCallback<RefreshAllActionCallback>(),
                GlanceTheme.colors.onSurfaceVariant,
                scale = s
            )
        }
    }
}

class MeshPulseWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MeshPulseWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        WidgetUpdates.repaintFromSystem(this, context)
}

// ----------------------------------------------------------------
// Account switcher: 2×1, 4×1, or 2×2 saved profiles
// ----------------------------------------------------------------
class AccountSwitcherWidget : GlanceAppWidget() {

    companion object {
        private val COMPACT = DpSize(110.dp, 40.dp)
        private val BAR = DpSize(180.dp, 40.dp)
        private val TALL = DpSize(110.dp, 100.dp)
    }

    override val stateDefinition = WidgetStateDef
    override val sizeMode = SizeMode.Responsive(setOf(COMPACT, BAR, TALL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val fallback = runCatching {
            val active = AccountManager.getActiveAccount(context).id
            AccountsWidgetModel(
                title = context.getString(R.string.widget_accounts_title),
                running = ProxyState.isActualRunning(context),
                refreshLabel = context.getString(R.string.widget_refresh),
                accounts = AccountManager.getAccounts(context).map { AccountRow(it.id, it.name, it.id == active) },
            )
        }.getOrNull()
        requestModelIfMissing(context, id, ::decodeAccountsModel)
        provideContent {
            val encoded = currentState(WidgetStateKeys.MODEL)
            val model = remember(encoded) { decodeAccountsModel(encoded) } ?: fallback
            GlanceTheme {
                if (model == null) LoadingContent() else AccountsContent(model)
            }
        }
    }

    @Composable
    private fun AccountsContent(model: AccountsWidgetModel) {
        val size = LocalSize.current
        when {
            size.height >= TALL.height -> AccountsTall(model)
            size.width >= BAR.width -> AccountsBar(model)
            else -> AccountsCompact(model)
        }
    }

    @Composable
    private fun AccountChip(row: AccountRow, scale: Float, fillWidth: Boolean = false) {
        val fill = if (row.active) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer
        val ink = if (row.active) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSecondaryContainer
        val base = chipSurface(fill)
            .padding(horizontal = (10f * scale).dp, vertical = (6f * scale).dp)
            .clickable(
                actionRunCallback<SwitchAccountActionCallback>(
                    actionParametersOf(paramAccountId to row.id, paramAccountName to row.name)
                )
            )
        Row(
            modifier = if (fillWidth) base.fillMaxWidth() else base,
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Text(
                text = "${if (row.active) "●" else "○"}  ${row.name}",
                style = TextStyle(color = ink, fontSize = (12f * scale).sp, fontWeight = if (row.active) FontWeight.Bold else FontWeight.Medium),
                maxLines = 1
            )
        }
    }

    @Composable
    private fun AccountsCompact(model: AccountsWidgetModel) {
        val s = widgetScale(model.scalePct)
        val active = model.accounts.firstOrNull { it.active }
        Row(
            modifier = widgetSurface()
                .padding(horizontal = (10f * s).dp, vertical = (6f * s).dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = model.title,
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = (10f * s).sp, fontWeight = FontWeight.Medium),
                    maxLines = 1
                )
                Text(
                    text = active?.name.orEmpty(),
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (13f * s).sp, fontWeight = FontWeight.Bold),
                    maxLines = 1
                )
            }
            if (model.statusHint.isNotEmpty()) {
                Text(text = "●", style = TextStyle(color = GlanceTheme.colors.primary, fontSize = (10f * s).sp))
            }
        }
    }

    @Composable
    private fun AccountsBar(model: AccountsWidgetModel) {
        val s = widgetScale(model.scalePct)
        Row(
            modifier = widgetSurface()
                .padding(horizontal = (10f * s).dp, vertical = (6f * s).dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Row(modifier = GlanceModifier.defaultWeight(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                model.accounts.take(3).forEachIndexed { idx, row ->
                    if (idx > 0) Spacer(GlanceModifier.width((6f * s).dp))
                    AccountChip(row, scale = s)
                }
            }
            IconAction(
                R.drawable.ic_widget_refresh,
                model.refreshLabel,
                actionRunCallback<RefreshAllActionCallback>(),
                GlanceTheme.colors.onSurfaceVariant,
                scale = s
            )
        }
    }

    @Composable
    private fun AccountsTall(model: AccountsWidgetModel) {
        val s = widgetScale(model.scalePct)
        Column(
            modifier = widgetSurface()
                .padding(start = (12f * s).dp, end = (12f * s).dp, top = (10f * s).dp, bottom = (6f * s).dp)
                .clickable(actionStartActivity<MainActivity>())
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(start = (2f * s).dp, bottom = (6f * s).dp),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = model.title,
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (15f * s).sp, fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                    if (model.statusHint.isNotEmpty()) {
                        Text(
                            text = model.statusHint,
                            style = TextStyle(color = GlanceTheme.colors.outline, fontSize = (11f * s).sp),
                            maxLines = 1
                        )
                    }
                }
                IconAction(
                    R.drawable.ic_widget_refresh,
                    model.refreshLabel,
                    actionRunCallback<RefreshAllActionCallback>(),
                    GlanceTheme.colors.onSurfaceVariant,
                    scale = s
                )
            }
            LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                items(model.accounts, itemId = { it.id.hashCode().toLong() }) { row ->
                    Box(modifier = GlanceModifier.fillMaxWidth().padding(bottom = (6f * s).dp)) {
                        AccountChip(row, scale = s, fillWidth = true)
                    }
                }
            }
        }
    }
}

class AccountSwitcherWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = AccountSwitcherWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        WidgetUpdates.repaintFromSystem(this, context)
}

// ----------------------------------------------------------------
// Pinned peers: scrollable 2×2 or 4×2 peer list
// ----------------------------------------------------------------
class PinnedPeersWidget : GlanceAppWidget() {

    override val stateDefinition = WidgetStateDef
    override val sizeMode = SizeMode.Single

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val fallback = PinnedPeersWidgetModel(
            title = context.getString(R.string.widget_pinned_peers_title),
            emptyText = context.getString(R.string.widget_pinned_peers_empty),
            refreshLabel = context.getString(R.string.widget_refresh),
            copyLabel = context.getString(R.string.widget_pinned_peers_copy_ip),
            offlineLabel = context.getString(R.string.widget_offline),
        )
        requestModelIfMissing(context, id, ::decodePinnedPeersModel)
        provideContent {
            val encoded = currentState(WidgetStateKeys.MODEL)
            val model = remember(encoded) { decodePinnedPeersModel(encoded) } ?: fallback
            GlanceTheme {
                PinnedPeersContent(model)
            }
        }
    }

    @Composable
    private fun PinnedPeersContent(model: PinnedPeersWidgetModel) {
        val s = widgetScale(model.scalePct)
        Column(
            modifier = widgetSurface()
                .padding(start = (12f * s).dp, end = (12f * s).dp, top = (10f * s).dp, bottom = (6f * s).dp)
                .clickable(actionStartActivity<PeersActivity>())
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(start = (4f * s).dp, bottom = (8f * s).dp),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = model.title,
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (15f * s).sp, fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                    Text(
                        text = model.subtitle,
                        style = TextStyle(color = GlanceTheme.colors.outline, fontSize = (12f * s).sp),
                        maxLines = 1
                    )
                }
                IconAction(
                    R.drawable.ic_widget_refresh,
                    model.refreshLabel,
                    actionRunCallback<RefreshAllActionCallback>(),
                    GlanceTheme.colors.onSurfaceVariant,
                    scale = s
                )
            }
            LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                items(model.rows, itemId = { it.id.hashCode().toLong() }) { row ->
                    val fill = if (row.online) GlanceTheme.colors.secondaryContainer else GlanceTheme.colors.surfaceVariant
                    val ink = if (row.online) GlanceTheme.colors.onSecondaryContainer else GlanceTheme.colors.outline
                    Box(modifier = GlanceModifier.fillMaxWidth().padding(bottom = (6f * s).dp)) {
                        Column(
                            modifier = chipSurface(fill)
                                .fillMaxWidth()
                                .padding(horizontal = (12f * s).dp, vertical = (8f * s).dp)
                                .clickable(
                                    actionRunCallback<CopyTextActionCallback>(
                                        actionParametersOf(
                                            paramCopyValue to row.ip,
                                            paramCopyLabel to model.copyLabel,
                                        )
                                    )
                                )
                        ) {
                            Text(
                                text = "${if (row.online) "●" else "○"}  ${row.name}",
                                style = TextStyle(color = ink, fontSize = (14f * s).sp, fontWeight = FontWeight.Medium),
                                maxLines = 1
                            )
                            Text(
                                text = if (row.online) row.ip else "${row.ip} · ${model.offlineLabel}",
                                style = TextStyle(color = ink, fontSize = (11f * s).sp, fontFamily = FontFamily.Monospace),
                                maxLines = 1
                            )
                        }
                    }
                }
                if (model.rows.isEmpty()) {
                    item(0L) {
                        Text(
                            text = model.emptyText,
                            style = TextStyle(color = GlanceTheme.colors.outline, fontSize = (13f * s).sp),
                            modifier = GlanceModifier.padding(horizontal = (4f * s).dp, vertical = (8f * s).dp),
                            maxLines = 2
                        )
                    }
                }
            }
        }
    }
}

class PinnedPeersWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PinnedPeersWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        WidgetUpdates.repaintFromSystem(this, context)
}

// ----------------------------------------------------------------
// Action callbacks
// ----------------------------------------------------------------

/** The refresh button: a pass now, the exit-node list read afresh, every instance repainted. */
class RefreshAllActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetUpdates.refresh(context, force = true, live = WidgetUpdates.Live.NOW)
    }
}

/**
 * Start/Stop, decided on what is happening when tapped — never on what an older render
 * showed — and shown as Starting…/Stopping… on every instance until the service gets there.
 */
class ToggleServiceActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        val start = withContext(Dispatchers.IO) { WidgetUpdates.beginToggle(app) }
        WidgetUpdates.refresh(app, live = WidgetUpdates.Live.NEVER)

        ProxyState.setUserState(app, start)
        val intent = Intent(app, TailscaledService::class.java).apply {
            action = if (start) "START_ACTION" else "STOP_ACTION"
        }
        try {
            // Foreground for both, as the tile does: the stop path enters the foreground first,
            // and a plain start of a service that is not running is refused from the background.
            ContextCompat.startForegroundService(app, intent)
        } catch (e: Exception) {
            Log.w("Widgets", "The service did not take the widget's ${intent.action}: ${e.message}")
            WidgetUpdates.cancelToggle(app)
            WidgetUpdates.refresh(app, live = WidgetUpdates.Live.NEVER)
        }
    }
}

class SelectExitNodeActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        val id = parameters[paramExitNodeId].orEmpty()
        val ip = parameters[paramExitNodeIp].orEmpty()
        val name = parameters[paramExitNodeName].orEmpty().ifEmpty { ip }

        val accountId = parameters[paramExitAccount].orEmpty()
        val result = withContext(Dispatchers.IO) { ExitNodeApply.select(app, id, ip, accountId = accountId) }
        val res = TailscaledService.localized(app)
        val message = when (result) {
            ExitNodeApply.Result.Applied ->
                if (ip.isEmpty()) res.getString(R.string.widget_toast_exit_disabled)
                else res.getString(R.string.widget_toast_exit_routing_format, name)
            ExitNodeApply.Result.Incomplete -> {
                // The account changed before repaint or this is a row from an older build.
                WidgetUpdates.refresh(app, live = WidgetUpdates.Live.NOW)
                res.getString(R.string.widget_toast_exit_unknown)
            }
            is ExitNodeApply.Result.Refused -> res.getString(R.string.settings_local_api_error_format, result.message)
        }
        toast(message, app)
    }
}

/**
 * "Best exit node" on the widget: asks the daemon for its recommendation and selects that
 * node exactly as its own button would; with none to be had, a toast says why. Asked when
 * tapped, not when drawn: a widget is rendered on its own schedule and the answer moves.
 */
class SelectBestExitNodeActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        when (val best = withContext(Dispatchers.IO) { ExitNodeSuggestion.fetch() }) {
            is ExitNodeSuggestion.Outcome.Suggested -> SelectExitNodeActionCallback().onAction(
                context, glanceId,
                actionParametersOf(
                    paramExitAccount to parameters[paramExitAccount].orEmpty(),
                    paramExitNodeId to best.id, paramExitNodeIp to best.ip, paramExitNodeName to best.name
                )
            )
            is ExitNodeSuggestion.Outcome.Unavailable ->
                toast(TailscaledService.localized(context).getString(bestExitNodeReasonRes(best.reason)), context.applicationContext)
        }
    }
}

/** The tailnet address on the switch: to the clipboard, with the app's usual toast. */
class CopyTailnetIpActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val ip = parameters[paramTailnetIp].orEmpty()
        if (ip.isEmpty()) return
        val app = context.applicationContext
        val res = TailscaledService.localized(app)
        withContext(Dispatchers.Main) {
            app.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(res.getString(R.string.widget_copy_ip), ip))
            Toast.makeText(app, res.getString(R.string.copied_to_clipboard, ip), Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Generalized copy action for widget chips (IP, Port, IP:Port).
 * When copying a LAN/Wi-Fi address, re-checks [io.github.bropines.tailscaled.core.NetAddr.lanIpv4]
 * so a stale IP after a network switch is never copied silently.
 */
class CopyTextActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val rawValue = parameters[paramCopyValue].orEmpty()
        if (rawValue.isEmpty()) return
        val label = parameters[paramCopyLabel].orEmpty()
        val mode = parameters[paramCopyMode]
        val part = parameters[paramCopyPart]
        val app = context.applicationContext
        val res = TailscaledService.localized(app)

        var valueToCopy = rawValue
        var changedToast: String? = null
        if (mode == ProxyWidgetMode.LAN.name && (part == "ip" || part == "all")) {
            val freshLan = withContext(Dispatchers.IO) { io.github.bropines.tailscaled.core.NetAddr.lanIpv4() }
            if (freshLan.isNullOrBlank()) {
                WidgetUpdates.request(app)
                toast(res.getString(R.string.widget_proxy_unavailable_no_lan_ip), app)
                return
            }
            val expectedIp = if (part == "all") io.github.bropines.tailscaled.core.NetAddr.host(rawValue) else rawValue
            if (freshLan != expectedIp) {
                valueToCopy = if (part == "all") {
                    val port = io.github.bropines.tailscaled.core.NetAddr.port(rawValue)
                    if (port != null) "$freshLan:$port" else freshLan
                } else {
                    freshLan
                }
                changedToast = res.getString(R.string.widget_proxy_lan_changed_toast, valueToCopy)
                WidgetUpdates.request(app)
            }
        }

        withContext(Dispatchers.Main) {
            app.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(label, valueToCopy))
            Toast.makeText(
                app,
                changedToast ?: res.getString(R.string.copied_to_clipboard, valueToCopy),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

/**
 * Copies the SagerNet SOCKS5 share link for [ProxyInfoWidget].
 * Credentials and active account name are read at tap time so secrets are never
 * persisted inside widget preferences.
 */
class CopySagerLinkActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val rawEndpoint = parameters[paramCopyValue].orEmpty()
        if (rawEndpoint.isEmpty()) return
        val label = parameters[paramCopyLabel].orEmpty()
        val mode = parameters[paramCopyMode]
        val app = context.applicationContext
        val res = TailscaledService.localized(app)

        var endpoint = rawEndpoint
        var changedToast: String? = null
        if (mode == ProxyWidgetMode.LAN.name) {
            if (!GlobalSettings.isLanAccessEnabled(app)) {
                WidgetUpdates.request(app)
                toast(res.getString(R.string.widget_proxy_unavailable_lan_disabled), app)
                return
            }
            val freshLan = withContext(Dispatchers.IO) { NetAddr.lanIpv4() }
            if (freshLan.isNullOrBlank()) {
                WidgetUpdates.request(app)
                toast(res.getString(R.string.widget_proxy_unavailable_no_lan_ip), app)
                return
            }
            val expectedIp = NetAddr.host(rawEndpoint)
            if (freshLan != expectedIp) {
                val port = NetAddr.port(rawEndpoint)
                endpoint = if (port != null) "$freshLan:$port" else freshLan
                changedToast = res.getString(R.string.widget_proxy_lan_changed_toast, endpoint)
                WidgetUpdates.request(app)
            }
        }

        val user = GlobalSettings.getString(app, "socks5_user", "")
        val pass = GlobalSettings.getString(app, "socks5_pass", "")
        val account = AccountManager.getActiveAccount(app).name
        val link = buildProxySagerLink(endpoint, user, pass, account)
        val sensitive = user.isNotBlank() && pass.isNotBlank()

        withContext(Dispatchers.Main) {
            if (sensitive) {
                SensitiveClipboard.copy(app, label, link)
            } else {
                app.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(label, link))
            }
            Toast.makeText(
                app,
                changedToast ?: res.getString(R.string.widget_proxy_link_copied),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

/**
 * Switches the active account when the daemon is stopped; when running, opens
 * [MainActivity] so the user confirms instead of silently killing a live tunnel.
 */
class SwitchAccountActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val targetId = parameters[paramAccountId].orEmpty()
        if (targetId.isEmpty()) return
        val targetName = parameters[paramAccountName].orEmpty()
        val app = context.applicationContext
        val res = TailscaledService.localized(app)

        if (withContext(Dispatchers.IO) { ProxyState.isActualRunning(app) }) {
            withContext(Dispatchers.Main) {
                Toast.makeText(app, res.getString(R.string.widget_accounts_running_toast), Toast.LENGTH_SHORT).show()
                app.startActivity(
                    Intent(app, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                )
            }
            return
        }

        withContext(Dispatchers.IO) {
            AccountManager.setActiveAccount(app, targetId)
        }
        toast(res.getString(R.string.widget_accounts_switched_format, targetName.ifEmpty { targetId }), app)
    }
}
