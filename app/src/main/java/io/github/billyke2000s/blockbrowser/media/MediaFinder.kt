/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package io.github.billyke2000s.blockbrowser.media

import kotlinx.coroutines.Dispatchers
import mozilla.components.browser.state.state.BrowserState
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.webextension.MessageHandler
import mozilla.components.concept.engine.webextension.Port
import mozilla.components.concept.engine.webextension.WebExtension
import mozilla.components.lib.state.ext.flowScoped
import mozilla.components.support.base.log.logger.Logger
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps track of the videos each tab has loaded, for the "Download video" menu item.
 *
 * The detection is done by a small built-in extension (assets/extensions/blockbrowser-media) that watches the
 * responses a tab receives. Its content script reports the tab's current list here; messages from content scripts
 * arrive tagged with their engine session, which is how each list is matched to its tab.
 */
object MediaFinder {
    private const val EXTENSION_ID = "media@blockbrowser.billyke2000s.github.io"
    private const val EXTENSION_URL = "resource://android/assets/extensions/blockbrowser-media/"
    private const val MESSAGE_ID = "blockbrowserMedia"
    private val logger = Logger("MediaFinder")

    /** What a page loaded that may be downloadable. */
    data class Item(
        val url: String,
        val kind: Kind,
        val mimeType: String,
        val size: Long,
        val inFrame: Boolean,
    )

    enum class Kind { HLS, DASH, FILE }

    /** The videos found for one tab, with the page they were found on. */
    data class Found(
        val pageUrl: String,
        val title: String,
        val items: List<Item>,
    )

    /** Only a network response matching the actual fullscreen player's source is eligible. */
    fun fullscreenFor(tabId: String, currentUrl: String): Found? {
        val found = foundFor(tabId, currentUrl, allowSameOrigin = false) ?: return null
        val source = fullscreenPlayers[tabId]?.source?.takeIf { it.isNotEmpty() }?.let(::stripFragment) ?: return null
        val item = found.items.firstOrNull { stripFragment(it.url) == source } ?: return null
        return found.copy(items = listOf(item))
    }

    private val byTab = ConcurrentHashMap<String, Found>()
    private data class FullscreenPlayer(val port: Port, val id: String, val source: String = "")

    private val fullscreenPlayers = ConcurrentHashMap<String, FullscreenPlayer>()

    /** Applies an aspect mode in the content frame currently presenting the fullscreen player. */
    fun setFullscreenAspect(tabId: String, mode: String): Boolean {
        val port = fullscreenPlayers[tabId]?.port ?: return false
        return try {
            port.postMessage(JSONObject().put("type", "aspect").put("mode", mode))
            true
        } catch (_: IllegalStateException) {
            false
        }
    }

    /** The videos the given tab's current page loaded, or null when nothing has been reported for it. */
    fun foundFor(tabId: String, currentUrl: String?, allowSameOrigin: Boolean = true): Found? {
        val found = byTab[tabId] ?: return null
        // Ignore a list reported for a page the tab has since left (the new page's list may not be in yet).
        if (currentUrl != null && stripFragment(found.pageUrl) != stripFragment(currentUrl)) {
            // Same-document navigations (history.pushState) keep the content script, and its list, alive.
            return found.takeIf { allowSameOrigin && sameOrigin(it.pageUrl, currentUrl) }
        }
        return found
    }

    /** Installs the extension and starts listening to every tab. Call once, with the browser's store. */
    fun install(engine: Engine, store: BrowserStore) {
        engine.installBuiltInWebExtension(
            id = EXTENSION_ID,
            url = EXTENSION_URL,
            onSuccess = { extension ->
                if (!extension.isAllowedInPrivateBrowsing()) {
                    engine.setAllowedInPrivateBrowsing(
                        extension,
                        true,
                        onError = { e -> logger.warn("Video finder not enabled in private tabs", e) },
                    )
                }
                store.flowScoped(dispatcher = Dispatchers.Main) { flow -> registerHandlers(flow, extension) }
            },
            onError = { e -> logger.error("Could not install the video finder", e) },
        )
    }

    private suspend fun registerHandlers(
        flow: kotlinx.coroutines.flow.Flow<BrowserState>,
        extension: WebExtension,
    ) {
        flow.collect { state ->
            val tabs = (state.tabs + state.customTabs).associateBy { it.id }
            byTab.keys.retainAll(tabs.keys)
            fullscreenPlayers.keys.retainAll(tabs.keys)
            for (tab in tabs.values) {
                val session = tab.engineState.engineSession ?: continue
                if (!extension.hasContentMessageHandler(session, MESSAGE_ID)) {
                    byTab.remove(tab.id)
                    fullscreenPlayers.remove(tab.id)
                    extension.registerContentMessageHandler(session, MESSAGE_ID, Handler(tab.id, session))
                }
            }
        }
    }

    private class Handler(private val tabId: String, private val session: EngineSession) : MessageHandler {
        override fun onPortConnected(port: Port) {
            val player = FullscreenPlayer(port, UUID.randomUUID().toString())
            fullscreenPlayers[tabId] = player
            port.postMessage(JSONObject().put("type", "identify").put("id", player.id))
        }

        override fun onPortMessage(message: Any, port: Port) {
            val json = message as? JSONObject ?: return
            if (json.optString("type") != "fullscreen-player") return
            // Gecko wraps the native port again for each received message.
            fullscreenPlayers.computeIfPresent(tabId) { _, player ->
                if (player.id == json.optString("id")) player.copy(source = json.optString("source")) else player
            }
        }

        override fun onPortDisconnected(port: Port) {
            fullscreenPlayers.computeIfPresent(tabId) { _, player ->
                player.takeUnless { it.port === port }
            }
        }

        override fun onMessage(message: Any, source: EngineSession?): Any? {
            if (source !== session) return null
            val json = message as? JSONObject ?: return null
            if (json.optString("type") != "media") return null
            val items = mutableListOf<Item>()
            val array = json.optJSONArray("items")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i) ?: continue
                    val url = o.optString("url")
                    if (!url.startsWith("https://") && !url.startsWith("http://")) continue
                    val kind =
                        when (o.optString("kind")) {
                            "hls" -> Kind.HLS
                            "dash" -> Kind.DASH
                            "file" -> Kind.FILE
                            else -> continue
                        }
                    items.add(
                        Item(
                            url = url,
                            kind = kind,
                            mimeType = o.optString("mime"),
                            size = o.optLong("size", -1),
                            inFrame = o.optBoolean("inFrame"),
                        )
                    )
                }
            }
            byTab[tabId] = Found(
                pageUrl = json.optString("page"),
                title = json.optString("title"),
                items = items,
            )
            return null
        }
    }

    private fun stripFragment(url: String) = url.substringBefore('#')

    private fun sameOrigin(a: String, b: String): Boolean {
        fun origin(u: String) = u.substringAfter("://", "").substringBefore('/').lowercase()
        return origin(a).isNotEmpty() && origin(a) == origin(b)
    }
}
