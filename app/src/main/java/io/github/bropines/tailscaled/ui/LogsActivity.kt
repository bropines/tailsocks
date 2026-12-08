package io.github.bropines.tailscaled.ui
import io.github.bropines.tailscaled.R
import io.github.bropines.tailscaled.BuildConfig
import androidx.compose.ui.res.stringResource

import io.github.bropines.tailscaled.admin.*
import io.github.bropines.tailscaled.core.*
import io.github.bropines.tailscaled.models.*

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import appctr.Appctr
import io.github.bropines.tailscaled.ui.theme.TailSocksTheme
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.decodeFromString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import androidx.compose.material3.pulltorefresh.PullToRefreshBox

/**
 * One log line as the Go bridge reports it. [unix] is epoch milliseconds and
 * the key the merged list is ordered by; [timestamp] is the `HH:MM:SS` shown.
 * [seq] numbers the bridge's entries in the order they were added (from 1);
 * lines from the root file and logcat have none (0).
 */
@Serializable
data class LogEntry(
    @SerialName("seq") val seq: Long = 0L,
    @SerialName("unix") val unix: Long = 0L,
    @SerialName("timestamp") val timestamp: String = "",
    @SerialName("level") val level: String = "",
    @SerialName("category") val category: String = "",
    @SerialName("message") val message: String = ""
)

/**
 * What `Appctr.getLogsJSONSince(gen, seq)` answers: the bridge's entries after
 * [seq], or its whole buffer when [reset] — a first read (gen −1) or a clear
 * since the last one. [first] is the oldest entry the buffer still holds (it
 * drops its older half when full); [gen] and [last] go into the next call.
 */
@Serializable
internal data class LogDelta(
    @SerialName("gen") val gen: Long = 0L,
    @SerialName("reset") val reset: Boolean = false,
    @SerialName("first") val first: Long = 0L,
    @SerialName("last") val last: Long = 0L,
    @SerialName("entries") val entries: List<LogEntry> = emptyList()
)

/**
 * The bridge's buffer as the Logs screen holds it, brought up to date by [delta]: replaced on
 * a reset, otherwise trimmed where the buffer trimmed itself and extended by the new entries.
 * The same list comes back when nothing changed, so the screen can tell.
 */
internal fun mergeLogDelta(current: List<LogEntry>, delta: LogDelta): List<LogEntry> {
    if (delta.reset) return delta.entries
    val kept = if (current.isNotEmpty() && current.first().seq < delta.first) current.dropWhile { it.seq < delta.first } else current
    return if (delta.entries.isEmpty()) kept else kept + delta.entries
}

/** Where the Logs screen's read of the bridge's buffer stands, between two reads. */
private class GoLogCursor {
    var gen = -1L
    var seq = 0L
    var entries: List<LogEntry> = emptyList()
}

class LogsActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_CATEGORY = "category"

        /** The Logs screen with one category picked, e.g. [TAILCAT_CATEGORY]. */
        fun intent(context: Context, category: String): Intent =
            Intent(context, LogsActivity::class.java).putExtra(EXTRA_CATEGORY, category)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapContextWithLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val category = intent.getStringExtra(EXTRA_CATEGORY) ?: "ALL"
        setContent {
            TailSocksTheme {
                LogsScreen(onBack = { finish() }, initialCategory = category)
            }
        }
    }
}

/** What tailcat connections write, by name (appctr/tailcat.go); a chip only once there is some. */
const val TAILCAT_CATEGORY = "TAILCAT"

fun getDebugHeader(context: Context): String = Diagnostics.report(context) + "\n\n"

/**
 * The category of the daemon's own lines: its stdout in Proxy mode (tagged by
 * the Go bridge), its file in Root Mode (parsed here). CORE is the app, ROOT
 * the app's Root Mode routing decisions, OTHER the DPI bypass, TAILCAT the
 * tailcat connections. Clearing works by this split: the daemon's lines, the
 * app's (tailcat's among them), or everything.
 */
private const val DAEMON_CATEGORY = "TAILSCALE"

/** What one Clear removes. */
private enum class ClearScope { ALL, APP, DAEMON }

/**
 * Tail reader for the Root Mode daemon log (`<dataDir>/logs/tailscaled.log`).
 * Its lines are the daemon's, so they join the TAILSCALE category, the same
 * tab the daemon's stdout fills in Proxy mode; until 4.1.1 they were a
 * separate ROOT category and shared that tab with the app's routing lines.
 *
 * The daemon appends as root and the file grows without bound; hundreds of KB
 * of netmap dumps are normal. Reading and parsing the whole file on every
 * 2-second refresh made the Logs screen crawl, so only the last [TAIL_BYTES]
 * are read, and the parse is reused until the file's length or mtime changes.
 */
internal object RootDaemonLog {
    private const val TAIL_BYTES = 128 * 1024
    private const val MAX_ENTRIES = 300

    /** `2006/01/02 15:04:05 message`: what Go's log package writes with LstdFlags. */
    private val lineRegex = Regex("""^(\d{4}/\d{2}/\d{2}) (\d{2}:\d{2}:\d{2}) (.*)$""")

    private class Snapshot(val length: Long, val lastModified: Long, val entries: List<LogEntry>)

    @Volatile
    private var cached: Snapshot? = null

    /** Drops the cached parse, e.g. after the file was truncated. */
    fun invalidate() { cached = null }

    /** Parsed entries from the end of the file; empty if it is missing or unreadable. */
    fun tailEntries(file: File): List<LogEntry> {
        if (!file.exists()) { cached = null; return emptyList() }
        val length = file.length()
        val lastModified = file.lastModified()
        cached?.let { if (it.length == length && it.lastModified == lastModified) return it.entries }
        val text = try {
            readTail(file, TAIL_BYTES)
        } catch (e: Exception) {
            android.util.Log.e("LogsActivity", "Error reading root log file: ${e.message}")
            return emptyList()
        }
        val entries = parse(text).takeLast(MAX_ENTRIES)
        cached = Snapshot(length, lastModified, entries)
        return entries
    }

