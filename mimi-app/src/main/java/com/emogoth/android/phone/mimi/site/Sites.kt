package com.emogoth.android.phone.mimi.site

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.emogoth.android.phone.mimi.db.SiteStorage
import com.emogoth.android.phone.mimi.site.engine.SiteConfig
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import io.reactivex.Flowable
import io.reactivex.processors.BehaviorProcessor
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The image boards the app knows. A board that names no site belongs to 4chan. */
object Sites {
    const val FOURCHAN_ID = "4chan.org"
    private const val LOG_TAG = "Sites"
    private const val KEY_SITES = "sites"
    private const val KEY_CURRENT = "current"

    @JvmField
    val FOURCHAN: Site = FourChanSite()

    // Kept away from the app's shared settings, which versions without other image boards also read.
    private var preferences: SharedPreferences? = null

    @Volatile
    private var added: Map<String, Site> = emptyMap()

    private val changes = BehaviorProcessor.createDefault(0).toSerialized()

    /** Must run before anything asks for a board, so it is the first thing the app does. */
    fun load(context: Context) {
        val saved = context.getSharedPreferences("image_boards", Context.MODE_PRIVATE)
        preferences = saved
        val configs = try {
            JsonParser.parseString(saved.getString(KEY_SITES, null) ?: "[]").asJsonArray
                    .mapNotNull { if (it.isJsonObject) SiteConfig.fromJson(it.asJsonObject) else null }
        } catch (e: RuntimeException) {
            Log.e(LOG_TAG, "Could not read the saved image boards", e)
            emptyList()
        }
        setAdded(configs.map(::create))
    }

    @JvmStatic
    fun of(boardName: String?): Site {
        val id = BoardName.siteId(boardName) ?: return FOURCHAN
        return byId(id) ?: RemovedSite(id)
    }

    @JvmStatic
    fun byId(id: String): Site? = if (id == FOURCHAN_ID) FOURCHAN else added[id]

    @JvmStatic
    fun all(): List<Site> = listOf(FOURCHAN) + added.values

    /** The added site a file or page address belongs to. */
    @JvmStatic
    fun forHost(host: String): AddedSite? {
        if (added.isEmpty()) return null
        return added.values.firstOrNull { it is AddedSite && it.owns(host) } as AddedSite?
    }

    private val beingTried = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** Lets a site that is about to be added pass its browser check before it is in the list. */
    fun tryOut(host: String) {
        beingTried.add(host)
    }

    /** The start page of the site a request goes to, or null when it isn't one of these sites. */
    fun webAddressFor(host: String): String? =
            forHost(host)?.config?.address ?: if (host in beingTried) "https://$host" else null

    /** The thread an address leads to on one of the added sites. */
    @JvmStatic
    fun findThread(address: String?): ThreadLink? {
        if (added.isEmpty()) return null
        val url = address?.toHttpUrlOrNull() ?: return null
        return forHost(url.host)?.findThread(url)
    }

    /** The site whose boards are listed. 4chan unless the user chose another. */
    var current: Site
        get() = preferences?.getString(KEY_CURRENT, null)?.let(::byId) ?: FOURCHAN
        set(value) {
            preferences?.edit()?.putString(KEY_CURRENT, value.id)?.apply()
        }

    /** Adds a site, or replaces its settings when it is already there. */
    fun add(config: SiteConfig): Site {
        val site = create(config)
        setAdded(added.values.filter { it.id != site.id } + site)
        save()
        return site
    }

    /** Forgets a site and deletes everything saved for it. Call away from the main thread. */
    fun remove(site: Site) {
        if (site.id == FOURCHAN_ID) return
        if (current.id == site.id) current = FOURCHAN
        setAdded(added.values.filter { it.id != site.id })
        save()
        SiteStorage.delete(site.id)
    }

    /** Sends one signal straight away, and another whenever a site is added or removed. */
    fun watch(): Flowable<Int> = changes.onBackpressureLatest()

    internal fun setAdded(sites: List<Site>) {
        synchronized(this) {
            added = sites.associateByTo(LinkedHashMap()) { it.id }
        }
        changes.onNext(sites.size)
    }

    private fun create(config: SiteConfig): Site = AddedSite(config) { save() }

    @Synchronized
    private fun save() {
        val array = JsonArray()
        added.values.forEach { site -> if (site is AddedSite) array.add(site.config.toJson()) }
        preferences?.edit()?.putString(KEY_SITES, array.toString())?.apply()
    }
}
