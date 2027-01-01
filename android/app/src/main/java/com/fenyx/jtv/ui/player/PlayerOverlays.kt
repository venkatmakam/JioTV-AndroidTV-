package com.fenyx.jtv.ui.player

import com.fenyx.jtv.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Color
import com.fenyx.jtv.ui.components.NumberBlock
import com.fenyx.jtv.ui.components.formatAmPm
import com.fenyx.jtv.ui.components.formatDay
import com.fenyx.jtv.ui.components.formatTime
import com.fenyx.jtv.ui.components.formatTimeShort
import com.fenyx.jtv.ui.components.minutesLeft
import com.fenyx.jtv.ui.components.JtvProgress
import com.fenyx.jtv.ui.components.progress
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.tv.material3.Icon
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JText
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.JtvClock
import com.fenyx.jtv.ui.components.KeyHint
import com.fenyx.jtv.ui.components.LocalNow
import com.fenyx.jtv.ui.components.rememberMinuteClock
import com.fenyx.jtv.ui.main.MainViewModel
import kotlinx.coroutines.delay
import kotlin.math.abs

private val fadeInFast = fadeIn(tween(150))
private val fadeOutFast = fadeOut(tween(120))

private val BannerHint = listOf(
    R.string.player_key_up_down to R.string.player_hint_change_channel, R.string.player_key_left to R.string.player_hint_channel_list,
    R.string.player_key_right to R.string.player_hint_options, R.string.player_key_hold_ok to R.string.player_hint_menu,
)
private val ControlsHint = listOf(
    R.string.player_key_left_right to R.string.player_hint_move, R.string.player_key_up_down to R.string.player_hint_row,
    R.string.player_key_ok to R.string.player_hint_select, R.string.player_key_back to R.string.player_hint_hide,
)
private val ControlsPausedHint = listOf(
    R.string.player_key_left_right to R.string.player_hint_rewind_forward, R.string.player_key_hold to R.string.player_hint_faster,
    R.string.player_key_ok to R.string.player_hint_play, R.string.player_key_back to R.string.player_hint_hide,
)
private val BrowseHint = listOf(
    R.string.player_key_left_right to R.string.player_hint_browse, R.string.player_key_ok to R.string.player_hint_watch,
    R.string.player_key_up_down to R.string.player_hint_category, R.string.player_key_digits to R.string.player_hint_channel_number,
    R.string.player_key_back to R.string.player_hint_hide,
)

/** A key-hint list from (key, action) string resources, in the app language. */
@Composable
private fun hints(items: List<Pair<Int, Int>>): List<Pair<String, String>> =
    items.map { (k, a) -> stringResource(k) to stringResource(a) }

/**
 * Hides the banner / touch controls (and the TV controls layer) after [ms] unless something restarts
 * the timer. The controls stay up while [paused], and while a finger is still dragging the seek bar.
 */
@Composable
internal fun BannerAutoHide(ui: PlayerUi, ms: Long, paused: Boolean = false, ts: Timeshift? = null) {
    val ov = ui.overlay
    val token = ui.bannerToken
    LaunchedEffect(ov, token, paused) {
        if (ov == PlayerOverlay.Banner || (ov == PlayerOverlay.Controls && !paused)) {
            delay(ms)
            while (ts?.scrubMs != null) delay(500)
            if (ui.overlay == ov) {
                ui.overlay = PlayerOverlay.None
                ui.pointerChrome = false
            }
        }
    }
}

/** Data the overlays need from the player. Passed as one object so the call sites stay readable. */
internal class OverlayData(
    val playing: Channel?,
    val currentGroup: String?,
    val browseGroups: List<String>,
    val resolveGroup: (String?) -> List<Channel>,
    val findByNumber: (Int) -> Channel?,
    val epg: EpgSource,
    val model: OptionsModel,
    val actions: PlayerActions,
    val timeshift: Timeshift,
    /** A buffering spinner is up (drawn round Play/Pause in the controls). */
    val buffering: Boolean = false,
    /** TV channel browser: true = two-pane panel (default), false = the old tile strip. */
    val browserPanel: Boolean = true,
)