    /**
     * Returns at most the last [maxBytes] of [file] as text. When the read does
     * not start at the beginning of the file the partial first line is dropped,
     * so the result always begins on a line boundary.
     */
    fun readTail(file: File, maxBytes: Int): String {
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            val start = maxOf(0L, length - maxBytes.coerceAtLeast(0))
            val buf = ByteArray((length - start).toInt())
            raf.seek(start)
            raf.readFully(buf)
            val text = String(buf, Charsets.UTF_8)
            if (start == 0L) return text
            val nl = text.indexOf('\n')
            return if (nl >= 0) text.substring(nl + 1) else ""
        }
    }

    /**
     * Splits daemon output into entries. A line that does not start with the
     * Go log date and time is a continuation (multi-line netmap dumps, panics)
     * and is appended to the previous entry. The old code took the first 19
     * characters of every line as its timestamp, which rendered continuation
     * lines as `netmap: self: [B06o [ROOT] netmap: self: [B06oh] ...`.
     *
     * The date and time are local wall-clock, the same clock the Go buffer
     * stamps its entries with, and become the entry's [LogEntry.unix]; a line
     * without a stamp inherits the previous entry's so it stays in place.
     */
    fun parse(text: String): List<LogEntry> {
        // Not thread-safe, hence one per parse: two refresh ticks can overlap on IO.
        val stampFormat = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.US)
        val unixes = ArrayList<Long>()
        val timestamps = ArrayList<String>()
        val messages = ArrayList<StringBuilder>()
        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            val m = lineRegex.matchEntire(line)
            when {
                m != null -> {
                    val unix = try { stampFormat.parse("${m.groupValues[1]} ${m.groupValues[2]}")?.time ?: 0L } catch (e: Exception) { 0L }
                    unixes.add(unix)
                    timestamps.add(m.groupValues[2])
                    messages.add(StringBuilder(m.groupValues[3]))
                }
                messages.isNotEmpty() -> messages.last().append('\n').append(line)
                else -> {
                    unixes.add(0L)
                    timestamps.add("")
                    messages.add(StringBuilder(line))
                }
            }
        }
        return List(timestamps.size) { i ->
            val message = messages[i].toString()
            LogEntry(unix = unixes[i], timestamp = timestamps[i], level = levelOf(message), category = DAEMON_CATEGORY, message = message)
        }
    }

    private fun levelOf(message: String): String {
        val lower = message.lowercase()
        return when {
            lower.contains("error") || lower.contains("failed") || lower.contains("panic") -> "ERROR"
            lower.contains("warn") -> "WARN"
            else -> "INFO"
        }
    }
}

/** Preference: whether the Logs screen also shows the process's own logcat. */
private const val LOGCAT_PREF = "logs_include_logcat"
private const val LOGCAT_CATEGORY = "LOGCAT"

/**
 * The app's own logcat: what the Kotlin side writes with android.util.Log, plus
 * the platform's lines for this process. An app may read its own without any
 * permission; `--pid` keeps it to this process. Optional, because Compose and
 * the platform are chatty, and off by default.
 */
private object LogcatSource {
    private const val MAX_LINES = 600

    /** `-v epoch`: `1757340000.123  pid  tid L Tag: message` */
    private val lineRegex = Regex("""^\s*(\d+)\.(\d{3})\s+\d+\s+\d+\s+([VDIWEF])\s+(.*?)\s*:\s?(.*)$""")

    fun rawText(): String = try {
        val pid = android.os.Process.myPid()
        val proc = ProcessBuilder("logcat", "-d", "-v", "epoch", "--pid=$pid", "-t", MAX_LINES.toString())
            .redirectErrorStream(true).start()
        val text = proc.inputStream.bufferedReader().readText()
        proc.waitFor()
        text
    } catch (e: Exception) {
        ""
    }

    /** Entries newer than [since] (epoch millis); the level follows logcat's priority letter. */
    fun entries(since: Long): List<LogEntry> {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US)
        val out = ArrayList<LogEntry>()
        for (line in rawText().lineSequence()) {
            val m = lineRegex.matchEntire(line) ?: continue
            val unix = m.groupValues[1].toLong() * 1000 + m.groupValues[2].toLong()
            if (unix <= since) continue
            val level = when (m.groupValues[3]) {
                "E", "F" -> "ERROR"
                "W" -> "WARN"
                else -> "INFO"
            }
            out += LogEntry(
                unix = unix,
                timestamp = time.format(Date(unix)),
                level = level,
                category = LOGCAT_CATEGORY,
                message = "${m.groupValues[4]}: ${m.groupValues[5]}"
            )
        }
        return out
    }
}

/** `[2006/01/02 ]15:04:05 [LEVEL] [CATEGORY] message`: a line of [Appctr.getLogs]. */
private val storeLineRegex = Regex("""^(?:(\d{4}/\d{2}/\d{2}) )?(\d{2}:\d{2}:\d{2}) \[([A-Z]+)] \[([A-Z_]+)] (.*)$""")

/**
 * [DemoData.logLines] as entries: each a line of the log store's text export, a line that
 * is not one being the continuation of the entry before it.
 */
private fun demoLogEntries(lines: List<String>): List<LogEntry> {
    val stampFormat = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.US)
    val out = ArrayList<LogEntry>()
    for (line in lines) {
        val m = storeLineRegex.matchEntire(line)
        if (m == null) {
            out.lastOrNull()?.let { out[out.lastIndex] = it.copy(message = it.message + "\n" + line) }
            continue
        }
        val (day, time, level, category, message) = m.destructured
        val unix = if (day.isEmpty()) 0L else runCatching { stampFormat.parse("$day $time")?.time }.getOrNull() ?: 0L
        out += LogEntry(unix = unix, timestamp = time, level = level, category = category, message = message)
    }
    return out
}

/** The widest the category chips get beside the search field before they scroll. */
private val LogFilterChipsMaxWidth = 560.dp

/** One row of the list: an entry, or the divider that opens a new day. */
internal sealed interface LogRow {
    /** [repeats]: how many lines in a row said the same thing; this one is the last of them. */
    data class Entry(val log: LogEntry, val repeats: Int = 1) : LogRow
    data class Day(val label: String) : LogRow
}

/**
 * Inserts a day divider before the first entry of each day, but only when the
 * list spans more than one day. Every line shows just `HH:MM:SS`, and the Go
 * buffer lives as long as the app process — with the phone on for two days,
 * yesterday's "16:43" and today's "11:27" are otherwise indistinguishable.
 */
