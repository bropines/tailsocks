package io.github.bropines.tailscaled.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import kotlinx.coroutines.delay

internal fun copyUriHost(host: String): String =
    if (':' in host && !host.startsWith("[")) "[$host]" else host

internal fun localEndpoint(raw: String): String? {
    val port = NetAddr.port(raw)?.takeIf { it in 1..65535 } ?: return null
    if (':' !in raw || raw.any { it.isWhitespace() || it in "/@?#" }) return null
    return "${copyUriHost(NetAddr.dialableHost(raw))}:$port"
}

internal fun sagerLink(endpoint: String, user: String, pass: String, account: String): String {
    val auth = if (user.isNotBlank() && pass.isNotBlank())
        "${GlobalSettings.pctEncodeUserInfo(user)}:${GlobalSettings.pctEncodeUserInfo(pass)}@" else ""
    return "socks5://$auth$endpoint#${GlobalSettings.pctEncodeUserInfo("TAILSCALE ($account)")}"
}

internal class CopyPart(val label: String, val value: String, val sensitive: Boolean = false, val link: Boolean = false)

@Composable
internal fun CopyAction(
    part: CopyPart, scope: String, modifier: Modifier = Modifier,
    caption: String? = null, leading: ImageVector? = null,
) {
    val context = LocalContext.current
    var tick by remember(part.label, part.value) { mutableIntStateOf(0) }
    if (tick != 0) LaunchedEffect(tick) { delay(1200); tick = 0 }
    val description = listOf(stringResource(R.string.action_copy), scope, part.label).filter { it.isNotBlank() }.joinToString(" ")
    val copy = {
        if (copyToClipboard(context, part.label, part.value,
                context.getString(R.string.copied_to_clipboard, part.label), sensitive = part.sensitive)) tick++
        Unit
    }
    val icon = if (tick == 0) leading ?: Icons.Default.ContentCopy else Icons.Default.Check
    val scheme = MaterialTheme.colorScheme
    val shape = if (caption == null) CircleShape else MaterialTheme.shapes.medium
    Surface(
        modifier = modifier.semantics { contentDescription = description },
        onClick = copy, shape = shape, color = scheme.primary.copy(alpha = 0.11f),
        contentColor = scheme.primary
    ) {
        Row(
            Modifier.then(if (caption == null) Modifier.size(36.dp) else Modifier.heightIn(min = 42.dp).padding(horizontal = 10.dp, vertical = 6.dp)),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (caption == null || leading != null) Icon(icon, null, Modifier.size(18.dp))
            if (caption != null) Text(caption, style = MaterialTheme.typography.labelLarge,
                maxLines = if (leading == null) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            if (caption != null && leading == null) Icon(icon, null, Modifier.size(17.dp))
        }
    }
}

@Composable
internal fun CopyIcon(label: String, value: String, sensitive: Boolean = false) {
    if (value.isNotEmpty() && Feature.CLIPBOARD_ACTIONS.offered()) CopyAction(CopyPart(label, value, sensitive), "")
}

@Composable
internal fun CopyButtons(scope: String, parts: List<CopyPart>, modifier: Modifier = Modifier) {
    if (!Feature.CLIPBOARD_ACTIONS.offered()) return
    Row(modifier.fillMaxWidth().padding(top = 8.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (part in parts) CopyAction(part, scope, Modifier.weight(1f).fillMaxHeight(),
            caption = part.label, leading = if (part.link) Icons.Default.Link else Icons.Default.ContentCopy)
    }
}

@Composable
internal fun PencilLabel(label: String, editable: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f, fill = false))
        if (editable) Icon(Icons.Default.Edit, null, Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .7f))
    }
}

private enum class Field { HOST, PORT, USER, PASSWORD }

internal fun editedEndpoint(host: String, port: String): String? {
    val h = host.trim().removeSurrounding("[", "]")
    val p = port.trim()
    if (h.isEmpty() || !validControlProxy("SOCKS5", copyUriHost(h), p)) return null
    return "${copyUriHost(h)}:${p.toInt()}"
}