@Composable
private fun neighbours(groups: List<String>, g: String?): Pair<String?, String?> {
    if (groups.size < 2) return null to null
    val i = groups.indexOf(g ?: MainViewModel.GROUP_ALL).coerceAtLeast(0)
    val n = groups.size
    return groupLabel(groups[(i - 1 + n) % n]) to groupLabel(groups[(i + 1) % n])
}

// ───────────────────────── TV ─────────────────────────

@Composable
internal fun TvOverlays(ui: PlayerUi, d: OverlayData) {
    val c = Jtv.colors
    val now = rememberMinuteClock()
    val act by rememberUpdatedState(d.actions)
    CompositionLocalProvider(LocalNow provides now) {
        Box(Modifier.fillMaxSize()) {
            BannerAutoHide(ui, 4_000, paused = d.model.paused, ts = d.timeshift)
            val ov = ui.overlay
            val browsing = ov == PlayerOverlay.Browse
            val panel = browsing && d.browserPanel
            val strip = browsing && !d.browserPanel
            val strapVisible = ov == PlayerOverlay.Banner || browsing
            val bGroup = ui.browseGroup
            val browseList = remember(bGroup, strip) { if (strip) d.resolveGroup(bGroup) else emptyList() }
            val onRailFocus = remember(ui) { { i: Int -> ui.browseIndex = i } }
            val onRailClick = remember(bGroup) { { i: Int -> act.tune(bGroup, i) } }

            // Top-left: category header while browsing, mouse top bar, or compact channel + date/time plate.
            if (strip) {
                val (prev, next) = neighbours(d.browseGroups, bGroup)
                BrowseHeader(
                    groupLabel(bGroup), browseList.size, prev, next,
                    Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 27.dp),
                )
            } else if (ui.pointerChrome && ov == PlayerOverlay.Banner) {
                Column(
                    Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 27.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PointerTopBar(d.playing, onBack = { act.leave() }, onOptions = { ui.openOptions() }, modifier = Modifier)
                    CompactClockPlate(now)
                }
            } else if (ov == PlayerOverlay.Banner) {
                PlayerHeaderPlate(
                    d.playing, now,
                    Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 27.dp),
                )
            }

            // Top-right: number entry (clock now sits below the channel name on the top-left).
            val digits = ui.number
            val miss = ui.numberMiss
            if (digits.isNotEmpty() || miss != null) {
                val match = remember(digits) { digits.toIntOrNull()?.let(d.findByNumber) }
                NumberEntry(digits, match, miss, Modifier.align(Alignment.TopEnd).padding(end = 48.dp, top = 27.dp))
            }

            AnimatedVisibility(
                visible = panel, enter = fadeInFast, exit = fadeOutFast,
                modifier = Modifier.align(Alignment.CenterStart),
            ) { BrowsePanel(ui, d) }

            AnimatedVisibility(
                visible = ov == PlayerOverlay.Banner || strip, enter = fadeInFast, exit = fadeOutFast,
                modifier = Modifier.align(Alignment.BottomStart),
            ) {
                Column(Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 27.dp)) {
                    if (strip && browseList.isNotEmpty()) {
                        ChannelRail(
                            channels = browseList,
                            playingId = d.playing?.id,
                            focusIndex = ui.browseIndex.coerceIn(0, browseList.size - 1),
                            focusToken = ui.browseFocusToken,
                            takeFocus = true,
                            sizes = TvTiles,
                            onFocused = onRailFocus,
                            onClick = onRailClick,
                            positional = ui.browseGroup == MainViewModel.GROUP_FAVORITES,
                            wrap = true,
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    val strapCh = if (browsing) browseList.getOrNull(ui.browseIndex) ?: d.playing else d.playing
                    if (strapCh != null) {
                        val isPlaying = strapCh.id == d.playing?.id
                        val nums = when {
                            !browsing -> LocalFavNumbers.current
                            ui.browseGroup == MainViewModel.GROUP_FAVORITES -> positions(browseList)
                            else -> emptyMap()
                        }
                        CompositionLocalProvider(LocalFavNumbers provides nums) {
                            EpgStrap(strapCh, d.epg, TvStrap, playing = isPlaying, timeshift = if (isPlaying) d.timeshift else null)
                        }
                    }
                    BottomHint(hints(if (browsing) BrowseHint else BannerHint))
                }
            }

            AnimatedVisibility(visible = ov == PlayerOverlay.Controls, enter = fadeInFast, exit = fadeOutFast) {
                TvControls(ui, d)
            }

            OptionsAndMenu(ui, d, touch = false, panelWidth = 420.dp, edge = 48.dp)
        }
    }
}