internal fun withDayDividers(logs: List<LogEntry>, today: String, yesterday: String): List<LogRow> {
    if (logs.isEmpty()) return emptyList()
    val cal = Calendar.getInstance()
    fun dayOf(unix: Long): Long {
        cal.timeInMillis = unix
        return cal.get(Calendar.YEAR) * 1000L + cal.get(Calendar.DAY_OF_YEAR)
    }
    val days = HashSet<Long>()
    for (log in logs) if (log.unix != 0L) days.add(dayOf(log.unix))
    if (days.size < 2) return logs.map { LogRow.Entry(it) }

    val now = System.currentTimeMillis()
    val todayDay = dayOf(now)
    val yesterdayDay = dayOf(now - 86_400_000L)
    val dateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)
    val rows = ArrayList<LogRow>(logs.size + days.size)
    var lastDay = -1L
    for (log in logs) {
        if (log.unix != 0L) {
            val day = dayOf(log.unix)
            if (day != lastDay) {
                lastDay = day
                rows.add(LogRow.Day(when (day) {
                    todayDay -> today
                    yesterdayDay -> yesterday
                    else -> dateFormat.format(Date(log.unix))
                }))
            }
        }
        rows.add(LogRow.Entry(log))
    }
    return rows
}

/**
 * Lines in a row that say the same thing — the same source, level and words, at other times —
 * as one row carrying how many there were and the latest time: a keepalive every few seconds
 * was a screen of one sentence.
 */
internal fun foldRepeatedRows(rows: List<LogRow>): List<LogRow> {
    if (rows.size < 2) return rows
    val out = ArrayList<LogRow>(rows.size)
    for (row in rows) {
        val last = out.lastOrNull()
        if (row is LogRow.Entry && last is LogRow.Entry &&
            last.log.message == row.log.message && last.log.category == row.log.category && last.log.level == row.log.level
        ) {
            out[out.size - 1] = LogRow.Entry(row.log, last.repeats + row.repeats)
        } else out.add(row)
    }
    return out
}

/**
 * An entry longer than [FOLD_OVER_LINES] lines — a netmap dump, a panic — is
 * shown as its first [FOLDED_LINES] lines until tapped, so one dump does not
 * push a screen of real lines out of view.
 */
private const val FOLD_OVER_LINES = 6
private const val FOLDED_LINES = 3

/** Identity of an entry across refreshes, for the set of unfolded ones. */
private fun foldKey(log: LogEntry): Long = log.unix * 31 + log.message.hashCode()

private const val ROOT_LOG_SECTION_HEADER = "\n--- ROOT DAEMON LOGS (tailscaled.log) ---\n"
private const val LOGCAT_SECTION_HEADER = "\n--- LOGCAT (this process) ---\n"
private const val NET_TRACE_SECTION_HEADER = "\n--- NETWORK TRACE (dev build: Root Mode snapshots around network changes) ---\n"

/**
 * Upper bound on what Copy hands to the clipboard. A ClipData travels in a
 * single Binder transaction (about 1 MB, strings as UTF-16), so a daemon log
 * of a few hundred KB made setPrimaryClip fail and nothing was copied at all.
 */
private const val CLIPBOARD_LOG_LIMIT = 400 * 1024

private const val CLIPBOARD_TRUNCATED_MARKER =
    "[... log is large: only the tail is on the clipboard; Save exports the complete log ...]\n"

/** Everything, for Save: the debug header, the Go buffer and the whole daemon log. */
fun buildFullLogString(context: Context): String {
    val header = getDebugHeader(context)
    val goLogs = try { Appctr.getLogs() } catch (e: Exception) { "" }
    val logFile = RootUtils.rootDaemonLogFile(context)
    val rootLogs = if (logFile.exists()) {
        try { ROOT_LOG_SECTION_HEADER + logFile.readText() } catch (e: Exception) { "" }
    } else ""
    val logcat = if (GlobalSettings.getBoolean(context, LOGCAT_PREF, false)) LOGCAT_SECTION_HEADER + LogcatSource.rawText() else ""
    val trace = if (NetTrace.enabled) NetTrace.text(context).let { if (it.isEmpty()) "" else NET_TRACE_SECTION_HEADER + it } else ""
    return header + goLogs + rootLogs + logcat + trace
}

/** Drops the beginning of [text] so that at most [maxChars] remain, cutting at a line boundary. */
internal fun cutToTail(text: String, maxChars: Int): String {
    if (text.length <= maxChars) return text
    val cut = text.length - maxChars.coerceAtLeast(0)
    val nl = text.indexOf('\n', cut)
    return if (nl >= 0) text.substring(nl + 1) else text.substring(cut)
}

/**
 * Text for the clipboard: like [buildFullLogString] but capped at
 * [CLIPBOARD_LOG_LIMIT] characters. The debug header is always kept; the Go
 * buffer gets at most half of the remaining budget and the daemon log the
 * rest, each cut from the front at a line boundary so only whole lines are
 * pasted. The daemon file is read as a tail, never whole.
 *
 * @return the text and whether anything was left out.
 */
fun buildClipboardLogString(context: Context): Pair<String, Boolean> {
    val header = getDebugHeader(context)
    val budget = CLIPBOARD_LOG_LIMIT - header.length - ROOT_LOG_SECTION_HEADER.length - CLIPBOARD_TRUNCATED_MARKER.length
    var truncated = false

    var goLogs = try { Appctr.getLogs() } catch (e: Exception) { "" }
    if (goLogs.length > budget / 2) {
        goLogs = cutToTail(goLogs, budget / 2)
        truncated = true
    }

    val logFile = RootUtils.rootDaemonLogFile(context)
    val rootLogs = if (logFile.exists()) {
        try {
            val remaining = budget - goLogs.length
            val tail = RootDaemonLog.readTail(logFile, remaining)
            if (logFile.length() > remaining) truncated = true
            ROOT_LOG_SECTION_HEADER + tail
        } catch (e: Exception) { "" }
    } else ""

    val text = buildString {
        append(header)
        if (truncated) append(CLIPBOARD_TRUNCATED_MARKER)
        append(goLogs)
        append(rootLogs)
    }
    return text to truncated
}

/**
 * Empties the daemon log. The app can only truncate the file itself when it is
 * app-writable, which it never is in practice (the daemon creates it as root
 * and `writeText("")` fails with EACCES), so it otherwise goes through su.
 * Blocking; call from Dispatchers.IO.
 */