@Composable
internal fun EndpointField(
    scope: String, label: String, value: String, modifier: Modifier, edit: (() -> Unit)?
) {
    val action = stringResource(R.string.action_edit)
    Surface(
        modifier = modifier, shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .3f)
    ) {
        Row(Modifier.then(if (edit != null) Modifier.clickable(onClickLabel = action, role = Role.Button, onClick = edit) else Modifier)
            .padding(start = 12.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PencilLabel(label, edit != null)
                Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                    autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 14.sp),
                    maxLines = if (value.length > 15) Int.MAX_VALUE else 1)
            }
            CopyAction(CopyPart(label, value), scope)
        }
    }
}

@Composable
private fun LoginRow(
    scope: String, label: String, value: String, password: Boolean, anchor: String, edit: (() -> Unit)?
) {
    val action = stringResource(R.string.action_edit)
    val shown = when {
        value.isEmpty() -> stringResource(R.string.settings_not_set)
        password -> "••••••••"
        else -> value
    }
    Row(Modifier.fillMaxWidth().settingAnchor(anchor)
        .then(if (edit != null) Modifier.clickable(onClickLabel = action, role = Role.Button, onClick = edit) else Modifier)
        .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(if (password) Icons.Default.Password else Icons.Default.Person, null, Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.primary)
        PencilLabel(label, edit != null, Modifier.weight(1f))
        if (value.isNotEmpty()) CopyAction(CopyPart(label, value, true), scope, Modifier.weight(1.35f), caption = shown)
        else Text(shown, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ConnectionCopy(
    scope: String, address: String, user: String = "", password: String = "",
    lan: String? = null, tailnet: String? = null, sagerAccount: String? = null,
    webDav: Boolean = false, proxyTabs: Boolean = false, modifier: Modifier = Modifier,
    onAddress: ((String) -> Unit)? = null, onPort: ((String) -> Unit)? = null,
    onUser: ((String) -> Unit)? = null, onPassword: ((String) -> Unit)? = null,
) {
    if (!Feature.CLIPBOARD_ACTIONS.offered()) return
    val endpoint = localEndpoint(address) ?: return
    val port = NetAddr.port(endpoint)?.toString() ?: return
    val local = NetAddr.host(endpoint)
    // LAN and tailnet switches live below these cards. Keep their height stable
    // even while addresses are loading or the selected listener is closed.
    val hosts = buildList<ModeChoice<String?>> {
        add(ModeChoice(local, stringResource(R.string.settings_sagernet_copy_local), Icons.Default.PhoneAndroid))
        if (proxyTabs || lan != null) add(ModeChoice(lan, "Wi-Fi", Icons.Default.Wifi))
        if (proxyTabs || tailnet != null) add(ModeChoice(tailnet, stringResource(R.string.settings_lan_endpoint_tailnet), Icons.Default.Apps))
    }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val index = selected.takeIf { hosts.getOrNull(it)?.value != null } ?: 0
    if (selected != index) SideEffect { selected = index }
    val host = hosts[index].value ?: local
    var editing by remember { mutableStateOf<Field?>(null) }
    val hostLabel = stringResource(R.string.admin_dev_action_ip)
    val portLabel = stringResource(R.string.settings_control_proxy_port)
    val username = stringResource(R.string.copy_username)
    val secret = stringResource(R.string.copy_password)
    val login = user.isNotBlank() && password.isNotBlank()
    Column(modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        if (hosts.size > 1) ConnectionTabs(hosts, index) { selected = it }
        val hostEdit: (() -> Unit)? = if (index == 0 && onAddress != null) ({ editing = Field.HOST }) else null
        val portEdit: (() -> Unit)? = if (onPort != null || onAddress != null) ({ editing = Field.PORT }) else null
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale
            if (local.length > 15 || host.length > 15 || maxWidth.value < 305 * scale) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    EndpointField(scope, hostLabel, host, Modifier.fillMaxWidth(), hostEdit)
                    EndpointField(scope, portLabel, port, Modifier.fillMaxWidth(), portEdit)
                }
            } else {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EndpointField(scope, hostLabel, host, Modifier.weight(1.44f).fillMaxHeight(), hostEdit)
                    EndpointField(scope, portLabel, port, Modifier.weight(1f).fillMaxHeight(), portEdit)
                }
            }
        }
        if (login || onUser != null || onPassword != null) {
            Spacer(Modifier.height(8.dp))
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .3f)) {
                Column {
                    LoginRow(scope, username, user, false,
                        if (onUser != null) stringResource(R.string.settings_socks5_username_title) else username,
                        if (onUser != null) ({ editing = Field.USER }) else null)
                    HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    LoginRow(scope, secret, password, true,
                        if (onPassword != null) stringResource(R.string.settings_socks5_password_title) else secret,
                        if (onPassword != null) ({ editing = Field.PASSWORD }) else null)
                }
            }
        }
        val target = "${copyUriHost(host)}:$port"
        CopyButtons(scope, listOfNotNull(
            CopyPart(stringResource(R.string.copy_endpoint), target),
            sagerAccount?.let { CopyPart("SagerNet", sagerLink(target, user, password, it), login, link = true) },
            if (webDav) CopyPart("URL", "http://$target", link = true) else null
        ), if (sagerAccount != null) Modifier.settingAnchor(stringResource(R.string.settings_sagernet_copy)) else Modifier)
    }
    val field = editing ?: return
    val badHost = stringResource(R.string.copy_bad_host)
    val badPort = stringResource(R.string.serve_editor_port_invalid)
    val (label, current) = when (field) {
        Field.HOST -> hostLabel to NetAddr.host(address)
        Field.PORT -> portLabel to port
        Field.USER -> username to user
        Field.PASSWORD -> secret to password
    }
    fun save(input: String) {
        when (field) {
            Field.HOST -> editedEndpoint(input, port)?.let { onAddress?.invoke(it) }
            Field.PORT -> if (onPort != null) onPort(input.toInt().toString())
                else onAddress?.invoke(address.substringBeforeLast(':') + ":" + input.toInt())
            Field.USER -> onUser?.invoke(input)
            Field.PASSWORD -> onPassword?.invoke(input)
        }
    }
    SettingsValueDialog(
        title = "$scope · $label", value = current, onDismiss = { editing = null }, onSave = ::save,
        secret = field == Field.PASSWORD, keyboardType = if (field == Field.PORT) KeyboardType.Number else KeyboardType.Text,
        error = { input ->
            when {
                field == Field.HOST && editedEndpoint(input, port) == null -> badHost
                field == Field.PORT && (input.any { !it.isDigit() } || input.toIntOrNull() !in 1..65535) -> badPort
                else -> null
            }
        },
        actionIcon = Icons.Default.Casino,
        onAction = {
            when (field) {
                Field.HOST -> NetAddr.host(generateRandomLoopbackAddress())
                Field.PORT -> (1024..65535).random().toString()
                Field.USER -> generateRandomString(8)
                Field.PASSWORD -> generateRandomString(12)
            }
        }
    )
}


@Composable
internal fun <T> ConnectionTabs(hosts: List<ModeChoice<T>>, index: Int, onSelect: (Int) -> Unit) {
    ModeTileRow(Modifier.padding(bottom = 10.dp)) {
        hosts.forEachIndexed { i, item ->
            val available = item.value != null
            val active = i == index
            val scheme = MaterialTheme.colorScheme
            Surface(
                selected = active, enabled = available,
                onClick = { onSelect(i) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
                shape = MaterialTheme.shapes.medium,
                color = if (active) scheme.primaryContainer else scheme.surfaceContainerHigh,
                contentColor = when {
                    active -> scheme.onPrimaryContainer
                    available -> scheme.onSurfaceVariant
                    else -> scheme.onSurface.copy(alpha = .38f)
                }
            ) {
                Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                    Icon(item.icon, null, Modifier.size(19.dp))
                    Text(item.title, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 14.sp))
                }
            }
        }
    }
}
