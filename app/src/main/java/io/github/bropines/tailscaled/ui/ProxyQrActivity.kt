package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.core.AccountManager
import io.github.bropines.tailscaled.core.GlobalSettings
import io.github.bropines.tailscaled.core.NetAddr
import io.github.bropines.tailscaled.core.wrapContextWithLocale
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Displays the SOCKS5 SagerNet QR code from [ProxyInfoWidget].
 * Credentials are read directly from [GlobalSettings] at launch time rather than
 * passed in intent extras or stored inside widget preferences.
 */
class ProxyQrActivity : ComponentActivity() {

    companion object {
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_HOST = "extra_host"

        fun createIntent(context: Context, mode: ProxyWidgetMode, host: String): Intent =
            Intent(context, ProxyQrActivity::class.java).apply {
                putExtra(EXTRA_MODE, mode.name)
                putExtra(EXTRA_HOST, host)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapContextWithLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val modeName = intent?.getStringExtra(EXTRA_MODE)
        val mode = ProxyWidgetMode.entries.firstOrNull { it.name == modeName } ?: ProxyWidgetMode.LOCAL
        val expectedHost = intent?.getStringExtra(EXTRA_HOST).orEmpty()

        val socks5 = GlobalSettings.getString(this, "socks5", GlobalSettings.DEFAULT_SOCKS5)
        val port = NetAddr.port(socks5)?.takeIf { it in 1..65535 }
        if (port == null) {
            Toast.makeText(this, R.string.widget_proxy_unavailable_disabled, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val user = GlobalSettings.getString(this, "socks5_user", "")
        val pass = GlobalSettings.getString(this, "socks5_pass", "")
        val accountName = AccountManager.getActiveAccount(this).name

        setContent {
            TailSocksTheme {
                ProxyQrSheetContent(
                    mode = mode,
                    expectedHost = expectedHost,
                    socks5 = socks5,
                    port = port,
                    user = user,
                    password = pass,
                    account = accountName,
                    onClose = { finish() }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProxyQrSheetContent(
    mode: ProxyWidgetMode,
    expectedHost: String,
    socks5: String,
    port: Int,
    user: String,
    password: String,
    account: String,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val hasCredentials = user.isNotBlank() && password.isNotBlank()
    var revealed by remember { mutableStateOf(!hasCredentials) }
    var resolvedHost by remember(mode, expectedHost, socks5) {
        mutableStateOf(
            when (mode) {
                ProxyWidgetMode.LOCAL -> NetAddr.dialableHost(socks5)
                ProxyWidgetMode.LAN -> ""
                ProxyWidgetMode.TAILNET -> expectedHost
            }
        )
    }
    var verified by remember(mode, expectedHost, revealed) { mutableStateOf(mode != ProxyWidgetMode.LAN) }

    LaunchedEffect(mode, expectedHost, revealed) {
        if (mode == ProxyWidgetMode.LAN) {
            val lanEnabled = GlobalSettings.isLanAccessEnabled(context)
            val freshLan = withContext(Dispatchers.IO) { NetAddr.lanIpv4() }
            when {
                !lanEnabled -> {
                    Toast.makeText(context, R.string.widget_proxy_unavailable_lan_disabled, Toast.LENGTH_SHORT).show()
                    onClose()
                }
                freshLan.isNullOrBlank() -> {
                    Toast.makeText(context, R.string.widget_proxy_unavailable_no_lan_ip, Toast.LENGTH_SHORT).show()
                    WidgetUpdates.request(context)
                    onClose()
                }
                expectedHost.isNotBlank() && freshLan != expectedHost -> {
                    Toast.makeText(context, R.string.proxy_lan_changed, Toast.LENGTH_SHORT).show()
                    WidgetUpdates.request(context)
                    onClose()
                }
                else -> {
                    resolvedHost = freshLan
                    verified = true
                }
            }
        } else if (mode == ProxyWidgetMode.TAILNET && expectedHost.isBlank()) {
            Toast.makeText(context, R.string.widget_proxy_unavailable_no_tailnet_ip, Toast.LENGTH_SHORT).show()
            onClose()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { onClose() }

    val qrTitle = stringResource(R.string.proxy_qr_title)
    val localNote = stringResource(R.string.proxy_qr_local)
    val credsNote = stringResource(R.string.proxy_qr_credentials)
    val tooLong = stringResource(R.string.proxy_qr_too_long)
    val closeLabel = stringResource(R.string.action_close)
    val showLabel = stringResource(R.string.proxy_qr_show)
    val endpoint = if (resolvedHost.isNotBlank()) "${copyUriHost(resolvedHost)}:$port" else ""

    AppModalSheet(
        onDismissRequest = onClose,
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(qrTitle, style = MaterialTheme.typography.titleLarge)
            if (endpoint.isNotEmpty()) {
                Text(endpoint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))
            if (mode == ProxyWidgetMode.LOCAL) {
                Text(localNote, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
            }
            if (hasCredentials) {
                Text(credsNote, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
            }
            if (revealed && verified && endpoint.isNotEmpty()) {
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
                TextButton(onClick = onClose) { Text(closeLabel) }
                if (!revealed) Button(onClick = { revealed = true }) { Text(showLabel) }
            }
        }
    }
}
