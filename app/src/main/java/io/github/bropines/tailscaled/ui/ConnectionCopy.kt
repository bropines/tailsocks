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
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

// QrCodeImage falls back to printing its input on overflow. Keep secrets
// within the QR version 40-M byte capacity, or return no payload at all.
internal fun proxyQrPayload(endpoint: String, user: String, password: String, account: String): String? =
    sagerLink(endpoint, user, password, account).takeIf { it.toByteArray().size <= 2331 }

internal class CopyPart(
    val label: String,
    val value: String,
    val sensitive: Boolean = false,
    val link: Boolean = false,
    val lanHost: String? = null,
    val proxyTarget: ProxyShareTarget? = null,
)

/** Only the local (or tailnet) tab can be copied without consulting the current LAN. */
internal fun canShareAddress(expected: String?, current: String?): Boolean =
    expected == null || (expected.isNotBlank() && expected == current)

private suspend fun checkLanAddress(context: android.content.Context, expected: String?): Boolean {
    if (expected == null) return true
    val current = withContext(Dispatchers.IO) { NetAddr.lanIpv4() }
    if (canShareAddress(expected, current)) return true
    android.widget.Toast.makeText(context, R.string.proxy_lan_changed, android.widget.Toast.LENGTH_SHORT).show()
    return false
}