/** Crisp replay clock icon for Catch-up shortcut chip. */
private val CatchupClockIcon: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder(
        name = "CatchupClock",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        val fill = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.White)
        // Simple rewind / replay triangles (crisp at small sizes, no extended icons dependency).
        fun tri(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            addPath(
                pathData = listOf(
                    androidx.compose.ui.graphics.vector.PathNode.MoveTo(x1, y1),
                    androidx.compose.ui.graphics.vector.PathNode.LineTo(x2, y2),
                    androidx.compose.ui.graphics.vector.PathNode.LineTo(x3, y3),
                    androidx.compose.ui.graphics.vector.PathNode.Close,
                ),
                fill = fill,
            )
        }
        tri(11f, 6f, 3f, 12f, 11f, 18f)
        tri(20f, 6f, 12f, 12f, 20f, 18f)
    }.build()
}

/** Crisp 2×2 grid icon for Multiscreen (no material-icons-extended dependency needed). */
private val MultiscreenGridIcon: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder(
        name = "MultiscreenGrid",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        val fill = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.White)
        fun rect(x: Float, y: Float, w: Float, h: Float) {
            addPath(
                pathData = listOf(
                    androidx.compose.ui.graphics.vector.PathNode.MoveTo(x, y),
                    androidx.compose.ui.graphics.vector.PathNode.HorizontalTo(x + w),
                    androidx.compose.ui.graphics.vector.PathNode.VerticalTo(y + h),
                    androidx.compose.ui.graphics.vector.PathNode.HorizontalTo(x),
                    androidx.compose.ui.graphics.vector.PathNode.Close,
                ),
                fill = fill,
            )
        }
        rect(3f, 3f, 8f, 8f)
        rect(13f, 3f, 8f, 8f)
        rect(3f, 13f, 8f, 8f)
        rect(13f, 13f, 8f, 8f)
    }.build()
}

/**
 * TV controls layer (OK on the picture): clean top bar (Back with a mouse, channel title, clock),
 * Previous / Play-Pause / Next, then seek bar, a colorful shortcut icon row directly above the
 * channel/programme info card, and the key hint. Focus starts on Play/Pause (or the bar when
 * opened by seeking). Down moves through Seek bar → Shortcuts; Up moves back up.
 */
