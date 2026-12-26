package com.emogoth.android.phone.mimi.site

import org.junit.Assert.assertEquals
import org.junit.Test

class PostHtmlTest {
    @Test
    fun vichanQuotesRepliesAndSpoilers() {
        val post = read(TextRules.VICHAN, "<a onclick=\"highlightReply('12', event);\" href=\"/b/res/1.html#12\">&gt;&gt;12</a><br/>" +
                "<span class=\"quote\">&gt;be me</span><br/><strong>bold</strong> and <span class=\"spoiler\">hidden</span>")
        assertEquals(">>12\n>be me\nbold and hidden", post.text)
        assertEquals(listOf("REPLY[>>12]12", "QUOTE[>be me]", "BOLD[bold]", "SPOILER[hidden]"), show(post))
    }

    @Test
    fun eightKunLinesAreParagraphs() {
        val post = read(TextRules.VICHAN, "<p class=\"body-line ltr quote\">&gt;green</p><p class=\"body-line empty \"></p>" +
                "<p class=\"body-line ltr rquote\">&lt;red</p><p class=\"body-line ltr \"><s>gone</s> <span class=\"heading\">BIG</span></p>")
        assertEquals(">green\n\n<red\ngone BIG", post.text)
        assertEquals(listOf("QUOTE[>green]", "INVERSE_QUOTE[<red]", "STRIKE[gone]", "HEADING[BIG]"), show(post))
    }

    @Test
    fun lynxchanStyles() {
        val post = read(TextRules.LYNXCHAN, "<a class=\"quoteLink\" href=\"/b/res/1.html#2\">&gt;&gt;2</a><br>" +
                "<span class=\"greenText\">&gt;a</span><br><span class=\"orangeText\">&lt;b</span><br><span class=\"redText\">c</span>")
        assertEquals(">>2\n>a\n<b\nc", post.text)
        assertEquals(listOf("REPLY[>>2]2", "QUOTE[>a]", "INVERSE_QUOTE[<b]", "HEADING[c]"), show(post))
    }

    @Test
    fun jschanKeepsLineFeeds() {
        val post = read(TextRules.JSCHAN, "<span class='greentext'>&gt;a</span>\n<span class='pinktext'>&lt;b</span>\n  <span class='mono'>x</span>")
        assertEquals(">a\n<b\n  x", post.text)
        assertEquals(listOf("QUOTE[>a]", "INVERSE_QUOTE[<b]", "CODE[x]"), show(post))
    }

    @Test
    fun dvachStyles() {
        val post = read(TextRules.DVACH, "<a href=\"/b/res/1.html#2\" class=\"post-reply-link\" data-num=\"2\">&gt;&gt;2 (OP)</a><br>" +
                "<span class=\"unkfunc\">&gt;a</span><br><span class=\"s\">b</span>")
        assertEquals(listOf("REPLY[>>2 (OP)]2", "QUOTE[>a]", "STRIKE[b]"), show(post))
    }

    @Test
    fun futabaColours() {
        val post = read(TextRules.FUTABA, "<font color=\"#789922\">&gt;quoted</font><br>text")
        assertEquals(listOf("COLOR[>quoted]#789922"), show(post))
    }

    @Test
    fun linksOnOtherBoardsAndOtherSites() {
        val post = read(TextRules.VICHAN, "<a href=\"/tech/res/7.html#9\">&gt;&gt;&gt;/tech/9</a> <a href=\"/rules\">rules</a> " +
                "(https://example.org/x?a=1&amp;b=2).")
        assertEquals(listOf("REPLY[>>>/tech/9]/tech/7", "LINK[rules]https://board.test/rules",
                "LINK[https://example.org/x?a=1&b=2]https://example.org/x?a=1&b=2"), show(post))
    }

    @Test
    fun linksToAnotherThreadOnTheSameBoardOpenThatThread() {
        val post = read(TextRules.VICHAN, "<a href=\"/b/res/30.html#31\">&gt;&gt;31</a> <a href=\"/b/res/1.html#2\">&gt;&gt;2</a>")
        assertEquals(listOf("REPLY[>>31]/b/30", "REPLY[>>2]2"), show(post))
    }

    @Test
    fun labelsAndAsciiArt() {
        val post = PostHtml(TextRules.VICHAN, "https://board.test/b/", 1) { if (it == "1") " (OP)" else "" }
                .read("<a href='#1'>&gt;&gt;1</a><br><span class='aa'>  /\\\n /  \\</span>")
        assertEquals(">>1 (OP)\n  /\\\n /  \\", post.text)
        assertEquals("REPLY[>>1 (OP)]1", show(post)[0])
    }

    @Test
    fun unknownTagsKeepTheirTextAndNothingUnsafeRuns() {
        val post = read(TextRules.VICHAN, "<marquee class=\"glow\">hi</marquee><script>alert(1)</script><span></span><s></s>")
        assertEquals("hi", post.text)
        assertEquals(emptyList<String>(), show(post))
        assertEquals("", read(TextRules.VICHAN, "").text)
    }

    private fun read(rules: TextRules, html: String) = PostHtml(rules, "https://board.test/b/", 1).read(html)

    private fun show(post: StyledText) = post.runs.sortedBy { it.start }
            .map { "${it.style}[${post.text.substring(it.start, it.end)}]${it.argument.orEmpty()}" }
}
