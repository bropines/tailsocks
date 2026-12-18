package io.github.bropines.tailscaled.ui

import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.BuildConfig
import androidx.compose.ui.res.stringResource

import io.github.bropines.tailscaled.admin.*
import io.github.bropines.tailscaled.core.*
import io.github.bropines.tailscaled.models.*

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import appctr.Appctr
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme
import io.github.bropines.tailscaled.core.AppJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.decodeFromString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

// --- Typed models for the daemon's raw status / netcheck JSON ---

@Serializable
private data class NetcheckResponse(
    @SerialName("PortMappingSkipped") val portMappingSkipped: String? = null,
    @SerialName("Report") val report: NetcheckReport? = null,
    @SerialName("DERPMeta") val derpMeta: Map<String, DerpMetaEntry>? = null,
    @SerialName("Error") val error: String? = null
)

@Serializable
private data class NetcheckReport(
    @SerialName("UDP") val udp: Boolean = false,
    @SerialName("IPv4") val ipv4: Boolean = false,
    @SerialName("IPv6") val ipv6: Boolean = false,
    @SerialName("MappingVariesByDestIP") val mappingVaries: Boolean = false,
    @SerialName("UPnP") val upnp: Boolean? = null,
    @SerialName("PMP") val pmp: Boolean? = null,
    @SerialName("PCP") val pcp: Boolean? = null,
    @SerialName("GlobalV4") val globalV4: String = "",
    @SerialName("GlobalV6") val globalV6: String = "",
    @SerialName("PreferredDERP") val preferredDerp: Int = 0,
    @SerialName("RegionLatency") val regionLatency: Map<String, Double?>? = null
)

/** Older bridges may have no reason. Never infer one from a different network after the test. */
internal fun portMappingHint(reason: String?): Int? = when (reason) {
    "no_gateway" -> R.string.netcheck_no_gateway
    "non_private_gateway" -> R.string.netcheck_public_gateway
    "no_matching_interface" -> R.string.netcheck_no_subnet
    else -> null
}

/** Null when the check was skipped. An empty list means no service answered. */
internal fun portMappingProtocols(upnp: Boolean?, pmp: Boolean?, pcp: Boolean?): List<String>? {
    if (upnp == null && pmp == null && pcp == null) return null
    return listOfNotNull("UPnP".takeIf { upnp == true }, "NAT-PMP".takeIf { pmp == true }, "PCP".takeIf { pcp == true })
}

@Serializable
private data class DerpMetaEntry(
    @SerialName("Code") val code: String? = null,
    @SerialName("Name") val name: String? = null
)

// --- In-memory report holders for the Compose UI ---

/**
 * What the overview card says about this device. [CONFIRMING] is the moment right after a start:
 * the backend is Running and the tailnet answers, but the coordination server has not yet marked
 * this node online (`Self.Online` is false). Calling that OFFLINE was wrong — a re-run seconds
 * later said CONNECTED.
 */
enum class NetcheckVerdict { CONNECTED, CONFIRMING, OFFLINE }

/** How long after the daemon's start a node not yet marked online counts as being confirmed. */
internal const val NETCHECK_CONFIRM_GRACE_MS = 20_000L

/** How long a run that ended in [NetcheckVerdict.CONFIRMING] waits before it reads the status once more. */
internal const val NETCHECK_CONFIRM_REREAD_MS = 4_000L

/**
 * The verdict, from the status fields it rests on. Online in the coordination server's eyes is
 * connected, whatever else. Not online is offline when the backend is not Running; when it is,
 * the node is still being confirmed while the daemon is younger than [NETCHECK_CONFIRM_GRACE_MS]
 * ([daemonAgeMs], null when unknown) or while the same status shows the tailnet working — peers
 * marked online come from a network map, a home relay from a live DERP connection. With neither,
 * past the grace time, it is offline. Pure, so the table has a test.
 */
internal fun netcheckVerdict(
    selfOnline: Boolean,
    backendRunning: Boolean,
    onlinePeers: Int,
    hasHomeRelay: Boolean,
    daemonAgeMs: Long?
): NetcheckVerdict = when {
    selfOnline -> NetcheckVerdict.CONNECTED
    !backendRunning -> NetcheckVerdict.OFFLINE
    daemonAgeMs != null && daemonAgeMs in 0 until NETCHECK_CONFIRM_GRACE_MS -> NetcheckVerdict.CONFIRMING
    onlinePeers > 0 || hasHomeRelay -> NetcheckVerdict.CONFIRMING
    else -> NetcheckVerdict.OFFLINE
}

data class ConnectionStatus(
    val verdict: NetcheckVerdict,
    val tailscaleIp: String,
    /**
     * The home DERP region as "Name (code)", empty when the node has none.
     * Taken from Self.Relay, which magicsock sets to the home region's code: it
     * is where peers reach this node when no direct path works. It does not say
     * whether traffic is relayed right now — that is decided per peer — and
     * reading it as that made a healthy node always show "Relay" and a node
     * with no relay at all show "Direct P2P".
     */
    val homeDerp: String,
    /** This run's latency to [homeDerp], when that region answered the probes. */
    val homeDerpLatencyMs: Double?
) {
    val online: Boolean get() = verdict == NetcheckVerdict.CONNECTED
}