@Composable
internal fun CopyIconButton(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    copied: Boolean = false,
    icon: ImageVector = Icons.Default.ContentCopy,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (enabled) scheme.primary.copy(alpha = 0.11f) else scheme.onSurface.copy(alpha = 0.06f),
        contentColor = if (enabled) scheme.primary else scheme.onSurface.copy(alpha = 0.38f),
    ) {
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            Icon(if (copied) Icons.Default.Check else icon, description, Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun CopyAction(
    part: CopyPart, scope: String, modifier: Modifier = Modifier,
    caption: String? = null, leading: ImageVector? = null,
) {
    val context = LocalContext.current
    var tick by remember(part.label, part.value) { mutableIntStateOf(0) }
    if (tick != 0) LaunchedEffect(tick) { delay(1200); tick = 0 }
    val description = listOf(stringResource(R.string.action_copy), scope, part.label).filter { it.isNotBlank() }.joinToString(" ")
    val copyScope = rememberCoroutineScope()
    val copy: () -> Unit = {
        copyScope.launch {
            if (part.proxyTarget != null) {
                if (checkProxyTarget(context, part.proxyTarget) == null) return@launch
            } else if (!checkLanAddress(context, part.lanHost)) return@launch
            if (copyToClipboard(context, part.label, part.value,
                    context.getString(R.string.copied_to_clipboard, part.label), sensitive = part.sensitive)) tick++
        }
    }
    val icon = if (tick == 0) leading ?: Icons.Default.ContentCopy else Icons.Default.Check
    val scheme = MaterialTheme.colorScheme
    if (caption == null) {
        CopyIconButton(description, copy, modifier, icon = icon)
        return
    }
    Surface(
        modifier = modifier.semantics { contentDescription = description },
        onClick = copy, shape = MaterialTheme.shapes.medium,
        color = scheme.primary.copy(alpha = 0.11f),
        contentColor = scheme.primary
    ) {
        Row(
            Modifier.heightIn(min = 42.dp).padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leading != null) Icon(icon, null, Modifier.size(18.dp))
            Text(caption, style = MaterialTheme.typography.labelLarge,
                maxLines = if (leading == null) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            if (leading == null) Icon(icon, null, Modifier.size(17.dp))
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
    scope: String, label: String, value: String, modifier: Modifier, edit: (() -> Unit)?,
    lanHost: String? = null, proxyTarget: ProxyShareTarget? = null,
) {
    val action = stringResource(R.string.action_edit)
    val canCopy = Feature.CLIPBOARD_ACTIONS.offered()
    Surface(
        modifier = modifier, shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .3f)
    ) {
        Row(Modifier.then(if (edit != null) Modifier.clickable(onClickLabel = action, role = Role.Button, onClick = edit) else Modifier)
            .padding(start = 12.dp, end = if (canCopy) 4.dp else 12.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PencilLabel(label, edit != null)
                Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                    autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 14.sp),
                    maxLines = if (value.length > 15) Int.MAX_VALUE else 1)
            }
            if (canCopy) CopyAction(CopyPart(label, value, lanHost = lanHost, proxyTarget = proxyTarget), scope)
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
    val lanHost = host.takeIf { hosts[index].icon == Icons.Default.Wifi }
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
                    EndpointField(scope, hostLabel, host, Modifier.fillMaxWidth(), hostEdit, lanHost)
                    EndpointField(scope, portLabel, port, Modifier.fillMaxWidth(), portEdit)
                }
            } else {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EndpointField(scope, hostLabel, host, Modifier.weight(1.44f).fillMaxHeight(), hostEdit, lanHost)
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
            CopyPart(stringResource(R.string.copy_endpoint), target, lanHost = lanHost),
            sagerAccount?.let { CopyPart("SagerNet", sagerLink(target, user, password, it), login, link = true, lanHost = lanHost) },
            if (webDav) CopyPart("URL", "http://$target", link = true) else null
        ), if (sagerAccount != null) Modifier.settingAnchor(stringResource(R.string.settings_sagernet_copy)) else Modifier)
        if (sagerAccount != null) ProxyQrAction(target, user, password, sagerAccount, local = index == 0, lanHost = lanHost)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProxyQrAction(
    endpoint: String,
    user: String,
    password: String,
    account: String,
    local: Boolean,
    lanHost: String?,
    compact: Boolean = false,
    proxyTarget: ProxyShareTarget? = null,
) {
    var open by remember(endpoint, user, password, account, proxyTarget) { mutableStateOf(false) }
    val qrTitle = stringResource(R.string.proxy_qr_title)
    if (compact) {
        val scheme = MaterialTheme.colorScheme
        Surface(
            modifier = Modifier.semantics { contentDescription = qrTitle },
            onClick = { open = true },
            shape = CircleShape,
            color = scheme.primary.copy(alpha = 0.11f),
            contentColor = scheme.primary,
        ) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.QrCode, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    } else {
        TextButton(onClick = { open = true }) {
            Icon(Icons.Default.QrCode, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(qrTitle)
        }
    }
    if (!open) return
    val hasCredentials = user.isNotBlank() && password.isNotBlank()
    var revealed by remember(open, hasCredentials) { mutableStateOf(!hasCredentials) }
    // A hotspot can change without a default-network callback. Check again
    // before rendering, including after the separate credential confirmation.
    var verified by remember(endpoint, revealed, lanHost, proxyTarget) { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(endpoint, revealed, lanHost, proxyTarget) {
        verified = if (proxyTarget != null) checkProxyTarget(context, proxyTarget) != null
            else checkLanAddress(context, lanHost)
        if (!verified) open = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { open = false }
    // Resolve labels outside the sheet for locale safety (wrapContextWithLocale).
    val localNote = stringResource(R.string.proxy_qr_local)
    val credsNote = stringResource(R.string.proxy_qr_credentials)
    val tooLong = stringResource(R.string.proxy_qr_too_long)
    val closeLabel = stringResource(R.string.action_close)
    val showLabel = stringResource(R.string.proxy_qr_show)
    AppModalSheet(
        onDismissRequest = { open = false },
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(qrTitle, style = MaterialTheme.typography.titleLarge)
            Text(endpoint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            if (local) {
                Text(localNote, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
            }
            if (hasCredentials) {
                Text(credsNote, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
            }
            if (revealed && verified) {
                val link = proxyQrPayload(endpoint, user, password, account)
                if (link != null) {
                    QrCodeImage(
                        text = link,
                        modifier = Modifier.fillMaxWidth(.85f).align(Alignment.CenterHorizontally),
                        contentDescription = qrTitle,
                        tooLong = tooLong,
                    )
                } else {
                    Text(tooLong, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = { open = false }) { Text(closeLabel) }
                if (!revealed) Button(onClick = { revealed = true }) { Text(showLabel) }
            }
        }
    }
}

/**
 * Optional compact main-screen block ([MainItem.PROXY]) showing the live SOCKS5 proxy address
 * with Local / Wi-Fi / Tailnet tabs and quick copy buttons for IP, Port, and IP:Port.
 */
@Composable
internal fun ProxyAddressCard(modifier: Modifier, serviceUp: Boolean, deviceIp: String?) {
    val context = LocalContext.current
    var socks5 by remember { mutableStateOf(GlobalSettings.getString(context, "socks5", "127.0.0.1:48115")) }
    var user by remember { mutableStateOf(GlobalSettings.getString(context, "socks5_user", "")) }
    var password by remember { mutableStateOf(GlobalSettings.getString(context, "socks5_pass", "")) }
    var account by remember { mutableStateOf(AccountManager.getActiveAccount(context)) }
    var lanEnabled by remember { mutableStateOf(GlobalSettings.isLanAccessEnabled(context)) }
    var tailnetOpen by remember { mutableStateOf(TailnetReach.opened(context)) }
    var tailnetNet by remember { mutableStateOf(TailnetReach.net(context)) }
    LifecycleResumeEffect(Unit) {
        socks5 = GlobalSettings.getString(context, "socks5", "127.0.0.1:48115")
        user = GlobalSettings.getString(context, "socks5_user", "")
        password = GlobalSettings.getString(context, "socks5_pass", "")
        account = AccountManager.getActiveAccount(context)
        lanEnabled = GlobalSettings.isLanAccessEnabled(context)
        tailnetOpen = TailnetReach.opened(context)
        tailnetNet = TailnetReach.net(context)
        onPauseOrDispose { }
    }
    val (lanIp, tailnetIp) = key(serviceUp, deviceIp) { rememberProxyAddresses() }
    val endpoint = localEndpoint(socks5)
        ?: return MainBlockPlaceholder(MainItem.PROXY, modifier, R.string.widget_proxy_unavailable_disabled)
    val port = NetAddr.port(endpoint)?.toString() ?: return
    val local = NetAddr.host(endpoint)
    val lan = lanIp.takeIf { lanEnabled }
    val tailnet = tailnetIp.takeIf { serviceUp && proxyReachable(tailnetNet, TailnetListener.SOCKS5, tailnetOpen, lanEnabled) }

    val hosts = buildList {
        add(ModeChoice(ProxyWidgetMode.LOCAL, stringResource(R.string.settings_sagernet_copy_local), Icons.Default.PhoneAndroid))
        if (lan != null) add(ModeChoice(ProxyWidgetMode.LAN, "Wi-Fi", Icons.Default.Wifi))
        if (tailnet != null) add(ModeChoice(ProxyWidgetMode.TAILNET, stringResource(R.string.settings_lan_endpoint_tailnet), Icons.Default.Apps))
    }
    var selected by rememberSaveable { mutableStateOf(ProxyWidgetMode.LOCAL) }
    val mode = selected.takeIf { choice -> hosts.any { it.value == choice } } ?: ProxyWidgetMode.LOCAL
    val host = when (mode) {
        ProxyWidgetMode.LOCAL -> local
        ProxyWidgetMode.LAN -> lan ?: return
        ProxyWidgetMode.TAILNET -> tailnet ?: return
    }
    val target = "${copyUriHost(host)}:$port"
    val proxyTarget = ProxyShareTarget(mode, target, account.id)
    val hostLabel = stringResource(R.string.admin_dev_action_ip)
    val portLabel = stringResource(R.string.settings_control_proxy_port)
    val scope = "SOCKS5"

    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Lan, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(R.string.main_block_proxy),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (hosts.size > 1) {
                    val scheme = MaterialTheme.colorScheme
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        hosts.forEach { item ->
                            val active = item.value == mode
                            Surface(
                                selected = active,
                                onClick = { selected = item.value },
                                shape = MaterialTheme.shapes.small,
                                color = if (active) scheme.primaryContainer else scheme.surfaceContainerHigh,
                                contentColor = if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                            ) {
                                Text(
                                    item.title,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val scale = LocalDensity.current.fontScale
                if (host.length > 15 || maxWidth.value < 290 * scale) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        EndpointField(scope, hostLabel, host, Modifier.fillMaxWidth(), edit = null, proxyTarget = proxyTarget)
                        EndpointField(scope, portLabel, port, Modifier.fillMaxWidth(), edit = null, proxyTarget = proxyTarget)
                    }
                } else {
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EndpointField(scope, hostLabel, host, Modifier.weight(1.45f).fillMaxHeight(), edit = null, proxyTarget = proxyTarget)
                        EndpointField(scope, portLabel, port, Modifier.weight(1f).fillMaxHeight(), edit = null, proxyTarget = proxyTarget)
                    }
                }
            }
            if (Feature.CLIPBOARD_ACTIONS.offered()) {
                val hasCredentials = user.isNotBlank() && password.isNotBlank()
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CopyAction(
                        part = CopyPart(target, target, proxyTarget = proxyTarget),
                        scope = scope,
                        modifier = Modifier.weight(1f),
                        caption = target,
                    )
                    CopyAction(
                        part = CopyPart("SagerNet", sagerLink(target, user, password, account.name), sensitive = hasCredentials, link = true, proxyTarget = proxyTarget),
                        scope = scope,
                        leading = Icons.Default.Link,
                    )
                    ProxyQrAction(
                        endpoint = target,
                        user = user,
                        password = password,
                        account = account.name,
                        local = mode == ProxyWidgetMode.LOCAL,
                        lanHost = null,
                        proxyTarget = proxyTarget,
                        compact = true,
                    )
                }
            }
        }
    }
}
