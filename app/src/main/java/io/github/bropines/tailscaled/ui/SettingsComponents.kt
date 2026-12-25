package io.github.bropines.tailscaled.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import io.github.bropines.tailscaled.models.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.decodeFromString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import appctr.Appctr

/**
 * True while a Settings section stands its cards in columns, on a pane wide
 * enough for two: the columns space the cards, and a section's own long card
 * splits its rows in two. A phone never sets it.
 */
internal val LocalSettingsColumns = staticCompositionLocalOf { false }

/** The narrowest a column of Settings cards gets before the section keeps one column. */
internal val SettingsColumnWidth = 360.dp

/**
 * The space between two cards of a section. In a phone's single column it is
 * this spacer; in columns ([LocalSettingsColumns]) the columns keep the cards
 * apart, and a spacer there would stand in a column as a card of its own.
 */
@Composable
fun SettingsCardGap() {
    if (!LocalSettingsColumns.current) Spacer(Modifier.height(12.dp))
}

@Composable
fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            content()
        }
    }
}

/** The draft survives a tab change, but never goes into saved instance state. */
@Stable
internal class ControlProxyDraft(context: Context) {
    var type by mutableStateOf(GlobalSettings.getCPField(context, "type", "SOCKS5"))
    var host by mutableStateOf(GlobalSettings.getCPField(context, "host"))
    var port by mutableStateOf(GlobalSettings.getCPField(context, "port"))
    var user by mutableStateOf(GlobalSettings.getCPField(context, "user"))
    var pass by mutableStateOf(GlobalSettings.getCPField(context, "pass"))
    val effectivePort get() = port.ifEmpty { if (type == "SOCKS5") "1080" else "8080" }
    val valid get() = validControlProxy(type, host.trim(), effectivePort)
    private fun fields() = listOf(type, host, port, user, pass)
    private var saved by mutableStateOf(fields())
    val dirty get() = saved != fields()
    val savedEndpoint: String? get() {
        val (scheme, address, number) = saved
        if (address.isBlank()) return null
        val defaultPort = if (scheme == "SOCKS5") "1080" else "8080"
        return "$scheme · $address:${number.ifBlank { defaultPort }}"
    }

