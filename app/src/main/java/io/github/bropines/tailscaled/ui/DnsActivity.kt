package io.github.bropines.tailscaled.ui
import io.github.bropines.tailscaled.R
import androidx.compose.ui.res.stringResource

import io.github.bropines.tailscaled.admin.*
import io.github.bropines.tailscaled.core.*
import io.github.bropines.tailscaled.models.*

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import appctr.Appctr
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString

@Serializable
data class DnsAddr(@SerialName("Addr") val addr: String = "")

@Serializable
data class CurrentTailnetInfo(
    @SerialName("MagicDNSEnabled") val enabled: Boolean = false,
    @SerialName("MagicDNSSuffix") val suffix: String? = null,
    @SerialName("SelfDNSName") val selfName: String? = null
)

@Serializable
data class DnsStatus(
    @SerialName("TailscaleDNS") val active: Boolean? = null,
    @SerialName("CurrentTailnet") val tailnet: CurrentTailnetInfo? = null,
    @SerialName("SplitDNSRoutes") val splitRoutes: Map<String, List<DnsAddr>>? = null
)

private fun buildDnsQuery(domain: String): ByteArray {
    val clean = domain.trim().trimEnd('.').ifBlank { "google.com" }
    val baos = java.io.ByteArrayOutputStream()
    val dos = java.io.DataOutputStream(baos)
    
    // Transaction ID (2 bytes)
    dos.writeShort(0x1234)
    // Flags (2 bytes) - standard query with recursion desired
    dos.writeShort(0x0100)
    // Questions count (2 bytes) = 1
    dos.writeShort(1)
    // Answer RRs (2 bytes) = 0
    dos.writeShort(0)
    // Authority RRs (2 bytes) = 0
    dos.writeShort(0)
    // Additional RRs (2 bytes) = 0
    dos.writeShort(0)
    
    // Name (variable length)
    val parts = clean.split(".")
    for (part in parts) {
        if (part.isEmpty()) continue
        val bytes = part.toByteArray(java.nio.charset.StandardCharsets.US_ASCII)
        dos.writeByte(bytes.size)
        dos.write(bytes)
    }
    // Null terminator (1 byte)
    dos.writeByte(0)
    
    // Type (2 bytes) - 0x0001 (Type A)
    dos.writeShort(1)
    // Class (2 bytes) - 0x0001 (Class INET)
    dos.writeShort(1)
    
    return baos.toByteArray()
}

private fun testDnsServer(context: Context, serverIp: String, serverPort: Int = 53, domain: String = "google.com"): String {
    var targetHost = serverIp.trim()
    var targetPort = serverPort
    if (targetHost.startsWith("[")) {
        val closingIndex = targetHost.indexOf("]")
        if (closingIndex != -1) {
            val hostPart = targetHost.substring(1, closingIndex)
            val portPart = targetHost.substring(closingIndex + 1).removePrefix(":")
            targetHost = hostPart
            if (portPart.isNotEmpty()) targetPort = portPart.toIntOrNull() ?: serverPort
        }
    } else if (targetHost.count { it == ':' } == 1) {
        val parts = targetHost.split(":")
        targetHost = parts[0]
        targetPort = parts[1].toIntOrNull() ?: serverPort
    }

    val cleanDomain = domain.trim().trimEnd('.').ifBlank { "google.com" }

    // If daemon is running, execute real end-to-end resolution via Appctr to measure true network RTT
    if (ProxyState.isActualRunning(context)) {
        try {
            val startTime = System.currentTimeMillis()
            val result = Appctr.nativeDnsQuery(cleanDomain, "A")
            val latency = System.currentTimeMillis() - startTime
            if (result.isNotBlank() && !result.startsWith("Error")) {
                return "Success via Tailscale daemon (latency: ${latency} ms)\n$result"
            }
        } catch (e: Exception) {
            // fallback to direct socket test
        }
    }

    // Direct UDP socket test for custom external IPs
    return testUdpDnsServer(targetHost, targetPort, cleanDomain)
}

