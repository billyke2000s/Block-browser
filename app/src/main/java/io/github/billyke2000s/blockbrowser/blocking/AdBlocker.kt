/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package io.github.billyke2000s.blockbrowser.blocking

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.webextension.MessageHandler
import mozilla.components.concept.engine.webextension.Port
import mozilla.components.concept.engine.webextension.WebExtension
import mozilla.components.lib.state.ext.flowScoped
import mozilla.components.support.base.log.logger.Logger
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/**
 * Block Browser's own ad blocker: a built-in extension (assets/extensions/blockbrowser-blocker) cancels requests to
 * the ~215,000 domains in its blocklist. This object installs it, keeps the list of sites the user turned blocking
 * off for (and sends it to the extension), and keeps the blocking statistics shown on the home page and the Blocking
 * statistics screen. It also owns two switches from the Privacy and security screen: ad blocking everywhere, and
 * removing tracking codes from links (Gecko's query parameter stripping, with Block Browser's own list).
 */
object AdBlocker {
    private const val EXTENSION_ID = "blocker@blockbrowser.billyke2000s.github.io"
    private const val EXTENSION_URL = "resource://android/assets/extensions/blockbrowser-blocker/"
    private const val MESSAGE_ID = "blockbrowserBlocker"
    private const val PAGE_MESSAGE_ID = "blockbrowserBlockerPage"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_STRIP_LINKS = "strip_tracking_links"

    /** Tracking codes removed from page addresses when "Remove tracking from links" is on. */
    private val TRACKING_PARAMETERS =
        listOf(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id", "utm_name",
            "utm_cid", "utm_reader", "utm_referrer", "utm_social", "utm_social-type",
            "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid", "ttclid",
            "igshid", "igsh", "li_fat_id", "mc_eid", "mc_cid", "_hsenc", "_hsmi", "hsCtaTracking", "mkt_tok",
            "oly_anon_id", "oly_enc_id", "vero_id", "vero_conv", "__s", "rb_clickid", "s_cid", "ml_subscriber",
            "ml_subscriber_hash", "srsltid", "epik", "pk_campaign", "pk_kwd", "piwik_campaign", "piwik_kwd",
        ).joinToString(",")
    private const val PREFS = "blockbrowser_blocking"
    private const val KEY_ALLOWED = "allowed_sites"
    private const val KEY_TOTAL = "total"
    private const val KEY_DAYS = "days"
    private const val KEY_DOMAINS = "domains"
    private const val KEY_LIST_SIZE = "list_size"
    private const val KEEP_DAYS = 30L
    private const val KEEP_DOMAINS = 200
    private const val DEFAULT_LIST_SIZE = 215_000
    private val logger = Logger("AdBlocker")

    /** What the home page shows. */
    data class Stats(
        val today: Long = 0,
        val session: Long = 0,
        val total: Long = 0,
        /** Oldest first, the last entry is today. */
        val lastSevenDays: List<Pair<LocalDate, Long>> = emptyList(),
        /** Most blocked domains, most first (normal tabs only). */
        val topDomains: List<Pair<String, Long>> = emptyList(),
        val listSize: Int = DEFAULT_LIST_SIZE,
        /** Up to [TOP_LISTED] most blocked domains, for the Blocking statistics screen. */
        val moreDomains: List<Pair<String, Long>> = emptyList(),
        /** Days with something blocked, newest first (kept for [KEEP_DAYS] days). */
        val activeDays: List<Pair<LocalDate, Long>> = emptyList(),
    )

    /** How many requests the page shown in a tab had blocked. Kept in memory only, private tabs included. */
    data class PageCount(val url: String, val count: Long)

    private lateinit var prefs: SharedPreferences
    private var port: Port? = null
    private var session = 0L
    private val allowed = mutableSetOf<String>()
    private val privateOverrides = mutableMapOf<String, Boolean>()
    private var hasPrivateTabs = false
    private val days = mutableMapOf<LocalDate, Long>()
    private val domains = mutableMapOf<String, Long>()
    private var total = 0L
    private var listSize = DEFAULT_LIST_SIZE
    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats.asStateFlow()

    private val pageCounts = ConcurrentHashMap<String, PageCount>()
    private val _pages = MutableStateFlow<Map<String, PageCount>>(emptyMap())

    /** Tab id -> what its current page had blocked. */
    val pages: StateFlow<Map<String, PageCount>> = _pages.asStateFlow()

    private val _enabled = MutableStateFlow(true)

    /** Whether ad blocking is on at all (the Privacy and security switch). */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _allowedSites = MutableStateFlow<List<String>>(emptyList())

    /** Sites the user turned ad blocking off for, sorted. */
    val allowedSites: StateFlow<List<String>> = _allowedSites.asStateFlow()

    private val _stripLinks = MutableStateFlow(true)

    /** Whether tracking codes are removed from links. */
    val stripTrackingLinks: StateFlow<Boolean> = _stripLinks.asStateFlow()

    private var engine: Engine? = null