    fun save(context: Context) {
        host = host.trim()
        GlobalSettings.saveControlProxy(context, type, host, port, user, pass)
        saved = fields()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ControlProxyEditor(draft: ControlProxyDraft, active: Boolean, onApply: () -> Unit) = with(draft) {
    val context = LocalContext.current
    var importUri by remember { mutableStateOf("") }
    var presets by remember { mutableStateOf(GlobalSettings.getCPPresets(context)) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var presetName by remember { mutableStateOf("") }

    val copiesLink = Feature.CLIPBOARD_ACTIONS.offered()
    // Strings resolved in the parent composition — see wrapContextWithLocale().
    val strSettingsProxyImport = stringResource(R.string.settings_proxy_import)
    val strSettingsProxyCdPasteParse = stringResource(R.string.settings_proxy_cd_paste_parse)
    val strSettingsProxyPresetAddChip = stringResource(R.string.settings_proxy_preset_add_chip)
    val strSettingsControlProxyType = stringResource(R.string.settings_control_proxy_type)
    val strSettingsControlProxyHost = stringResource(R.string.settings_control_proxy_host)
    val strSettingsControlProxyPort = stringResource(R.string.settings_control_proxy_port)
    val strSettingsControlProxyUsername = stringResource(R.string.settings_control_proxy_username)
    val strSettingsControlProxyPassword = stringResource(R.string.settings_control_proxy_password)
    val strSettingsProxyCopyBtn = stringResource(R.string.settings_proxy_copy_btn)
    val strActionCancel = stringResource(R.string.action_cancel)
    val title = stringResource(R.string.settings_control_proxy_title)
    Column(Modifier.fillMaxWidth().settingAnchor(title)) {
        // Import Section. PageTextField, here and below: five fields in a column are
        // a page of them, which a remote crosses on its way to the buttons.
        PageTextField(
            value = importUri,
            onValueChange = { importUri = it },
            label = strSettingsProxyImport,
            placeholder = "socks5://user:pass@host:port",
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            trailingIcon = {
                IconButton(onClick = {
                    val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clipData = if (importUri.isBlank()) clipboardManager.primaryClip else null
                    val clipboardText = if (clipData != null && clipData.itemCount > 0) {
                        clipData.getItemAt(0).text?.toString()?.trim()
                    } else null

                    val linkToParse = if (importUri.isBlank() && !clipboardText.isNullOrEmpty()) {
                        importUri = clipboardText
                        clipboardText
                    } else {
                        importUri.trim()
                    }

                    if (linkToParse.isNotEmpty()) {
                        val parsed = GlobalSettings.parseProxyUri(linkToParse)
                        if (parsed != null) {
                            type = parsed["type"] ?: "SOCKS5"
                            host = parsed["host"] ?: ""
                            port = parsed["port"] ?: ""
                            user = parsed["user"] ?: ""
                            pass = parsed["pass"] ?: ""
                            importUri = ""
                            Toast.makeText(context, context.getString(R.string.settings_proxy_parsed_success), Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, context.getString(R.string.settings_proxy_import_error), Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(context, context.getString(R.string.settings_proxy_clipboard_empty), Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Icon(Icons.Default.ContentPaste, contentDescription = strSettingsProxyCdPasteParse)
                }
            }
        )
        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InputChip(
                selected = false,
                onClick = {
                    if (valid) {
                        presetName = "$host:$effectivePort"
                        showSavePresetDialog = true
                    } else {
                        Toast.makeText(context, context.getString(R.string.settings_proxy_preset_fill_fields_error), Toast.LENGTH_SHORT).show()
                    }
                },
                label = { Text(strSettingsProxyPresetAddChip) },
                leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp)) }
            )

            presets.forEach { preset ->
                InputChip(
                    selected = false,
                    onClick = {
                        type = preset.type
                        host = preset.host
                        port = preset.port
                        user = preset.user
                        pass = preset.pass
                    },
                    label = { Text(preset.name) },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                val updated = presets.filter { it != preset }
                                presets = updated
                                GlobalSettings.saveCPPresets(context, updated)
                            },
                            modifier = Modifier.size(16.dp)
                        ) {
                            Icon(Icons.Default.Close, null, modifier = Modifier.size(12.dp))
                        }
                    }
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Column(modifier = Modifier.fillMaxWidth()) {
            Text(strSettingsControlProxyType, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            val proxyTypes = listOf("SOCKS5", "HTTP", "HTTPS")
            val selectedProxyTypeIdx = proxyTypes.indexOf(type).coerceAtLeast(0)
            SlidingSegmentedChips(
                options = proxyTypes,
                selectedIndex = selectedProxyTypeIdx,
                onOptionSelected = { idx -> type = proxyTypes[idx] },
                modifier = Modifier.fillMaxWidth(),
                height = 36.dp
            )
        }
        Spacer(Modifier.height(16.dp))

        PageTextField(value = host, onValueChange = { host = it }, label = strSettingsControlProxyHost, trailingIcon = { CopyIcon(strSettingsControlProxyHost, host.trim().removeSurrounding("[", "]")) }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)
        PageTextField(
            value = port,
            onValueChange = { newValue ->
                val digits = newValue.filter { it.isDigit() }
                if (digits.length <= 5) {
                    val num = digits.toIntOrNull()
                    if (num == null || num <= 65535) {
                        port = digits
                    }
                }
            },
            label = strSettingsControlProxyPort,
            trailingIcon = { CopyIcon(strSettingsControlProxyPort, effectivePort) },
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            placeholder = if (type == "SOCKS5") "1080" else "8080",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        PageTextField(value = user, onValueChange = { user = it }, label = strSettingsControlProxyUsername, trailingIcon = { CopyIcon(strSettingsControlProxyUsername, user, true) }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)
        PageTextField(value = pass, onValueChange = { pass = it }, label = strSettingsControlProxyPassword,
            trailingIcon = { CopyIcon(strSettingsControlProxyPassword, pass, true) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium)

        if (copiesLink && valid) {
            CopyButtons(type, listOf(
                CopyPart(stringResource(R.string.copy_endpoint), "${host.trim()}:$effectivePort"),
                CopyPart(strSettingsProxyCopyBtn, GlobalSettings.buildProxyUri(type, host.trim(), effectivePort, user, pass),
                    sensitive = user.isNotEmpty(), link = true)
            ))
        }
        if (host.isNotEmpty() && !valid) {
            Text(stringResource(R.string.control_proxy_invalid), color = MaterialTheme.colorScheme.error)
        }
        Button(
            enabled = valid && dirty,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            onClick = { save(context); onApply() }
        ) { Text(stringResource(if (active) R.string.settings_proxy_apply else R.string.action_save)) }
    }

    if (showSavePresetDialog) {
        // Strings resolved in the parent composition — see wrapContextWithLocale().
        val strSettingsProxyPresetSaveTitle = stringResource(R.string.settings_proxy_preset_save_title)
        val strSettingsProxyPresetNameLabel = stringResource(R.string.settings_proxy_preset_name_label)
        val strSettingsProxyPresetSaveBtn = stringResource(R.string.settings_proxy_preset_save_btn)
        AppAlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text(strSettingsProxyPresetSaveTitle) },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text(strSettingsProxyPresetNameLabel) },
                    singleLine = true,
                    maxLines = 1,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val nameToSave = presetName.trim().ifEmpty { "$host:$port" }
                        val newPreset = GlobalSettings.ProxyPreset(
                            name = nameToSave,
                            type = type,
                            host = host,
                            port = port,
                            user = user,
                            pass = pass
                        )
                        val updated = presets + newPreset
                        presets = updated
                        GlobalSettings.saveCPPresets(context, updated)
                        showSavePresetDialog = false
                    }
                ) {
                    Text(strSettingsProxyPresetSaveBtn)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) {
                    Text(strActionCancel)
                }
            }
        )
    }
}

@Composable
fun SettingsClickableItem(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val help = remember(subtitle) { mutableStateOf(false) }
    ExplainedRow(
        onClick = { if (enabled) onClick() },
        help = help,
        modifier = modifier.padding(vertical = 4.dp).settingAnchor(title),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.3f else 0.1f)
    ) {
        ListItem(
            supportingContent = { HelpText(subtitle, color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline, expanded = help, inClickableRow = true) },
            leadingContent = { Icon(icon, null, tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) },
            trailingContent = { Icon(Icons.Default.ChevronRight, null, tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline) },
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
        ) { Text(title, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline) }
    }
}