@Composable
private fun TvControls(ui: PlayerUi, d: OverlayData) {
    val act by rememberUpdatedState(d.actions)
    val ts = d.timeshift
    val paused = d.model.paused
    val playFr = remember { FocusRequester() }
    val barFr = remember { FocusRequester() }
    val liveFr = remember { FocusRequester() }
    val shortcutFr = remember { FocusRequester() }
    val token = ui.controlsFocusToken
    LaunchedEffect(token) {
        withFrameNanos { }
        runCatching {
            if (ui.controlsFocusTarget == ControlFocus.Bar && ts.seekable) barFr.requestFocus() else playFr.requestFocus()
        }.getOrNull()
    }
    val bump = remember(ui) { { ui.bannerToken++; Unit } }

    val favLabel = stringResource(R.string.player_favourite)
    val scheduleLabel = stringResource(R.string.player_schedule)
    val multiLabel = stringResource(R.string.player_multiscreen)
    val listLabel = stringResource(R.string.player_list_view)
    val optionsLabel = stringResource(R.string.player_options)
    val settingsLabel = stringResource(R.string.common_settings)

    val upFromShortcuts = if (ts.seekable) barFr else if (ts.hasLiveButton) liveFr else playFr
    val downFromCentre = if (ts.seekable) barFr else if (ts.hasLiveButton) liveFr else shortcutFr

    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 48.dp, vertical = 27.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (ui.pointerChrome) {
                OverVideoButton(
                    stringResource(R.string.common_back),
                    { act.leave() },
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    modifier = Modifier.focusProperties { down = playFr },
                )
            }
            PlayerHeaderPlate(d.playing, LocalNow.current)
        }
        CentreControls(
            paused = paused, buffering = d.buffering, actions = act,
            modifier = Modifier.align(Alignment.Center),
            side = 56.dp, main = 72.dp, gap = 48.dp,
            playFocus = playFr,
            downFocus = downFromCentre,
            rightDownFocus = if (ts.hasLiveButton) liveFr else downFromCentre,
            replayTs = if (ts.replay) ts else null,
            onPlayFocus = { f ->
                if (f) ui.focusedControl = ControlFocus.Play
                else if (ui.focusedControl == ControlFocus.Play) ui.focusedControl = ControlFocus.None
            },
        )
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 48.dp)) {
            val epgNow = d.playing?.let { rememberNowNext(d.epg, it.id, always = true)?.now }
            SeekRow(
                ts, act, onInteract = bump,
                barFocus = barFr, liveFocus = liveFr, upFocus = playFr, downFocus = shortcutFr,
                onBarFocus = { f ->
                    if (f) ui.focusedControl = ControlFocus.Bar
                    else if (ui.focusedControl == ControlFocus.Bar) ui.focusedControl = ControlFocus.None
                },
                epgNow = epgNow,
                uniform = true,
            )
            Spacer(Modifier.height(10.dp))
            // Compact icon pills that expand smoothly to show their label when focused.
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val upMod = Modifier.focusProperties { up = upFromShortcuts }
                ShortcutChip(
                    icon = Icons.Filled.Star,
                    label = favLabel,
                    accent = Color(0xFFF59E0B),
                    active = d.model.favourite,
                    onClick = { bump(); act.toggleFavourite() },
                    onFocus = bump,
                    modifier = upMod.focusRequester(shortcutFr),
                )
                ShortcutChip(
                    icon = Icons.Filled.DateRange,
                    label = scheduleLabel,
                    accent = Color(0xFF38BDF8),
                    onClick = { act.openChannelList() },
                    onFocus = bump,
                    modifier = upMod,
                )
                val hasCatchup = d.playing?.let { it.isCatchup || it.catchupSource.isNotBlank() } == true
                if (hasCatchup) {
                    ShortcutChip(
                        icon = CatchupClockIcon,
                        label = stringResource(R.string.player_catchup),
                        accent = Color(0xFFF43F5E),
                        active = LocalReplay.current != null,
                        onClick = { act.openCatchup() },
                        onFocus = bump,
                        modifier = upMod,
                    )
                }
                ShortcutChip(
                    icon = MultiscreenGridIcon,
                    label = multiLabel,
                    accent = Color(0xFFA78BFA),
                    onClick = { act.openMultiScreen() },
                    onFocus = bump,
                    modifier = upMod,
                )
                ShortcutChip(
                    icon = Icons.AutoMirrored.Filled.List,
                    label = listLabel,
                    accent = Color(0xFF34D399),
                    onClick = { act.openHome() },
                    onFocus = bump,
                    modifier = upMod,
                )
                ShortcutChip(
                    icon = Icons.Filled.MoreVert,
                    label = optionsLabel,
                    accent = Color(0xFFFB923C),
                    onClick = { ui.openOptions() },
                    onFocus = bump,
                    modifier = upMod,
                )
                ShortcutChip(
                    icon = Icons.Filled.Settings,
                    label = settingsLabel,
                    accent = Color(0xFF2DD4BF),
                    onClick = { act.openSettings() },
                    onFocus = bump,
                    modifier = Modifier.focusProperties { up = if (ts.hasLiveButton) liveFr else upFromShortcuts },
                )
            }
            d.playing?.let { EpgStrap(it, d.epg, TvStrap, showProgress = false) }
            BottomHint(hints(if (paused && ts.seekable) ControlsPausedHint else ControlsHint))
        }
    }
}

