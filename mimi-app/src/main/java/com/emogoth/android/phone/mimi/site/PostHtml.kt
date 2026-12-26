package com.emogoth.android.phone.mimi.site

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.util.Locale

enum class TextStyle {
    /** Greentext. */
    QUOTE,
    /** Red, orange or pink text, usually from a line starting with "<". */
    INVERSE_QUOTE,
    HEADING, SPOILER, BOLD, ITALIC, UNDERLINE, STRIKE, CODE, ASCII_ART, SMALL, COLOR,
    /** A link to a post. The argument is what tapping it opens, such as "123" or "/b/123". */
    REPLY,
    /** The argument is the address. */
    LINK
}

/** [argument] depends on the style: see [TextStyle]. For COLOR it is a "#rrggbb" value. */
data class StyledRun(val start: Int, val end: Int, val style: TextStyle, val argument: String? = null)

class StyledText(val text: String, val runs: List<StyledRun>)

/**
 * Which HTML means which style on one engine. Class names are matched in lower case. Anything not
 * listed shows as plain text, so nothing a site writes can be lost.
 */
class TextRules(
        val classes: Map<String, TextStyle> = emptyMap(),
        /** Colour of INVERSE_QUOTE, which every engine picks for itself. */
        val inverseQuoteColor: String = "#E0727F",
        /** True when a plain line feed starts a new line, as it does inside <pre>. */
        val keepsLineFeeds: Boolean = false) {

    fun style(element: Element): TextStyle? {
        for (name in element.classNames()) {
            classes[name.lowercase(Locale.ROOT)]?.let { return it }
        }
        return TAGS[element.normalName()]
    }

    companion object {
        private val TAGS = mapOf(
                "strong" to TextStyle.BOLD, "b" to TextStyle.BOLD,
                "em" to TextStyle.ITALIC, "i" to TextStyle.ITALIC,
                "u" to TextStyle.UNDERLINE, "ins" to TextStyle.UNDERLINE,
                "s" to TextStyle.STRIKE, "strike" to TextStyle.STRIKE, "del" to TextStyle.STRIKE,
                "code" to TextStyle.CODE, "pre" to TextStyle.CODE,
                "small" to TextStyle.SMALL, "sub" to TextStyle.SMALL, "sup" to TextStyle.SMALL)

        private val COMMON = mapOf(
                "spoiler" to TextStyle.SPOILER,
                "aa" to TextStyle.ASCII_ART, "sjis" to TextStyle.ASCII_ART,
                "bold" to TextStyle.BOLD, "italic" to TextStyle.ITALIC, "em" to TextStyle.ITALIC,
                "underline" to TextStyle.UNDERLINE,
                "strike" to TextStyle.STRIKE, "strikethrough" to TextStyle.STRIKE,
                "heading" to TextStyle.HEADING, "header" to TextStyle.HEADING,
                "detected" to TextStyle.CODE, "small" to TextStyle.SMALL)

        /** vichan, infinity (8kun) and lainchan. */
        @JvmField
        val VICHAN = TextRules(COMMON + mapOf(
                "quote" to TextStyle.QUOTE,
                "rquote" to TextStyle.INVERSE_QUOTE, "quote2" to TextStyle.INVERSE_QUOTE,
                "orangequote" to TextStyle.INVERSE_QUOTE,
                "prettyprint" to TextStyle.CODE))

        @JvmField
        val LYNXCHAN = TextRules(COMMON + mapOf(
                "greentext" to TextStyle.QUOTE,
                "orangetext" to TextStyle.INVERSE_QUOTE,
                "redtext" to TextStyle.HEADING), inverseQuoteColor = "#F6750B")

        @JvmField
        val JSCHAN = TextRules(COMMON + mapOf(
                "greentext" to TextStyle.QUOTE,
                "pinktext" to TextStyle.INVERSE_QUOTE,
                "title" to TextStyle.HEADING,
                "mono" to TextStyle.CODE, "code" to TextStyle.CODE,
                "invalid-quote" to TextStyle.STRIKE), keepsLineFeeds = true)

        @JvmField
        val DVACH = TextRules(COMMON + mapOf(
                "unkfunc" to TextStyle.QUOTE, "quote" to TextStyle.QUOTE,
                "s" to TextStyle.STRIKE, "u" to TextStyle.UNDERLINE))

        /** Futaba writes greentext as <font color="#789922">, which is handled as a colour. */
        @JvmField
        val FUTABA = TextRules(COMMON)
    }
}

