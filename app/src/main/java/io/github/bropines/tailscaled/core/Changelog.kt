package io.github.bropines.tailscaled.core

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle

/**
 * Reader for the bundled `assets/CHANGELOG.md` (Keep a Changelog format), and for its
 * Russian twin `assets/CHANGELOG_RU.md`, which the "What's new" dialog shows in a Russian
 * interface.
 *
 * Both files are copied from the repository root at build time (see
 * `copyChangelogAsset` in app/build.gradle.kts), so the app always ships the
 * changelog of the commit it was built from. Only the structure the app needs
 * is parsed: `## [version] - date` sections, `### Group` sub-headings and
 * `- bullet` items (nested bullets are indented by two spaces per level). The
 * Russian file has the same structure, so the same parser reads it; English decides
 * which version is the newest, and a version the Russian file lacks is shown in English.
 */
object Changelog {
    const val ASSET_NAME = "CHANGELOG.md"
    const val ASSET_NAME_RU = "CHANGELOG_RU.md"
    const val FULL_CHANGELOG_URL = "https://github.com/bropines/tailsocks/blob/main/CHANGELOG.md"

    data class Item(val text: String, val level: Int)
    data class Group(val title: String, val items: List<Item>)
    data class Section(val version: String, val date: String, val groups: List<Group>)

    private val sectionHeading = Regex("""^##\s+\[([^\]]+)\](?:\s*-\s*(.*))?\s*$""")
    private val groupHeading = Regex("""^###\s+(.+?)\s*$""")
    private val bullet = Regex("""^(\s*)[-*+]\s+(.*)$""")

    private val cached = java.util.concurrent.ConcurrentHashMap<String, List<Section>>()

    /** All sections of [asset], newest first (file order). Never throws; a missing asset yields an empty list. */
    fun load(context: Context, asset: String = ASSET_NAME): List<Section> = cached.getOrPut(asset) {
        try {
            context.assets.open(asset).bufferedReader().use { parse(it.readText()) }
        } catch (e: Exception) {
            android.util.Log.w("Changelog", "Cannot read $asset asset: ${e.message}")
            emptyList()
        }
    }

    /**
     * The section the dialog shows in this build, in [language] where it has text: the newest
     * released one, or — in a beta — the `[Unreleased]` one, which is what a beta is made of.
     */
    fun latest(context: Context, language: String = java.util.Locale.getDefault().language): Section? {
        val english = load(context)
        val translated = if (language == "ru") load(context, ASSET_NAME_RU) else emptyList()
        return pick(english, translated, io.github.bropines.tailscaled.BuildConfig.VERSION_NAME)
    }

    /**
     * The section of [english] the dialog shows in a build named [versionName], or the section
     * of [translated] with the same version, when it has any text of its own.
     *
     * A release shows the newest released section and never `[Unreleased]`. A beta
     * (`5.1.0-beta.2`) has no section: betas go out while their changes are still listed
     * under `[Unreleased]` (docs/RELEASING.md), so it shows that one, under its own name — and
     * the newest released section if nothing is listed there.
     */
    fun pick(english: List<Section>, translated: List<Section>, versionName: String = ""): Section? {
        val beta = AppVersion.parse(versionName)?.takeIf { it.isBeta }
        val coming = if (beta != null) english.firstOrNull { it.isUnreleased && it.hasText } else null
        val shown = coming ?: english.firstOrNull { !it.isUnreleased } ?: return null
        val own = translated.firstOrNull { it.version.equals(shown.version, ignoreCase = true) && it.hasText } ?: shown
        return if (coming != null) own.copy(version = beta.toString()) else own
    }

    private val Section.isUnreleased: Boolean get() = version.equals("unreleased", ignoreCase = true)
    private val Section.hasText: Boolean get() = groups.any { it.items.isNotEmpty() }

    /**
     * The running build's version as the "already seen" key: `4.5.2`, also for a debug
     * build's `4.5.2-dev` (and for `v3.6.0-abc123.release`, the format up to 4.5.1), so a
     * suffix never re-shows the dialog. A beta keeps its number — `5.1.0-beta.2` — so each
     * beta shows what is new once, and the release after them once more.
     */
    fun currentVersion(): String = seenKey(io.github.bropines.tailscaled.BuildConfig.VERSION_NAME)

    fun seenKey(versionName: String): String =
        AppVersion.parse(versionName)?.toString() ?: versionName.removePrefix("v").substringBefore('-')