private fun testUdpDnsServer(host: String, port: Int, domain: String): String {
    return try {
        val socket = java.net.DatagramSocket()
        socket.soTimeout = 2500
        val dnsQuery = buildDnsQuery(domain)
        val address = java.net.InetAddress.getByName(host)
        val packet = java.net.DatagramPacket(dnsQuery, dnsQuery.size, address, port)
        val startTime = System.currentTimeMillis()
        socket.send(packet)
        val buffer = ByteArray(512)
        val receivePacket = java.net.DatagramPacket(buffer, buffer.size)
        socket.receive(receivePacket)
        val latency = System.currentTimeMillis() - startTime
        socket.close()
        "Success (reply: ${receivePacket.length} bytes, latency: ${latency} ms)"
    } catch (e: Exception) {
        "Failed: ${e.message ?: e.javaClass.simpleName}"
    }
}

class DnsActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapContextWithLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TailSocksTheme {
                DnsScreen(onBack = { finish() })
            }
        }
    }
}

/**
 * What [DnsScreen] gets from the daemon and from its tools, made up for the preview
 * renderer, which has neither: the DNS status as Appctr.getDnsStatusJSON returns it,
 * a lookup already made, and the tests' answers in the shape testDnsServer gives
 * them (route tests keyed "<domain>_<address>"). The app never provides it.
 */
class DemoDns(
    val statusJson: String,
    val lookupDomain: String = "",
    val lookupResult: String? = null,
    val localTest: String? = null,
    val routeTests: Map<String, String> = emptyMap(),
)