/** Compact top-left plate shared by Banner and TvControls: channel number/name over date · time. */
@Composable
private fun PlayerHeaderPlate(ch: Channel?, now: Long, modifier: Modifier = Modifier) {
    Column(
        modifier
            .widthIn(max = 520.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(StrapBg)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        ch?.let {
            JText(
                listOfNotNull(shownNumber(it).takeIf { n -> n > 0 }?.toString(), it.name).joinToString("  "),
                18.sp, color = Jtv.colors.tx, weight = FontWeight.SemiBold,
            )
        }
        JText(
            "${formatDay(now)} · ${formatTimeShort(now)} ${formatAmPm(now)}",
            13.sp, color = Jtv.colors.t2,
        )
    }
}

/** Compact single-line date · time chip (used under the mouse top bar on Banner). */
@Composable
private fun CompactClockPlate(now: Long, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(StrapBg)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        JText(
            "${formatDay(now)} · ${formatTimeShort(now)} ${formatAmPm(now)}",
            13.sp, color = Jtv.colors.t2,
        )
    }
}

/** Colorful rounded icon pill for the player OK-controls shortcut row. */
@Composable
private fun ShortcutChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit,
    onFocus: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> accent
        active -> accent.copy(alpha = 0.28f)
        else -> StrapBg
    }
    val borderColor = when {
        focused -> Color.White
        active -> accent
        else -> accent.copy(alpha = 0.55f)
    }
    val iconTint = if (focused) Color.Black else accent
    val textColor = if (focused) Color.Black else Color.White.copy(alpha = 0.92f)
    Row(
        modifier = modifier
            .height(44.dp)
            .widthIn(min = 44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(bg)
            .border(if (focused) 2.dp else 1.2.dp, borderColor, RoundedCornerShape(22.dp))
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = if (focused) 16.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        androidx.tv.material3.Icon(
            imageVector = icon,
            contentDescription = label,
            tint = iconTint,
            modifier = Modifier.size(22.dp),
        )
        AnimatedVisibility(
            visible = focused,
            enter = expandHorizontally(tween(140)) + fadeIn(tween(120)),
            exit = shrinkHorizontally(tween(120)) + fadeOut(tween(90)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(8.dp))
                JText(label, 16.sp, weight = FontWeight.SemiBold, color = textColor)
            }
        }
    }
}

/**
 * The key hint under the channel card: small and centred in a 48dp bottom gap, so the card sits the
 * same 48dp from the bottom as from the left and right edges.
 */
@Composable
private fun BottomHint(items: List<Pair<String, String>>) {
    val c = Jtv.colors
    Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.clip(RoundedCornerShape(6.dp)).background(StrapBg).padding(horizontal = 12.dp, vertical = 4.dp)) {
            KeyHint(items, keyColor = c.t2, color = c.t3)
        }
    }
}

@Composable
private fun PointerTopBar(playing: Channel?, onBack: () -> Unit, onOptions: () -> Unit, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OverVideoButton(stringResource(R.string.common_back), onBack, icon = Icons.AutoMirrored.Filled.ArrowBack)
        if (playing != null) {
            Plaque {
                JText(
                    shownNumber(playing).let { if (it > 0) "$it  ${playing.name}" else playing.name },
                    18.sp, weight = FontWeight.SemiBold,
                )
            }
        }
        OverVideoButton(stringResource(R.string.player_options), onOptions)
    }
}

/** An outlined button on a solid dark plate, so it reads over any picture. */
@Composable
internal fun OverVideoButton(
    text: String,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    minHeight: Dp = if (Jtv.isTv) 44.dp else 56.dp,
    modifier: Modifier = Modifier,
) {
    JtvButton(
        text, onClick,
        modifier = modifier.clip(RoundedCornerShape(6.dp)).background(StrapBg),
        icon = icon, minHeight = minHeight, fontSize = if (Jtv.isTv) 16.sp else 17.sp,
    )
}

