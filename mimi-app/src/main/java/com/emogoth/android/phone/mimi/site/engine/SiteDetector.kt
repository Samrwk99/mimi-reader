package com.emogoth.android.phone.mimi.site.engine

import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.mimireader.chanlib.models.ChanBoard
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import retrofit2.HttpException
import java.io.IOException

/** No engine the app knows answered at this address. */
class UnknownEngineException : IOException("The app doesn't recognise this site")

class AddressException : IOException("That isn't a site address")

/** Works out which engine runs a site from an address the user typed or pasted. */
class SiteDetector(private val client: OkHttpClient) {

    /** [boards] is empty when the site publishes no list, so the user has to name some. */
    class Found(val config: SiteConfig, val boards: List<ChanBoard>)

    fun detect(typed: String): Found {
        val typedUrl = parse(typed) ?: throw AddressException()
        val known = KNOWN[siteId(typedUrl)]
        val start = if (known?.address != null) known.address.toHttpUrl() else typedUrl
        var id = siteId(start)
        var address = origin(start)
        var http = SiteHttp(client, id, address)

        var home: Document? = null
        try {
            home = http.page("$address/".toHttpUrl())
            // Sites that moved send visitors on to their new address.
            home.location().toHttpUrlOrNull()?.let { landed ->
                if (siteId(landed) != id && known == null) {
                    id = siteId(landed)
                    address = origin(landed)
                    http = SiteHttp(client, id, address)
                }
            }
        } catch (e: HttpException) {
            // Some sites have no front page. The boards may still be there.
        }

        val typedBoard = typedUrl.pathSegments.firstOrNull { it.isNotEmpty() && !it.contains('.') }
                ?.takeUnless { id == FUTABA_ID }
        // Some sites open one of their boards instead of a front page.
        val landedBoard = home?.location()?.toHttpUrlOrNull()?.pathSegments
                ?.takeIf { it.size == 2 && it[0].isNotEmpty() && it[1] in listOf("", "index.html") }?.first()
                ?.takeUnless { id == FUTABA_ID }
        val names = (listOfNotNull(typedBoard, landedBoard) + home?.let { VichanEngine.boardLinks(http, it).map { board -> board.name } }.orEmpty())
                .distinct().ifEmpty { home?.let(VichanEngine::bareLinks).orEmpty() }
        val type = KNOWN[id]?.engine ?: known?.engine ?: probe(http, names) ?: throw UnknownEngineException()
        val futabaBoard = if (id == FUTABA_ID) futabaBoard(typedUrl) else null
        val config = SiteConfig(id, type, address, listOfNotNull(typedBoard ?: futabaBoard ?: landedBoard),
                fileHost = KNOWN[id]?.files.orEmpty(), thumbHost = KNOWN[id]?.files.orEmpty(),
                thumbExt = KNOWN[id]?.thumbExt.orEmpty())

        val engine = create(config, http)
        val listed = orNull { engine.boards() }.orEmpty()
        // A board in the address that isn't in the list may be hidden, or not a board at all.
        val extra = config.boards.filter { name ->
            listed.none { it.name == name } && (listed.isEmpty() || orNull { engine.catalog(name) } != null)
        }
        return Found(engine.config.copy(boards = extra, listsBoards = listed.isNotEmpty()), listed)
    }

    /** Null when the site doesn't have it. A browser check still counts as an error. */
    private fun <T> orNull(read: () -> T): T? = try {
        read()
    } catch (e: BrowserCheckException) {
        throw e
    } catch (e: IOException) {
        null
    } catch (e: HttpException) {
        null
    }

    private fun probe(http: SiteHttp, boards: List<String>): EngineType? {
        val list = answer(http, "/boards.json").asObjectOrNull()
        if (list != null && list.objects("boards").firstOrNull()?.let { it.has("settings") || it.has("sequence_value") } == true) {
            return EngineType.JSCHAN
        }
        val lynx = answer(http, "/boards.js?json=1").asObjectOrNull()
        if (lynx?.obj("data")?.has("boards") == true || lynx?.objects("boards")?.firstOrNull()?.has("boardUri") == true
                || answer(http, "/index.json").asObjectOrNull()?.has("topBoards") == true) {
            return EngineType.LYNXCHAN
        }
        if (answer(http, "/api/mobile/v2/boards").asList().firstOrNull().asObjectOrNull()?.has("id") == true) {
            return EngineType.DVACH
        }
        for (board in boards.take(MAX_BOARD_TRIES)) {
            val catalog = answer(http, http.url(board, "catalog.json").toString()) ?: continue
            engineOf(catalog)?.let { return it }
        }
        // vichan with the data feed switched off.
        for (board in boards.take(MAX_BOARD_TRIES)) {
            if (orNull { VichanPages.isBoard(http.page(http.url(board, "index.html"))) } == true) return EngineType.VICHAN
        }
        return null
    }