/** Reads post HTML into plain text plus the styles that apply to it. */
class PostHtml(
        private val rules: TextRules,
        private val baseUrl: String,
        /** The thread the post is in. Links to any other thread open that thread. */
        private val threadId: Long = 0,
        /** Added after links to these posts, for example " (OP)" or " (You)". */
        private val label: (String) -> String = { "" }) {

    private val text = StringBuilder()
    private val runs = ArrayList<StyledRun>()

    fun read(html: String): StyledText {
        text.setLength(0)
        runs.clear()
        val body = Jsoup.parseBodyFragment(html, baseUrl).body()
        body.childNodes().forEach { walk(it, rules.keepsLineFeeds, false) }
        linkPlainAddresses()
        return trimmed()
    }

    private fun walk(node: Node, keepSpaces: Boolean, insideLink: Boolean) {
        if (node is TextNode) {
            append(node.wholeText, keepSpaces)
            return
        }
        if (node !is Element) return
        when (node.normalName()) {
            "br" -> { text.append('\n'); return }
            "script", "style" -> return
            "img" -> { append(node.attr("alt").ifBlank { node.attr("title") }, false); return }
            "wbr" -> return
        }

        val block = node.normalName() in BLOCKS
        if (block) startLine()
        val start = text.length
        val style = rules.style(node)
        val spaces = keepSpaces || style == TextStyle.ASCII_ART || node.normalName() == "pre"
        val link = if (node.normalName() == "a" && !insideLink) node else null
        node.childNodes().forEach { walk(it, spaces, insideLink || link != null) }
        // 8kun writes an empty line as an empty paragraph.
        if (block && text.length == start && node.normalName() == "p") text.append('\n')

        if (link != null) {
            addLink(link, start)
        } else if (text.length > start) {
            if (style != null) runs.add(StyledRun(start, text.length, style))
            addInlineStyle(node, start)
        }
        if (block) startLine()
    }

    private fun append(value: String, keepSpaces: Boolean) {
        if (keepSpaces) {
            text.append(value.replace("\r", ""))
            return
        }
        for (char in value) {
            if (char == ' ' || char == '\n' || char == '\t' || char == '\r') {
                if (text.isNotEmpty() && text.last() != ' ' && text.last() != '\n') text.append(' ')
            } else {
                text.append(char)
            }
        }
    }

    private fun startLine() {
        if (text.isNotEmpty() && text.last() != '\n') text.append('\n')
    }

    private fun addLink(link: Element, start: Int) {
        val shown = text.substring(start).trim()
        val target = postTarget(shown, link)
        if (target != null) {
            text.append(label(target))
            runs.add(StyledRun(start, text.length, TextStyle.REPLY, target))
            return
        }
        val address = link.absUrl("href")
        if (text.length > start && (address.startsWith("http://") || address.startsWith("https://"))) {
            runs.add(StyledRun(start, text.length, TextStyle.LINK, address))
        }
    }

    private fun postTarget(shown: String, link: Element): String? {
        if (!shown.startsWith(">>")) return null
        val href = link.attr("href")
        // The address names the thread, which the text usually doesn't.
        THREAD_ADDRESS.find(href)?.destructured?.let { (board, thread) ->
            if (thread.toLongOrNull() != threadId || shown.startsWith(">>>")) return "/$board/$thread"
        }
        POST_LINK.matchEntire(shown)?.let { return it.groupValues[1] }
        BOARD_POST_LINK.matchEntire(shown)?.let { return "/${it.groupValues[1]}/${it.groupValues[2]}" }
        // Shown another way, such as ">>123 (OP)": the address still ends in the post number.
        return POST_FRAGMENT.find(href)?.groupValues?.get(1)
    }

    /** Colours and weights some sites write straight into the tag instead of using a class. */
    private fun addInlineStyle(element: Element, start: Int) {
        val css = element.attr("style").lowercase(Locale.ROOT)
        val color = if (element.normalName() == "font") element.attr("color") else CSS_COLOR.find(css)?.groupValues?.get(1)
        if (color != null && HEX_COLOR.matches(color)) {
            runs.add(StyledRun(start, text.length, TextStyle.COLOR, color))
        }
        if ("underline" in css) runs.add(StyledRun(start, text.length, TextStyle.UNDERLINE))
        if ("line-through" in css) runs.add(StyledRun(start, text.length, TextStyle.STRIKE))
        if (CSS_BOLD.containsMatchIn(css)) runs.add(StyledRun(start, text.length, TextStyle.BOLD))
        if (CSS_ITALIC.containsMatchIn(css)) runs.add(StyledRun(start, text.length, TextStyle.ITALIC))
    }

    /** Post numbers and addresses the site left as plain text. */
    private fun linkPlainAddresses() {
        val links = runs.filter { it.style == TextStyle.LINK || it.style == TextStyle.REPLY }
        for (match in PLAIN_ADDRESS.findAll(text)) {
            val address = match.value.trimEnd('.', ',', ')', ']', '"', '\'', '!', '?', ';', ':')
            val start = match.range.first
            val end = start + address.length
            if (links.none { start < it.end && end > it.start }) {
                runs.add(StyledRun(start, end, TextStyle.LINK, address))
            }
        }
    }

    private fun trimmed(): StyledText {
        // Leading spaces matter in ASCII art, so only whole blank lines go from the top.
        var start = 0
        while (start < text.length && text[start] == '\n') start++
        var end = text.length
        while (end > start && text[end - 1].isWhitespace()) end--
        val kept = runs.mapNotNull {
            val from = (it.start - start).coerceIn(0, end - start)
            val to = (it.end - start).coerceIn(0, end - start)
            if (to > from) it.copy(start = from, end = to) else null
        }
        return StyledText(text.substring(start, end), kept)
    }

    private companion object {
        val BLOCKS = setOf("p", "div", "pre", "blockquote", "li", "h1", "h2", "h3", "h4", "h5", "h6", "table", "tr")
        val POST_LINK = Regex(">>(\\d+)")
        val BOARD_POST_LINK = Regex(">>>/([^/\\s]+)/(\\d+)")
        val THREAD_ADDRESS = Regex("(?:^|/)([^/?#]+)/(?:res|thread|last)/(\\d+)")
        val POST_FRAGMENT = Regex("#q?(\\d+)$")
        val CSS_COLOR = Regex("(?:^|[;\\s])color\\s*:\\s*(#[0-9a-f]{6})")
        val CSS_BOLD = Regex("font-weight\\s*:\\s*(bold|[6-9]00)")
        val CSS_ITALIC = Regex("font-style\\s*:\\s*italic")
        val HEX_COLOR = Regex("#[0-9a-fA-F]{6}")
        val PLAIN_ADDRESS = Regex("https?://[^\\s<>\"]+")
    }
}