data class DiagnosticsReport(
    val udpWorking: Boolean,
    val ipv4Working: Boolean,
    val ipv4Address: String,
    val ipv6Working: Boolean,
    val ipv6Address: String,
    val mappingVaries: Boolean,
    val portMapping: String,
    val portMappingDetected: Boolean,
    val preferredDerpId: Int,
    val preferredDerpName: String,
    val totalPeers: Int,
    val onlinePeers: Int,
    /** The MTU of the link the packets leave by; null when it could not be read. */
    val link: LinkMtuReading? = null,
    val portMappingHint: String? = null
)

data class DerpLatencyItem(
    val regionId: Int,
    val code: String,
    val name: String,
    val latencyMs: Double,
    val isPreferred: Boolean
)

/** One finished run: what the screen draws, and the text the copy button hands out. */
data class NetcheckResult(
    val connection: ConnectionStatus,
    val diagnostics: DiagnosticsReport,
    val derpLatencies: List<DerpLatencyItem>,
    val textReport: String
)

/** The link MTU a preview shows beside the demo's netcheck, as [LinkMtu.read] would have found it. Null in the app. */
val LocalDemoLinkMtu = staticCompositionLocalOf<LinkMtuReading?> { null }

object NetcheckCache {
    var lastReportTime: Long = 0
    var daemonStartTime: Long = 0
    var result: NetcheckResult? = null
    var errorMessage: String? = null

    fun clear() {
        lastReportTime = 0
        daemonStartTime = 0
        result = null
        errorMessage = null
    }
}

/**
 * The status document, or the daemon's own complaint as the exception. Checked
 * before the netcheck is started: that takes seconds and is pointless once the
 * daemon has said it is not running.
 */
internal fun decodeNetcheckStatus(rawStatus: String): StatusResponse = when (val read = DaemonStatus.parse(rawStatus)) {
    is DaemonStatus.Read.Ok -> read.status
    is DaemonStatus.Read.Failed -> throw Exception(read.error)
}

/**
 * Turns the status document and the bridge's netcheck answer — the report plus
 * the DERP region names, as Appctr.getNetcheckFromAPI returns it — into what the
 * screen shows. The live run and a preview's LocalDemo both come through here,
 * so a render cannot show something the app would read differently. [link] is the
 * link MTU read beside the netcheck, which the daemon knows nothing about.
 * [backendRunning] and [daemonAgeMs] feed [netcheckVerdict]; a preview passes its demo's
 * backend state and no age, so a node not yet marked online reads as being confirmed only
 * when the same status shows the tailnet working, as it would past the grace time.
 */