    fun parse(markdown: String): List<Section> {
        val sections = mutableListOf<Section>()

        var version: String? = null
        var date = ""
        var groups = mutableListOf<MutableGroup>()
        var group: MutableGroup? = null

        fun flushSection() {
            val v = version ?: return
            sections += Section(v, date, groups.map { Group(it.title, it.items.toList()) })
        }

        for (raw in markdown.lineSequence()) {
            val line = raw.trimEnd()

            val section = sectionHeading.matchEntire(line)
            if (section != null) {
                flushSection()
                version = section.groupValues[1].trim()
                date = section.groupValues[2].trim()
                groups = mutableListOf()
                group = null
                continue
            }

            if (version == null) continue // preamble before the first section

            val heading = groupHeading.matchEntire(line)
            if (heading != null) {
                val title = heading.groupValues[1]
                // Keep a Changelog allows a group to appear only once, but a
                // hand-edited file can repeat one (3.6.0 has two "Fixed"); merge them.
                group = groups.firstOrNull { it.title.equals(title, ignoreCase = true) }
                    ?: MutableGroup(title).also { groups += it }
                continue
            }

            if (line.isBlank()) continue
            if (line.startsWith("#")) continue // any other heading level: ignore

            val g = group ?: MutableGroup("").also { groups += it; group = it }
            val item = bullet.matchEntire(line)
            if (item != null) {
                val indent = item.groupValues[1].replace("\t", "  ").length
                g.items += Item(item.groupValues[2].trim(), indent / 2)
                continue
            }

            // Continuation of the previous bullet (wrapped line).
            val last = g.items.lastOrNull()
            if (last != null) {
                g.items[g.items.lastIndex] = last.copy(text = last.text + " " + line.trim())
            } else {
                g.items += Item(line.trim(), 0)
            }
        }
        flushSection()
        return sections
    }

    private class MutableGroup(val title: String) {
        val items = mutableListOf<Item>()
    }

    /**
     * Renders the inline markdown subset used in the changelog: `**bold**`,
     * `` `code` `` and `[text](https://…)`. A link shows its text, underlined, and
     * calls [onLink] with the address when tapped (without [onLink] it is only
     * underlined); the address itself is never shown. Anything else is passed
     * through verbatim.
     */
    fun inlineMarkdown(
        text: String,
        codeBackground: Color = Color.Unspecified,
        codeColor: Color = Color.Unspecified,
        linkColor: Color = Color.Unspecified,
        onLink: ((String) -> Unit)? = null,
    ): AnnotatedString = buildAnnotatedString {
        var i = 0
        var bold = false
        var code = false
        val plain = StringBuilder()

        fun flush() {
            if (plain.isEmpty()) return
            val s = plain.toString()
            plain.setLength(0)
            when {
                code -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground, color = codeColor)) { append(s) }
                bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s) }
                else -> append(s)
            }
        }

        while (i < text.length) {
            val c = text[i]
            when {
                // Inside code spans markdown is literal, only the closing backtick matters.
                code && c == '`' -> { flush(); code = false; i++ }
                code -> { plain.append(c); i++ }
                c == '`' -> { flush(); code = true; i++ }
                c == '*' && i + 1 < text.length && text[i + 1] == '*' -> { flush(); bold = !bold; i += 2 }
                c == '[' && markdownLink(text, i) != null -> {
                    val (label, url, end) = markdownLink(text, i)!!
                    flush()
                    val style = SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline,
                        fontWeight = if (bold) FontWeight.Bold else null,
                    )
                    if (onLink != null) {
                        withLink(LinkAnnotation.Clickable(url, TextLinkStyles(style)) { onLink(url) }) { append(label) }
                    } else {
                        withStyle(style) { append(label) }
                    }
                    i = end
                }
                else -> { plain.append(c); i++ }
            }
        }
        flush()
    }

    /**
     * The `[label](url)` starting at [start] — label, address and the index past
     * the closing parenthesis — or null when it is not one: an empty label, a
     * label across a line, or an address that is not http(s).
     */
    internal fun markdownLink(text: String, start: Int): Triple<String, String, Int>? {
        val close = text.indexOf("](", start)
        if (close <= start + 1) return null
        val label = text.substring(start + 1, close)
        if ('\n' in label || '[' in label) return null
        val end = text.indexOf(')', close + 2)
        if (end < 0) return null
        val url = text.substring(close + 2, end)
        if (!(url.startsWith("https://") || url.startsWith("http://")) || url.any { it.isWhitespace() }) return null
        return Triple(label, url, end + 1)
    }
}