    /** Null when the page is missing or isn't data. Most tries are expected to fail. */
    private fun answer(http: SiteHttp, path: String): JsonElement? = try {
        http.json(http.resolve(path).toHttpUrl())
    } catch (e: IOException) {
        null
    } catch (e: HttpException) {
        null
    } catch (e: JsonParseException) {
        null
    }

    private class Known(val engine: EngineType, val address: String? = null, val thumbExt: String = "",
                        val files: String = "")

    companion object {
        const val FUTABA_ID = "2chan.net"
        private const val MAX_BOARD_TRIES = 4

        private val KNOWN = mapOf(
                "8kun.top" to Known(EngineType.VICHAN, "https://8kun.top", files = VichanEngine.EIGHT_KUN_FILES),
                "wizchan.org" to Known(EngineType.VICHAN),
                "soyjak.st" to Known(EngineType.VICHAN),
                "lainchan.org" to Known(EngineType.VICHAN, thumbExt = ".png"),
                "leftypol.org" to Known(EngineType.VICHAN, thumbExt = ".png"),
                "tvch.moe" to Known(EngineType.VICHAN),
                "smuglo.li" to Known(EngineType.VICHAN),
                // Its new front end is its own. The old one still runs next to it.
                "kissu.moe" to Known(EngineType.VICHAN, "https://${VichanEngine.KISSU}"),
                "endchan.net" to Known(EngineType.LYNXCHAN),
                "endchan.org" to Known(EngineType.LYNXCHAN),
                "kohlchan.net" to Known(EngineType.LYNXCHAN),
                "8chan.moe" to Known(EngineType.LYNXCHAN),
                "8chan.se" to Known(EngineType.LYNXCHAN),
                "alogs.space" to Known(EngineType.LYNXCHAN),
                "ptch.net" to Known(EngineType.JSCHAN),
                "zzzchan.xyz" to Known(EngineType.JSCHAN),
                "94chan.org" to Known(EngineType.JSCHAN),
                FUTABA_ID to Known(EngineType.FUTABA, "https://www.2chan.net"),
                "2ch.su" to Known(EngineType.DVACH),
                "2ch.org" to Known(EngineType.DVACH),
                "2ch.life" to Known(EngineType.DVACH),
                "2ch.hk" to Known(EngineType.DVACH, "https://2ch.su"))

        internal fun parse(typed: String): HttpUrl? {
            val text = typed.trim()
            if (text.isEmpty() || text.any { it.isWhitespace() }) return null
            val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: return null
            if (url.host == "localhost" || url.host.first().isDigit() && url.host.all { it.isDigit() || it == '.' }) return url
            if ('.' !in url.host) return null
            // Android only allows safe connections, and every site worth adding has one.
            return url.newBuilder().scheme("https").port(if (url.scheme == "http" && url.port == 80) 443 else url.port).build()
        }

        fun siteId(url: HttpUrl): String {
            val host = url.host.removePrefix("www.")
            return if (host.endsWith(".$FUTABA_ID")) FUTABA_ID else host
        }

        private fun futabaBoard(url: HttpUrl): String? {
            val server = url.host.removeSuffix(".$FUTABA_ID")
            val directory = url.pathSegments.firstOrNull { it.isNotEmpty() && '.' !in it } ?: return null
            return if (server == url.host || server == "www") null else "$server.$directory"
        }

        internal fun engineOf(catalog: JsonElement): EngineType? {
            val first = catalog.asList().firstOrNull().asObjectOrNull()
                    ?: catalog.asObjectOrNull()?.objects("threads")?.firstOrNull() ?: return null
            return when {
                first.objects("threads").firstOrNull()?.has("no") == true -> EngineType.VICHAN
                // A board with no threads yet still has vichan's shape.
                first.has("threads") && first.has("page") || first.keySet() == setOf("page") -> EngineType.VICHAN
                first.has("threadId") -> EngineType.LYNXCHAN
                first.has("postId") -> EngineType.JSCHAN
                first.has("num") && first.has("comment") -> EngineType.DVACH
                else -> null
            }
        }

        fun create(config: SiteConfig, http: SiteHttp): SiteEngine = when (config.engine) {
            EngineType.VICHAN -> VichanEngine(config, http)
            EngineType.LYNXCHAN -> LynxChanEngine(config, http)
            EngineType.JSCHAN -> JschanEngine(config, http)
            EngineType.FUTABA -> FutabaEngine(config, http)
            EngineType.DVACH -> DvachEngine(config, http)
        }
    }
}
