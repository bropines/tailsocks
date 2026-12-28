package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.AccountManager
import io.github.bropines.tailscaled.core.ExitNodeApply
import io.github.bropines.tailscaled.core.ExitNodeSuggestion
import io.github.bropines.tailscaled.core.GlobalSettings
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

    override val stateDefinition = WidgetStateDef
    override val sizeMode = SizeMode.Exact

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
        val scale = widgetScale(model.scalePct)
        val font = androidx.glance.LocalContext.current.resources.configuration.fontScale.coerceAtLeast(1f)
        val width = size.width.value / scale
        val height = size.height.value / scale
        val status = widgetLabelWidth(model.statusText, font)
        when {
            size.width.value < 78f || size.height.value < 30f -> ServiceTiny(model)
            width >= 250f && height >= 170f -> ServiceWide(model)
            height >= 190f && width >= 56f + status * 22f -> ServiceTall(model)
            height >= 110f && width >= 48f + status * 18f -> ServiceCard(model, details = height >= 150f)
            width >= 86f + status * 14f -> ServiceBar(model)
            else -> ServiceCompact(model, width, font)
        }
    }

    @Composable
    private fun ServiceCompact(model: ServiceWidgetModel, width: Float, font: Float) {
        val s = widgetScale(model.scalePct)
        val context = androidx.glance.LocalContext.current
        val textWidth = width - 48f
        val statusSize = minOf(14f, (textWidth - 9f) / widgetLabelWidth(model.statusText, font).coerceAtLeast(1f))
        val full = statusSize >= 8f || (model.statusText.length <= 10 && width >= 100f * font)
        val profileSize = minOf(12f, textWidth / widgetLabelWidth(model.profile, font).coerceAtLeast(1f))
        val label = if (full) model.statusText else when (model.status.tone) {
            WidgetTone.ON -> context.getString(R.string.widget_short_on)
            WidgetTone.OFF -> context.getString(R.string.widget_short_off)
            WidgetTone.BUSY -> "…"
            WidgetTone.WARN -> "!"
        }
        Row(
            modifier = widgetSurface().padding(horizontal = (8f * s).dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
                    Text("●", style = TextStyle(color = toneColor(model.status.tone), fontSize = (8f * s).sp))
                    Spacer(GlanceModifier.width((3f * s).dp))
                    Text(label, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = ((if (full) statusSize.coerceAtLeast(10f) else 11f) * s).sp, fontWeight = FontWeight.Medium), maxLines = 1)
                }
                if (profileSize >= 8f && model.profile.isNotEmpty()) {
                    Text(model.profile, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = (profileSize.coerceAtLeast(10f) * s).sp), maxLines = 1)
                }
            }
            RoundToggle(model, diameter = 34)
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
    override val sizeMode = SizeMode.Exact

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
        val font = androidx.glance.LocalContext.current.resources.configuration.fontScale.coerceAtLeast(1f)
        val narrow = LocalSize.current.height < 155.dp && LocalSize.current.width.value < 60f * s + widgetLabelWidth(model.subtitle, 13f * s * font)
        Column(
            modifier = widgetSurface()
                .padding(start = (12f * s).dp, end = (12f * s).dp, top = (10f * s).dp, bottom = (6f * s).dp)
                .clickable(actionStartActivity<MainActivity>())
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(start = (4f * s).dp, bottom = (4f * s).dp),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = model.title,
                        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = ((if (narrow) 14f else 16f) * s).sp, fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                    if (!narrow) Text(
                        text = model.subtitle,
                        style = TextStyle(
                            color = if (model.active) GlanceTheme.colors.primary else GlanceTheme.colors.outline,
                            fontSize = (13f * s).sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 2
                    )
                }
                IconAction(
                    R.drawable.ic_widget_refresh, model.refreshLabel,
                    actionRunCallback<RefreshAllActionCallback>(), GlanceTheme.colors.onSurfaceVariant,
                    scale = s
                )
            }

            if (narrow) {
                Text(
                    text = model.compactSubtitle.ifEmpty { model.subtitle },
                    style = TextStyle(color = if (model.active) GlanceTheme.colors.primary else GlanceTheme.colors.outline, fontSize = (11f * s).sp),
                    modifier = GlanceModifier.padding(bottom = (4f * s).dp),
                    maxLines = 1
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

    override val stateDefinition = WidgetStateDef
    // Responsive supplies the size of the selected template, not the actual
    // available width. Use the launcher dimensions to decide which actions fit.
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        requestModelIfMissing(context, id, ::decodeProxyModel)
        // If the initial refresh fails, show the configured mode and a retry action.
        // Never substitute a working loopback address for a LAN or tailnet widget.
        val res = TailscaledService.localized(context)
        val fallback = ProxyWidgetMode.entries.associateWith { mode ->
            ProxyWidgetModel(
                mode = mode,
                modeBadge = res.getString(WidgetUpdates.proxyModeRes(mode)),
                title = res.getString(R.string.widget_proxy_title),
                emptyText = res.getString(R.string.widget_refresh),
                refreshLabel = res.getString(R.string.widget_refresh),
                scalePct = GlobalSettings.getWidgetScalePct(context),
            )
        }
        provideContent {
            val encoded = currentState(WidgetStateKeys.MODEL)
            val config = currentState(WidgetStateKeys.CONFIG)
            val mode = remember(config) { decodeProxyConfig(config).mode }
            val model = remember(encoded) { decodeProxyModel(encoded) }
            GlanceTheme {
                ProxyContent(model?.takeIf { it.mode == mode } ?: fallback.getValue(mode))
            }
        }
    }

    @Composable
    private fun ProxyContent(model: ProxyWidgetModel) {
        val size = LocalSize.current
        val scale = widgetScale(model.scalePct)
        val fontScale = androidx.glance.LocalContext.current.resources.configuration.fontScale
        val layout = proxyWidgetLayout(size.width.value, size.height.value, scale, fontScale, model)
        Column(
            modifier = widgetSurface()
                .padding(horizontal = layout.inset.dp, vertical = 2.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.Vertical.CenterVertically,
            ) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    if (layout.rows == 3 || layout.caption) {
                        Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
                            Text(model.title, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = (12f * layout.labelScale).sp, fontWeight = FontWeight.Bold), maxLines = 1)
                            Spacer(GlanceModifier.width((5f * layout.labelScale).dp))
                            Text(
                                model.modeBadge,
                                style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer, fontSize = (10f * layout.labelScale).sp, fontWeight = FontWeight.Medium),
                                modifier = chipSurface(GlanceTheme.colors.secondaryContainer)
                                    .padding(horizontal = (5f * layout.labelScale).dp, vertical = (2f * layout.labelScale).dp),
                                maxLines = 1,
                            )
                        }
                    }
                    if (layout.rows < 3) Address(model, layout, layout.labelScale)
                }
                if (layout.rows == 1) Actions(model, layout, scale)
                if (layout.refresh) {
                    IconAction(
                        R.drawable.ic_widget_refresh, model.refreshLabel,
                        actionRunCallback<RefreshAllActionCallback>(),
                        GlanceTheme.colors.onSurfaceVariant, layout.buttonScale,
                    )
                }
                if (model.showToggle) {
                    RoundToggle(model.status.tone, "${model.statusText}. ${model.toggleLabel}", 32, layout.buttonScale)
                }
            }
            if (layout.rows == 3) {
                Spacer(GlanceModifier.defaultWeight())
                Address(model, layout, scale)
            }
            if (layout.rows > 1 && model.available) {
                Spacer(GlanceModifier.defaultWeight())
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Vertical.CenterVertically,
                    horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
                ) {
                    Actions(model, layout, scale)
                }
            }
        }
    }

    @Composable
    private fun Address(model: ProxyWidgetModel, layout: ProxyWidgetLayout, scale: Float) {
        val label = when {
            !model.available -> model.emptyText
            layout.shortAddress -> "…:${model.port}"
            else -> model.hostPort
        }
        Text(
            text = label,
            style = TextStyle(
                color = if (model.available) GlanceTheme.colors.onSurface else GlanceTheme.colors.outline,
                fontSize = ((if (layout.rows == 1 && layout.chips) 11f else 12f) * scale).sp,
                fontFamily = if (model.available) FontFamily.Monospace else null,
            ),
            maxLines = if (layout.rows == 1 && layout.chips && LocalSize.current.height >= 48.dp) 2 else 1,
            modifier = if (model.available) GlanceModifier.clickable(copy(model, model.copyAllLabel, "all"))
                else GlanceModifier,
        )
    }

    private fun copy(model: ProxyWidgetModel, label: String, part: String): Action =
        actionRunCallback<CopyTextActionCallback>(
            actionParametersOf(
                paramCopyValue to model.hostPort,
                paramCopyLabel to label,
                paramCopyMode to model.mode.name,
                paramCopyPart to part,
                paramAccountId to model.accountId,
            )
        )

    @Composable
    private fun CopyChip(model: ProxyWidgetModel, label: String, part: String, scale: Float) {
        Text(
            text = label,
            style = TextStyle(
                color = GlanceTheme.colors.onSecondaryContainer,
                fontSize = (11f * scale).sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            modifier = chipSurface(GlanceTheme.colors.secondaryContainer)
                .padding(horizontal = (8f * scale).dp, vertical = (4f * scale).dp)
                .clickable(copy(model, label, part)),
        )
    }

    @Composable
    private fun Actions(model: ProxyWidgetModel, layout: ProxyWidgetLayout, scale: Float) {
        if (layout.chips) {
            Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
                CopyChip(model, model.copyIpLabel, "ip", scale)
                Spacer(GlanceModifier.width((4f * scale).dp))
                CopyChip(model, model.copyPortLabel, "port", scale)
                Spacer(GlanceModifier.width((4f * scale).dp))
                CopyChip(model, model.copyAllLabel, "all", scale)
            }
        } else if (layout.copyIcon) {
            Box(
                modifier = chipSurface(GlanceTheme.colors.secondaryContainer)
                    .size((30f * layout.buttonScale).dp)
                    .clickable(copy(model, model.copyAllLabel, "all")),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_copy),
                    contentDescription = model.copyAllLabel,
                    modifier = GlanceModifier.size((17f * layout.buttonScale).dp),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onSecondaryContainer),
                )
            }
        }
        if (layout.share) {
            IconAction(
                R.drawable.ic_widget_link,
                model.copyLinkLabel,
                actionRunCallback<CopySagerLinkActionCallback>(
                    actionParametersOf(
                        paramCopyValue to model.hostPort,
                        paramCopyLabel to model.copyLinkLabel,
                        paramCopyMode to model.mode.name,
                        paramAccountId to model.accountId,
                    )
                ),
                GlanceTheme.colors.primary, layout.buttonScale,
            )
            IconAction(
                R.drawable.ic_widget_qr,
                model.qrLabel,
                actionStartIntentActivity(
                    ProxyQrActivity.createIntent(
                        androidx.glance.LocalContext.current, model.mode, model.hostPort, model.accountId,
                    )
                ),
                GlanceTheme.colors.primary, layout.buttonScale,
            )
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

    override val stateDefinition = WidgetStateDef
    override val sizeMode = SizeMode.Exact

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
        val font = androidx.glance.LocalContext.current.resources.configuration.fontScale.coerceAtLeast(1f)
        val width = LocalSize.current.width.value / s
        val ipWidth = if (model.tailnetIp.isEmpty()) 0f else 40f + widgetLabelWidth(model.tailnetIp, 11f * font)
        val textWidth = width - 74f - ipWidth
        val wide = textWidth >= maxOf(75f, widgetLabelWidth(model.peersText, 11f * font))
        val summary = listOf(model.peersText, model.relayLabel).filter { it.isNotEmpty() }.joinToString(" · ")
            .takeIf { widgetLabelWidth(it, 11f * font) <= textWidth } ?: model.peersText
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
        private val TALL = DpSize(110.dp, 100.dp)
    }

    override val stateDefinition = WidgetStateDef
    override val sizeMode = SizeMode.Exact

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
            else -> AccountsBar(model)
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
                    actionParametersOf(paramAccountId to row.id)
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
        val font = androidx.glance.LocalContext.current.resources.configuration.fontScale.coerceAtLeast(1f)
        val accounts = model.accounts.sortedByDescending { it.active }
        val count = accountChipsThatFit(LocalSize.current.width.value, s, font, accounts.map { it.name })
        if (count == 0) {
            AccountsCompact(model)
            return
        }
        Row(
            modifier = widgetSurface()
                .padding(horizontal = (10f * s).dp, vertical = (6f * s).dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Row(modifier = GlanceModifier.defaultWeight(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                accounts.take(count).forEachIndexed { idx, row ->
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

/** Never mix a cached address with a different widget mode, profile or current credentials. */
private suspend fun checkedProxy(
    app: Context, id: GlanceId, parameters: ActionParameters,
): ProxyEndpoint? {
    val mode = ProxyWidgetMode.entries.firstOrNull { it.name == parameters[paramCopyMode] }
    val config = runCatching { getAppWidgetState(app, WidgetStateDef, id) }.getOrNull()
    if (mode == null || config == null || decodeProxyConfig(config[WidgetStateKeys.CONFIG]).mode != mode) {
        proxyTargetChanged(app)
        return null
    }
    return checkProxyTarget(app, ProxyShareTarget(
        mode, parameters[paramCopyValue].orEmpty(), parameters[paramAccountId].orEmpty()
    ))
}

/** Proxy chips carry the whole displayed endpoint. Pinned peer rows carry only their IP. */
class CopyTextActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        val label = parameters[paramCopyLabel].orEmpty()
        val value = if (parameters[paramCopyMode] == null) {
            parameters[paramCopyValue]?.takeIf { it.isNotBlank() } ?: return
        } else {
            val endpoint = checkedProxy(app, glanceId, parameters) ?: return
            when (parameters[paramCopyPart]) {
                "ip" -> endpoint.ip
                "port" -> endpoint.port
                "all" -> endpoint.hostPort
                else -> return
            }
        }
        withContext(Dispatchers.Main) {
            app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, value))
            toast(TailscaledService.localized(app).getString(R.string.copied_to_clipboard, value), app)
        }
    }
}

/** Credentials never enter the widget model or the launcher's pending intents. */
class CopySagerLinkActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        val endpoint = checkedProxy(app, glanceId, parameters) ?: return
        val label = parameters[paramCopyLabel].orEmpty()
        withContext(Dispatchers.Main) {
            val account = AccountManager.getActiveAccount(app)
            if (account.id != parameters[paramAccountId]) {
                proxyTargetChanged(app)
                return@withContext
            }
            val user = GlobalSettings.getString(app, "socks5_user", "")
            val pass = GlobalSettings.getString(app, "socks5_pass", "")
            val link = buildProxySagerLink(endpoint.hostPort, user, pass, account.name)
            if (user.isNotBlank() && pass.isNotBlank()) {
                SensitiveClipboard.copy(app, label, link)
            } else {
                app.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, link))
            }
            toast(TailscaledService.localized(app).getString(R.string.widget_proxy_link_copied), app)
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

        val selected = withContext(Dispatchers.IO) {
            synchronized(AccountManager) {
                AccountManager.getAccounts(app).firstOrNull { it.id == targetId }?.also {
                    AccountManager.setActiveAccount(app, it.id)
                }
            }
        }
        if (selected == null) {
            WidgetUpdates.request(app, force = true)
            return
        }
        toast(res.getString(R.string.widget_accounts_switched_format, selected.name.ifEmpty { targetId }), app)
    }
}

