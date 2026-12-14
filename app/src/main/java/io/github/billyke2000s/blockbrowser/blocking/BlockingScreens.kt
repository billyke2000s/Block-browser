/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package io.github.billyke2000s.blockbrowser.blocking

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.compose.content
import androidx.navigation.fragment.NavHostFragment
import mozilla.components.browser.state.selector.findTab
import mozilla.components.compose.base.Switch
import mozilla.components.ui.icons.R as iconsR
import org.mozilla.fenix.NavGraphDirections
import org.mozilla.fenix.R
import org.mozilla.fenix.ext.requireComponents
import org.mozilla.fenix.theme.FirefoxTheme
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Block Browser's own full-screen panels, as on the old Block Browser: Privacy and security (ad blocking everywhere,
 * removing tracking from links, sites with ad blocking off) and Blocking statistics. Shown over whatever screen is
 * open with [show]; Back goes from a sub-screen to Privacy and security, then closes.
 */
class BlockingScreensFragment : DialogFragment() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.BlockBrowserPanelStyle)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val first = Screen.valueOf(requireArguments().getString(ARG_SCREEN, Screen.PRIVACY.name))
        return content {
            FirefoxTheme {
                var screen by rememberSaveable { mutableStateOf(first) }
                val back: () -> Unit = {
                    if (screen != first && screen != Screen.PRIVACY) {
                        screen = Screen.PRIVACY
                    } else {
                        dismiss()
                    }
                }
                BackHandler(onBack = back)
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TopBar(
                            title =
                                stringResource(
                                    when (screen) {
                                        Screen.PRIVACY -> R.string.bb_privacy_title
                                        Screen.STATS -> R.string.bb_stats_title
                                        Screen.EXCEPTIONS -> R.string.bb_exceptions_title
                                    }
                                ),
                            onBack = back,
                        )
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            when (screen) {
                                Screen.PRIVACY -> PrivacyScreen(
                                    onStats = { screen = Screen.STATS },
                                    onExceptions = { screen = Screen.EXCEPTIONS },
                                    onFirefoxProtections = {
                                        navigate(NavGraphDirections.actionGlobalTrackingProtectionFragment())
                                    },
                                    onClearData = {
                                        navigate(NavGraphDirections.actionGlobalDeleteBrowsingDataFragment())
                                    },
                                )

                                Screen.STATS -> StatsScreen(openPages = openPageCounts())
                                Screen.EXCEPTIONS -> ExceptionsScreen()
                            }
                        }
                    }
                }
            }
        }
    }

    /** Title and blocked count of each open tab whose page blocked something, most first. */
    private fun openPageCounts(): List<Pair<String, Long>> {
        val browserState = requireComponents.core.store.state
        return AdBlocker.pages.value.mapNotNull { (tabId, page) ->
            val tab = browserState.findTab(tabId) ?: return@mapNotNull null
            if (page.count <= 0 || page.url.substringBefore('#') != tab.content.url.substringBefore('#')) {
                return@mapNotNull null
            }
            val name = tab.content.title.ifEmpty { android.net.Uri.parse(tab.content.url).host.orEmpty() }
            name to page.count
        }.sortedByDescending { it.second }
    }

    private fun navigate(directions: androidx.navigation.NavDirections) {
        val host = activity?.supportFragmentManager?.findFragmentById(R.id.container) as? NavHostFragment
        dismiss()
        runCatching { host?.navController?.navigate(directions) }
    }

    enum class Screen { PRIVACY, STATS, EXCEPTIONS }

    companion object {
        private const val ARG_SCREEN = "screen"
        private const val TAG = "BlockBrowserScreens"

        /** Opens Privacy and security, or straight to Blocking statistics. */
        fun show(activity: FragmentActivity, screen: Screen = Screen.PRIVACY) {
            val manager = activity.supportFragmentManager
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            BlockingScreensFragment().apply {
                arguments = Bundle().apply { putString(ARG_SCREEN, screen.name) }
            }.show(manager, TAG)
        }
    }
}

