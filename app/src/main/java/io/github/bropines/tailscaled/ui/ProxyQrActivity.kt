package io.github.bropines.tailscaled.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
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
import io.github.bropines.tailscaled.core.wrapContextWithLocale
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme

/**
 * Displays the SOCKS5 SagerNet QR code from [ProxyInfoWidget].
 * Credentials are read directly from [GlobalSettings] at launch time rather than
 * passed in intent extras or stored inside widget preferences.
 */
class ProxyQrActivity : ComponentActivity() {

    companion object {
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_ENDPOINT = "extra_endpoint"
        const val EXTRA_ACCOUNT = "extra_account"

        fun createIntent(context: Context, mode: ProxyWidgetMode, hostPort: String, accountId: String): Intent =
            Intent(context, ProxyQrActivity::class.java).apply {
                putExtra(EXTRA_MODE, mode.name)
                putExtra(EXTRA_ENDPOINT, hostPort)
                putExtra(EXTRA_ACCOUNT, accountId)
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
        val mode = ProxyWidgetMode.entries.firstOrNull { it.name == modeName }
        val hostPort = intent?.getStringExtra(EXTRA_ENDPOINT).orEmpty()
        val accountId = intent?.getStringExtra(EXTRA_ACCOUNT).orEmpty()
        if (mode == null || hostPort.isBlank() || accountId.isBlank()) {
            WidgetUpdates.request(this, force = true)
            finish()
            return
        }
        val target = ProxyShareTarget(mode, hostPort, accountId)
        setContent {
            TailSocksTheme {
                ProxyQrSheetContent(target, onClose = { finish() })
            }
        }
    }
}

private class QrContent(val user: String, val password: String, val account: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProxyQrSheetContent(target: ProxyShareTarget, onClose: () -> Unit) {
    val context = LocalContext.current
    var confirmed by remember { mutableStateOf(false) }
    // The confirmation starts a new check. The previous address must never be
    // rendered with credentials while that second check is still running.
    var content by remember(target, confirmed) { mutableStateOf<QrContent?>(null) }
    LaunchedEffect(target, confirmed) {
        if (checkProxyTarget(context, target) == null) {
            onClose()
            return@LaunchedEffect
        }
        val account = AccountManager.getActiveAccount(context)
        if (account.id != target.accountId) {
            proxyTargetChanged(context)
            onClose()
            return@LaunchedEffect
        }
        content = QrContent(
            GlobalSettings.getString(context, "socks5_user", ""),
            GlobalSettings.getString(context, "socks5_pass", ""),
            account.name,
        )
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { onClose() }

    val verified = content ?: return
    val hasCredentials = verified.user.isNotBlank() && verified.password.isNotBlank()
    val revealed = !hasCredentials || confirmed
    val qrTitle = stringResource(R.string.proxy_qr_title)
    val localNote = stringResource(R.string.proxy_qr_local)
    val credsNote = stringResource(R.string.proxy_qr_credentials)
    val tooLong = stringResource(R.string.proxy_qr_too_long)
    val closeLabel = stringResource(R.string.action_close)
    val showLabel = stringResource(R.string.proxy_qr_show)
    val endpoint = target.hostPort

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
            if (target.mode == ProxyWidgetMode.LOCAL) {
                Text(localNote, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
            }
            if (hasCredentials) {
                Text(credsNote, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
            }
            if (revealed) {
                val link = proxyQrPayload(endpoint, verified.user, verified.password, verified.account)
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
                if (!revealed) Button(onClick = { confirmed = true }) { Text(showLabel) }
            }
        }
    }
}