/**
 * Icon-only control over the video (touch): a solid #141416 plate at 80% alpha, never a scrim.
 * Always carries a contentDescription.
 */
@Composable
internal fun OverVideoIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 26.dp,
) {
    val c = Jtv.colors
    JtvClickable(
        onClick = onClick,
        modifier = modifier.size(size).semantics { contentDescription = description; role = Role.Button },
        shape = CircleShape,
        container = StrapBg,
    ) { focused ->
        Icon(
            icon, contentDescription = null, tint = if (focused) c.invTx else c.tx,
            modifier = Modifier.align(Alignment.Center).size(iconSize),
        )
    }
}

/** Options panel (right) and quick menu (centre), shared by TV and touch. */
@Composable
internal fun OptionsAndMenu(ui: PlayerUi, d: OverlayData, touch: Boolean, panelWidth: Dp, edge: Dp) {
    val c = Jtv.colors
    val ov = ui.overlay
    Box(Modifier.fillMaxSize()) {
        // Touch: an invisible tap-catcher closes the panel/menu (no scrim is drawn).
        if (touch && (ov == PlayerOverlay.Options || ov == PlayerOverlay.Menu || ov == PlayerOverlay.Catchup)) {
            Box(
                Modifier.fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                ) { ui.overlay = PlayerOverlay.None },
            )
        }
        AnimatedVisibility(
            visible = ov == PlayerOverlay.Catchup, enter = fadeInFast, exit = fadeOutFast,
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            CatchupPanel(
                channel = d.playing,
                epg = d.epg,
                savedReplay = d.model.savedReplay,
                actions = d.actions,
                touch = touch,
                onClose = { ui.overlay = PlayerOverlay.None },
                modifier = Modifier.width(panelWidth).fillMaxHeight().background(c.s1.copy(alpha = 0.92f))
                    .padding(start = 24.dp, end = edge, top = 27.dp, bottom = 27.dp),
            )
        }
        AnimatedVisibility(
            visible = ov == PlayerOverlay.Options, enter = fadeInFast, exit = fadeOutFast,
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            OptionsPanel(
                page = ui.optionsPage,
                entry = ui.optionsEntry,
                model = d.model,
                channel = d.playing,
                epg = d.epg,
                actions = d.actions,
                touch = touch,
                onPage = { ui.optionsPage = it },
                onClose = { ui.overlay = PlayerOverlay.None },
                modifier = Modifier.width(panelWidth).fillMaxHeight().background(c.s1.copy(alpha = 0.92f))
                    .padding(start = 24.dp, end = edge, top = 27.dp, bottom = 27.dp),
            )
        }
        AnimatedVisibility(
            visible = ov == PlayerOverlay.Menu, enter = fadeInFast, exit = fadeOutFast,
            modifier = Modifier.align(Alignment.Center),
        ) {
            QuickMenu(
                model = d.model, channel = d.playing, actions = d.actions, touch = touch,
                onOpenPage = { ui.openOptions(it) }, onClose = { ui.overlay = PlayerOverlay.None },
            )
        }
    }
}

// ───────────────────────── Touch, full-screen video (tablet, phone landscape) ─────────────────────────

/** Tap toggles controls, long-press opens the quick menu, horizontal swipe zaps. */
internal fun Modifier.touchVideoGestures(ui: PlayerUi, actions: State<PlayerActions>, tapToggles: Boolean): Modifier = this
    .pointerInput(ui) {
        detectTapGestures(
            onTap = {
                if (!tapToggles) return@detectTapGestures
                when (ui.overlay) {
                    PlayerOverlay.None -> ui.showBanner()
                    else -> ui.overlay = PlayerOverlay.None
                }
            },
            onLongPress = { ui.overlay = PlayerOverlay.Menu },
        )
    }
    .pointerInput(ui) {
        var total = 0f
        val threshold = 80.dp.toPx()
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = { if (abs(total) > threshold) actions.value.zap(if (total < 0) 1 else -1) },
            onHorizontalDrag = { change, dx -> total += dx; change.consume() },
        )
    }