internal fun parseNetcheck(
    context: Context,
    status: StatusResponse,
    rawNetcheck: String,
    link: LinkMtuReading? = null,
    backendRunning: Boolean = false,
    daemonAgeMs: Long? = null
): NetcheckResult {
    val netcheckResp = if (rawNetcheck.isBlank()) null
        else runCatching { AppJson.decodeFromString<NetcheckResponse>(rawNetcheck) }.getOrNull()
    if (netcheckResp == null) throw Exception("Received invalid response from bridge")
    netcheckResp.error?.let { throw Exception(it) }
    val netcheck = netcheckResp.report ?: throw Exception("Received invalid response from bridge")
    val derpMeta = netcheckResp.derpMeta.orEmpty()

    val self = status.self
    val online = self?.online ?: false
    val tailscaleIp = self?.tailscaleIPs?.firstOrNull() ?: "Unknown"

    // "Frankfurt (fra)"; the code alone when the map has no name for it.
    fun regionLabel(id: Int): String {
        val meta = derpMeta[id.toString()] ?: return "Region $id"
        val code = meta.code ?: ""
        val name = meta.name ?: ""
        return if (name.isNotEmpty()) "$name ($code)" else code
    }

    val preferredDerp = netcheck.preferredDerp
    val preferredDerpName = if (preferredDerp != 0) regionLabel(preferredDerp) else "Unknown"

    val latencyList = netcheck.regionLatency.orEmpty().mapNotNull { (key, value) ->
        val rId = key.toIntOrNull() ?: 0
        if (rId == 0 || value == null) return@mapNotNull null
        val meta = derpMeta[key]
        DerpLatencyItem(
            regionId = rId,
            code = meta?.code ?: "region$rId",
            name = meta?.name ?: "Region $rId",
            latencyMs = if (value < 1000.0) value * 1000.0 else value / 1_000_000.0,
            isPreferred = rId == preferredDerp
        )
    }.sortedBy { it.latencyMs }

    // Self.Relay names the home region by its code; the report keys regions by id.
    val homeCode = self?.relay ?: ""
    val homeId = if (homeCode.isEmpty()) null
        else derpMeta.entries.firstOrNull { it.value.code == homeCode }?.key?.toIntOrNull()
    val homeDerp = when {
        homeCode.isEmpty() -> ""
        homeId != null -> regionLabel(homeId)
        else -> homeCode
    }
    val homeLatency = homeId?.let { id -> latencyList.firstOrNull { it.regionId == id }?.latencyMs }

    val peers = status.peers
    val peerCount = peers?.size ?: 0
    val onlinePeers = peers?.values?.count { it.online == true } ?: 0
    val verdict = netcheckVerdict(
        selfOnline = online,
        backendRunning = backendRunning,
        onlinePeers = onlinePeers,
        hasHomeRelay = homeCode.isNotEmpty(),
        daemonAgeMs = daemonAgeMs
    )

    val udp = netcheck.udp
    val ipv4 = netcheck.ipv4
    val ipv6 = netcheck.ipv6
    val mappingVaries = netcheck.mappingVaries
    val protocols = portMappingProtocols(netcheck.upnp, netcheck.pmp, netcheck.pcp)
    val mappingHint = if (protocols == null) portMappingHint(netcheckResp.portMappingSkipped)?.let { context.getString(it) } else null
    val portMapping = when {
        protocols == null -> context.getString(R.string.netcheck_port_mapping_skipped)
        protocols.isEmpty() -> context.getString(R.string.netcheck_port_mapping_none)
        else -> protocols.joinToString()
    }
    val globalV4 = netcheck.globalV4
    val globalV6 = netcheck.globalV6

    // Build text report for copying
    val healthOutput = StringBuilder()
    healthOutput.append(context.getString(R.string.netcheck_connection_health))
    healthOutput.append(context.getString(R.string.netcheck_status, when (verdict) {
        NetcheckVerdict.CONNECTED -> "🟢 ONLINE"
        NetcheckVerdict.CONFIRMING -> "🟡 CONNECTING (not confirmed by the coordination server yet)"
        NetcheckVerdict.OFFLINE -> "🔴 OFFLINE"
    }))
    healthOutput.append(context.getString(R.string.netcheck_tailscale_ip, tailscaleIp))
    healthOutput.append(
        when {
            homeDerp.isEmpty() -> context.getString(R.string.netcheck_report_no_home_derp)
            homeLatency != null -> context.getString(R.string.netcheck_report_home_derp, "$homeDerp · ${"%.1f".format(homeLatency)} ms")
            else -> context.getString(R.string.netcheck_report_home_derp, homeDerp)
        }
    )

    healthOutput.append(context.getString(R.string.netcheck_running_diagnostics))
    healthOutput.append(context.getString(R.string.netcheck_udp, if (udp) "✅ Working" else "❌ Blocked"))
    healthOutput.append(context.getString(R.string.netcheck_ipv4, if (ipv4) "✅ Yes, $globalV4" else "❌ No"))
    healthOutput.append(context.getString(R.string.netcheck_ipv6, if (ipv6) "✅ Yes, $globalV6" else "❌ No"))
    healthOutput.append(context.getString(R.string.netcheck_nat_mapping, if (mappingVaries) "⚠️ Yes (Symmetric NAT)" else "✅ No"))
    healthOutput.appendLine(context.getString(R.string.netcheck_port_mapping, portMapping))
    mappingHint?.let { healthOutput.appendLine(it) }
    // Said only when it is a problem, as on the screen; the diagnostics report has it always.
    if (link != null && link.verdict is MtuVerdict.TooSmall) {
        healthOutput.append(context.getString(R.string.netcheck_report_mtu_small, link.verdict.mtu, link.iface, link.verdict.needed))
    }
    if (preferredDerp != 0) {
        healthOutput.append(context.getString(R.string.netcheck_nearest_derp, preferredDerp))
    }
    if (latencyList.isNotEmpty()) {
        healthOutput.append(context.getString(R.string.netcheck_derp_latency))
        latencyList.forEach { healthOutput.append("${it.code}: ${"%.1f".format(it.latencyMs)}ms (${it.name})\n") }
    }

    healthOutput.append(context.getString(R.string.netcheck_peer_summary))
    if (peers != null) {
        healthOutput.append(context.getString(R.string.netcheck_total_peers, peerCount))
        healthOutput.append(context.getString(R.string.netcheck_online_peers, onlinePeers))
    }

    return NetcheckResult(
        connection = ConnectionStatus(
            verdict = verdict,
            tailscaleIp = tailscaleIp,
            homeDerp = homeDerp,
            homeDerpLatencyMs = homeLatency
        ),
        diagnostics = DiagnosticsReport(
            udpWorking = udp,
            ipv4Working = ipv4,
            ipv4Address = globalV4,
            ipv6Working = ipv6,
            ipv6Address = globalV6,
            mappingVaries = mappingVaries,
            portMapping = portMapping,
            portMappingDetected = !protocols.isNullOrEmpty(),
            portMappingHint = mappingHint,
            preferredDerpId = preferredDerp,
            preferredDerpName = preferredDerpName,
            totalPeers = peerCount,
            onlinePeers = onlinePeers,
            link = link
        ),
        derpLatencies = latencyList,
        textReport = healthOutput.toString()
    )
}