private val Accent = Color(0xFF58D9FF)
private val PageColors =
    listOf(Color(0xFF83B9FF), Color(0xFF60D6BB), Color(0xFFFFBC76), Color(0xFFBC9BFF), Color(0xFFFF829E))
private val CardShape = RoundedCornerShape(16.dp)

@Composable
private fun TopBar(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                painter = painterResource(iconsR.drawable.mozac_ic_back_24),
                contentDescription = stringResource(R.string.bb_back),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun Card(
    title: String,
    subtitle: String?,
    icon: Int,
    onClick: (() -> Unit)?,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier =
            Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(CardShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
            if (subtitle != null) {
                Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing?.invoke()
    }
}

@Composable
private fun PrivacyScreen(
    onStats: () -> Unit,
    onExceptions: () -> Unit,
    onFirefoxProtections: () -> Unit,
    onClearData: () -> Unit,
) {
    val number = NumberFormat.getIntegerInstance()
    val enabled by AdBlocker.enabled.collectAsState()
    val strip by AdBlocker.stripTrackingLinks.collectAsState()
    val stats by AdBlocker.stats.collectAsState()
    val exceptions by AdBlocker.allowedSites.collectAsState()
    var showLimits by remember { mutableStateOf(false) }

    Card(
        title = stringResource(R.string.bb_privacy_ad_blocking),
        subtitle =
            if (enabled) {
                stringResource(
                    R.string.bb_privacy_ad_blocking_on,
                    number.format(stats.listSize),
                    number.format(stats.session),
                )
            } else {
                stringResource(R.string.bb_privacy_ad_blocking_off)
            },
        icon = iconsR.drawable.mozac_ic_shield_24,
        onClick = { AdBlocker.setEnabled(!enabled) },
    ) { Switch(checked = enabled, onCheckedChange = { AdBlocker.setEnabled(it) }) }

    Card(
        title = stringResource(R.string.bb_stats_title),
        subtitle = stringResource(R.string.bb_privacy_stats_summary),
        icon = iconsR.drawable.mozac_ic_arrow_trending_24,
        onClick = onStats,
    )

    Card(
        title = stringResource(R.string.bb_privacy_strip_links),
        subtitle = stringResource(R.string.bb_privacy_strip_links_summary),
        icon = iconsR.drawable.mozac_ic_link_24,
        onClick = { AdBlocker.setStripTrackingLinks(!strip) },
    ) { Switch(checked = strip, onCheckedChange = { AdBlocker.setStripTrackingLinks(it) }) }

    Card(
        title = stringResource(R.string.bb_exceptions_title),
        subtitle =
            if (exceptions.isEmpty()) {
                stringResource(R.string.bb_exceptions_none)
            } else {
                stringResource(R.string.bb_exceptions_count, number.format(exceptions.size))
            },
        icon = iconsR.drawable.mozac_ic_globe_24,
        onClick = onExceptions,
    )

    Card(
        title = stringResource(R.string.bb_privacy_firefox_protections),
        subtitle = stringResource(R.string.bb_privacy_firefox_protections_summary),
        icon = iconsR.drawable.mozac_ic_settings_24,
        onClick = onFirefoxProtections,
    )

    Card(
        title = stringResource(R.string.bb_privacy_clear_data),
        subtitle = null,
        icon = iconsR.drawable.mozac_ic_delete_24,
        onClick = onClearData,
    )

    Card(
        title = stringResource(R.string.bb_privacy_limits),
        subtitle = null,
        icon = iconsR.drawable.mozac_ic_information_24,
        onClick = { showLimits = true },
    )

    if (showLimits) {
        AlertDialog(
            onDismissRequest = { showLimits = false },
            confirmButton = { TextButton(onClick = { showLimits = false }) { Text(stringResource(R.string.bb_ok)) } },
            title = { Text(stringResource(R.string.bb_privacy_limits)) },
            text = { Text(stringResource(R.string.bb_privacy_limits_text)) },
        )
    }
}

@Composable
private fun ExceptionsScreen() {
    val sites by AdBlocker.allowedSites.collectAsState()
    Text(
        stringResource(R.string.bb_exceptions_explanation),
        fontSize = 14.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp),
    )
    if (sites.isEmpty()) {
        Text(
            stringResource(R.string.bb_exceptions_none),
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(vertical = 16.dp),
        )
    }
    sites.forEach { site ->
        Card(title = site, subtitle = null, icon = iconsR.drawable.mozac_ic_globe_24, onClick = null) {
            TextButton(onClick = { AdBlocker.removeException(site) }) {
                Text(stringResource(R.string.bb_exceptions_turn_on))
            }
        }
    }
}

@Composable
private fun StatsScreen(openPages: List<Pair<String, Long>>) {
    val number = NumberFormat.getIntegerInstance()
    val stats by AdBlocker.stats.collectAsState()
    var confirmReset by remember { mutableStateOf(false) }

    Text(
        stringResource(R.string.bb_stats_kept_here),
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(12.dp))
    Text(
        stringResource(R.string.bb_stats_total, number.format(stats.total)),
        fontSize = 24.sp,
        color = Accent,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        stringResource(
            R.string.bb_stats_today_session,
            number.format(stats.today),
            number.format(stats.session),
        ),
        fontSize = 14.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Heading(stringResource(R.string.bb_stats_open_pages))
    if (openPages.isEmpty()) {
        Muted(stringResource(R.string.bb_stats_open_pages_none))
    } else {
        Doughnut(openPages.map { it.second })
        Spacer(Modifier.height(12.dp))
        openPages.forEachIndexed { i, (name, count) -> Legend(PageColors[i % PageColors.size], name, number.format(count)) }
    }

    Heading(stringResource(R.string.bb_home_most_blocked))
    if (stats.moreDomains.isEmpty()) {
        Muted(stringResource(R.string.bb_stats_nothing_yet))
    } else {
        stats.moreDomains.forEachIndexed { i, (domain, count) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(
                    "${i + 1}. $domain",
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 15.sp,
                )
                Text(number.format(count), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            }
        }
    }

    Heading(stringResource(R.string.bb_stats_daily))
    if (stats.activeDays.isEmpty()) {
        Muted(stringResource(R.string.bb_stats_nothing_yet))
    } else {
        val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        stats.activeDays.forEach { (day, count) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(day.format(format), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)
                Text(
                    stringResource(R.string.bb_stats_blocked_count, number.format(count)),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                )
            }
        }
    }

    Spacer(Modifier.height(16.dp))
    Muted(stringResource(R.string.bb_stats_note))
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { confirmReset = true }) { Text(stringResource(R.string.bb_stats_reset)) }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            confirmButton = {
                TextButton(onClick = {
                    AdBlocker.resetStatistics()
                    confirmReset = false
                }) { Text(stringResource(R.string.bb_stats_reset)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.bb_cancel)) }
            },
            title = { Text(stringResource(R.string.bb_stats_reset_title)) },
            text = { Text(stringResource(R.string.bb_stats_reset_text)) },
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurface,
        fontSize = 18.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun Muted(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
}

@Composable
private fun Legend(color: Color, label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(color))
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 15.sp,
        )
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
    }
}

@Composable
private fun Doughnut(values: List<Long>) {
    val sum = values.sumOf { it.toDouble() }
    if (sum <= 0) return
    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(160.dp)) {
            val stroke = 24.dp.toPx()
            val inset = stroke / 2
            val diameter = size.minDimension - stroke
            var start = -90f
            values.forEachIndexed { index, count ->
                val sweep = (360 * count / sum).toFloat()
                drawArc(
                    color = PageColors[index % PageColors.size],
                    startAngle = start,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = Size(diameter, diameter),
                    style = Stroke(stroke),
                )
                start += sweep
            }
        }
    }
}