/** Portrait phone video: a downward swipe shrinks the player into the mini player. */
internal fun Modifier.swipeDownToMinimize(actions: State<PlayerActions>): Modifier = this
    .pointerInput(actions) {
        var total = 0f
        val threshold = 72.dp.toPx()
        detectVerticalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = { if (total > threshold && actions.value.canMinimize) actions.value.minimize() },
            onVerticalDrag = { change, dy -> total += dy; change.consume() },
        )
    }

/**
 * Touch, full-screen (phone landscape + tablet), YouTube-style: the picture stays visible. Small round
 * icons at the edges, Previous / Play-Pause / Next in the centre, one slim info line at the bottom.
 * Channel tiles + categories are one tap away behind "Channels" instead of always covering the video.
 */
@Composable
internal fun TouchOverlays(ui: PlayerUi, d: OverlayData, compact: Boolean, exitFullScreen: Boolean = compact) {
    val now = rememberMinuteClock()
    val act by rememberUpdatedState(d.actions)
    val c = Jtv.colors
    val pad = if (compact) 12.dp else 24.dp
    val tiles = if (compact) PhoneLandTiles else TabletTiles
    CompositionLocalProvider(LocalNow provides now) {
        Box(Modifier.fillMaxSize()) {
            BannerAutoHide(ui, 4_000, ts = d.timeshift)
            val paused = d.model.paused
            val bump = remember(ui) { { ui.bannerToken++; Unit } }
            val controls = ui.overlay == PlayerOverlay.Banner || paused
            var showChannels by remember { mutableStateOf(false) }
            LaunchedEffect(controls) { if (!controls) showChannels = false }
            val playingId = d.playing?.id
            LaunchedEffect(showChannels) {
                if (showChannels) {
                    ui.browseGroup = d.currentGroup ?: MainViewModel.GROUP_ALL
                    ui.browseIndex = d.resolveGroup(ui.browseGroup).indexOfFirst { it.id == playingId }.coerceAtLeast(0)
                    ui.browseFocusToken++
                }
            }
            val bGroup = ui.browseGroup
            val list = remember(bGroup, showChannels) { if (showChannels) d.resolveGroup(bGroup) else emptyList() }
            val onRailClick = remember(bGroup) { { i: Int -> act.tune(bGroup, i) } }
            val noFocus = remember { { _: Int -> } }

            AnimatedVisibility(visible = controls, enter = fadeInFast, exit = fadeOutFast) {
                Box(Modifier.fillMaxSize()) {
                    // ── Top: minimise · channel · (channels, settings, exit full screen, clock) ──
                    Row(
                        Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = pad, vertical = pad),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (act.canMinimize) OverVideoIcon(PlayerIcons.ExpandMore, stringResource(R.string.player_minimise), { act.minimize() }, iconSize = 30.dp)
                        else OverVideoIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back), { act.leave() })
                        ControlsTitle(d.playing, 16.sp, 360.dp)
                        Spacer(Modifier.weight(1f))
                        OverVideoIcon(Icons.AutoMirrored.Filled.List, stringResource(if (showChannels) R.string.player_hide_channels else R.string.player_channels), {
                            showChannels = !showChannels; ui.bannerToken++
                        })
                        OverVideoIcon(Icons.Filled.Settings, stringResource(R.string.common_settings), { ui.openOptions() })
                        if (exitFullScreen) OverVideoIcon(PlayerIcons.FullscreenExit, stringResource(R.string.player_exit_full_screen), { act.fullScreen(false) })
                        if (!compact) Plaque { JtvClock(now, size = 18.sp) }
                    }
                    // ── Centre: previous · play/pause · next ──
                    if (!showChannels) CentreControls(
                        paused = paused, buffering = d.buffering, actions = act,
                        modifier = Modifier.align(Alignment.Center),
                        gap = if (compact) 40.dp else 56.dp,
                    )
                    // ── Bottom: seek bar + Live, or the channel rail; then the slim info line ──
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = pad, end = pad, bottom = pad)) {
                        if (showChannels) {
                            CategoryChips(
                                d.browseGroups, bGroup,
                                onPick = { g ->
                                    ui.browseGroup = g
                                    ui.browseIndex = d.resolveGroup(g).indexOfFirst { it.id == playingId }.coerceAtLeast(0)
                                    ui.browseFocusToken++
                                    ui.bannerToken++
                                },
                            )
                            Spacer(Modifier.height(8.dp))
                            if (list.isNotEmpty()) ChannelRail(
                                channels = list, playingId = playingId,
                                focusIndex = ui.browseIndex.coerceIn(0, list.size - 1),
                                focusToken = ui.browseFocusToken, takeFocus = false, sizes = tiles,
                                onFocused = noFocus, onClick = onRailClick,
                                positional = bGroup == MainViewModel.GROUP_FAVORITES,
                            )
                            Spacer(Modifier.height(8.dp))
                        } else {
                            SeekRow(d.timeshift, act, onInteract = bump)
                            Spacer(Modifier.height(4.dp))
                        }
                        // Full width between the same left / right / bottom gaps as the TV card.
                        d.playing?.let { MiniInfoLine(it, d.epg, d.timeshift) }
                    }
                }
            }

            OptionsAndMenu(ui, d, touch = true, panelWidth = if (compact) 340.dp else 400.dp, edge = pad)
        }
    }
}