private fun clearRootDaemonLogFile(context: Context): Boolean {
    val logFile = RootUtils.rootDaemonLogFile(context)
    val ok = when {
        !logFile.exists() -> true
        logFile.canWrite() && runCatching { logFile.writeText("") }.isSuccess -> true
        else -> RootUtils.clearRootDaemonLog(context)
    }
    RootDaemonLog.invalidate()
    return ok
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(onBack: () -> Unit, initialCategory: String = "ALL") {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    
    // The preview renderer has no native bridge to read logs from: there the screen counts as
    // loaded and shows the demo's lines, or the state it would with an empty buffer.
    val inPreview = androidx.compose.ui.platform.LocalInspectionMode.current
    val demoLines = LocalDemo.current?.logLines
    var allLogs by remember { mutableStateOf(demoLines?.let(::demoLogEntries).orEmpty()) }
    // Whether a read has come back, so the empty state does not flash before the first one.
    var loaded by remember { mutableStateOf(inPreview) }
    var selectedCategory by remember { mutableStateOf(initialCategory) }
    var searchQuery by remember { mutableStateOf("") }
    var unfolded by remember { mutableStateOf(emptySet<Long>()) }
    var clearMenuOpen by remember { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    var copiedAck by remember { mutableStateOf(false) }
    /** The number of rows when the reader left the tail: what came since is "new". */
    var rowsWhenLeft by remember { mutableIntStateOf(0) }
    var includeLogcat by remember { mutableStateOf(GlobalSettings.getBoolean(context, LOGCAT_PREF, false)) }
    // Clearing cannot empty logcat itself (that is the system's buffer); it hides what came before.
    var logcatSince by remember { mutableStateOf(0L) }
    
    var isAutoScroll by remember { mutableStateOf(true) }
    var isRefreshing by remember { mutableStateOf(false) }
    
    var scale by remember { mutableFloatStateOf(1f) }
    // A page per chip, swiped like pages (HorizontalPager below), each with its own place in
    // its list. A page first seen opens on its tail, so swiping onto it does not show its top.
    val pageStates = remember { mutableMapOf<String, androidx.compose.foundation.lazy.LazyListState>() }
    fun stateOf(category: String, tail: Int): androidx.compose.foundation.lazy.LazyListState =
        pageStates.getOrPut(category) { androidx.compose.foundation.lazy.LazyListState((tail - 1).coerceAtLeast(0)) }

    // A television: no pinch, no pull, no touch selection, no clipboard to paste from, and
    // maybe no document picker. The log is read page by page with the arrows (tvReadingPane),
    // its size and its folds are buttons, and a file goes to a folder chosen in the app.
    val tv = isTv
    val clipboardOffered = Feature.CLIPBOARD_ACTIONS.offered()
    val pickerOffered = Feature.SYSTEM_FILE_PICKER.offered()
    var unfoldLong by remember { mutableStateOf(false) }
    /** Where the remote starts: on the log, once. */
    val initialFocusSpent = remember { mutableStateOf(false) }
    var pickingFolder by remember { mutableStateOf(false) }
    /** Where the last in-app save went; shown until acknowledged. */
    var savedPath by remember { mutableStateOf<String?>(null) }

    val isRootMode = remember { GlobalSettings.isRootModeEnabled(context) }
    val showTailcat = remember(allLogs, selectedCategory) {
        selectedCategory == TAILCAT_CATEGORY || allLogs.any { it.category == TAILCAT_CATEGORY }
    }
    val categoryItems = remember(isRootMode, includeLogcat, showTailcat) {
        val list = mutableListOf(
            SegmentedChipItem("ALL", Icons.AutoMirrored.Filled.List),
            SegmentedChipItem("ERROR", Icons.Default.Error, containerColor = Color(0xFFEF5350).copy(alpha = 0.25f), contentColor = Color(0xFFEF5350)),
            SegmentedChipItem("CORE", Icons.Default.Memory, containerColor = Color(0xFF42A5F5).copy(alpha = 0.25f), contentColor = Color(0xFF1E88E5)),
            SegmentedChipItem("TAILSCALE", Icons.Default.VpnLock, containerColor = Color(0xFF66BB6A).copy(alpha = 0.25f), contentColor = Color(0xFF43A047))
        )
        if (isRootMode) {
            // The app's Root Mode work: tiers, rules, the daemon's launch. The
            // daemon's own lines are under TAILSCALE, as in Proxy mode.
            list.add(SegmentedChipItem("ROOT", Icons.Default.Terminal, containerColor = Color(0xFF9C27B0).copy(alpha = 0.25f), contentColor = Color(0xFF9C27B0)))
        }
        list.add(SegmentedChipItem("OTHER", Icons.Default.Category, containerColor = Color(0xFFFFA726).copy(alpha = 0.25f), contentColor = Color(0xFFFB8C00)))
        if (showTailcat) {
            list.add(SegmentedChipItem(TAILCAT_CATEGORY, Icons.Default.Pets, containerColor = Color(0xFFA1887F).copy(alpha = 0.25f), contentColor = Color(0xFFA1887F)))
        }
        if (includeLogcat) {
            list.add(SegmentedChipItem(LOGCAT_CATEGORY, Icons.Default.BugReport, containerColor = Color(0xFF26A69A).copy(alpha = 0.25f), contentColor = Color(0xFF26A69A)))
        }
        list.toList()
    }
    val categories = remember(categoryItems) { categoryItems.map { it.title } }
    // How many lines each chip holds, on the chip: where the errors are is seen before a tap.
    val countedItems = remember(categoryItems, allLogs) {
        val byCategory = allLogs.groupingBy { it.category }.eachCount()
        val errors = allLogs.count { it.category == "ERROR" || it.level == "ERROR" }
        categoryItems.map { item ->
            val n = when (item.title) {
                "ALL" -> allLogs.size
                "ERROR" -> errors
                else -> byCategory[item.title] ?: 0
            }
            item.copy(count = n)
        }
    }

    val todayLabel = stringResource(R.string.logs_day_today)
    val yesterdayLabel = stringResource(R.string.logs_day_yesterday)
    /** The rows of [category]'s page: its lines, the search, the day dividers, the repeats folded. */
    fun rowsOf(category: String): List<LogRow> = foldRepeatedRows(withDayDividers(
        allLogs.filter { log ->
            val matchCategory = when (category) {
                "ALL" -> true
                // An error is a level as much as a category: the daemon file's
                // lines are all ROOT and the app's own logAndroid("ERROR", "CORE", …)
                // are CORE, and the ERROR chip used to show neither.
                "ERROR" -> log.category == "ERROR" || log.level == "ERROR"
                else -> log.category == category
            }
            val matchQuery = searchQuery.isEmpty() || log.message.contains(searchQuery, ignoreCase = true)
            matchCategory && matchQuery
        },
        todayLabel, yesterdayLabel
    ))
    val rows = remember(allLogs, selectedCategory, searchQuery, todayLabel, yesterdayLabel) { rowsOf(selectedCategory) }
    val listState = stateOf(selectedCategory, rows.size)
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(
        initialPage = categories.indexOf(selectedCategory).coerceAtLeast(0)
    ) { categories.size }
    // The page the finger left the pager on is the chip; a chip tapped scrolls the pager to it.
    LaunchedEffect(pagerState.settledPage, categories) {
        categories.getOrNull(pagerState.settledPage)?.let { if (it != selectedCategory) { selectedCategory = it; isAutoScroll = true } }
    }
    LaunchedEffect(selectedCategory, categories) {
        val target = categories.indexOf(selectedCategory)
        if (target >= 0 && target != pagerState.settledPage && !pagerState.isScrollInProgress) pagerState.animateScrollToPage(target)
    }

    val saveFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let {
            coroutineScope.launch(Dispatchers.IO) {
                try {
                    val fullLog = buildFullLogString(context)
                    context.contentResolver.openOutputStream(it)?.use { os ->
                        OutputStreamWriter(os).use { writer -> writer.write(fullLog) }
                    }
                    withContext(Dispatchers.Main) { Toast.makeText(context, context.getString(R.string.logs_saved), Toast.LENGTH_SHORT).show() }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) { Toast.makeText(context, context.getString(R.string.error_generic, e.message), Toast.LENGTH_LONG).show() }
                }
            }
        }
    }

    /** Where the picker is missing: the whole log into [dir], and a dialog saying where it went. */
    fun saveLogInto(dir: File) {
        coroutineScope.launch(Dispatchers.IO) {
            val file = File(dir, "tailsocks_logs_${System.currentTimeMillis()}.txt")
            try {
                file.writeText(buildFullLogString(context))
                withContext(Dispatchers.Main) { savedPath = file.path }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { Toast.makeText(context, context.getString(R.string.error_generic, e.message), Toast.LENGTH_LONG).show() }
            }
        }
    }

    fun saveLog() {
        // A television's placeholder picker counts as none (tryLaunch), and so does a phone's
        // missing one: the in-app browser stands in.
        if (!pickerOffered || !saveFileLauncher.tryLaunch("tailsocks_logs_${System.currentTimeMillis()}.txt")) pickingFolder = true
    }

    // The bridge's buffer as read so far, and the lock that keeps two reads — the 2 s tick, a
    // pull, a clear — from running at once: a read that overtook another used to land the
    // older list last.
    val goLogs = remember { GoLogCursor() }
    val readLock = remember { Mutex() }

    /**
     * One read of every source. The bridge is asked only for what it added since the last
     * read (until 6.1 the whole buffer, up to 10,000 entries, was marshalled, copied and
     * decoded every 2 s); the root daemon's file and logcat are read as before.
     */
    suspend fun loadLogsData(manual: Boolean = false) {
        if (manual) isRefreshing = true
        val logsList = readLock.withLock {
            withContext(Dispatchers.IO) {
                val json = try { Appctr.getLogsJSONSince(goLogs.gen, goLogs.seq) } catch (e: Exception) { "" }
                val delta = if (json.isBlank()) null else runCatching { AppJson.decodeFromString<LogDelta>(json) }.getOrNull()
                if (delta != null) {
                    goLogs.entries = mergeLogDelta(goLogs.entries, delta)
                    goLogs.gen = delta.gen
                    goLogs.seq = delta.last
                }
                var logsList = goLogs.entries

                if (GlobalSettings.isRootModeEnabled(context)) {
                    val parsed = RootDaemonLog.tailEntries(RootUtils.rootDaemonLogFile(context))
                    if (parsed.isNotEmpty()) {
                        // Both sources carry epoch millis, so the merge is by that.
                        // Until 4.1.1 this sorted by seconds since midnight, which put
                        // yesterday's "16:43" from the Go buffer (alive as long as the
                        // app process) after today's "11:27" from the daemon file
                        // (only its last minutes are read) — the bottom of the screen
                        // was stale. sortedBy is stable: entries from one source keep
                        // their original order when they share a millisecond.
                        logsList = (logsList + parsed).sortedBy { it.unix }
                    }
                }
                if (includeLogcat) {
                    val lines = LogcatSource.entries(logcatSince)
                    if (lines.isNotEmpty()) logsList = (logsList + lines).sortedBy { it.unix }
                }
                logsList
            }
        }
        // The same list as last time is the same state: no recomposition, no re-filter.
        if (logsList !== allLogs) allLogs = logsList
        loaded = true
        if (manual) isRefreshing = false
    }

    /**
     * One Clear for both sources. The daemon's lines live in the Go buffer in
     * Proxy mode and in the root-owned file in Root Mode; the app's only in the
     * buffer. Two buttons with different, unstated scopes (the whole buffer plus
     * the file, or the file alone) used to do this.
     */
    fun clearLogs(scope: ClearScope) {
        // Under the read lock: a read in flight would otherwise put back what was just cleared.
        coroutineScope.launch(Dispatchers.IO) { readLock.withLock {
            val fileOk = scope == ClearScope.APP ||
                !GlobalSettings.isRootModeEnabled(context) || clearRootDaemonLogFile(context)
            when (scope) {
                ClearScope.ALL -> Appctr.clearLogs()
                ClearScope.APP -> Appctr.clearLogsWhere(DAEMON_CATEGORY, true)
                ClearScope.DAEMON -> Appctr.clearLogsWhere(DAEMON_CATEGORY, false)
            }
            if (scope != ClearScope.DAEMON) logcatSince = System.currentTimeMillis()
            withContext(Dispatchers.Main) {
                allLogs = when (scope) {
                    ClearScope.ALL -> if (fileOk) emptyList() else allLogs.filter { it.category == DAEMON_CATEGORY }
                    ClearScope.APP -> allLogs.filter { it.category == DAEMON_CATEGORY }
                    ClearScope.DAEMON -> if (fileOk) allLogs.filter { it.category != DAEMON_CATEGORY } else allLogs
                }
                val message = if (fileOk) R.string.logs_cleared else R.string.logs_root_clear_failed
                Toast.makeText(context, context.getString(message), if (fileOk) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
            }
        } }
    }

    // STARTED, not just composed: the screen left open under another app kept reading every
    // source every 2 s for nobody. Each read finishes before the next delay begins.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        if (inPreview || demoLines != null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                loadLogsData()
                delay(2000)
            }
        }
    }

    // Follow the tail only while the reader is at the tail. isAutoScroll used to
    // be set once and never cleared, so every refresh tick (2 s) yanked the list
    // back to the bottom while the user was reading further up — "the log is
    // stuck at the bottom". A manual scroll away from the end switches following
    // off; scrolling back to the end, or the arrow button, switches it on again.
    val isAtBottom by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount == 0 || last >= info.totalItemsCount - 2
        }
    }
    LaunchedEffect(listState.isScrollInProgress) {
        if (!listState.isScrollInProgress) {
            if (isAutoScroll && !isAtBottom) rowsWhenLeft = rows.size
            isAutoScroll = isAtBottom
        }
    }

    // Opening the screen, or another chip or search, lands on the tail at once: rolling down
    // through the whole log to get there read as the screen scrolling by itself. Only lines
    // arriving while the reader is at the tail scroll in.
    var landedFor by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(rows.size, selectedCategory, searchQuery) {
        if (!isAutoScroll || rows.isEmpty()) return@LaunchedEffect
        val view = selectedCategory to searchQuery
        if (landedFor != view) {
            landedFor = view
            listState.scrollToItem(rows.size - 1)
        } else {
            listState.animateScrollToItem(rows.size - 1)
        }
    }

    // From an expanded window up the search and the category chips share one row: two
    // full-width rows of chrome over a log that wants the height, with the chips bunched at
    // one end of a bar across the window, was what a tablet got.
    val window = rememberWindowLayout()
    val filtersInOneRow = !window.isPhone && window.widthClass >= WindowWidthClass.EXPANDED

    if (pickingFolder) {
        // In place of the screen, not over it: the remote must not wander onto what is under.
        PickFolderScreen(
            source = remember { RealFileSource(context) },
            onPicked = { dir ->
                pickingFolder = false
                saveLogInto(dir)
            },
            onCancel = { pickingFolder = false },
            writable = true,
            title = stringResource(R.string.tv_logs_save_title),
            confirmLabel = stringResource(R.string.tv_logs_save_here)
        )
        return
    }
    savedPath?.let { path ->
        val strTitle = stringResource(R.string.tv_logs_saved_title)
        val strWhere = stringResource(R.string.tv_logs_saved_where)
        val strClose = stringResource(R.string.action_close)
        AppAlertDialog(
            onDismissRequest = { savedPath = null },
            title = { Text(strTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strWhere)
                    Text(path, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                }
            },
            confirmButton = { TextButton(onClick = { savedPath = null }, modifier = Modifier.tvInitialFocus()) { Text(strClose) } }
        )
    }

    PredictiveBackContainer(
        onBack = onBack,
        // Back here only closes the Activity, so the container installs no callback and
        // the platform animates across to the real screen underneath.
        popsInAppState = false
    ) {
        Scaffold(
            topBar = {
                Column {
                    AppTopBar(
                        title = stringResource(R.string.logs_title),
                        onBack = onBack,
                        actions = {
                            val flushDns = {
                                coroutineScope.launch(Dispatchers.IO) {
                                    Appctr.flushDNS()
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(context, context.getString(R.string.logs_dns_flushed), Toast.LENGTH_SHORT).show()
                                    }
                                }
                                Unit
                            }
                            val toggleLogcat = {
                                includeLogcat = !includeLogcat
                                GlobalSettings.setBoolean(context, LOGCAT_PREF, includeLogcat)
                                if (!includeLogcat && selectedCategory == LOGCAT_CATEGORY) selectedCategory = "ALL"
                            }
                            val copyLog = {
                                // Reads the root daemon log and calls JNI — off the main thread.
                                coroutineScope.launch(Dispatchers.IO) {
                                    val (text, truncated) = buildClipboardLogString(context)
                                    withContext(Dispatchers.Main) {
                                        // The helper catches a clip the binder refuses as too large.
                                        copyToClipboard(
                                            context, "TailSocks Logs", text,
                                            context.getString(if (truncated) R.string.logs_copied_tail else R.string.logs_copied),
                                            longToast = truncated
                                        )
                                    }
                                }
                                Unit
                            }
                            if (tv) {
                                // Words, not icons: nothing on a remote says what an icon is for.
                                TvTextAction(Icons.Default.CleaningServices, stringResource(R.string.logs_cd_flush_dns), onClick = flushDns)
                                if (clipboardOffered) TvTextAction(Icons.Default.ContentCopy, stringResource(R.string.action_copy), onClick = copyLog)
                                TvTextAction(Icons.Default.Save, stringResource(R.string.action_save), onClick = ::saveLog)
                                TvTextAction(
                                    Icons.Default.BugReport, stringResource(R.string.tv_logs_logcat),
                                    active = includeLogcat, onClick = toggleLogcat
                                )
                                TvTextAction(
                                    Icons.Default.TextFields, stringResource(R.string.tv_text_size, (scale * 100).roundToInt()),
                                    onClick = { scale = nextTvTextScale(scale) }
                                )
                                TvTextAction(
                                    if (unfoldLong) Icons.Default.UnfoldLess else Icons.Default.UnfoldMore,
                                    stringResource(if (unfoldLong) R.string.tv_logs_fold_long else R.string.tv_logs_unfold_long),
                                    active = unfoldLong, onClick = { unfoldLong = !unfoldLong }
                                )
                            } else {
                                // Copy and Save stay in sight — they are what a log is opened for; the
                                // rest is in the menu, Clear with its scopes among it, out of the
                                // thumb's way (it was a button over the log's last lines).
                                IconButton(onClick = {
                                    copyLog()
                                    copiedAck = true
                                    coroutineScope.launch { delay(1500); copiedAck = false }
                                }) {
                                    PopSwap(copiedAck, label = "logsCopyAck") { done ->
                                        if (done) Icon(Icons.Default.Check, contentDescription = stringResource(R.string.action_copy), tint = MaterialTheme.colorScheme.primary)
                                        else Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.action_copy))
                                    }
                                }
                                IconButton(onClick = ::saveLog) { Icon(Icons.Default.Save, contentDescription = stringResource(R.string.action_save)) }
                                Box {
                                    IconButton(onClick = { overflowOpen = true }) { Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.action_more)) }
                                    DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.logs_cd_flush_dns)) },
                                            leadingIcon = { Icon(Icons.Default.CleaningServices, null) },
                                            onClick = { overflowOpen = false; flushDns() }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.logs_cd_logcat)) },
                                            leadingIcon = { Icon(Icons.Default.BugReport, null) },
                                            trailingIcon = { Checkbox(checked = includeLogcat, onCheckedChange = null) },
                                            onClick = { overflowOpen = false; toggleLogcat() }
                                        )
                                        HorizontalDivider()
                                        Text(
                                            stringResource(R.string.action_clear),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                        )
                                        for ((scope, label) in listOf(
                                            ClearScope.ALL to R.string.logs_clear_all,
                                            ClearScope.APP to R.string.logs_clear_app,
                                            ClearScope.DAEMON to R.string.logs_clear_daemon
                                        )) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(label)) },
                                                leadingIcon = { Icon(Icons.Default.Delete, null) },
                                                onClick = { overflowOpen = false; clearLogs(scope) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    )
                    
                    val selectedCategoryIndex = categories.indexOf(selectedCategory).coerceAtLeast(0)
                    val chips: @Composable (Modifier) -> Unit = { modifier ->
                        ScrollableSlidingSegmentedChips(
                            items = if (tv) categoryItems else countedItems,
                            selectedIndex = selectedCategoryIndex,
                            // The pill rides along with a page being dragged.
                            positionOffset = (pagerState.currentPage + pagerState.currentPageOffsetFraction).takeIf { pagerState.isScrollInProgress },
                            onOptionSelected = { idx ->
                                selectedCategory = categories[idx]
                                isAutoScroll = true
                            },
                            modifier = modifier,
                            height = 36.dp
                        )
                    }
                    if (filtersInOneRow) {
                        // The field takes what the chips leave; the chips as wide as they are,
                        // up to a cap past which they scroll — not a bar across the window.
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (tv) TvQueryField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = stringResource(R.string.logs_search_placeholder),
                                modifier = Modifier.weight(1f)
                            ) else CompactSearchBar(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholderText = stringResource(R.string.logs_search_placeholder),
                                modifier = Modifier.weight(1f)
                            )
                            chips(Modifier.widthIn(max = LogFilterChipsMaxWidth))
                        }
                    } else {
                        if (tv) TvQueryField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = stringResource(R.string.logs_search_placeholder),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        ) else CompactSearchBar(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholderText = stringResource(R.string.logs_search_placeholder),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )

                        chips(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
            },
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // The arrows page through the log, so the start is a button too: a key held down
                // takes a few seconds to cross a full buffer.
                if (tv) AnimatedVisibility(visible = listState.canScrollBackward) {
                    SmallFloatingActionButton(onClick = { coroutineScope.launch { listState.scrollToItem(0) } }) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = stringResource(R.string.tv_logs_to_start))
                    }
                }
                // Back to the live tail after reading further up; following resumes. On a phone
                // it says how much came in meanwhile.
                AnimatedVisibility(
                    visible = !isAutoScroll && rows.isNotEmpty(),
                    enter = scaleIn(popSpring()) + fadeIn(),
                    exit = scaleOut(softSpring()) + fadeOut()
                ) {
                    val fresh = (rows.size - rowsWhenLeft).coerceAtLeast(0)
                    if (tv || fresh == 0) {
                        SmallFloatingActionButton(onClick = {
                            isAutoScroll = true
                            coroutineScope.launch { listState.scrollToItem(rows.size - 1) }
                        }) { Icon(Icons.Default.ArrowDownward, contentDescription = stringResource(R.string.logs_cd_jump_to_end)) }
                    } else {
                        ExtendedFloatingActionButton(
                            onClick = {
                                isAutoScroll = true
                                coroutineScope.launch { listState.animateScrollToItem(rows.size - 1) }
                            },
                            icon = { Icon(Icons.Default.ArrowDownward, contentDescription = null) },
                            text = { RollingText(stringResource(R.string.logs_jump_new, fresh)) },
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.heightIn(max = 44.dp)
                        )
                    }
                }
                // The scopes slide out beside the button instead of a menu: one tap opens, the
                // next clears and folds them back. A television's; a phone clears from the menu.
                if (tv) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AnimatedVisibility(
                        visible = clearMenuOpen,
                        enter = slideInHorizontally(initialOffsetX = { it / 2 }) + fadeIn(),
                        exit = slideOutHorizontally(targetOffsetX = { it / 2 }) + fadeOut()
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((scope, label) in listOf(
                                ClearScope.ALL to R.string.logs_clear_all,
                                ClearScope.APP to R.string.logs_clear_app,
                                ClearScope.DAEMON to R.string.logs_clear_daemon
                            )) {
                                FilledTonalButton(
                                    onClick = { clearMenuOpen = false; clearLogs(scope) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) { Text(stringResource(label), maxLines = 1) }
                            }
                        }
                    }
                    FloatingActionButton(onClick = { clearMenuOpen = !clearMenuOpen }) {
                        Icon(
                            if (clearMenuOpen) Icons.Default.Close else Icons.Default.Delete,
                            contentDescription = stringResource(R.string.action_clear)
                        )
                    }
                }
            }
        }
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { coroutineScope.launch { loadLogsData(true) } },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // A pinch sizes the text. Sideways is the pager's.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val zoom = event.calculateZoom()
                            if (event.changes.size > 1 && kotlin.math.abs(zoom - 1f) > 0.002f) {
                                scale = (scale * zoom).coerceIn(0.5f, 4f)
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
            // A remote does not pull, and its held arrow is taken for one; the log reads
            // itself again every two seconds anyway.
            enabled = !tv
        ) {
            androidx.compose.foundation.pager.HorizontalPager(
                state = pagerState,
                // A remote moves by the chips; its arrows read the page.
                userScrollEnabled = !tv,
                beyondViewportPageCount = 0,
                key = { categories.getOrElse(it) { "$it" } },
                modifier = Modifier.fillMaxSize()
            ) { index ->
                val page = categories.getOrElse(index) { "ALL" }
                val pageRows = if (page == selectedCategory) rows
                    else remember(allLogs, page, searchQuery, todayLabel, yesterdayLabel) { rowsOf(page) }
                val pageState = stateOf(page, pageRows.size)
                if (loaded && pageRows.isEmpty()) {
                    // In a list, so a pull still refreshes. A filter that hides everything says
                    // which one and offers to lift it; an empty buffer just says it is empty.
                    LazyColumn(Modifier.fillMaxSize()) {
                        item {
                            val fill = Modifier.fillParentMaxSize()
                            when {
                                allLogs.isNotEmpty() && searchQuery.isNotEmpty() -> EmptyState(
                                    icon = Icons.Default.SearchOff,
                                    text = stringResource(R.string.state_nothing_found),
                                    modifier = fill,
                                    actionLabel = stringResource(R.string.state_clear_search),
                                    onAction = { searchQuery = "" }
                                )
                                allLogs.isNotEmpty() && page != "ALL" -> EmptyState(
                                    icon = Icons.Default.FilterAltOff,
                                    text = stringResource(R.string.state_logs_category_empty, page),
                                    modifier = fill,
                                    actionLabel = stringResource(R.string.state_show_all),
                                    onAction = { selectedCategory = "ALL" }
                                )
                                else -> EmptyState(
                                    icon = Icons.Default.Description,
                                    text = stringResource(R.string.state_logs_empty),
                                    modifier = fill
                                )
                            }
                        }
                    }
                } else {
                    val lines: @Composable () -> Unit = {
                        LazyColumn(
                            state = pageState,
                            // Room under the last line for the buttons, which otherwise cover the tail.
                            // A television keeps them beside the log instead, out of the way of the
                            // arrows: the log is a stop of its own and the buttons are the next.
                            contentPadding = PaddingValues(bottom = if (tv) 16.dp else 72.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .then(if (tv) Modifier.padding(end = LogButtonsStrip) else Modifier)
                                .tvReadingPane(pageState, focusOnce = initialFocusSpent)
                                .padding(horizontal = 8.dp)

                        ) {
                            items(pageRows, contentType = { it::class }) { row ->
                                when (row) {
                                    is LogRow.Day -> DayDivider(row.label)
                                    is LogRow.Entry -> {
                                        val key = foldKey(row.log)
                                        LogEntryRow(
                                            log = row.log,
                                            repeats = row.repeats,
                                            scale = scale,
                                            expanded = unfoldLong || key in unfolded,
                                            // A line that is a stop of its own would take the arrows from
                                            // the page: on a television the folds are one button above.
                                            onToggle = if (tv) null else {
                                                { unfolded = if (key in unfolded) unfolded - key else unfolded + key }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    // No touch selection on a television, and a thousand selectable lines are weight
                    // the page-by-page reading does not need.
                    if (tv) lines() else SelectionContainer { lines() }
                }
            }
        }
    }
}
}

@Composable
private fun DayDivider(label: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(horizontal = 8.dp)
        )
        HorizontalDivider(modifier = Modifier.weight(1f))
    }
}

/**
 * One entry, in columns: a stripe in its source's colour down the left, the time with the
 * source's short name under it, then the words, coloured (highlightLogMessage). An error sits
 * on a red wash and a warning on a warm one, so they are found while scrolling; lines that
 * repeated carry ×N. [onToggle] folds and unfolds a long one; null where the line is not a
 * target (a television), and then a folded entry says how much is hidden instead.
 */
@Composable
private fun LogEntryRow(log: LogEntry, scale: Float, expanded: Boolean, onToggle: (() -> Unit)?, repeats: Int = 1) {
    val context = LocalContext.current
    val defaultColor = MaterialTheme.colorScheme.onSurface
    val hintColor = MaterialTheme.colorScheme.primary
    // A reply logged with its line breaks as text (\r\n) is unfolded into lines first, so it folds.
    val message = remember(log.message) { unescapeLogDump(log.message) }
    val lineCount = remember(message) { message.count { it == '\n' } + 1 }
    val foldable = lineCount > FOLD_OVER_LINES
    val text = remember(log, message, defaultColor, expanded, onToggle == null) {
        val shown = if (foldable && !expanded) message.lineSequence().take(FOLDED_LINES).joinToString("\n") else message
        val body = highlightLogMessage(log.timestamp, log.category, shown, defaultColor, withPrefix = false)
        val hint = when {
            !foldable -> null
            onToggle != null ->
                if (expanded) context.getString(R.string.logs_collapse)
                else context.getString(R.string.logs_expand_more, lineCount - FOLDED_LINES)
            expanded -> null
            else -> context.getString(R.string.tv_logs_folded_more, lineCount - FOLDED_LINES)
        }
        if (hint == null) body else buildAnnotatedString {
            append(body)
            withStyle(SpanStyle(color = hintColor, fontStyle = FontStyle.Italic)) {
                append('\n')
                append(hint)
            }
        }
    }
    val scheme = MaterialTheme.colorScheme
    val isError = log.level == "ERROR" || log.category == "ERROR"
    val isWarn = !isError && (log.level == "WARN" || log.level == "WARNING")
    val accent = if (isError) logCategoryColor("ERROR", defaultColor) else logCategoryColor(log.category, defaultColor)
    val wash = when {
        isError -> scheme.errorContainer.copy(alpha = 0.35f)
        isWarn -> scheme.tertiaryContainer.copy(alpha = 0.35f)
        else -> Color.Transparent
    }
    val size = (12 * scale).sp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .height(IntrinsicSize.Min)
            .clip(MaterialTheme.shapes.extraSmall)
            .background(wash)
            .then(if (foldable && onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier)
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(accent.copy(alpha = 0.8f)))
        // The time and the source on one line, in front of the words, as a console prints
        // them: under each other they made every one-line entry two lines tall.
        Row(Modifier.padding(start = 6.dp, top = 3.dp)) {
            Text(
                log.timestamp.takeLast(8),
                fontFamily = FontFamily.Monospace,
                fontSize = (11 * scale).sp,
                lineHeight = size * 1.35f,
                color = logTimeColor(defaultColor),
                maxLines = 1,
                softWrap = false
            )
            Text(
                logSourceTag(log.category),
                fontFamily = FontFamily.Monospace,
                fontSize = (10 * scale).sp,
                lineHeight = size * 1.35f,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(start = 5.dp).width((30 * scale).dp)
            )
        }
        Text(
            text = text,
            fontFamily = FontFamily.Monospace,
            fontSize = size,
            lineHeight = size * 1.35f,
            modifier = Modifier.weight(1f).padding(start = 2.dp, end = 4.dp, top = 3.dp, bottom = 3.dp)
        )
        if (repeats > 1) {
            Text(
                "×$repeats",
                fontFamily = FontFamily.Monospace,
                fontSize = (10 * scale).sp,
                fontWeight = FontWeight.Bold,
                color = scheme.onSecondaryContainer,
                modifier = Modifier
                    .padding(top = 3.dp, end = 4.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(scheme.secondaryContainer)
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            )
        }
    }
}

/** A source's short name under a line's time: the chip's word, cut to what the column holds. */
private fun logSourceTag(category: String): String = when (category) {
    "TAILSCALE" -> "TS"
    "LOGCAT" -> "LCAT"
    "TAILCAT" -> "CAT"
    "OTHER" -> "OTH"
    "ERROR" -> "ERR"
    "" -> "—"
    else -> category.take(4)
}

/** What the television's log leaves free beside it for the floating buttons. */
private val LogButtonsStrip = 88.dp