/**
 * Explanatory text that starts folded: [lines] lines at most, an ⓘ at the end
 * when there is more. Tapping unfolds it in place; a parent may drive
 * [expanded] itself, for instance from a long press on its row. Screens used to
 * carry whole paragraphs under every control; this keeps the first sentence in
 * view and the rest one tap away.
 *
 * On its own the whole folded text is the tap target. Inside a row that is a
 * button itself, pass [inClickableRow]: then only the ⓘ unfolds — Compose
 * widens a small clickable to the minimum touch size, so it is easy to hit —
 * and a tap on the text is the row's. Taking the whole text there left the
 * row a few pixels of its own to be pressed.
 *
 * With a remote the same two cases read differently (ExplainedRow.kt). On its
 * own a folded text is a stop, ringed, and OK unfolds it — which also lets the
 * remote scroll to a text that has nothing else near it. In an [ExplainedRow]
 * it is no stop at all: the row unfolds it once the remote has rested there.
 */
@Composable
fun HelpText(
    text: String,
    modifier: Modifier = Modifier,
    lines: Int = 2,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    expanded: MutableState<Boolean> = remember(text) { mutableStateOf(false) },
    inClickableRow: Boolean = false,
) {
    var cut by remember(text) { mutableStateOf(false) }
    // Non-null in a row a television unfolds the help of. Only a text that is
    // cut follows it: one that fits has nothing to unfold, and marking it open
    // would hang the fold's arrow on it.
    val rowRevealed = LocalRowHelpRevealed.current
    val open = expanded.value || (rowRevealed == true && cut)
    // The whole folded text is the tap target, not only the ⓘ: at 16dp the
    // icon was a third of the minimum touch size, and "tap the explanation to
    // read it" is what the fold promises. No ripple — it is text, not a button.
    val expandLabel = stringResource(if (open) R.string.help_collapse else R.string.help_expand)
    val source = remember { MutableInteractionSource() }
    val toggle = Modifier.clickable(
        enabled = cut || open,
        interactionSource = source,
        indication = null,
        onClickLabel = expandLabel,
        role = Role.Button
    ) { expanded.value = !open }
    // What the remote makes of the ⓘ in a row: nothing where the row unfolds
    // the text itself, a ringed stop in a row that does not.
    val iconToggle = if (rowRevealed != null) Modifier.tvNoFocus().then(toggle) else Modifier.tvFocusRing(source, CircleShape).then(toggle)
    Row(
        modifier = modifier
            .then(if (inClickableRow) Modifier else Modifier.tvHelpFocusRing(source))
            .animateContentSize()
            .then(if (inClickableRow) Modifier else toggle),
        verticalAlignment = Alignment.Bottom
    ) {
        Text(
            text,
            style = style,
            color = color,
            fontWeight = fontWeight,
            textAlign = textAlign,
            lineHeight = lineHeight,
            maxLines = if (open) Int.MAX_VALUE else lines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) cut = it.hasVisualOverflow },
            modifier = Modifier.weight(1f)
        )
        if (cut || open) {
            Icon(
                if (open) Icons.Default.ExpandLess else Icons.Default.Info,
                contentDescription = null,
                tint = color.copy(alpha = 0.7f),
                modifier = Modifier
                    .padding(start = 4.dp, bottom = 1.dp)
                    .then(if (inClickableRow) iconToggle else Modifier)
                    .size(16.dp)
            )
        }
    }
}