/** One slim line over the video: logo · show title · time left · thin progress. */
@Composable
private fun MiniInfoLine(ch: Channel, epg: EpgSource, ts: Timeshift?, modifier: Modifier = Modifier) {
    val c = Jtv.colors
    val tv = Jtv.isTv
    val now = LocalNow.current
    val cur = rememberNowNext(epg, ch.id, always = true)?.now
    val replaying = isReplaying(cur)
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(StrapBg)) {
        Row(Modifier.height(if (tv) 56.dp else 48.dp), verticalAlignment = Alignment.CenterVertically) {
            com.fenyx.jtv.ui.components.ChannelPlate(ch.logoUrl, if (tv) 60.dp else 52.dp, if (tv) 40.dp else 34.dp, Modifier.padding(start = 8.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                JText(cur?.title ?: ch.name, if (tv) 18.sp else 16.sp, color = c.tx, weight = FontWeight.SemiBold)
                JText(
                    when {
                        cur != null && replaying -> replayStatus(cur)
                        cur != null -> "${formatTime(cur.startMs)} – ${formatTime(cur.stopMs)} · " + cur.minutesLeft(now).let { pluralStringResource(R.plurals.player_min_left, it, it) }
                        else -> listOfNotNull(com.fenyx.jtv.ui.main.groupLabel(ch.group), com.fenyx.jtv.ui.main.languageLabel(ch.language)).joinToString(" · ")
                    },
                    14.sp, color = c.t2,
                )
            }
            if (ts != null) BehindLiveTag(ts, 14.sp, Modifier.padding(end = 12.dp))
        }
        if (cur != null && !replaying) JtvProgress(cur.progress(now), height = 2.dp, track = Color(0x33FFFFFF))
    }
}

/** Category pills; the selected one is inverted. */
@Composable
internal fun CategoryChips(
    groups: List<String>,
    selected: String?,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    overVideo: Boolean = true,
) {
    val c = Jtv.colors
    val sel = selected ?: MainViewModel.GROUP_ALL
    val start = remember(groups) { groups.indexOf(sel).coerceAtLeast(0) }
    val state = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = (start - 1).coerceAtLeast(0))
    LazyRow(
        state = state, modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        items(groups, key = { it }, contentType = { "chip" }) { g ->
            val isSel = g == sel
            JtvClickable(
                onClick = { onPick(g) },
                modifier = Modifier.height(if (Jtv.isTv) 56.dp else 40.dp),
                shape = RoundedCornerShape(28.dp),
                container = if (isSel) c.inv else if (overVideo) StrapBg else c.s1,
            ) { focused ->
                JText(
                    groupLabel(g), if (Jtv.isTv) 16.sp else 14.sp,
                    color = if (isSel || focused) c.invTx else c.tx,
                    weight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = if (Jtv.isTv) 18.dp else 14.dp),
                )
            }
        }
    }
}