/**
 * Starts the service and returns once its daemon can answer a netcheck; false
 * when the start was given up instead.
 *
 * The Start button used to run the diagnostics right after the start command,
 * which only reproduced the error it was pressed to fix: the daemon was nowhere
 * near up yet. The service announces START once the daemon is launched and STOP
 * when a start is abandoned (the root daemon refused, a stop came in meanwhile).
 * START alone is not enough either: the netcheck asks the daemon for its DERP
 * map, which it holds only once the backend is Running, so the wait goes on
 * until it is, or settles somewhere no waiting helps (logged out). A daemon that
 * is already up is not started again — the service would announce nothing.
 *
 * Null when the start was refused before anything was started: the SOCKS5 address
 * is empty and the shared refusal has said so in a toast (ServiceStart.kt). The
 * start and the wait are the shared ones; only the receiver is Netcheck's own,
 * because it has to hear a start given up (STOP).
 */
private suspend fun startServiceAndWait(context: Context): Boolean? {
    if (refuseEmptySocks5(context)) return null
    val alreadyUp = withContext(Dispatchers.IO) { runCatching { Appctr.isRunning() }.getOrDefault(false) }
    if (!alreadyUp) {
        val heard = CompletableDeferred<String?>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) { heard.complete(intent.action) }
        }
        // Registered before the start, or a quick start could announce itself unheard.
        ContextCompat.registerReceiver(
            context, receiver,
            IntentFilter().apply { addAction("START"); addAction("STOP") },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        try {
            // Refused only if the address was cleared since the check above.
            if (!startTailSocks(context)) return null
            // A Root Mode start goes through su and can take a while. Past this the
            // diagnostics run anyway and say for themselves what is wrong.
            if (withTimeoutOrNull(45_000) { heard.await() } == "STOP") return false
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
    awaitDaemonAnswering()
    return true
}

class NetcheckActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapContextWithLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TailSocksTheme {
                NetcheckScreen(onBack = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NetcheckScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    // LocalInspectionMode is true only in the preview renderer, which has no
    // daemon and no native bridge: touching Appctr there loads gojni and fails.
    val inPreview = LocalInspectionMode.current
    // A preview may hand in the daemon's answers. They are parsed here and now —
    // nothing started from LaunchedEffect would land before the picture is taken —
    // and one that does not parse shows as the error it would be in the app.
    val demo = LocalDemo.current
    val demoLink = LocalDemoLinkMtu.current
    val demoOutcome = remember(demo, demoLink) {
        demo?.let { d ->
            runCatching {
                parseNetcheck(
                    context, decodeNetcheckStatus(d.statusJson ?: ""), d.netcheckJson ?: "", demoLink,
                    backendRunning = d.backendState == "Running"
                )
            }
        }
    }
    var isRunning by remember { mutableStateOf(false) }
    // Set while the Start button's service start is under way; the diagnostics follow it.
    var startingService by remember { mutableStateOf(false) }
    var result by remember {
        mutableStateOf(if (demoOutcome != null) demoOutcome.getOrNull() else NetcheckCache.result)
    }
    var errorMessage by remember {
        mutableStateOf(
            if (demoOutcome != null) demoOutcome.exceptionOrNull()?.let { it.message ?: "Unknown error" }
            else NetcheckCache.errorMessage
        )
    }
    val busy = isRunning || startingService
    val clipboardOffered = Feature.CLIPBOARD_ACTIONS.offered()
    /** Where the remote starts on a television: on the report, once. */
    val initialFocusSpent = remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    fun copyReport(text: String) {
        if (text.isEmpty()) return
        copyToClipboard(context, "Netcheck Report", text, context.getString(R.string.netcheck_report_copied))
    }

    // Which run is the latest: the status re-read of an older one must not draw over a newer run.
    var runSeq by remember { mutableStateOf(0) }

    fun runDiagnostics() {
        val thisRun = ++runSeq
        isRunning = true
        errorMessage = null
        scope.launch(Dispatchers.IO) {
            try {
                val currentDaemonStart = Appctr.getDaemonStartTime()
                // Neither answer goes to logcat: the status names every device of the tailnet
                // with its addresses, and this process's logcat can end up in a saved log file.
                val status = decodeNetcheckStatus(Appctr.getStatusFromAPI())
                val rawNetcheck = Appctr.getNetcheckFromAPI()
                val link = LinkMtu.read(context)
                // The backend state and the daemon's age tell "not confirmed yet" from offline
                // (netcheckVerdict). The start time is in Unix seconds; a daemon that never
                // started has none.
                fun verdictInputs(): Pair<Boolean, Long?> {
                    val running = runCatching { Appctr.getBackendState() }.getOrDefault("") == "Running"
                    val age = currentDaemonStart.takeIf { it > 0 }?.let { System.currentTimeMillis() - it * 1000 }
                    return running to age
                }
                val (running, age) = verdictInputs()
                val fresh = parseNetcheck(context, status, rawNetcheck, link, running, age)

                fun publish(shown: NetcheckResult) {
                    NetcheckCache.lastReportTime = System.currentTimeMillis()
                    NetcheckCache.daemonStartTime = currentDaemonStart
                    NetcheckCache.result = shown
                    NetcheckCache.errorMessage = null
                    result = shown
                    errorMessage = null
                }

                withContext(Dispatchers.Main) {
                    publish(fresh)
                    isRunning = false
                }

                // Run while the coordination server has not confirmed this node yet: read the
                // status once more a few seconds later and redraw the verdict from it (the
                // netcheck itself is not asked again — the relays have not moved). Once only:
                // a node still unconfirmed then keeps saying so until the user runs it again.
                // A failed re-read changes nothing: the first verdict stays.
                if (fresh.connection.verdict == NetcheckVerdict.CONFIRMING) {
                    delay(NETCHECK_CONFIRM_REREAD_MS)
                    val reread = runCatching {
                        val (runningNow, ageNow) = verdictInputs()
                        parseNetcheck(context, decodeNetcheckStatus(Appctr.getStatusFromAPI()), rawNetcheck, link, runningNow, ageNow)
                    }.getOrNull()
                    if (reread != null) withContext(Dispatchers.Main) { if (runSeq == thisRun && !isRunning) publish(reread) }
                }
            } catch (e: Exception) {
                android.util.Log.e("Netcheck", "Error: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    NetcheckCache.clear()
                    NetcheckCache.errorMessage = e.message ?: "Unknown error"

                    errorMessage = NetcheckCache.errorMessage
                    result = null
                    isRunning = false
                }
            }
        }
    }

    fun startServiceThenDiagnose() {
        startingService = true
        errorMessage = null
        scope.launch {
            // The system may refuse the foreground start itself; that is an error
            // to show here, not a crash.
            val cameUp = try {
                startServiceAndWait(context)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("Netcheck", "Service start failed: ${e.message}", e)
                startingService = false
                NetcheckCache.errorMessage = e.message ?: context.getString(R.string.netcheck_service_stopped)
                errorMessage = NetcheckCache.errorMessage
                return@launch
            }
            startingService = false
            when (cameUp) {
                true -> runDiagnostics()
                false -> {
                    NetcheckCache.errorMessage = context.getString(R.string.netcheck_service_stopped)
                    errorMessage = NetcheckCache.errorMessage
                }
                // Refused with its own toast: nothing was started, there is no error to show.
                null -> Unit
            }
        }
    }

    LaunchedEffect(Unit) {
        // A preview shows what LocalDemo handed in, or the waiting state: it has
        // no daemon to ask.
        if (demo != null || inPreview) return@LaunchedEffect
        val currentDaemonStart = try { Appctr.getDaemonStartTime() } catch (e: Exception) { 0L }
        val isCacheValid = NetcheckCache.lastReportTime > 0 &&
                (System.currentTimeMillis() - NetcheckCache.lastReportTime < 30 * 60 * 1000) &&
                (NetcheckCache.daemonStartTime == currentDaemonStart)

        if (isCacheValid) {
            // Use cached values
            result = NetcheckCache.result
            errorMessage = NetcheckCache.errorMessage
        } else {
            runDiagnostics()
        }
    }

    // A phone keeps its single column; a medium window and up lays the report out (NetcheckWide).
    val window = rememberWindowLayout()

    PredictiveBackContainer(
        onBack = onBack,
        // Back here only closes the Activity, so the container installs no callback and
        // the platform animates across to the real screen underneath.
        popsInAppState = false
    ) {
        Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.netcheck_title),
                onBack = onBack,
                actions = {
                    // Nothing to paste into on a television: the report is read off the screen.
                    result?.takeIf { clipboardOffered }?.let { shown ->
                        IconButton(onClick = { copyReport(shown.textReport) }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.netcheck_cd_copy_report))
                        }
                    }
                    // On a television the button stays a target while a run is under way (the click
                    // is ignored): a target that goes dead takes the remote's focus with it.
                    IconButton(onClick = { if (!busy) runDiagnostics() }, enabled = !busy || isTv) {
                        if (busy) {
                            ButtonBusyIndicator(24.dp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.netcheck_cd_run_diagnostics))
                        }
                    }
                }
            )
        }
    ) { padding ->
        val wideResult = result.takeIf { window.multiColumn && errorMessage == null }
        if (wideResult != null) {
            // A report on a medium window and up: cards side by side, the relays in columns.
            Box(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            ) { NetcheckWide(wideResult, window, initialFocusSpent) }
        } else {
        // Held to a readable width on a tablet; see ReadableWidth.
        ReadableWidth {
        Box(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            val shown = result
            when {
                errorMessage != null -> {
                    // Error State
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp)
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Default.Error,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(64.dp)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = stringResource(R.string.netcheck_failed),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = errorMessage ?: "Unknown error",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(16.dp),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Spacer(modifier = Modifier.height(24.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(
                                onClick = { startServiceThenDiagnose() },
                                shape = MaterialTheme.shapes.medium,
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.action_start_service))
                            }
                            OutlinedButton(
                                onClick = { runDiagnostics() },
                                shape = MaterialTheme.shapes.medium
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.action_retry))
                            }
                        }
                    }
                }

                shown == null -> {
                    // Loading State — also the first frame, before the first run has begun,
                    // which used to be an empty page.
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        LoadingIndicator(
                            modifier = Modifier.size(64.dp),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Text(
                            text = stringResource(if (startingService) R.string.netcheck_starting_service else R.string.netcheck_analyzing),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(if (startingService) R.string.netcheck_starting_service_desc else R.string.netcheck_testing_latency_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                else -> {
                    // Success State Dashboard
                    val report = shown.diagnostics
                    val derpLatencies = shown.derpLatencies

                    val listState = rememberLazyListState()
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .tvReadingPane(listState, focusOnce = initialFocusSpent)
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        item {
                            Spacer(modifier = Modifier.height(8.dp))
                            NetcheckOverviewCard(shown.connection)
                        }

                        // Protocol capabilities Card
                        item { NetcheckProtocolCard(report) }

                        // DERP Server Latencies Card
                        if (derpLatencies.isNotEmpty()) {
                            item { NetcheckDerpCard(report, derpLatencies) }
                        }

                        item { NetcheckHint() }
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
 * The verdict — connected, not confirmed yet, or offline — this node's address, its home relay. [fill] stretches its
 * content to the card's height, for a card that stands beside a taller one.
 */
@Composable
private fun NetcheckOverviewCard(status: ConnectionStatus, modifier: Modifier = Modifier, fill: Boolean = false) {
    val homeMissing = status.homeDerp.isEmpty()
    // Online without a home relay is connected in name only for every
    // peer it has no direct path to, so it gets a warning, not a tick.
    val confirming = status.verdict == NetcheckVerdict.CONFIRMING
    val (statusIcon, statusTint) = when {
        // Not an error yet: the coordination server has not answered for this node.
        confirming -> Icons.Default.HourglassTop to MaterialTheme.colorScheme.tertiary
        !status.online -> Icons.Default.Cancel to MaterialTheme.colorScheme.error
        homeMissing -> Icons.Default.Warning to MaterialTheme.colorScheme.error
        else -> Icons.Default.CheckCircle to MaterialTheme.colorScheme.primary
    }

    // Overview Card. The tint is flattened onto the background: an
    // elevated card with a see-through container shows its own shadow
    // through it, a grey cast over the whole card in a light theme.
    ElevatedCard(
        colors = CardDefaults.elevatedCardColors(
            containerColor = (when {
                status.online -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                confirming -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.4f)
                else -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
            })
                .compositeOver(MaterialTheme.colorScheme.background)
        ),
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (fill) Modifier.fillMaxHeight() else Modifier)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(statusTint.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = statusTint,
                    modifier = Modifier.size(28.dp)
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        when (status.verdict) {
                            NetcheckVerdict.CONNECTED -> R.string.netcheck_connected
                            NetcheckVerdict.CONFIRMING -> R.string.netcheck_confirming
                            NetcheckVerdict.OFFLINE -> R.string.netcheck_offline
                        }
                    ),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium,
                    color = when (status.verdict) {
                        NetcheckVerdict.CONNECTED -> MaterialTheme.colorScheme.onPrimaryContainer
                        // The card is a 40% tint over the background, so in a dark theme
                        // whose tertiary container is light, its on-colour is dark on dark.
                        NetcheckVerdict.CONFIRMING -> MaterialTheme.colorScheme.tertiary
                        NetcheckVerdict.OFFLINE -> MaterialTheme.colorScheme.onErrorContainer
                    }
                )
                if (confirming) {
                    Text(
                        text = stringResource(R.string.netcheck_confirming_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = stringResource(R.string.netcheck_ip_label, status.tailscaleIp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (homeMissing) {
                    Text(
                        text = stringResource(R.string.netcheck_no_home_derp),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error
                    )
                    HelpText(stringResource(R.string.netcheck_no_home_derp_help))
                } else {
                    Text(
                        text = status.homeDerpLatencyMs?.let {
                            stringResource(R.string.netcheck_home_derp_latency, status.homeDerp, it.roundToInt())
                        } ?: stringResource(R.string.netcheck_home_derp, status.homeDerp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** UDP, IPv4, IPv6, the NAT's mapping, the peers in the map: each working or not. */
@Composable
private fun NetcheckProtocolCard(report: DiagnosticsReport, modifier: Modifier = Modifier) {
    Card(
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.netcheck_sect_protocol),
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.1f))

            CapabilityRow(
                label = stringResource(R.string.netcheck_udp_stun),
                success = report.udpWorking,
                successText = stringResource(R.string.netcheck_working),
                failText = stringResource(R.string.netcheck_blocked)
            )

            CapabilityRow(
                label = stringResource(R.string.netcheck_ipv4_conn),
                success = report.ipv4Working,
                successText = stringResource(R.string.netcheck_available),
                failText = stringResource(R.string.netcheck_unavailable),
                subText = report.ipv4Address
            )

            // Plenty of networks have no IPv6 and Tailscale works on
            // IPv4 alone: worth knowing, not an error.
            CapabilityRow(
                label = stringResource(R.string.netcheck_ipv6_conn),
                success = report.ipv6Working,
                successText = stringResource(R.string.netcheck_available),
                failText = stringResource(R.string.netcheck_unavailable),
                subText = report.ipv6Address,
                warnStyle = true
            )

            CapabilityRow(
                label = stringResource(R.string.netcheck_nat_varies),
                success = !report.mappingVaries,
                successText = stringResource(R.string.netcheck_nat_varies_no),
                failText = stringResource(R.string.netcheck_nat_varies_yes),
                warnStyle = true
            )

            // A router without port mapping is normal, including on mobile data.
            CapabilityRow(
                label = stringResource(R.string.netcheck_port_mapping_label),
                success = report.portMappingDetected,
                successText = report.portMapping,
                failText = report.portMapping,
                warnStyle = true
            )

            CapabilityRow(
                label = stringResource(R.string.netcheck_peers_map),
                success = report.onlinePeers > 0,
                successText = stringResource(R.string.netcheck_peers_online_format, report.onlinePeers, report.totalPeers),
                failText = stringResource(R.string.netcheck_peers_online_none, report.totalPeers)
            )

            report.portMappingHint?.let { HelpText(it, lines = 3) }
            // Only when the link is too small; a fine or unreadable MTU adds nothing here.
            (report.link?.verdict as? MtuVerdict.TooSmall)?.let { LinkMtuFinding(it) }
        }
    }
}

/**
 * The link cannot carry Tailscale's direct packets whole: the number, what is needed, and
 * what a person can do about it, folded. A warning, in the colour of the other checks that
 * degrade a connection without breaking it.
 */
@Composable
private fun LinkMtuFinding(verdict: MtuVerdict.TooSmall) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(top = 2.dp).size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.netcheck_mtu_small, verdict.mtu, verdict.needed),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        // The arrows of a television's reading pane scroll it and never land on a fold inside
        // it, so there the explanation comes open: nothing is left to unfold with the remote.
        val help = stringResource(R.string.netcheck_mtu_help)
        val onTv = isTv
        HelpText(help, modifier = Modifier.padding(start = 28.dp), expanded = remember(help) { mutableStateOf(onTv) })
    }
}

/**
 * Every relay that answered, nearest first. With [minRowWidth] its rows stand in as many
 * columns of at least that width as the card has room for; without, in one.
 */
@Composable
private fun NetcheckDerpCard(
    report: DiagnosticsReport,
    derpLatencies: List<DerpLatencyItem>,
    modifier: Modifier = Modifier,
    minRowWidth: Dp? = null,
) {
    Card(
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                 modifier = Modifier.fillMaxWidth(),
                 verticalAlignment = Alignment.CenterVertically
             ) {
                 Text(
                     text = stringResource(R.string.netcheck_sect_derp),
                     fontWeight = FontWeight.Bold,
                     style = MaterialTheme.typography.titleSmall,
                     color = MaterialTheme.colorScheme.primary
                 )
                 if (report.preferredDerpId != 0) {
                     Text(
                         text = stringResource(R.string.netcheck_nearest_format, report.preferredDerpName),
                         style = MaterialTheme.typography.bodySmall,
                         fontWeight = FontWeight.Medium,
                         color = MaterialTheme.colorScheme.onSurfaceVariant,
                         textAlign = TextAlign.End,
                         modifier = Modifier
                             .weight(1f)
                             .padding(start = 8.dp)
                     )
                 }
             }
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.1f))
            Spacer(modifier = Modifier.height(8.dp))

            if (minRowWidth == null) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    derpLatencies.forEach { item ->
                        DerpLatencyRow(item = item)
                    }
                }
            } else {
                // As many columns of relays as fit, read down and then across:
                // the list is sorted by latency, nearest first, and should read so.
                BoxWithConstraints {
                    val columns = columnsFor(maxWidth, minRowWidth, spacing = 24.dp)
                    val chunks = derpLatencies.chunked(((derpLatencies.size + columns - 1) / columns).coerceAtLeast(1))
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        chunks.forEach { chunk ->
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                chunk.forEach { item -> DerpLatencyRow(item = item) }
                            }
                        }
                        // A list shorter than the columns: the rest stay empty.
                        repeat(columns - chunks.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NetcheckHint() {
    Text(
        text = stringResource(R.string.netcheck_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

/**
 * The report on a medium window and up. From expanded, the verdict and the protocol checks
 * in a column of their own and the relays beside them, in as many columns as fit — the
 * whole report on one screen of a tablet on its side. On a medium window the verdict and
 * the checks side by side when both fit, the relays across under them.
 */
@Composable
private fun NetcheckWide(shown: NetcheckResult, window: WindowLayout, focusOnce: MutableState<Boolean>) {
    val status = shown.connection
    val report = shown.diagnostics
    val derpLatencies = shown.derpLatencies
    if (window.listDetail && derpLatencies.isNotEmpty()) {
        SideBySide(window, Modifier.fillMaxSize(), start = { side ->
            // Nothing in a report is a target for the remote, so each column is one: ringed
            // while the remote is on it, paged by Up and Down.
            val scroll = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .tvReadingPane(scroll, focusOnce = focusOnce)
                    .verticalScroll(scroll)
                    .padding(start = side.start, end = side.end, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                NetcheckOverviewCard(status)
                NetcheckProtocolCard(report)
                NetcheckHint()
            }
        }, end = { side ->
            val scroll = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .tvReadingPane(scroll)
                    .verticalScroll(scroll)
                    .padding(start = side.start, end = side.end, top = 8.dp, bottom = 24.dp)
            ) {
                NetcheckDerpCard(report, derpLatencies, minRowWidth = DerpRowMinWidth)
            }
        })
    } else {
        val scroll = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .tvReadingPane(scroll, focusOnce = focusOnce)
                .verticalScroll(scroll)
                .padding(start = window.margin, end = window.margin, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (columnsFor(window.width - window.margin * 2, 340.dp, 16.dp, maxColumns = 2) == 2) {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    NetcheckOverviewCard(status, Modifier.weight(1f).fillMaxHeight(), fill = true)
                    NetcheckProtocolCard(report, Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                NetcheckOverviewCard(status)
                NetcheckProtocolCard(report)
            }
            if (derpLatencies.isNotEmpty()) NetcheckDerpCard(report, derpLatencies, minRowWidth = DerpRowMinWidth)
            NetcheckHint()
        }
    }
}

/** What a relay's row needs: its code and name, the latency and its bar. */
private val DerpRowMinWidth = 240.dp

/**
 * One line of the capabilities card. [warnStyle] marks a check whose failure
 * degrades the connection rather than breaking it (symmetric NAT, no IPv6): it
 * is drawn as a warning instead of an error.
 *
 * The colours are theme roles, not fixed hues. Primary, tertiary and error are
 * each made to read on the theme's own surfaces, light or dark; the Material
 * green and amber that were here sat at 2.8:1 and 1.6:1 on a light background.
 */
@Composable
fun CapabilityRow(
    label: String,
    success: Boolean,
    successText: String,
    failText: String,
    subText: String = "",
    warnStyle: Boolean = false
) {
    val tint = when {
        success -> MaterialTheme.colorScheme.primary
        warnStyle -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.error
    }
    // The verdict is measured before the weighted label, so unbounded it could
    // take the whole width and leave the label a letter per line (issue #24).
    // Capping it keeps at least 40% for the label; a long verdict wraps instead.
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val verdictMaxWidth = maxWidth * 0.6f
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (subText.isNotEmpty()) {
                    Text(
                        text = subText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            Row(
                modifier = Modifier.widthIn(max = verdictMaxWidth),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (success) successText else failText,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                    textAlign = TextAlign.End
                )
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = when {
                        success -> Icons.Default.CheckCircle
                        warnStyle -> Icons.Default.Warning
                        else -> Icons.Default.Cancel
                    },
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/** Fast, middling, slow — theme roles, for the reason given at [CapabilityRow]. */
@Composable
private fun latencyTint(latencyMs: Double): Color = when {
    latencyMs < 60.0 -> MaterialTheme.colorScheme.primary
    latencyMs < 150.0 -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.error
}

@Composable
fun DerpLatencyRow(item: DerpLatencyItem) {
    val tint = latencyTint(item.latencyMs)
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.code,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (item.isPreferred) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.small
                    ) {
                        // labelSmall is 11sp; the 8sp this badge had was below legible.
                        Text(
                            text = stringResource(R.string.netcheck_nearest_label),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(16.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = stringResource(R.string.netcheck_latency_ms, "%.1f".format(item.latencyMs)),
                fontWeight = FontWeight.SemiBold,
                color = tint,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(4.dp))
            // Visual latency meter bar
            Box(
                modifier = Modifier
                    .width(70.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            ) {
                val fraction = (item.latencyMs / 300.0).coerceIn(0.05, 1.0).toFloat()
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(fraction = fraction)
                        .background(color = tint)
                )
            }
        }
    }
}