// Both transfer widgets use the same event-driven cache as the service widgets.
@kotlinx.serialization.Serializable
internal data class TransferWidgetModel(
    val title: String,
    val rows: List<String>,
    val targets: List<Boolean>,
    val compactRows: List<String>,
    val drop: String,
    val share: String,
    val scale: Int,
    val locale: String,
    val night: Boolean?
)

private fun decodeTransfers(encoded: String?) = encoded?.let {
    runCatching { io.github.bropines.tailscaled.core.AppJson.decodeFromString(TransferWidgetModel.serializer(), it) }.getOrNull()
}

internal abstract class TransferWidget(private val send: Boolean) : GlanceAppWidget() {
    override val stateDefinition = WidgetStateDef
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val fallback = TransferWidgetModel(context.getString(if (send) R.string.transfer_send else R.string.transfer_history),
            emptyList(), emptyList(), emptyList(), "Taildrop", "TailShare", 100, "", null)
        requestModelIfMissing(context, id, ::decodeTransfers)
        provideContent {
            val encoded = currentState(WidgetStateKeys.MODEL)
            val model = remember(encoded) { decodeTransfers(encoded) } ?: fallback
            GlanceTheme {
                val s = widgetScale(model.scale)
                val font = s * context.resources.configuration.fontScale.coerceAtLeast(1f)
                val h = LocalSize.current.height.value
                val width = LocalSize.current.width.value
                val layout = transferWidgetLayout(h, font, send)
                Column(modifier = widgetSurface().padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.Vertical.CenterVertically) {
                    if (layout.heading) {
                        Text(model.title, maxLines = 1, style = TextStyle(color = GlanceTheme.colors.onSurface,
                            fontWeight = FontWeight.Bold, fontSize = (14 * s).sp))
                        Spacer(GlanceModifier.height(5.dp))
                    }
                    model.rows.take(layout.rows).forEachIndexed { index, label ->
                        val share = model.targets.getOrNull(index) ?: false
                        Row(GlanceModifier.fillMaxWidth().height(layout.line.dp)
                            .clickable(actionStartIntentActivity(transferIntent(context, share, false))),
                            verticalAlignment = Alignment.Vertical.CenterVertically) {
                            val compact = if (widgetLabelWidth(label, 12 * font) <= width - 20) label
                                else model.compactRows.getOrNull(index) ?: label
                            Text(compact, maxLines = 1, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = (12 * s).sp))
                        }
                    }
                    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                        for (share in listOf(false, true)) {
                            if (share) Spacer(GlanceModifier.width(6.dp))
                            val label = if (share) model.share else model.drop
                            val textSize = minOf(13f * s, (width - 38f) / 2 / widgetLabelWidth(label, 1f).coerceAtLeast(1f)
                                / context.resources.configuration.fontScale).coerceAtLeast(9f)
                            Box(GlanceModifier.defaultWeight().height(layout.button.dp)
                                .cornerRadius(18.dp).background(if (send) GlanceTheme.colors.primary else GlanceTheme.colors.primaryContainer)
                                .clickable(actionStartIntentActivity(transferIntent(context, share, send))),
                                contentAlignment = Alignment.Center) {
                                Text(label, maxLines = 1, style = TextStyle(color = if (send) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onPrimaryContainer,
                                    fontSize = textSize.sp, fontWeight = FontWeight.Medium))
                            }
                        }
                    }
                }
            }
        }
    }
}

internal class TransferHistoryWidget : TransferWidget(false)
internal class TransferSendWidget : TransferWidget(true)

class TransferHistoryWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TransferHistoryWidget()
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        WidgetUpdates.repaintFromSystem(this, context)
}

class TransferSendWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TransferSendWidget()
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) =
        WidgetUpdates.repaintFromSystem(this, context)
}
