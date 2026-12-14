/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package io.github.billyke2000s.blockbrowser.zapper

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import java.util.concurrent.ConcurrentHashMap

/**
 * "Remove elements" in the menu: lets the user tap pop-ups, walls and banners that cover a page and hide them.
 *
 * The page side is a small built-in extension (assets/extensions/blockbrowser-zapper). Its content script opens a
 * port to the app when a page loads; [start] sends the tab's port a message that shows the picker toolbar.
 *
 * The same extension does "Dark websites" (dark.js): the setting is sent to each page as its port connects, and to
 * every open page when it changes.
 */
object ElementZapper {
    private const val EXTENSION_ID = "zapper@blockbrowser.billyke2000s.github.io"
    private const val EXTENSION_URL = "resource://android/assets/extensions/blockbrowser-zapper/"
    private const val MESSAGE_ID = "blockbrowserZapper"
    private val logger = Logger("ElementZapper")

    private const val PREFS = "blockbrowser_page_tools"
    private const val KEY_DARK = "dark_websites"

    private val ports = ConcurrentHashMap<String, Port>()
    private var prefs: SharedPreferences? = null
    private val _darkWebsites = MutableStateFlow(false)

    /** Whether "Dark websites" is on. */
    val darkWebsites: StateFlow<Boolean> = _darkWebsites.asStateFlow()

    /** Turns "Dark websites" on or off for every open page and the ones loaded after. */
    fun setDarkWebsites(on: Boolean) {
        _darkWebsites.value = on
        prefs?.edit { putBoolean(KEY_DARK, on) }
        for ((tabId, port) in ports) {
            if (!send(port, darkMessage())) ports.remove(tabId, port)
        }
    }

    private fun darkMessage() = JSONObject().put("type", "dark").put("on", _darkWebsites.value)

    private fun send(port: Port, message: JSONObject): Boolean =
        try {
            port.postMessage(message)
            true
        } catch (_: IllegalStateException) {
            false
        }

    /** Shows the picker on the tab's page. False when the page can't take it (not loaded yet, or not a web page). */
    fun start(tabId: String): Boolean {
        val port = ports[tabId] ?: return false
        if (send(port, JSONObject().put("type", "pick"))) return true
        ports.remove(tabId, port)
        return false
    }

    /** Installs the extension and starts listening to every tab. Call once, with the browser's store. */
    fun install(context: Context, engine: Engine, store: BrowserStore) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also {
            _darkWebsites.value = it.getBoolean(KEY_DARK, false)
        }
        engine.installBuiltInWebExtension(
            id = EXTENSION_ID,
            url = EXTENSION_URL,
            onSuccess = { extension ->
                if (!extension.isAllowedInPrivateBrowsing()) {
                    engine.setAllowedInPrivateBrowsing(
                        extension,
                        true,
                        onError = { e -> logger.warn("Element remover not enabled in private tabs", e) },
                    )
                }
                store.flowScoped(dispatcher = Dispatchers.Main) { flow -> registerHandlers(flow, extension) }
            },
            onError = { e -> logger.error("Could not install the element remover", e) },
        )
    }

    private suspend fun registerHandlers(flow: Flow<BrowserState>, extension: WebExtension) {
        flow.collect { state ->
            val tabs = (state.tabs + state.customTabs).associateBy { it.id }
            ports.keys.retainAll(tabs.keys)
            for (tab in tabs.values) {
                val session = tab.engineState.engineSession ?: continue
                if (!extension.hasContentMessageHandler(session, MESSAGE_ID)) {
                    ports.remove(tab.id)
                    extension.registerContentMessageHandler(session, MESSAGE_ID, Handler(tab.id))
                }
            }
        }
    }

    private class Handler(private val tabId: String) : MessageHandler {
        override fun onPortConnected(port: Port) {
            // Each page load connects again; the newest port is the current page's.
            ports[tabId] = port
            send(port, darkMessage())
        }

        override fun onPortDisconnected(port: Port) {
            ports.remove(tabId, port)
        }

        override fun onMessage(message: Any, source: EngineSession?): Any? = null
    }
}