val LocalDemoDns = staticCompositionLocalOf<DemoDns?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DnsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    // A television: no clipboard to copy for (the values are read off the screen, a size
    // larger), buttons big enough to hit with a remote, and the remote put back on the lookup
    // button when the keyboard has been dismissed.
    val tv = isTv
    val tvBump = if (tv) 3 else 0
    val clipboardOffered = Feature.CLIPBOARD_ACTIONS.offered()
    val queryButtonFocus = remember { FocusRequester() }
    // The preview renderer has no daemon and no native bridge: there the demo, or its
    // absence, says whether the service counts as running. In the app a load decides.
    val inPreview = LocalInspectionMode.current
    val demo = LocalDemo.current
    // A preview's answers, in the first frame: nothing loaded later reaches the picture.
    val demoDns = if (inPreview) LocalDemoDns.current else null
    var status by remember {
        mutableStateOf(demoDns?.let { d -> runCatching { AppJson.decodeFromString<DnsStatus>(d.statusJson) }.getOrNull() })
    }
    var loading by remember { mutableStateOf(demoDns == null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var daemonStopped by remember { mutableStateOf(inPreview && demo?.running != true) }

    var queryDomain by remember { mutableStateOf(demoDns?.lookupDomain ?: "") }
    var queryResult by remember { mutableStateOf(demoDns?.lookupResult) }
    var isQuerying by remember { mutableStateOf(false) }

    // Split Route & Local DNS test states
    var routeTestResults by remember { mutableStateOf(demoDns?.routeTests ?: emptyMap()) }
    var routeTestingState by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var localTestResult by remember { mutableStateOf(demoDns?.localTest) }
    var isTestingLocal by remember { mutableStateOf(false) }

    fun runLocalDnsTest() {
        isTestingLocal = true
        scope.launch(Dispatchers.IO) {
            val domainToTest = queryDomain.ifBlank { status?.tailnet?.selfName ?: status?.tailnet?.suffix ?: "google.com" }
            val firstConfiguredIp = status?.splitRoutes?.values?.flatMap { list -> list.map { it.addr } }?.firstOrNull() ?: "127.0.0.1"
            var res = testDnsServer(context, firstConfiguredIp, 53, domainToTest)
            if (res.startsWith("Failed")) {
                val localDns = GlobalSettings.getString(context, "dns_proxy", "127.0.0.1:1053")
                val resLocal = testDnsServer(
                    context,
                    NetAddr.dialableHost(localDns),
                    NetAddr.port(localDns) ?: 1053,
                    domainToTest
                )
                if (resLocal.startsWith("Success")) {
                    res = resLocal
                }
            }
            withContext(Dispatchers.Main) {
                localTestResult = res
                isTestingLocal = false
            }
        }
    }

    fun refresh(doFlush: Boolean) {
        loading = true
        errorText = null
        scope.launch(Dispatchers.IO) {
            // Every tool on this screen goes through the daemon, so a stopped service gets
            // the Start button in place of the screen, not an error card above dead tools.
            if (!ProxyState.isActualRunning(context)) {
                withContext(Dispatchers.Main) {
                    status = null
                    daemonStopped = true
                    loading = false
                }
                return@launch
            }
            val json = Appctr.getDnsStatusJSON()
            val parsed = if (json.isBlank()) null
                else runCatching { AppJson.decodeFromString<DnsStatus>(json) }.getOrNull()
            withContext(Dispatchers.Main) {
                daemonStopped = false
                status = parsed
                if (parsed == null) {
                    errorText = context.getString(R.string.dns_error_parse_failed, json)
                }
                loading = false
            }
        }
    }

    fun performQuery(domain: String) {
        if (domain.isBlank()) return
        isQuerying = true
        focusManager.clearFocus()
        scope.launch(Dispatchers.IO) {
            val out = try {
                Appctr.nativeDnsQuery(domain.trim(), "A")
            } catch (e: Exception) { context.getString(R.string.error_generic, e.message) }
            withContext(Dispatchers.Main) {
                queryResult = out.trim()
                isQuerying = false
                // clearFocus() above let the keyboard go and the remote with it.
                if (tv) runCatching { queryButtonFocus.requestFocus() }
            }
        }
    }

    fun runRouteTest(domain: String, ip: String) {
        val key = "${domain}_${ip}"
        routeTestingState = routeTestingState + (key to true)
        scope.launch(Dispatchers.IO) {
            val cleanDomain = domain.trimEnd('.')
            val res = testDnsServer(context, ip, 53, cleanDomain)
            withContext(Dispatchers.Main) {
                routeTestResults = routeTestResults + (key to res)
                routeTestingState = routeTestingState + (key to false)
            }
        }
    }

    LaunchedEffect(Unit) { if (!inPreview) refresh(doFlush = false) }

    // The copies on this screen, each confirmed in its own words, as before.
    val copyName: (String) -> Unit = { name ->
        copyToClipboard(context, "SelfName", name, context.getString(R.string.dns_domain_copied))
    }
    val copyDomain: (String) -> Unit = { domain ->
        copyToClipboard(context, "Domain", domain, context.getString(R.string.dns_domain_copied))
    }
    val copyIp: (String) -> Unit = { ip ->
        copyToClipboard(context, "IP", ip, context.getString(R.string.dns_ips_copied))
    }

    // The screen's cards, the same in the phone's list and in a large window's columns.
    val errorCard: @Composable (String) -> Unit = { msg -> DnsErrorCard(msg, tvBump) }
    val headerCard: @Composable (DnsStatus) -> Unit = { data ->
        DnsHeaderCard(
            data = data,
            tvBump = tvBump,
            onCopyDomain = if (clipboardOffered) copyDomain else null,
            onCopyName = if (clipboardOffered) copyName else null
        )
    }
    val toolsHeading: @Composable () -> Unit = { DnsSectionHeading(stringResource(R.string.dns_section_tools)) }
    val localServerCard: @Composable () -> Unit = {
        DnsLocalTestCard(
            result = localTestResult,
            testing = isTestingLocal,
            tv = tv,
            tvBump = tvBump,
            onTest = { if (!isTestingLocal) runLocalDnsTest() }
        )
    }
    val lookupCard: @Composable () -> Unit = {
        DnsToolCard(
            icon = Icons.Default.TravelExplore,
            title = stringResource(R.string.dns_lookup_tool),
            description = stringResource(R.string.dns_lookup_desc)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (tv) TvQueryField(
                    value = queryDomain,
                    onValueChange = { queryDomain = it },
                    placeholder = stringResource(R.string.dns_lookup_placeholder),
                    modifier = Modifier.weight(1f),
                    onDone = { performQuery(queryDomain) }
                ) else CompactSearchBar(
                    value = queryDomain,
                    onValueChange = { queryDomain = it },
                    placeholderText = stringResource(R.string.dns_lookup_placeholder),
                    modifier = Modifier.weight(1f),
                    onSearch = { performQuery(queryDomain) }
                )
                Spacer(Modifier.width(8.dp))
                FilledIconButton(
                    onClick = { performQuery(queryDomain) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.size(height = 40.dp, width = 50.dp).focusRequester(queryButtonFocus)
                ) {
                    if (isQuerying) {
                        ButtonBusyIndicator(18.dp, color = MaterialTheme.colorScheme.onPrimary)
                    } else {
                        Icon(Icons.Default.Search, contentDescription = stringResource(R.string.dns_cd_query), modifier = Modifier.size(18.dp))
                    }
                }
            }
            queryResult?.let { answer ->
                Spacer(Modifier.height(12.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SelectionContainer {
                        Text(
                            text = answer,
                            fontFamily = FontFamily.Monospace,
                            fontSize = (13 + tvBump).sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        }
    }
    // Every resolver of every split route at once; those already being asked are left to finish.
    val testAllRoutes: (DnsStatus) -> Unit = { data ->
        data.splitRoutes.orEmpty().forEach { (domain, ips) ->
            ips.map { it.addr }.filter { it.isNotBlank() }.forEach { ip ->
                if (routeTestingState["${domain}_${ip}"] != true) runRouteTest(domain, ip)
            }
        }
    }
    val splitHeading: @Composable (DnsStatus) -> Unit = { data ->
        val anyResolver = data.splitRoutes.orEmpty().values.any { list -> list.any { it.addr.isNotBlank() } }
        val anyTesting = routeTestingState.values.any { it }
        DnsSectionHeading(
            stringResource(R.string.dns_section_split),
            // Just the number: the header card says it in words.
            trailing = data.splitRoutes?.size?.takeIf { it > 0 }?.toString(),
            action = if (!anyResolver) null else ({
                FilledTonalButton(
                    onClick = { testAllRoutes(data) },
                    enabled = !anyTesting || tv,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 36.dp)
                ) {
                    if (anyTesting) {
                        ButtonBusyIndicator(16.dp)
                    } else {
                        Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.dns_test_all), style = MaterialTheme.typography.labelLarge)
                }
            })
        )
    }
    val splitEmptyCard: @Composable () -> Unit = { DnsSplitEmptyCard() }
    val splitRouteCard: @Composable (String, List<DnsAddr>) -> Unit = { domain, ips ->
        DnsSplitRouteCard(
            domain = domain,
            resolvers = ips,
            results = routeTestResults,
            testing = routeTestingState,
            tv = tv,
            tvBump = tvBump,
            onTest = { ip -> if (routeTestingState["${domain}_${ip}"] != true) runRouteTest(domain, ip) },
            onCopyDomain = if (clipboardOffered) copyDomain else null,
            onCopyIp = if (clipboardOffered) copyIp else null
        )
    }
    val progress: @Composable () -> Unit = { LinearProgressIndicator(Modifier.fillMaxWidth()) }

    // Two columns from a medium window that has room for two of 320dp, and on a foldable
    // open like a book: the state and the tools on one side, with their answers growing under
    // them, the split routes on the other. A phone keeps its single list.
    val window = rememberWindowLayout()
    val twoColumns = window.listDetail ||
        (window.multiColumn && columnsFor(window.width - window.margin * 2, 320.dp, 16.dp, maxColumns = 2) == 2)

    PredictiveBackContainer(
        onBack = onBack,
        // Back here only closes the Activity, so the container installs no callback and
        // the platform animates across to the real screen underneath.
        popsInAppState = false
    ) {
        Scaffold(
            topBar = {
                AppTopBar(
                    title = stringResource(R.string.dns_title),
                    onBack = onBack,
                    actions = { IconButton(onClick = { refresh(doFlush = false) }) { Icon(Icons.Default.Refresh, stringResource(R.string.action_refresh)) } }
                )
            }
        ) { padding ->
            if (twoColumns && !daemonStopped) {
                SideBySide(window, Modifier.padding(padding).fillMaxSize(), start = { side ->
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = side.with(top = 8.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        errorText?.let { msg -> item { errorCard(msg) } }
                        status?.let { data -> item { headerCard(data) } }
                        if (loading) item { progress() }
                        item { toolsHeading() }
                        item { localServerCard() }
                        item { lookupCard() }
                    }
                }, end = { side ->
                    // The routes in two columns where they fit, so a tablet on its side shows
                    // every split route without scrolling.
                    val line = StaggeredGridItemSpan.FullLine
                    LazyVerticalStaggeredGrid(
                        columns = StaggeredGridCells.Adaptive(300.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = side.with(top = 8.dp, bottom = 24.dp),
                        verticalItemSpacing = 12.dp,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        status?.let { data ->
                            item(span = line) { splitHeading(data) }
                            val routes = data.splitRoutes.orEmpty()
                            if (routes.isEmpty()) item(span = line) { splitEmptyCard() }
                            else routes.forEach { (domain, ips) -> item { splitRouteCard(domain, ips) } }
                        }
                    }
                })
            } else {
            // Held to a readable width on a tablet; see ReadableWidth.
            ReadableWidth {
            if (daemonStopped) {
                DaemonStoppedState(
                    onStarted = { refresh(doFlush = false) },
                    modifier = Modifier.padding(padding).fillMaxSize()
                )
            } else LazyColumn(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                errorText?.let { msg -> item { errorCard(msg) } }
                status?.let { data -> item { headerCard(data) } }
                if (loading) item { progress() }

                item { toolsHeading() }
                item { localServerCard() }
                item { lookupCard() }

                status?.let { data ->
                    item { splitHeading(data) }
                    val routes = data.splitRoutes.orEmpty()
                    if (routes.isEmpty()) item { splitEmptyCard() }
                    else routes.forEach { (domain, ips) -> item { splitRouteCard(domain, ips) } }
                }
            }
            }
            }
        }
    }
}

/**
 * A test's answer as testDnsServer words it — "Success (reply: 61 bytes, latency: 3 ms)",
 * "Success via Tailscale daemon (latency: 14 ms)\n…" or "Failed: timeout" — taken apart for
 * the screen. A reply size is there only when the test went over UDP itself.
 */
private class DnsTestOutcome(val ok: Boolean, val latencyMs: Int, val replyBytes: Int?, val reason: String)

private fun dnsTestOutcome(raw: String): DnsTestOutcome {
    val ok = raw.startsWith("Success")
    val latency = raw.substringAfter("latency: ", "").substringBefore(" ms").toIntOrNull() ?: 0
    val bytes = if (raw.contains("reply: ")) raw.substringAfter("reply: ").substringBefore(" bytes").toIntOrNull() else null
    return DnsTestOutcome(ok, latency, bytes, raw.substringAfter("Failed: "))
}

/** A heading over a group of cards, with an optional count at its end. */
@Composable
private fun DnsSectionHeading(text: String, trailing: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f).semantics { heading() }
        )
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                trailing,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (action != null) {
            Spacer(Modifier.width(4.dp))
            action()
        }
    }
}

/** The card every block of the screen sits on, Netcheck's: tonal, large corners. */
@Composable
private fun DnsCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), content = content)
    }
}

