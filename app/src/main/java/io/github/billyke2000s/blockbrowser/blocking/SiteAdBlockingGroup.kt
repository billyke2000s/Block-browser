/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package io.github.billyke2000s.blockbrowser.blocking

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import mozilla.components.ui.icons.R as iconsR
import org.mozilla.fenix.R
import org.mozilla.fenix.components.menu.compose.Badge
import org.mozilla.fenix.components.menu.compose.MenuGroup
import org.mozilla.fenix.components.menu.compose.MenuItem
import org.mozilla.fenix.components.menu.compose.MenuItemState
import java.text.NumberFormat

/**
 * Block Browser's part of the site information panel (tap the padlock), as on the old Block Browser: how many
 * requests its ad blocker stopped on this page, and the switch that turns ad blocking off or on for the site.
 *
 * @param tabId The tab the panel is for.
 * @param url The page shown in it.
 * @param private Whether the tab is private: a change then lasts until private tabs are closed.
 * @param onChanged Called after the switch is used, to reload the page.
 */
@Composable
internal fun SiteAdBlockingGroup(tabId: String, url: String, private: Boolean, onChanged: () -> Unit) {
    val host = remember(url) { runCatching { Uri.parse(url).host }.getOrNull() }
    if (host.isNullOrEmpty() || !(url.startsWith("http://") || url.startsWith("https://"))) return

    val pages by AdBlocker.pages.collectAsState()
    val enabled by AdBlocker.enabled.collectAsState()
    var on by remember(host, enabled) { mutableStateOf(AdBlocker.isBlockingOn(host, private)) }
    val page = pages[tabId]?.takeIf { it.url.substringBefore('#') == url.substringBefore('#') }
    val count = page?.count ?: 0L
    val number = NumberFormat.getIntegerInstance()

    MenuGroup {
        MenuItem(
            label =
                pluralStringResource(
                    R.plurals.bb_site_blocked,
                    count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    number.format(count),
                ),
            beforeIconPainter = painterResource(iconsR.drawable.mozac_ic_shield_24),
            description = stringResource(R.string.bb_site_blocked_summary),
        )
        val state = if (on) MenuItemState.ACTIVE else MenuItemState.ENABLED
        val badge = stringResource(if (on) R.string.bb_menu_ad_blocking_on else R.string.bb_menu_ad_blocking_off)
        MenuItem(
            label = stringResource(R.string.bb_site_ad_blocking),
            beforeIconPainter = painterResource(iconsR.drawable.mozac_ic_shield_24),
            description =
                stringResource(
                    when {
                        !enabled -> R.string.bb_site_ad_blocking_off_everywhere
                        on -> R.string.bb_site_ad_blocking_on_summary
                        else -> R.string.bb_site_ad_blocking_off_summary
                    }
                ),
            stateDescription = badge,
            state = state,
            onClick = {
                AdBlocker.setBlockingOn(host, !on, private)
                on = AdBlocker.isBlockingOn(host, private)
                onChanged()
            },
        ) {
            Badge(badgeText = badge, state = state)
        }
    }
}