/** Long press on a settings row: the full explanation, in the parent's locale. */
@Composable
private fun SettingsHelpDialog(title: String, text: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(ctx.getString(android.R.string.ok)) } }
    )
}

@Composable
fun SettingsSwitchItem(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    val help = remember(subtitle) { mutableStateOf(false) }
    ExplainedRow(
        onClick = { if (enabled) onCheckedChange(!checked) },
        help = help,
        modifier = Modifier.padding(vertical = 4.dp).settingAnchor(title),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.3f else 0.1f)
    ) {
        ListItem(
            supportingContent = { HelpText(subtitle, color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline, expanded = help, inClickableRow = true) },
            leadingContent = { Icon(icon, null, tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) },
            // The row toggles it: for a remote the switch is no stop of its own.
            trailingContent = { Switch(checked = checked, onCheckedChange = if (enabled) onCheckedChange else null, modifier = Modifier.tvNoFocus(), enabled = enabled) },
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
        ) { Text(title, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline) }
    }
}

@Composable
fun SettingsEditItem(
    title: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    placeholder: String = "",
    description: String = "",
    enabled: Boolean = true,
    suggestions: List<String> = emptyList(),
    onAction: (() -> String)? = null,
    actionIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    /** What is wrong with a typed value, said under the field, or null: Save waits until nothing is. */
    error: ((String) -> String?)? = null,
    /** What to know before saving, always in full above the field. */
    note: String = "",
    trailingAction: (@Composable () -> Unit)? = null,
    secret: Boolean = false,
    pencil: Boolean = false,
    onSave: (String) -> Unit
) {
    var showDialog by remember { mutableStateOf(false) }
    val notSet = stringResource(R.string.settings_not_set)
    // What the row shows under its title: the description while there is no
    // value (or the row is locked), otherwise the value. A shown description
    // folds like every other explanation; a hidden one opens on a long press —
    // and, for a remote, under the value once the remote has rested on the row.
    val showsDescription = description.isNotEmpty() && (!enabled || value.isEmpty())
    val supporting = if (showsDescription) description else if (value.isEmpty()) placeholder.ifEmpty { notSet } else if (secret) "••••••••" else value
    val help = remember(supporting) { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    if (showHelp) SettingsHelpDialog(title, description.ifEmpty { placeholder.ifEmpty { notSet } }) { showHelp = false }
    ExplainedRow(
        onClick = { if (enabled) showDialog = true },
        help = help,
        modifier = Modifier.padding(vertical = 4.dp).settingAnchor(title),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.3f else 0.15f),
        onLongClick = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            if (showsDescription) help.value = !help.value else showHelp = true
        }
    ) {
        ListItem(
            supportingContent = {
                val supportingColor = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                val shown: @Composable () -> Unit = {
                    HelpText(
                        supporting,
                        lines = if (showsDescription) 2 else 1,
                        color = supportingColor,
                        expanded = help,
                        inClickableRow = true
                    )
                }
                if (LocalRowHelpRevealed.current != null && !showsDescription && description.isNotEmpty()) {
                    Column(Modifier.animateContentSize()) {
                        shown()
                        if (LocalRowHelpRevealed.current == true) {
                            Text(description, style = MaterialTheme.typography.bodySmall, color = supportingColor.copy(alpha = 0.7f))
                        }
                    }
                } else {
                    shown()
                }
            },
            leadingContent = { Icon(icon, null, tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)) },
            trailingContent = if (!enabled) { { Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), modifier = Modifier.size(18.dp)) } } else trailingAction,
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
        ) {
            if (pencil) PencilLabel(title, enabled)
            else Text(title, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
        }
    }
    if (showDialog) SettingsValueDialog(
        title, value, onDismiss = { showDialog = false }, onSave = onSave,
        placeholder = placeholder, suggestions = suggestions, onAction = onAction,
        actionIcon = actionIcon, error = error, note = note, secret = secret
    )
}

