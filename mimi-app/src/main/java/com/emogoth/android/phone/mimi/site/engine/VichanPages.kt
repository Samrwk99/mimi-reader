package com.emogoth.android.phone.mimi.site.engine

import com.mimireader.chanlib.models.ChanPost
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Reads vichan's web pages. Some sites switched the data feed off, and some leave the names of the
 * files out of it.
 */
internal object VichanPages {
    private val THREAD = Regex("/(?:res|threads?)/(\\d+)[^/]*\\.html")
    private val DIMENSIONS = Regex("(\\d{1,5})\\s*x\\s*(\\d{1,5})")
    private val REPLIES = Regex("R:\\s*(\\d+)|(\\d+)\\s*repl", RegexOption.IGNORE_CASE)
    private val IMAGES = Regex("I:\\s*(\\d+)|(\\d+)\\s*(?:image|file)", RegexOption.IGNORE_CASE)

    fun isBoard(page: Document): Boolean =
            page.selectFirst("form[name=postcontrols]") != null && page.selectFirst("div[id^=thread_]") != null

    /** The first posts from a catalog page. Only their thumbnails are known. */
    fun catalog(page: Document): List<ChanPost> {
        val threads = LinkedHashMap<Long, ChanPost>()
        for (link in page.select("a[href]:has(img)")) {
            val number = THREAD.find(link.attr("href"))?.groupValues?.get(1)?.toLongOrNull() ?: continue
            if (number in threads) continue
            val entry = link.closest("li, .mix, .grid-li, .thread") ?: link
            val words = entry.selectFirst(".replies")?.clone()
            val counts = entry.select("strong, .reply-count").text().ifEmpty { entry.text() }
            val post = ChanPost()
            post.no = number
            post.name = "Anonymous"
            post.sub = entry.selectFirst(".subject")?.text()?.ifBlank { null }
            post.replies = count(REPLIES, counts)
            post.images = count(IMAGES, counts)
            words?.select("strong, .reply-count, .subject")?.remove()
            post.com = words?.html()?.ifBlank { null }
            SiteFiles.attach(post, listOfNotNull(thumbnail(link)))
            threads[number] = post
        }
        return threads.values.toList()
    }

    fun thumbnails(page: Document): Map<Long, SiteFile> = page.select("a[href]:has(img)").mapNotNull { link ->
        val number = THREAD.find(link.attr("href"))?.groupValues?.get(1)?.toLongOrNull()
        val file = thumbnail(link)
        if (number == null || file == null) null else number to file
    }.toMap()

    fun thread(page: Document, threadId: Long): List<ChanPost> {
        val root = page.getElementById("thread_$threadId") ?: return emptyList()
        return sections(root, threadId).map { (number, element) ->
            ChanPost().also {
                it.no = number
                it.resto = if (number == threadId) 0 else threadId.toInt()
                it.time = isoSeconds(element.selectFirst("time[datetime]")?.attr("datetime"))
                it.name = element.selectFirst(".name")?.text()?.ifBlank { null } ?: "Anonymous"
                it.trip = element.selectFirst(".trip")?.text()?.ifBlank { null }
                it.sub = element.selectFirst(".subject")?.text()?.ifBlank { null }
                it.com = element.selectFirst(".body")?.html()?.ifBlank { null }
                SiteFiles.attach(it, files(element))
            }
        }
    }

    /** The files of every post on a thread's page, by post number. */
    fun files(page: Document, threadId: Long): Map<Long, List<SiteFile>> =
            page.getElementById("thread_$threadId")?.let { sections(it, threadId).toMap() }.orEmpty().mapValues { files(it.value) }

    /** The first post's files stand beside it instead of inside it, so it gets all that isn't a reply. */
    private fun sections(root: Element, threadId: Long): List<Pair<Long, Element>> {
        val replies = root.select("[id^=reply_]")
        val first = root.clone()
        first.select("[id^=reply_]").remove()
        return listOf(threadId to first) + replies.mapNotNull { reply ->
            reply.id().removePrefix("reply_").toLongOrNull()?.let { it to reply }
        }
    }

    private fun files(post: Element): List<SiteFile> =
            post.select("a[href*=/src/]:has(img), a[href*=/file_store/]:has(img)").mapNotNull { link ->
                val url = fileUrl(link)
                val image = link.selectFirst("img")?.absUrl("src").orEmpty()
                if (url.isEmpty()) return@mapNotNull null
                val address = link.attr("href")
                val info = post.select(".fileinfo").firstOrNull { it.selectFirst("a[href]")?.attr("href") == address }
                val ext = SiteFiles.extension(null, url, null)
                val named = info?.selectFirst("a[download]")?.attr("download")?.ifBlank { null }
                        ?: info?.selectFirst(".postfilename")?.let { it.attr("title").ifBlank { it.text() } }
                        ?: info?.selectFirst("a[title]")?.attr("title")?.substringBeforeLast(" (")
                val about = info?.let { it.text() + " " + it.select("a[title]").joinToString(" ") { a -> a.attr("title").substringAfterLast(" (") } }.orEmpty()
                val size = DIMENSIONS.find(about)?.destructured
                SiteFile(url, image, named.orEmpty().removeSuffix(ext), ext, 0,
                        size?.component1()?.toInt() ?: 0, size?.component2()?.toInt() ?: 0,
                        // The page gives a rounded size. A file must never be judged by that.
                        spoiler = "/thumb/" !in image && "spoiler" in image)
            }.distinctBy { it.url }

    /** Videos link to a page with a player, which names the real file. */
    private fun fileUrl(link: Element): String {
        val url = link.absUrl("href").toHttpUrlOrNull() ?: return ""
        val video = url.queryParameter("v")?.takeIf { url.encodedPath.endsWith("player.php") } ?: return url.toString()
        return url.resolve(video)?.toString().orEmpty()
    }

    private fun thumbnail(link: Element): SiteFile? {
        val image = link.selectFirst("img[src*=/thumb/]")?.absUrl("src")?.ifEmpty { null } ?: return null
        return SiteFile(image, image, "", SiteFiles.extension(null, image, null))
    }

    private fun count(pattern: Regex, text: String): Int =
            pattern.find(text)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toIntOrNull() ?: 0
}
