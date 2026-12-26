package com.emogoth.android.phone.mimi.site

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import androidx.core.content.res.ResourcesCompat
import com.emogoth.android.phone.mimi.R
import com.emogoth.android.phone.mimi.span.CodeSpan
import com.emogoth.android.phone.mimi.span.LinkSpan
import com.emogoth.android.phone.mimi.span.ReplySpan
import com.emogoth.android.phone.mimi.span.SpoilerSpan
import com.emogoth.android.phone.mimi.span.YoutubeLinkSpan
import com.mimireader.chanlib.util.CommentParser

/** Shows post text from every engine except 4chan's, following that engine's [TextRules]. */
class SiteCommentParser private constructor(
        private val rules: TextRules, private val baseUrl: String,
        replies: MutableList<String>?, userPostIds: List<Long>, highlightedPosts: List<Long>, context: Context?,
        comment: CharSequence?, boardName: String?, opTag: String, youTag: String, threadId: Long,
        replyColor: Int, highlightColor: Int, quoteColor: Int, linkColor: Int, demoMode: Boolean)
    : CommentParser(replies, userPostIds, highlightedPosts, context, comment, boardName, opTag, youTag,
        threadId, replyColor, highlightColor, quoteColor, linkColor, demoMode) {

    override fun parse(): CharSequence {
        val yours = userPostIds.orEmpty()
        val styled = PostHtml(rules, baseUrl, threadId) { target ->
            val id = target.toLongOrNull()
            (if (id != null && id == threadId) opTag else "") + (if (id != null && id in yours) youTag else "")
        }.read(comment?.toString().orEmpty())

        if (replies != null) {
            for (run in styled.runs) {
                val target = run.argument
                if (run.style == TextStyle.REPLY && target != null && target !in replies) replies.add(target)
            }
        }

        val span = SpannableStringBuilder(styled.text)
        // Outer tags come after what is inside them, so apply them first and let inner colours win.
        for (run in styled.runs.asReversed()) {
            for (what in spansFor(run)) span.setSpan(what, run.start, run.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return span
    }

    private fun spansFor(run: StyledRun): List<Any> = when (run.style) {
        TextStyle.QUOTE -> listOf(ForegroundColorSpan(quoteColor))
        TextStyle.INVERSE_QUOTE -> listOf(ForegroundColorSpan(Color.parseColor(rules.inverseQuoteColor)))
        TextStyle.HEADING -> listOf(ForegroundColorSpan(HEADING_COLOR), StyleSpan(Typeface.BOLD))
        TextStyle.SPOILER -> listOf(SpoilerSpan())
        TextStyle.BOLD -> listOf(StyleSpan(Typeface.BOLD))
        TextStyle.ITALIC -> listOf(StyleSpan(Typeface.ITALIC))
        TextStyle.UNDERLINE -> listOf(UnderlineSpan())
        TextStyle.STRIKE -> listOf(StrikethroughSpan())
        TextStyle.CODE -> listOf(CodeSpan())
        TextStyle.ASCII_ART -> listOf(CodeSpan(), RelativeSizeSpan(0.8f))
        TextStyle.SMALL -> listOf(RelativeSizeSpan(0.8f))
        TextStyle.COLOR -> listOf(ForegroundColorSpan(Color.parseColor(run.argument)))
        TextStyle.REPLY -> listOf(replySpan(run.argument.orEmpty()))
        TextStyle.LINK -> listOf(linkSpan(run.argument.orEmpty()))
    }

    private fun replySpan(target: String): Any {
        val id = target.toLongOrNull()
        val highlight = id != null && (userPostIds.orEmpty().contains(id)
                || highlightedPosts.orEmpty().contains(id) && (replies?.size ?: 0) > 1)
        val color = if (highlight) highlightReplyColor else replyColor
        val all = replies
        val board = boardName
        return if (all.isNullOrEmpty() || board == null) ForegroundColorSpan(color) else ReplySpan(board, threadId, all, color)
    }

    private fun linkSpan(address: String): Any {
        if ("youtube.com" in address || "youtu.be" in address) {
            val matcher = YOUTUBE_PATTERN.matcher(address)
            val id = if (matcher.matches()) matcher.group(1) else null
            if (!id.isNullOrEmpty()) return YoutubeLinkSpan(id, linkColor)
        }
        return LinkSpan(address, linkColor)
    }

    class Builder(private val rules: TextRules, private val baseUrl: String) : CommentParser.Builder() {
        override fun build(): CommentParser {
            fun color(chosen: Int, fallback: Int) = if (chosen != -1) chosen
                    else ResourcesCompat.getColor(context.resources, fallback, context.theme)
            return SiteCommentParser(rules, baseUrl, replies, userPostIds, highlightedPosts, context, comment,
                    boardName, opTag, youTag, threadId, color(replyColor, R.color.reply),
                    color(highlightColor, R.color.reply_highlight), color(quoteColor, R.color.quote),
                    color(linkColor, R.color.link), demoMode)
        }
    }

    private companion object {
        /** Readable on light, dark and black themes. */
        val HEADING_COLOR = Color.parseColor("#E04848")
    }
}