/** The status could not be read: what came back instead, in the error colours. */
@Composable
private fun DnsErrorCard(message: String, tvBump: Int) {
    Card(
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(
                Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.dns_error_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    message,
                    fontFamily = FontFamily.Monospace,
                    fontSize = (12 + tvBump).sp,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

/**
 * The state at the head of the screen, as Netcheck's verdict is drawn: MagicDNS on or off in
 * the icon and the title, then the tailnet's domain and this device's name, each a row a tap
 * copies where there is a clipboard ([onCopyName] null on a television).
 */
@Composable
private fun DnsHeaderCard(
    data: DnsStatus,
    tvBump: Int,
    onCopyDomain: ((String) -> Unit)?,
    onCopyName: ((String) -> Unit)?
) {
    val on = data.tailnet?.enabled ?: false
    val tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    // The tint is flattened onto the background: an elevated card with a see-through
    // container shows its own shadow through it (NetcheckOverviewCard).
    ElevatedCard(
        colors = CardDefaults.elevatedCardColors(
            containerColor = (if (on) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                .compositeOver(MaterialTheme.colorScheme.background)
        ),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(48.dp).clip(CircleShape).background(tint.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Dns, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(if (on) R.string.dns_header_magic_on else R.string.dns_header_magic_off),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                    )
                    val routes = data.splitRoutes?.size ?: 0
                    Text(
                        if (routes > 0) pluralStringResource(R.plurals.dns_split_domains, routes, routes)
                        else stringResource(R.string.dns_header_no_split),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            val suffix = data.tailnet?.suffix?.takeIf { it.isNotBlank() }
            val name = data.tailnet?.selfName?.takeIf { it.isNotBlank() }
            if (suffix != null || name != null) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.1f))
                Spacer(Modifier.height(4.dp))
            }
            suffix?.let {
                DnsValueRow(
                    label = stringResource(R.string.dns_network_domain),
                    value = it,
                    copyLabel = stringResource(R.string.dns_cd_copy_domain),
                    tvBump = tvBump,
                    onCopy = onCopyDomain?.let { copy -> { copy(it) } }
                )
            }
            name?.let {
                DnsValueRow(
                    label = stringResource(R.string.dns_device_name),
                    value = it,
                    copyLabel = stringResource(R.string.dns_cd_copy_name),
                    tvBump = tvBump,
                    onCopy = onCopyName?.let { copy -> { copy(it) } }
                )
            }
        }
    }
}

/**
 * A label small over its value, in the manner of a peer's detail rows. With [onCopy] the row
 * is a target with a copy icon at its end; without, it is only read.
 */
@Composable
private fun DnsValueRow(
    label: String,
    value: String,
    copyLabel: String,
    tvBump: Int,
    onCopy: (() -> Unit)?
) {
    val shape = MaterialTheme.shapes.medium
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onCopy != null) Modifier
                    .tvFocusRing(source, shape)
                    .clip(shape)
                    .clickable(
                        interactionSource = source,
                        indication = LocalIndication.current,
                        onClickLabel = copyLabel,
                        onClick = onCopy
                    )
                else Modifier
            )
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                fontFamily = FontFamily.Monospace,
                fontSize = (13 + tvBump).sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        if (onCopy != null) {
            Spacer(Modifier.width(8.dp))
            Icon(
                Icons.Default.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** A tool's card: its icon, its name and one line on what it does, over the tool itself. */
@Composable
private fun DnsToolCard(
    icon: ImageVector,
    title: String,
    description: String,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    DnsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GroupIcon(icon)
            Spacer(Modifier.width(14.dp))
            // The title takes what is left after the button, and the button never shrinks:
            // with both sized by their own text, the Russian strings collided.
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (action != null) {
                Spacer(Modifier.width(12.dp))
                action()
            }
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

/** The answer of a test: a tick or a cross and what it says, tinted by the outcome. */
@Composable
private fun DnsResultPill(ok: Boolean, text: String, tvBump: Int) {
    val tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
    Surface(
        color = tint.copy(alpha = 0.12f),
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (ok) Icons.Default.CheckCircle else Icons.Default.Error,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(text, color = tint, fontWeight = FontWeight.SemiBold, fontSize = (13 + tvBump).sp)
        }
    }
}

@Composable
private fun DnsLocalTestCard(result: String?, testing: Boolean, tv: Boolean, tvBump: Int, onTest: () -> Unit) {
    DnsToolCard(
        icon = Icons.Default.NetworkCheck,
        title = stringResource(R.string.dns_test_local_server_title),
        description = stringResource(R.string.dns_local_test_desc),
        action = {
            Button(
                onClick = onTest,
                // Still a target for the remote while the test runs: see the route tests.
                enabled = !testing || tv,
                shape = MaterialTheme.shapes.medium,
                // Busy, not dead: it keeps its fill, as the lookup button's does, or the
                // indicator (onPrimary) sits on the disabled grey and barely shows.
                colors = ButtonDefaults.buttonColors(
                    disabledContainerColor = MaterialTheme.colorScheme.primary,
                    disabledContentColor = MaterialTheme.colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 36.dp)
            ) {
                // The label stays laid out, unseen, while the indicator is drawn over it:
                // the button keeps its width instead of shrinking to its minimum and back.
                Box(contentAlignment = Alignment.Center) {
                    Row(Modifier.alpha(if (testing) 0f else 1f), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.dns_test_btn), fontSize = (12 + tvBump).sp, maxLines = 1, softWrap = false)
                    }
                    if (testing) ButtonBusyIndicator(16.dp, color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
    ) {
        if (result != null) {
            val outcome = dnsTestOutcome(result)
            val text = when {
                !outcome.ok -> stringResource(R.string.dns_test_failed_format, outcome.reason)
                outcome.replyBytes != null -> stringResource(R.string.dns_test_success_format, outcome.replyBytes, outcome.latencyMs)
                else -> stringResource(R.string.dns_test_ok_latency_format, outcome.latencyMs)
            }
            DnsResultPill(outcome.ok, text, tvBump)
        } else {
            Text(
                stringResource(R.string.dns_test_not_run),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

/** No split routes: said in a card, so the section does not end in nothing. */
@Composable
private fun DnsSplitEmptyCard() {
    DnsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GroupIcon(Icons.AutoMirrored.Filled.AltRoute, tint = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.dns_split_empty),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    stringResource(R.string.dns_split_empty_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * One split-DNS domain and the resolvers it is sent to: the domain as the card's title, with
 * its copy button, then a row per resolver with its test and its copy. The test buttons keep a
 * remote's size on a television and stay a target while the test runs (the click is ignored):
 * a button that goes dead takes the remote's focus with it.
 */
@Composable
private fun DnsSplitRouteCard(
    domain: String,
    resolvers: List<DnsAddr>,
    results: Map<String, String>,
    testing: Map<String, Boolean>,
    tv: Boolean,
    tvBump: Int,
    onTest: (String) -> Unit,
    onCopyDomain: ((String) -> Unit)?,
    onCopyIp: ((String) -> Unit)?
) {
    val cleanDomain = domain.trimEnd('.')
    DnsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GroupIcon(Icons.AutoMirrored.Filled.AltRoute)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    cleanDomain,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    pluralStringResource(R.plurals.dns_resolvers, resolvers.size, resolvers.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (onCopyDomain != null) {
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = { onCopyDomain(cleanDomain) }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.ContentCopy,
                        stringResource(R.string.dns_cd_copy_domain),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            resolvers.forEach { dnsAddr ->
                val ip = dnsAddr.addr
                val key = "${domain}_${ip}"
                DnsResolverRow(
                    ip = ip,
                    result = results[key]?.let(::dnsTestOutcome),
                    testing = testing[key] ?: false,
                    tv = tv,
                    tvBump = tvBump,
                    onTest = { onTest(ip) },
                    onCopy = onCopyIp?.let { copy -> { copy(ip) } }
                )
            }
        }
    }
}

@Composable
private fun DnsResolverRow(
    ip: String,
    result: DnsTestOutcome?,
    testing: Boolean,
    tv: Boolean,
    tvBump: Int,
    onTest: () -> Unit,
    onCopy: (() -> Unit)?
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(ip, fontFamily = FontFamily.Monospace, fontSize = (13 + tvBump).sp, color = MaterialTheme.colorScheme.onSurface)
                if (result != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                        val tint = if (result.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        Icon(
                            if (result.ok) Icons.Default.CheckCircle else Icons.Default.Error,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (result.ok) stringResource(R.string.dns_route_ping_format, result.latencyMs)
                            else stringResource(R.string.dns_test_failed_format, result.reason),
                            fontSize = (11 + tvBump).sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tint,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            IconButton(
                onClick = onTest,
                modifier = Modifier.size(if (tv) 44.dp else 36.dp),
                enabled = !testing || tv
            ) {
                if (testing) {
                    ButtonBusyIndicator(if (tv) 20.dp else 16.dp)
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = stringResource(R.string.dns_cd_test_server),
                        modifier = Modifier.size(if (tv) 26.dp else 20.dp),
                        tint = if (result?.ok == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (onCopy != null) {
                IconButton(onClick = onCopy, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = stringResource(R.string.dns_cd_copy_ip),
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