    /** Installs the blocker. Call once at startup, on the main thread. */
    fun install(context: Context, engine: Engine, store: BrowserStore) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        this.engine = engine
        load()
        applyLinkStripping()
        store.flowScoped(dispatcher = Dispatchers.Main) { flow ->
            flow.collect { state ->
                hasPrivateTabs = state.tabs.any { it.content.private } || state.customTabs.any { it.content.private }
                if (!hasPrivateTabs && privateOverrides.isNotEmpty()) {
                    privateOverrides.clear()
                    sendAllowed()
                }
            }
        }
        engine.installBuiltInWebExtension(
            id = EXTENSION_ID,
            url = EXTENSION_URL,
            onSuccess = { extension ->
                if (!extension.isAllowedInPrivateBrowsing()) {
                    engine.setAllowedInPrivateBrowsing(
                        extension,
                        true,
                        onError = { e -> logger.warn("Ad blocker not enabled in private tabs", e) },
                    )
                }
                extension.registerBackgroundMessageHandler(MESSAGE_ID, Handler)
                store.flowScoped(dispatcher = Dispatchers.Main) { flow -> registerPageHandlers(flow, extension) }
            },
            onError = { e -> logger.error("Could not install the ad blocker", e) },
        )
    }

    /**
     * Whether ads are blocked on [host]: false when ad blocking is off everywhere, or the user turned it off for the
     * host or a parent domain.
     */
    fun isBlockingOn(host: String?, private: Boolean = false): Boolean {
        if (!_enabled.value) return false
        if (host.isNullOrEmpty()) return true
        var h = host.lowercase()
        if (private) {
            while (h.isNotEmpty()) {
                privateOverrides[h]?.let { return it }
                h = h.substringAfter('.', "")
            }
            h = host.lowercase()
        }
        while (h.isNotEmpty()) {
            if (h in allowed) return false
            h = h.substringAfter('.', "")
        }
        return true
    }

    /**
     * Turns ad blocking on or off for [host]. Turning it on also clears any parent domain's exception, and turns ad
     * blocking back on everywhere if it was off.
     */
    fun setBlockingOn(host: String, on: Boolean, private: Boolean = false) {
        if (on && !_enabled.value) setEnabled(true)
        val h = host.lowercase()
        if (private) {
            if (hasPrivateTabs) {
                privateOverrides[h] = on
                sendAllowed()
            }
            return
        }
        if (on) {
            var p = h
            while (p.isNotEmpty()) {
                allowed.remove(p)
                p = p.substringAfter('.', "")
            }
        } else {
            allowed.add(h)
        }
        saveAllowed()
        sendAllowed()
    }

    /** Turns ad blocking on or off everywhere. Sites turned off one by one stay off. */
    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        sendAllowed()
    }

    /** Turns ad blocking back on for a site in the list of exceptions (and its subdomains' entries). */
    fun removeException(host: String) {
        val h = host.lowercase()
        allowed.removeAll { it == h || it.endsWith(".$h") }
        saveAllowed()
        sendAllowed()
    }

    /** Turns removing tracking codes from links on or off. Applies to the next page loaded. */
    fun setStripTrackingLinks(on: Boolean) {
        _stripLinks.value = on
        prefs.edit { putBoolean(KEY_STRIP_LINKS, on) }
        applyLinkStripping()
    }

    /** What the page currently shown in [tabId] had blocked, or null if nothing was reported for [currentUrl]. */
    fun blockedOnPage(tabId: String, currentUrl: String?): Long? {
        val page = pageCounts[tabId] ?: return null
        if (currentUrl != null && page.url.substringBefore('#') != currentUrl.substringBefore('#')) return null
        return page.count
    }

    /** Clears the totals, the daily counts and the most blocked domains. */
    fun resetStatistics() {
        total = 0
        session = 0
        days.clear()
        domains.clear()
        save()
        publish()
    }

    private fun applyLinkStripping() {
        val settings = engine?.settings ?: return
        val on = _stripLinks.value
        try {
            settings.queryParameterStrippingStripList = if (on) TRACKING_PARAMETERS else ""
            settings.queryParameterStripping = on
            settings.queryParameterStrippingPrivateBrowsing = on
        } catch (e: mozilla.components.concept.engine.UnsupportedSettingException) {
            logger.warn("This engine can't remove tracking codes from links", e)
        }
    }

    private suspend fun registerPageHandlers(
        flow: kotlinx.coroutines.flow.Flow<mozilla.components.browser.state.state.BrowserState>,
        extension: WebExtension,
    ) {
        flow.collect { state ->
            val tabs = (state.tabs + state.customTabs).associateBy { it.id }
            if (pageCounts.keys.retainAll(tabs.keys)) _pages.value = HashMap(pageCounts)
            for (tab in tabs.values) {
                val session = tab.engineState.engineSession ?: continue
                if (!extension.hasContentMessageHandler(session, PAGE_MESSAGE_ID)) {
                    extension.registerContentMessageHandler(session, PAGE_MESSAGE_ID, PageHandler(tab.id, session))
                }
            }
        }
    }

    private class PageHandler(private val tabId: String, private val session: EngineSession) : MessageHandler {
        override fun onMessage(message: Any, source: EngineSession?): Any? {
            if (source !== session) return null
            val json = message as? JSONObject ?: return null
            if (json.optString("type") != "page") return null
            pageCounts[tabId] = PageCount(json.optString("page"), json.optLong("count", 0))
            _pages.value = HashMap(pageCounts)
            return null
        }
    }

    private object Handler : MessageHandler {
        override fun onPortConnected(port: Port) {
            AdBlocker.port = port
            sendAllowed()
        }

        override fun onPortDisconnected(port: Port) {
            if (AdBlocker.port === port) AdBlocker.port = null
        }

        override fun onPortMessage(message: Any, port: Port) {
            val json = message as? JSONObject ?: return
            when (json.optString("type")) {
                "ready" -> {
                    listSize = json.optInt("domains", listSize)
                    prefs.edit { putInt(KEY_LIST_SIZE, listSize) }
                    publish()
                }

                "blocked" -> record(json)

                "allow" -> {
                    val host = json.optString("host")
                    if (host.isNotEmpty()) {
                        setBlockingOn(host, on = false, private = json.optBoolean("private"))
                    }
                }
            }
        }
    }

    private fun record(json: JSONObject) {
        var added = 0L
        json.optJSONObject("hosts")?.let { hosts ->
            for (key in hosts.keys()) {
                val n = hosts.optLong(key, 0)
                added += n
                domains[key] = (domains[key] ?: 0) + n
            }
        }
        if (added <= 0) return
        session += added
        total += added
        val today = LocalDate.now()
        days[today] = (days[today] ?: 0) + added
        trim(today)
        save()
        publish()
    }

    private fun trim(today: LocalDate) {
        days.keys.filter { it.isBefore(today.minusDays(KEEP_DAYS)) }.forEach { days.remove(it) }
        if (domains.size > KEEP_DOMAINS * 2) {
            val keep = domains.entries.sortedByDescending { it.value }.take(KEEP_DOMAINS).map { it.key }.toSet()
            domains.keys.retainAll(keep)
        }
    }

    private fun publish() {
        val today = LocalDate.now()
        _stats.value =
            Stats(
                today = days[today] ?: 0,
                session = session,
                total = total,
                lastSevenDays = (6L downTo 0L).map { today.minusDays(it) }.map { it to (days[it] ?: 0) },
                topDomains = domains.entries.sortedByDescending { it.value }.take(TOP_SHOWN).map { it.key to it.value },
                listSize = listSize,
                moreDomains =
                    domains.entries.sortedByDescending { it.value }.take(TOP_LISTED).map { it.key to it.value },
                activeDays = days.entries.filter { it.value > 0 }.sortedByDescending { it.key }.map { it.key to it.value },
            )
    }

    private const val TOP_SHOWN = 5
    private const val TOP_LISTED = 10

    private fun sendAllowed() {
        val p = port ?: return
        try {
            p.postMessage(
                JSONObject().put("type", "allowed")
                    .put("enabled", _enabled.value)
                    .put("hosts", JSONArray(allowed.toList()))
                    .put("privateOverrides", JSONObject(privateOverrides)),
            )
        } catch (e: IllegalStateException) {
            logger.warn("Could not send the allowed sites to the ad blocker", e)
        }
    }

    private fun load() {
        allowed.clear()
        allowed.addAll(prefs.getStringSet(KEY_ALLOWED, emptySet()).orEmpty())
        _allowedSites.value = allowed.sorted()
        _enabled.value = prefs.getBoolean(KEY_ENABLED, true)
        _stripLinks.value = prefs.getBoolean(KEY_STRIP_LINKS, true)
        total = prefs.getLong(KEY_TOTAL, 0)
        listSize = prefs.getInt(KEY_LIST_SIZE, DEFAULT_LIST_SIZE)
        days.clear()
        runCatching {
            val o = JSONObject(prefs.getString(KEY_DAYS, "{}").orEmpty())
            for (k in o.keys()) days[LocalDate.parse(k)] = o.optLong(k)
        }
        domains.clear()
        runCatching {
            val o = JSONObject(prefs.getString(KEY_DOMAINS, "{}").orEmpty())
            for (k in o.keys()) domains[k] = o.optLong(k)
        }
        publish()
    }

    private fun save() {
        val d = JSONObject()
        days.forEach { (k, v) -> d.put(k.toString(), v) }
        val top = JSONObject()
        domains.forEach { (k, v) -> top.put(k, v) }
        prefs.edit {
            putLong(KEY_TOTAL, total)
            putString(KEY_DAYS, d.toString())
            putString(KEY_DOMAINS, top.toString())
        }
    }

    private fun saveAllowed() {
        prefs.edit { putStringSet(KEY_ALLOWED, allowed.toSet()) }
        _allowedSites.value = allowed.sorted()
    }
}