@Composable
internal fun SettingsValueDialog(
    title: String, value: String, onDismiss: () -> Unit, onSave: (String) -> Unit,
    placeholder: String = "", suggestions: List<String> = emptyList(),
    onAction: (() -> String)? = null,
    actionIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    error: ((String) -> String?)? = null, note: String = "", secret: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text
) {
    val ctx = LocalContext.current
    val tv = isTv
    var text by remember { mutableStateOf(value) }
    var visible by remember(title, value) { mutableStateOf(!secret) }
    if (secret) LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { visible = false }
    val problem = error?.invoke(text)
    AppAlertDialog(
        onDismissRequest = { onDismiss() },
        properties = if (secret) DialogProperties(securePolicy = SecureFlagPolicy.SecureOn) else DialogProperties(),
        title = { Text(title) },
        text = {
            Column {
                if (note.isNotEmpty()) {
                    Text(note, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                }
                OutlinedTextField(
                    value = text,
                    visualTransformation = if (secret && !visible) androidx.compose.ui.text.input.PasswordVisualTransformation()
                        else androidx.compose.ui.text.input.VisualTransformation.None,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    maxLines = 1,
                    shape = MaterialTheme.shapes.medium,
                    label = { if (placeholder.isNotEmpty()) Text(ctx.getString(R.string.settings_field_example, placeholder)) },
                    placeholder = { if (placeholder.isNotEmpty()) Text(placeholder) },
                    isError = problem != null,
                    supportingText = problem?.let { { Text(it) } },
                    // A television's keyboard covers the buttons, and its own
                    // confirm key is the one under the thumb: there it saves.
                    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboardType,
                        imeAction = if (tv || secret) ImeAction.Done else ImeAction.Default),
                    keyboardActions = if (tv) KeyboardActions(onDone = { if (problem == null) { onSave(text); onDismiss() } }) else KeyboardActions.Default,
                    trailingIcon = if (secret || (onAction != null && actionIcon != null)) {
                        {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (secret) {
                                    IconButton(onClick = { visible = !visible }) {
                                        Icon(if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility, null)
                                    }
                                }
                                if (onAction != null && actionIcon != null) {
                                    IconButton(onClick = { text = onAction() }) { Icon(actionIcon, ctx.getString(R.string.action_generate)) }
                                }
                            }
                        }
                    } else null
                )
                if (suggestions.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(ctx.getString(R.string.settings_suggested), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        suggestions.forEach { tag ->
                            val cleanTag = if (tag.startsWith("tag:")) tag else "tag:$tag"
                            val isSelected = text.split(",").map { it.trim() }.contains(cleanTag)

                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    val currentTags = text.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                                    if (currentTags.contains(cleanTag)) {
                                        currentTags.remove(cleanTag)
                                    } else {
                                        currentTags.add(cleanTag)
                                    }
                                    text = currentTags.joinToString(", ")
                                },
                                label = { Text(tag) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(text); onDismiss() }, enabled = problem == null) { Text(ctx.getString(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = { onDismiss() }) { Text(ctx.getString(R.string.action_cancel)) } }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsExitNodeItem(
    title: String,
    accountId: String,
    prefs: SharedPreferences,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    screenScope: CoroutineScope,
) {
    // All writers, including profile failover, commit the pair in one edit.
    fun current() = prefs.getString("exit_node_id", "").orEmpty() to prefs.getString("exit_node_ip", "").orEmpty()
    var choice by remember(prefs) { mutableStateOf(current()) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "exit_node_id" || key == "exit_node_ip" || key == null) choice = current()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        choice = current()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val (currentId, currentIp) = choice
    var showDialog by remember { mutableStateOf(false) }
    var exitNodes by remember { mutableStateOf<List<PeerData>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    fun applyExitNode(id: String, ip: String) {
        // A peer listed without its StableID: selecting it would clear the exit node.
        if (!ExitNodeApply.isSelectable(id, ip)) return
        // The picker can close before IO starts. Only ExitNodeApply writes the selection.
        screenScope.launch(Dispatchers.IO) {
            val result = ExitNodeApply.select(context, id, ip, accountId = accountId)
            if (result is ExitNodeApply.Result.Refused) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(context, context.getString(R.string.settings_local_api_error_format, result.message), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    suspend fun readExitNodes() {
        try {
            // A failed read keeps the list the dialog already has.
            val status = DaemonStatus.readOrNull()
            if (status != null) {
                val nodes = status.peers?.values?.filter { it.exitNodeOption == true }?.toList() ?: emptyList()
                withContext(Dispatchers.Main) { exitNodes = nodes }
            }
        } catch (e: Exception) {}
    }

    // Read once up front as well, so the row can name the chosen node rather than its address.
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { readExitNodes() } }
    val currentName = exitNodes
        .firstOrNull { (currentId.isNotEmpty() && it.id == currentId) || it.getPrimaryIp() == currentIp }
        ?.getDisplayName()

    Surface(
        onClick = {
            showDialog = true
            isLoading = true
            scope.launch(Dispatchers.IO) {
                readExitNodes()
                withContext(Dispatchers.Main) { isLoading = false }
            }
        },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        modifier = Modifier.padding(vertical = 4.dp).settingAnchor(title)
    ) {
        ListItem(
            supportingContent = {
                Text(
                    if (currentIp.isEmpty()) stringResource(R.string.settings_none) else currentName ?: currentIp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
        ) { Text(title) }
    }

    if (showDialog) {
        val configuration = androidx.compose.ui.platform.LocalConfiguration.current
        val maxHeight = (configuration.screenHeightDp * 0.85f).dp

        // Strings resolved in the parent composition — see wrapContextWithLocale().
        val strSettingsExitNodeSelect = stringResource(R.string.settings_exit_node_select)
        val strSettingsExitNodeEmpty = stringResource(R.string.settings_exit_node_empty)
        val strSettingsNone = stringResource(R.string.settings_none)
        val strMainRouteTrafficDirectly = stringResource(R.string.main_route_traffic_directly)
        // The node Tailscale recommends, asked once the list is in; see the main screen's sheet.
        val bestStrings = bestExitNodeStrings()
        var bestExitNode by remember { mutableStateOf<ExitNodeSuggestion.Outcome?>(null) }
        var bestAsked by remember { mutableIntStateOf(0) }
        LaunchedEffect(isLoading, bestAsked) {
            if (isLoading || exitNodes.isEmpty()) return@LaunchedEffect
            bestExitNode = null
            bestExitNode = fetchBestExitNode(exitNodes)
        }
        AppModalSheet(onDismissRequest = { showDialog = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .navigationBarsPadding()
            ) {
                Text(
                    strSettingsExitNodeSelect,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                if (isLoading) {
                    Box(Modifier.fillMaxWidth().height(120.dp), Alignment.Center) { LoadingIndicator() }
                } else if (exitNodes.isEmpty()) {
                    Box(Modifier.fillMaxWidth().height(120.dp), Alignment.Center) {
                        Text(strSettingsExitNodeEmpty, color = MaterialTheme.colorScheme.outline)
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                            ),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            )
                        ) {
                            androidx.compose.foundation.lazy.LazyColumn(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                contentPadding = PaddingValues(bottom = 16.dp)
                            ) {
                                item {
                                    BestExitNodeRow(
                                        outcome = bestExitNode,
                                        strings = bestStrings,
                                        onApply = { applyExitNode(it.id, it.ip); showDialog = false },
                                        onRetry = { bestAsked++ }
                                    )
                                }

                                item(key = "none") {
                                    val isSelected = currentIp.isEmpty()
                                    val shape = MaterialTheme.shapes.medium
                                    val source = remember { MutableInteractionSource() }
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 6.dp)
                                            // Ring before the clip, clip before the click: the
                                            // ripple and the remote's focus keep the corners.
                                            .tvFocusRing(source, shape)
                                            .clip(shape)
                                            .clickable(interactionSource = source, indication = LocalIndication.current) {
                                                applyExitNode("", ""); showDialog = false
                                            },
                                        shape = MaterialTheme.shapes.medium,
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp,
                                            if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
                                        ),
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.15f)
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(38.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    Icons.Default.Clear,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Spacer(Modifier.width(16.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    strSettingsNone,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 15.sp,
                                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                                )
                                                Text(
                                                    strMainRouteTrafficDirectly,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (isSelected) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(MaterialTheme.colorScheme.primary)
                                                )
                                            }
                                        }
                                    }
                                }

                                // Keyed uniquely (LazyKeys.kt): two nodes may carry one fallback.
                                val nodeKeys = uniqueKeys(exitNodes) { it.id ?: it.getPrimaryIp() }
                                itemsIndexed(exitNodes, key = { i, _ -> nodeKeys[i] }) { _, node ->
                                    val isSelected = node.id == currentId || node.getPrimaryIp() == currentIp
                                    val (osIcon, osColor) = getOsVisuals(node.iconOs()).let { (icon, color) ->
                                        if (icon == Icons.Default.Devices) Icons.Default.VpnKey to MaterialTheme.colorScheme.primary
                                        else icon to color
                                    }
                                    val shape = MaterialTheme.shapes.medium
                                    val source = remember { MutableInteractionSource() }
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 6.dp)
                                            .tvFocusRing(source, shape)
                                            .clip(shape)
                                            .clickable(interactionSource = source, indication = LocalIndication.current) {
                                                applyExitNode(node.id ?: "", node.getPrimaryIp()); showDialog = false
                                            },
                                        shape = MaterialTheme.shapes.medium,
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp,
                                            if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
                                        ),
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.15f)
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(38.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                                        else osColor.copy(alpha = 0.12f)
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    osIcon,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp),
                                                    tint = if (isSelected) MaterialTheme.colorScheme.primary else osColor
                                                )
                                            }
                                            Spacer(Modifier.width(16.dp))
                                            Column(Modifier.weight(1f)) {
                                              Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    node.getDisplayName(),
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 15.sp,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                                )
                                                if (node.id != null && node.id == bestExitNode.suggestedId) {
                                                    Spacer(Modifier.width(6.dp))
                                                    SuggestedExitNodeMark(bestStrings.suggestedBy)
                                                }
                                              }
                                                Text(
                                                    node.getPrimaryIp(),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (isSelected) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(MaterialTheme.colorScheme.primary)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A path under its [label]; a tap copies it. Where there is no clipboard to speak of
 * ([Feature.CLIPBOARD_ACTIONS]) — a television — it is only read: no target, no copy icon.
 */
@Composable
fun CopyablePathItem(
    label: String,
    path: String,
    context: Context
) {
    val copies = Feature.CLIPBOARD_ACTIONS.offered()
    val clipboard = remember(context) { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (copies) Modifier.clickable {
                    clipboard.setPrimaryClip(ClipData.newPlainText(label, path))
                    Toast.makeText(context, context.getString(R.string.copied_to_clipboard, label), Toast.LENGTH_SHORT).show()
                } else Modifier
            )
            .padding(vertical = 2.dp)
            .settingAnchor(label, outset = 6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            if (copies) Icon(
                Icons.Default.ContentCopy,
                contentDescription = stringResource(R.string.settings_copy_cd_format, label),
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                modifier = Modifier.size(14.dp)
            )
        }
        Text(path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
