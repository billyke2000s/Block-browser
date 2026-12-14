/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package io.github.billyke2000s.blockbrowser.browsing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Full screen" in the menu, as on the old Block Browser: hides the toolbar and the system bars while browsing, until
 * the user taps the floating Exit full screen control, presses Back or picks the menu item again. It stays on across
 * pages and tabs; the browser screen applies it whenever it is showing (BaseBrowserFragment).
 */
object BrowsingFullScreen {
    private val _isOn = MutableStateFlow(false)
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    fun set(on: Boolean) {
        _isOn.value = on
    }

    fun toggle() = set(!_isOn.value)
}
