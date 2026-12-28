package com.fenyx.jtv.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.fenyx.jtv.R
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.EpgProgram
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.data.shownNo
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.ChannelPlate
import com.fenyx.jtv.ui.components.EndsSoonPill
import com.fenyx.jtv.ui.components.JText
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.JtvProgress
import com.fenyx.jtv.ui.components.KeyHint
import com.fenyx.jtv.ui.components.LocalNow
import com.fenyx.jtv.ui.components.formatDay
import com.fenyx.jtv.ui.components.formatTime
import com.fenyx.jtv.ui.components.minutesLeft
import com.fenyx.jtv.ui.components.numberStyle
import com.fenyx.jtv.ui.components.progress
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.MainViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

/*
 * Full-width schedule browser for the TV player (opened on Left while watching):
 * - First Left press: shows ONLY the channel column + 2-hour horizontal EPG schedule.
 *   Each visible row shows channel number/logo/name + horizontal programme-name blocks.
 *   The focused row expands inline into a second row showing the selected programme's poster image,
 *   title, time range, progress bar and description.
 * - Left/Right inside the schedule steps between programmes (future -> back toward current).
 *   Pressing Left while already on the current programme moves focus to the Channel column.
 * - Pressing Left again from the Channel column slides in the Categories column on the left.
 *   Right / OK / Back collapses Categories back to the Channels + Schedule view.
 */

// ───────────────────────── Pure logic (unit tested) ─────────────────────────

internal enum class BrowseCol { Categories, Channels, Schedule }
internal enum class PanelKey { Left, Right, Ok }

internal const val SCHEDULE_HALF_HOUR_MS = 30 * 60 * 1000L
internal const val SCHEDULE_WINDOW_MS = 2 * 60 * 60 * 1000L
internal const val SCHEDULE_MAX_AHEAD_MS = 7 * 24 * 60 * 60 * 1000L

/**
 * Which column holds focus after [key]:
 * - Schedule + Left -> stays in Schedule when [canStepLeftInSchedule] is true (moves to an earlier
 *   programme back toward now), otherwise goes to Channels.
 * - Channels + Left -> Categories (reveals the categories drawer); Right -> Schedule.
 * - Categories + Right / Ok -> Channels (collapses the categories drawer).
 */
internal fun panelColumnAfter(
    col: BrowseCol,
    key: PanelKey,
    canStepLeftInSchedule: Boolean = false,
): BrowseCol = when (col) {
    BrowseCol.Schedule -> if (key == PanelKey.Left && !canStepLeftInSchedule) BrowseCol.Channels else col
    BrowseCol.Channels -> when (key) {
        PanelKey.Left -> BrowseCol.Categories
        PanelKey.Right -> BrowseCol.Schedule
        PanelKey.Ok -> col
    }
    BrowseCol.Categories -> if (key == PanelKey.Right || key == PanelKey.Ok) BrowseCol.Channels else col
}

/** Rounds [nowMs] down to the start of the current half-hour (e.g. 19:19 -> 19:00). */
internal fun scheduleWindowStart(nowMs: Long): Long =
    Math.floorDiv(nowMs, SCHEDULE_HALF_HOUR_MS) * SCHEDULE_HALF_HOUR_MS

/** A single horizontal block inside the schedule window; [program] is null for gaps / missing EPG. */
@Immutable
internal data class ScheduleSlot(
    val program: EpgProgram?,
    val startMs: Long,
    val stopMs: Long,
) {
    val durationMs: Long get() = (stopMs - startMs).coerceAtLeast(1L)
}

/**
 * Clips [programs] into non-overlapping blocks covering `[viewStart, viewEnd]`, filling any gaps
 * (or an empty schedule) with `ScheduleSlot(null, gapStart, gapEnd)`.
 */
internal fun buildScheduleSlots(
    programs: List<EpgProgram>,
    viewStart: Long,
    viewEnd: Long,
): List<ScheduleSlot> {
    if (viewEnd <= viewStart) return emptyList()
    val relevant = programs
        .filter { it.stopMs > viewStart && it.startMs < viewEnd }
        .sortedBy { it.startMs }
    if (relevant.isEmpty()) return listOf(ScheduleSlot(null, viewStart, viewEnd))

    val out = ArrayList<ScheduleSlot>(relevant.size + 2)
    var cursor = viewStart
    for (p in relevant) {
        val s = p.startMs.coerceAtLeast(cursor)
        val e = p.stopMs.coerceAtMost(viewEnd)
        if (e <= s) continue
        if (s > cursor) out.add(ScheduleSlot(null, cursor, s))
        out.add(ScheduleSlot(p, s, e))
        cursor = e
        if (cursor >= viewEnd) break
    }
    if (cursor < viewEnd) out.add(ScheduleSlot(null, cursor, viewEnd))
    return out
}

/** Index of the slot covering [anchorMs], else the first slot starting after it, else 0. */
internal fun currentSlotIndex(slots: List<ScheduleSlot>, anchorMs: Long): Int {
    if (slots.isEmpty()) return 0
    val containing = slots.indexOfFirst { anchorMs >= it.startMs && anchorMs < it.stopMs }
    if (containing >= 0) return containing
    val next = slots.indexOfFirst { it.startMs > anchorMs }
    return if (next >= 0) next else slots.lastIndex
}

/**
 * True when pressing Left inside the schedule should step back to an earlier programme instead of
 * moving focus to the Channel column (i.e. the user is looking past the current programme / window).
 */
internal fun canStepLeftInSchedule(
    slots: List<ScheduleSlot>,
    selectedSlotIdx: Int,
    nowMs: Long,
    viewStart: Long,
    baseViewStart: Long,
): Boolean {
    if (viewStart > baseViewStart) return true
    val liveSlotIdx = slots.indexOfFirst { nowMs >= it.startMs && nowMs < it.stopMs }
    return if (liveSlotIdx >= 0) selectedSlotIdx > liveSlotIdx else selectedSlotIdx > 0
}

/** Shifts [viewStart] in half-hour steps so [targetStartMs] is comfortably visible within `[minStart, maxStart]`. */
internal fun shiftWindowFor(
    viewStart: Long,
    targetStartMs: Long,
    minStart: Long,
    maxStart: Long,
): Long {
    var vs = viewStart
    val endMargin = SCHEDULE_HALF_HOUR_MS
    while (targetStartMs >= vs + SCHEDULE_WINDOW_MS - endMargin && vs < maxStart) {
        vs += SCHEDULE_HALF_HOUR_MS
    }
    while (targetStartMs < vs && vs > minStart) {
        vs -= SCHEDULE_HALF_HOUR_MS
    }
    return vs.coerceIn(minStart, maxStart.coerceAtLeast(minStart))
}

/** Rows to move per key repeat: 1 for a tap, then faster the longer Up/Down is held. */
internal fun holdStep(repeat: Int): Int = when {
    repeat >= 16 -> 4
    repeat >= 6 -> 2
    else -> 1
}

/**
 * The next index moving [dir] (-1 up, +1 down) in a list of [size], [holdStep] rows at a time. Wraps at
 * the ends; a long jump that would overshoot stops on the end first, the next press wraps.
 */
internal fun stepIndex(cur: Int, dir: Int, size: Int, repeat: Int = 0): Int {
    if (size <= 0) return 0
    val last = size - 1
    val c = cur.coerceIn(0, last)
    val t = c + dir * holdStep(repeat)
    return when {
        t in 0..last -> t
        c == 0 && dir < 0 -> last
        c == last && dir > 0 -> 0
        else -> if (dir < 0) 0 else last
    }
}

/**
 * First item to scroll to so [index] is visible, or null when it already is. [firstFull] / [lastFull]
 * are the first and last fully visible items (-1 when nothing is laid out yet). [open] puts the item one
 * row below the top, so the playing channel sits near the top with a little context above it.
 */
internal fun scrollTarget(index: Int, firstFull: Int, lastFull: Int, open: Boolean): Int? = when {
    open || lastFull < firstFull -> (index - 1).coerceAtLeast(0)
    index < firstFull -> index
    index > lastFull -> firstFull + (index - lastFull)
    else -> null
}

// ───────────────────────── Panel ─────────────────────────

@Immutable
private data class CatItem(val id: String, val count: Int)

private class JobSlot {
    var job: Job? = null
}

private class OkState {
    var longFired: Boolean = false
}

private val CatWidth = 176.dp
private val ChannelColWidth = 228.dp
private val NumberWidth = 42.dp
private val ScheduleRowH = 48.dp
private val CatH = 34.dp
private val DetailPosterW = 160.dp
private val DetailPosterH = 90.dp

/** Full-width EPG schedule overlay with an expandable Categories column on the left. */
@Composable
internal fun BrowsePanel(ui: PlayerUi, d: OverlayData, modifier: Modifier = Modifier) {
    val c = Jtv.colors
    val context = LocalContext.current
    val settings = remember(context) { SettingsManager(context) }
    val nowLineEnabled by settings.epgNowLineFlow.collectAsState(initial = false)
    val syncStatusFlow = d.epg.syncStatus()
    val syncStatus = syncStatusFlow?.collectAsState()?.value
    val act by rememberUpdatedState(d.actions)
    val scope = rememberCoroutineScope()
    val playingId = d.playing?.id
    val playingGroup = d.currentGroup ?: MainViewModel.GROUP_ALL
    val now = LocalNow.current
    val baseViewStart = remember(now / SCHEDULE_HALF_HOUR_MS) { scheduleWindowStart(now) }
    val defaultMaxViewStart = baseViewStart + SCHEDULE_MAX_AHEAD_MS - SCHEDULE_WINDOW_MS

    // Categories with their counts, once per open (empty ones are skipped; the browsed one is always kept).
    val cats = remember(d.browseGroups) {
        val current = Snapshot.withoutReadObservation { ui.browseGroup }
        d.browseGroups.mapNotNull { g ->
            val n = d.resolveGroup(g).size
            if (n > 0 || g == current) CatItem(g, n) else null
        }
    }
    val bGroup = ui.browseGroup ?: MainViewModel.GROUP_ALL
    val list = remember(bGroup) { d.resolveGroup(bGroup) }
    val positional = bGroup == MainViewModel.GROUP_FAVORITES

    var col by remember { mutableStateOf(BrowseCol.Schedule) }
    val showCategories = col == BrowseCol.Categories
    var viewStart by remember { mutableLongStateOf(baseViewStart) }
    val viewEnd = viewStart + SCHEDULE_WINDOW_MS
    var anchor by remember { mutableLongStateOf(now) }
    var futureConfirmKey by remember { mutableStateOf<String?>(null) }
    var futureConfirmMsg by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(futureConfirmKey) {
        if (futureConfirmKey != null) {
            delay(3_000)
            futureConfirmKey = null
            futureConfirmMsg = null
        }
    }
    var catIdx by remember { mutableIntStateOf(cats.indexOfFirst { it.id == bGroup }.coerceAtLeast(0)) }
    val stepJob = remember { JobSlot() }
    val okState = remember { OkState() }

    val listState = remember(bGroup) {
        LazyListState(Snapshot.withoutReadObservation { ui.browseIndex }.minus(1).coerceAtLeast(0))
    }
    val catState = remember(cats) {
        LazyListState(Snapshot.withoutReadObservation { cats.indexOfFirst { it.id == ui.browseGroup } }.minus(3).coerceAtLeast(0))
    }
    val scheduleFocus = remember { FocusRequester() }
    val catReq = remember(cats) { HashMap<String, FocusRequester>() }

    // Keep focused channel's full programme list ready for Left/Right navigation in key handler.
    val focusedIdx = ui.browseIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0))
    val focusedChannel = list.getOrNull(focusedIdx)
    val maxViewStart = remember(focusedChannel?.source, baseViewStart, defaultMaxViewStart) {
        val b = focusedChannel?.source?.takeIf { it.isNotEmpty() }?.let { d.epg.boundsFor(it) }
        if (b != null && b.maxStopMs > baseViewStart + SCHEDULE_WINDOW_MS) {
            scheduleWindowStart(b.maxStopMs - SCHEDULE_WINDOW_MS).coerceAtLeast(baseViewStart)
        } else {
            defaultMaxViewStart
        }
    }
    val focusedPrograms = focusedChannel?.let { d.epg.programs(it.id, always = it.id == playingId) }.orEmpty()
    val latestFocusedPrograms by rememberUpdatedState(focusedPrograms)
    val latestList by rememberUpdatedState(list)
    val latestNow by rememberUpdatedState(now)
    val latestBaseStart by rememberUpdatedState(baseViewStart)
    val latestMaxStart by rememberUpdatedState(maxViewStart)

    // Scroll-based EPG loading: fetch any missing 6-hour SQLite slices for visible custom channels.
    LaunchedEffect(listState, bGroup, viewStart) {
        androidx.compose.runtime.snapshotFlow {
            val idx = listState.layoutInfo.visibleItemsInfo.map { it.index }
            val start = idx.firstOrNull() ?: 0
            val end = idx.lastOrNull() ?: -1
            start to end
        }.collect { (firstIdx, lastIdx) ->
            if (lastIdx < firstIdx) return@collect
            val visibleCustom = list.subList(firstIdx.coerceAtLeast(0), (lastIdx + 1).coerceAtMost(list.size))
                .filter { it.source.isNotEmpty() }
            if (visibleCustom.isNotEmpty()) {
                d.epg.loadWindow(
                    visibleCustom,
                    viewStart - 2 * 60 * 60_000L,
                    viewStart + SCHEDULE_WINDOW_MS + 6 * 60 * 60_000L,
                )
            }
        }
    }

    fun commit(g: String) {
        ui.browseGroup = g
        ui.browseIndex = d.resolveGroup(g).indexOfFirst { it.id == playingId }.coerceAtLeast(0)
        viewStart = latestBaseStart
        anchor = latestNow
    }

    /** Scroll [ui.browseIndex] into view so both row 1 and the expanded detail row 2 fit. */
    suspend fun ensureRowVisible(open: Boolean) {
        val currentList = latestList
        if (currentList.isEmpty()) return
        val i = ui.browseIndex.coerceIn(0, currentList.lastIndex)
        val info = listState.layoutInfo
        val full = info.visibleItemsInfo.filter {
            it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset
        }
        val target = scrollTarget(i, full.firstOrNull()?.index ?: -1, full.lastOrNull()?.index ?: -1, open)
        if (target != null) {
            listState.scrollToItem(target)
        } else {
            // If the expanded row is clipped at the bottom edge, nudge down by one item.
            val item = info.visibleItemsInfo.firstOrNull { it.index == i }
            if (item != null && item.offset + item.size > info.viewportEndOffset) {
                listState.scrollToItem((listState.firstVisibleItemIndex + 1).coerceAtMost(currentList.lastIndex))
            }
        }
    }

    fun focusCategories() {
        val g = ui.browseGroup ?: MainViewModel.GROUP_ALL
        col = BrowseCol.Categories
        catIdx = cats.indexOfFirst { it.id == g }.coerceAtLeast(0)
        scope.launch {
            // Wait for AnimatedVisibility to compose the categories column before requesting focus.
            repeat(6) {
                withFrameNanos { }
                if (runCatching { catReq[g]?.requestFocus() ?: false }.getOrDefault(false)) return@launch
            }
        }
    }

    fun closeCategoriesAndFocusChannels() {
        pending?.let { if (it != ui.browseGroup) commit(it) }
        pending = null
        col = BrowseCol.Channels
        scope.launch {
            repeat(4) {
                withFrameNanos { }
                if (runCatching { scheduleFocus.requestFocus(); true }.getOrDefault(false)) return@launch
            }
        }
    }

    fun stepScheduleRight() {
        val programs = latestFocusedPrograms
        val curViewEnd = viewStart + SCHEDULE_WINDOW_MS
        val slots = buildScheduleSlots(programs, viewStart, curViewEnd)
        val selIdx = currentSlotIndex(slots, anchor)
        val progIdx = programs.indexOfFirst { anchor >= it.startMs && anchor < it.stopMs }

        when {
            progIdx >= 0 && progIdx + 1 < programs.size -> {
                val next = programs[progIdx + 1]
                anchor = next.startMs
                viewStart = shiftWindowFor(viewStart, next.startMs, latestBaseStart, latestMaxStart)
            }
            selIdx + 1 < slots.size -> {
                anchor = slots[selIdx + 1].startMs
            }
            viewStart < latestMaxStart -> {
                viewStart = (viewStart + SCHEDULE_HALF_HOUR_MS).coerceAtMost(latestMaxStart)
                anchor = anchor.coerceAtLeast(viewStart)
            }
        }
    }

    fun stepScheduleLeft() {
        val programs = latestFocusedPrograms
        val curNow = latestNow
        val baseStart = latestBaseStart
        val curViewEnd = viewStart + SCHEDULE_WINDOW_MS
        val slots = buildScheduleSlots(programs, viewStart, curViewEnd)
        val selIdx = currentSlotIndex(slots, anchor)

        if (!canStepLeftInSchedule(slots, selIdx, curNow, viewStart, baseStart)) {
            col = BrowseCol.Channels
            return
        }

        val liveProg = programs.firstOrNull { curNow >= it.startMs && curNow < it.stopMs }
        val progIdx = programs.indexOfFirst { anchor >= it.startMs && anchor < it.stopMs }
        when {
            progIdx > 0 && programs[progIdx - 1].stopMs > baseStart -> {
                val prev = programs[progIdx - 1]
                if (liveProg != null && prev.startMs <= liveProg.startMs) {
                    viewStart = baseStart
                    anchor = curNow
                } else {
                    anchor = prev.startMs.coerceAtLeast(baseStart)
                    viewStart = shiftWindowFor(viewStart, anchor, baseStart, latestMaxStart)
                }
            }
            selIdx > 0 -> {
                val prevSlot = slots[selIdx - 1]
                if (curNow >= prevSlot.startMs && curNow < prevSlot.stopMs) {
                    viewStart = baseStart
                    anchor = curNow
                } else {
                    anchor = prevSlot.startMs
                }
            }
            viewStart > baseStart -> {
                viewStart = (viewStart - SCHEDULE_HALF_HOUR_MS).coerceAtLeast(baseStart)
                anchor = if (viewStart == baseStart && curNow >= viewStart && curNow < viewStart + SCHEDULE_WINDOW_MS) {
                    curNow
                } else {
                    anchor.coerceAtMost(viewStart + SCHEDULE_WINDOW_MS - 1L)
                }
            }
            else -> col = BrowseCol.Channels
        }
    }

    fun jumpToNow() {
        viewStart = latestBaseStart
        anchor = latestNow
        futureConfirmKey = null
        futureConfirmMsg = null
    }

    // Reset focus and window on every open.
    LaunchedEffect(ui.browseFocusToken) {
        col = BrowseCol.Schedule
        jumpToNow()
        ensureRowVisible(open = true)
        repeat(4) {
            withFrameNanos { }
            if (runCatching { scheduleFocus.requestFocus(); true }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    // Debounce category preview while moving Up/Down in Categories.
    LaunchedEffect(pending) {
        val g = pending ?: return@LaunchedEffect
        if (g == ui.browseGroup) return@LaunchedEffect
        delay(120)
        commit(g)
    }

    val onCatFocus = remember(cats) {
        { id: String ->
            col = BrowseCol.Categories
            pending = id
            catIdx = cats.indexOfFirst { it.id == id }.coerceAtLeast(0)
        }
    }
    val catClick = rememberUpdatedState { id: String ->
        if (id != ui.browseGroup) commit(id)
        pending = null
        closeCategoriesAndFocusChannels()
    }
    val onCatClick = remember { { id: String -> catClick.value(id) } }

    Column(
        modifier
            .fillMaxSize()
            .background(StrapBg.copy(alpha = 0.90f))
            .padding(horizontal = 24.dp, vertical = 18.dp),
    ) {
        // ── Body: optional Categories drawer + Channels/Schedule grid ──
        Row(Modifier.fillMaxWidth().weight(1f)) {
            AnimatedVisibility(
                visible = showCategories,
                enter = expandHorizontally(expandFrom = Alignment.Start) + fadeIn(),
                exit = shrinkHorizontally(shrinkTowards = Alignment.Start) + fadeOut(),
            ) {
                Row(Modifier.fillMaxHeight()) {
                    Column(Modifier.width(CatWidth).fillMaxHeight()) {
                        Row(
                            Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            JText(
                                groupLabel(bGroup),
                                15.sp,
                                weight = FontWeight.Bold,
                                color = c.tx,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                list.size.toString(),
                                style = textStyle(12.sp).copy(fontFeatureSettings = "tnum"),
                                color = c.t2,
                                maxLines = 1,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        LazyColumn(
                            state = catState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    when (ev.key) {
                                        Key.DirectionUp -> catIdx <= 0
                                        Key.DirectionDown -> catIdx >= cats.lastIndex
                                        Key.DirectionLeft -> true
                                        Key.DirectionRight, Key.Back -> {
                                            closeCategoriesAndFocusChannels()
                                            true
                                        }
                                        else -> false
                                    }
                                },
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(cats, key = { _, it -> it.id }, contentType = { _, _ -> "cat" }) { _, item ->
                                PanelCategoryRow(
                                    item = item,
                                    selected = item.id == bGroup,
                                    playing = item.id == playingGroup,
                                    modifier = Modifier.focusRequester(catReq.getOrPut(item.id) { FocusRequester() }),
                                    onFocused = onCatFocus,
                                    onClick = onCatClick,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                }
            }

            // ── Channels + Schedule column ──
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .focusRequester(scheduleFocus)
                    .focusable()
                    .onPreviewKeyEvent { ev ->
                        when (ev.key) {
                            Key.DirectionUp, Key.DirectionDown -> {
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                                futureConfirmKey = null
                                futureConfirmMsg = null
                                if (list.isNotEmpty()) {
                                    ui.browseIndex = stepIndex(
                                        ui.browseIndex,
                                        if (ev.key == Key.DirectionUp) -1 else 1,
                                        list.size,
                                        ev.nativeKeyEvent.repeatCount,
                                    )
                                    stepJob.job?.cancel()
                                    stepJob.job = scope.launch { ensureRowVisible(open = false) }
                                }
                                true
                            }
                            Key.DirectionLeft -> {
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                                futureConfirmKey = null
                                futureConfirmMsg = null
                                when (col) {
                                    BrowseCol.Schedule -> stepScheduleLeft()
                                    BrowseCol.Channels -> focusCategories()
                                    BrowseCol.Categories -> Unit
                                }
                                true
                            }
                            Key.DirectionRight -> {
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                                futureConfirmKey = null
                                futureConfirmMsg = null
                                when (col) {
                                    BrowseCol.Schedule -> stepScheduleRight()
                                    BrowseCol.Channels -> {
                                        col = BrowseCol.Schedule
                                        if (anchor < viewStart || anchor >= viewEnd) anchor = now.coerceIn(viewStart, viewEnd - 1L)
                                    }
                                    BrowseCol.Categories -> closeCategoriesAndFocusChannels()
                                }
                                true
                            }
                            Key.MediaRewind, Key.MoveHome -> {
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                                if (col == BrowseCol.Schedule) jumpToNow()
                                true
                            }
                            Key.DirectionCenter, Key.Enter -> {
                                if (col == BrowseCol.Categories) return@onPreviewKeyEvent false
                                when (ev.type) {
                                    KeyEventType.KeyDown -> {
                                        if (ev.nativeKeyEvent.repeatCount == 0) {
                                            okState.longFired = false
                                        } else if (!okState.longFired && (ev.nativeKeyEvent.isLongPress || ev.nativeKeyEvent.repeatCount >= 4)) {
                                            okState.longFired = true
                                            ui.overlay = PlayerOverlay.Menu
                                        }
                                        true
                                    }
                                    KeyEventType.KeyUp -> {
                                        if (!okState.longFired && list.isNotEmpty()) {
                                            val idx = ui.browseIndex.coerceIn(0, list.lastIndex)
                                            val ch = list[idx]
                                            val curNow = latestNow
                                            val curSlots = buildScheduleSlots(latestFocusedPrograms, viewStart, viewStart + SCHEDULE_WINDOW_MS)
                                            val selProg = curSlots.getOrNull(currentSlotIndex(curSlots, anchor))?.program
                                            if (col == BrowseCol.Schedule && selProg != null && selProg.startMs > curNow) {
                                                val key = "${ch.id}:${selProg.startMs}"
                                                if (futureConfirmKey == key) {
                                                    futureConfirmKey = null
                                                    futureConfirmMsg = null
                                                    act.tune(bGroup, idx)
                                                } else {
                                                    futureConfirmKey = key
                                                    futureConfirmMsg = context.getString(R.string.player_future_confirm, formatTime(selProg.startMs))
                                                }
                                            } else {
                                                futureConfirmKey = null
                                                futureConfirmMsg = null
                                                act.tune(bGroup, idx)
                                            }
                                        }
                                        true
                                    }
                                    else -> false
                                }
                            }
                            else -> false
                        }
                    },
            ) {
                val chanW = if (showCategories) 196.dp else ChannelColWidth
                val timelineW = (maxWidth - chanW).coerceAtLeast(180.dp)
                val nowFraction = ((now - viewStart).toFloat() / SCHEDULE_WINDOW_MS.toFloat()).coerceIn(0f, 1f)
                val showNowLine = nowLineEnabled && now >= viewStart && now <= viewEnd

                Column(Modifier.fillMaxSize()) {
                    // ── Header: Date/time + active category label + Time ruler ──
                    Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.width(chanW).padding(start = 6.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${formatDay(now)}, ${formatTime(now)}",
                                style = textStyle(13.sp, FontWeight.SemiBold).copy(fontFeatureSettings = "tnum"),
                                color = c.tx,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (viewStart > baseViewStart) {
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(c.acc)
                                        .clickable { jumpToNow() }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.player_schedule_now),
                                        style = textStyle(11.sp, FontWeight.Bold),
                                        color = c.accTx,
                                        maxLines = 1,
                                    )
                                }
                            } else if (!showCategories) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    groupLabel(bGroup),
                                    style = textStyle(12.sp),
                                    color = c.t2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        ScheduleTimeRuler(
                            viewStart = viewStart,
                            now = now,
                            modifier = Modifier.width(timelineW).fillMaxHeight(),
                        )
                    }
                    Spacer(Modifier.height(6.dp))

                    // ── Rows with continuous vertical "now" line overlay ──
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            itemsIndexed(list, key = { _, ch -> ch.id }, contentType = { _, _ -> "sched" }) { i, ch ->
                                val isFocusedRow = i == ui.browseIndex
                                val programs = d.epg.programs(ch.id, always = ch.id == playingId).orEmpty()
                                val slots = remember(programs, viewStart, viewEnd) {
                                    buildScheduleSlots(programs, viewStart, viewEnd)
                                }
                                val selSlotIdx = if (isFocusedRow) currentSlotIndex(slots, anchor) else -1
                                val selectedSlot = slots.getOrNull(selSlotIdx)

                                ScheduleChannelRow(
                                    channel = ch,
                                    number = if (positional) i + 1 else ch.shownNo,
                                    playing = ch.id == playingId,
                                    channelColWidth = chanW,
                                    slots = slots,
                                    now = now,
                                    rowFocused = isFocusedRow,
                                    channelCellFocused = isFocusedRow && col == BrowseCol.Channels,
                                    selectedSlotIdx = if (isFocusedRow && col == BrowseCol.Schedule) selSlotIdx else -1,
                                    expandedSlot = if (isFocusedRow) selectedSlot else null,
                                    onChannelClick = {
                                        ui.browseIndex = i
                                        col = BrowseCol.Channels
                                        act.tune(bGroup, i)
                                    },
                                    onSlotClick = { slot ->
                                        ui.browseIndex = i
                                        col = BrowseCol.Schedule
                                        anchor = slot.startMs
                                        if (now >= slot.startMs && now < slot.stopMs) {
                                            act.tune(bGroup, i)
                                        }
                                    },
                                )
                            }
                        }

                        if (showNowLine) {
                            val xOffset: Dp = chanW + timelineW * nowFraction
                            Box(
                                Modifier
                                    .offset(x = xOffset)
                                    .width(1.5.dp)
                                    .fillMaxHeight()
                                    .background(c.acc.copy(alpha = 0.75f)),
                            )
                        }
                    }
                }
            }
        }

        // ── Bottom key hints for the active column ──
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val statusText = when (syncStatus) {
                com.fenyx.jtv.data.EpgSyncStatus.DOWNLOADING -> stringResource(R.string.settings_guide_status_downloading)
                com.fenyx.jtv.data.EpgSyncStatus.EXTRACTING -> stringResource(R.string.settings_guide_status_extracting)
                com.fenyx.jtv.data.EpgSyncStatus.PARSING -> stringResource(R.string.settings_guide_status_parsing)
                com.fenyx.jtv.data.EpgSyncStatus.ERROR -> stringResource(R.string.settings_guide_status_error)
                else -> null
            }
            if (futureConfirmMsg != null) {
                JText(futureConfirmMsg!!, 13.sp, color = c.acc, weight = FontWeight.SemiBold)
            } else {
                PanelHint(col, positional)
            }
            Spacer(Modifier.weight(1f))
            if (statusText != null) {
                Text(
                    statusText,
                    style = textStyle(12.sp, FontWeight.SemiBold),
                    color = if (syncStatus == com.fenyx.jtv.data.EpgSyncStatus.ERROR) c.error else c.acc,
                    maxLines = 1,
                    modifier = Modifier.padding(end = 14.dp),
                )
            }
            if (positional) {
                JText(stringResource(R.string.player_panel_fav_note), 13.sp, color = c.t2)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlayingDot()
                    Spacer(Modifier.width(6.dp))
                    JText(stringResource(R.string.player_playing), 13.sp, color = c.t2)
                }
            }
        }
    }
}

// ───────────────────────── Pieces ─────────────────────────

@Composable
private fun PlayingDot() {
    Box(Modifier.size(7.dp).clip(CircleShape).background(Jtv.colors.acc))
}

@Composable
private fun ScheduleTimeRuler(viewStart: Long, now: Long, modifier: Modifier = Modifier) {
    val c = Jtv.colors
    val ticks = remember(viewStart) {
        List(4) { idx -> viewStart + idx * SCHEDULE_HALF_HOUR_MS }
    }
    Box(modifier.clipToBounds()) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            ticks.forEach { t ->
                Text(
                    formatTime(t),
                    style = textStyle(12.sp, FontWeight.Medium).copy(fontFeatureSettings = "tnum"),
                    color = c.t2,
                    maxLines = 1,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
            }
        }
        val viewEnd = viewStart + SCHEDULE_WINDOW_MS
        if (now in viewStart..viewEnd) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val frac = ((now - viewStart).toFloat() / SCHEDULE_WINDOW_MS.toFloat()).coerceIn(0f, 1f)
                Box(
                    Modifier
                        .offset(x = maxWidth * frac - 3.dp)
                        .align(Alignment.BottomStart)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(c.acc),
                )
            }
        }
    }
}

@Composable
private fun PanelCategoryRow(
    item: CatItem,
    selected: Boolean,
    playing: Boolean,
    modifier: Modifier,
    onFocused: (String) -> Unit,
    onClick: (String) -> Unit,
) {
    val c = Jtv.colors
    JtvClickable(
        onClick = { onClick(item.id) },
        modifier = modifier.fillMaxWidth().height(CatH).onFocusChanged { if (it.hasFocus) onFocused(item.id) },
        container = if (selected) c.s2 else Color.Transparent,
    ) { focused ->
        Row(
            Modifier.padding(horizontal = 10.dp).align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                groupLabel(item.id),
                style = textStyle(15.sp, if (selected || focused) FontWeight.SemiBold else FontWeight.Normal),
                color = if (focused) c.invTx else if (selected) c.tx else c.t2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (playing) {
                PlayingDot()
                Spacer(Modifier.width(6.dp))
            }
            Text(
                item.count.toString(),
                style = textStyle(13.sp).copy(fontFeatureSettings = "tnum"),
                color = if (focused) c.invTx.copy(alpha = 0.7f) else if (selected) c.t2 else c.t3,
                maxLines = 1,
            )
        }
    }
}

/**
 * One channel row in the schedule view:
 * - Row 1: Channel number + logo + name (left) and horizontal programme-name blocks (right).
 * - Row 2 (focused row only): expanded inline details for the selected programme (image, title, time, description).
 */
@Composable
private fun ScheduleChannelRow(
    channel: Channel,
    number: Int,
    playing: Boolean,
    channelColWidth: Dp,
    slots: List<ScheduleSlot>,
    now: Long,
    rowFocused: Boolean,
    channelCellFocused: Boolean,
    selectedSlotIdx: Int,
    expandedSlot: ScheduleSlot?,
    onChannelClick: () -> Unit,
    onSlotClick: (ScheduleSlot) -> Unit,
) {
    val c = Jtv.colors
    val noInfo = stringResource(R.string.player_schedule_no_info)

    Column(Modifier.fillMaxWidth()) {
        // ── Row 1: Channel cell + Programme name blocks ──
        Row(Modifier.fillMaxWidth().height(ScheduleRowH), verticalAlignment = Alignment.CenterVertically) {
            val chBg = when {
                channelCellFocused -> c.tx
                rowFocused -> c.s2.copy(alpha = 0.75f)
                else -> Color.Transparent
            }
            val chFg = if (channelCellFocused) c.invTx else c.tx
            Row(
                modifier = Modifier
                    .width(channelColWidth)
                    .fillMaxHeight()
                    .padding(end = 6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(chBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onChannelClick,
                    )
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (number > 0) number.toString() else "",
                    style = numberStyle(14.sp),
                    color = if (channelCellFocused) chFg else c.t2,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(NumberWidth),
                )
                Spacer(Modifier.width(6.dp))
                ChannelPlate(channel.logoUrl, 34.dp, 24.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    channel.name,
                    style = textStyle(14.sp, if (rowFocused) FontWeight.SemiBold else FontWeight.Medium),
                    color = chFg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (playing) {
                    Spacer(Modifier.width(6.dp))
                    PlayingDot()
                }
            }

            Row(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                slots.forEachIndexed { idx, slot ->
                    val isSelected = idx == selectedSlotIdx
                    val isPast = slot.stopMs <= now
                    val isLive = now >= slot.startMs && now < slot.stopMs
                    val blockBg = when {
                        isSelected -> c.tx
                        isLive -> c.s2.copy(alpha = 0.92f)
                        isPast -> c.s1.copy(alpha = 0.55f)
                        else -> c.s1.copy(alpha = 0.85f)
                    }
                    val blockFg = when {
                        isSelected -> c.invTx
                        isPast -> c.t3
                        else -> c.tx
                    }
                    Box(
                        modifier = Modifier
                            .weight(slot.durationMs.toFloat())
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(8.dp))
                            .background(blockBg)
                            .then(
                                if (isLive && !isSelected) Modifier.border(1.dp, c.acc.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                else Modifier,
                            )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSlotClick(slot) },
                            )
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = slot.program?.title?.takeIf { it.isNotBlank() } ?: noInfo,
                            style = textStyle(14.sp, if (isSelected || isLive) FontWeight.SemiBold else FontWeight.Normal),
                            color = blockFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // ── Row 2: Expanded details of the selected programme (focused row only) ──
        if (expandedSlot != null) {
            ExpandedProgrammeDetail(
                channel = channel,
                slot = expandedSlot,
                now = now,
                leftIndent = channelColWidth,
            )
        }
    }
}

@Composable
private fun ExpandedProgrammeDetail(
    channel: Channel,
    slot: ScheduleSlot,
    now: Long,
    leftIndent: Dp,
) {
    val c = Jtv.colors
    val ctx = LocalContext.current
    val prog = slot.program
    val isLive = prog != null && now >= prog.startMs && now < prog.stopMs
    val desc = prog?.episodeDesc?.takeIf { it.isNotBlank() } ?: prog?.description?.takeIf { it.isNotBlank() }
    val posterUrl = prog?.posterUrl

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = leftIndent, top = 6.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (posterUrl != null) {
            val req = remember(posterUrl) {
                ImageRequest.Builder(ctx)
                    .data(posterUrl)
                    .size(320, 180)
                    .allowRgb565(true)
                    .crossfade(120)
                    .build()
            }
            AsyncImage(
                model = req,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(DetailPosterW)
                    .height(DetailPosterH)
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.s1),
            )
            Spacer(Modifier.width(14.dp))
        }

        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            JText(
                prog?.title?.takeIf { it.isNotBlank() } ?: channelSubtitle(channel),
                20.sp,
                weight = FontWeight.Bold,
                color = c.tx,
            )
            if (prog != null) {
                val timeText = "${scheduleDayLabel(prog.startMs, now)}, ${formatTime(prog.startMs)} – ${formatTime(prog.stopMs)}"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        timeText,
                        style = textStyle(13.sp, FontWeight.SemiBold).copy(fontFeatureSettings = "tnum"),
                        color = c.tx.copy(alpha = 0.9f),
                        maxLines = 1,
                    )
                    if (isLive) {
                        Spacer(Modifier.width(10.dp))
                        JtvProgress(prog.progress(now), Modifier.width(140.dp))
                        Spacer(Modifier.width(10.dp))
                        val left = prog.minutesLeft(now)
                        if (left <= 10) EndsSoonPill(prog.stopMs, fontSize = 12.sp)
                        else JText(pluralStringResource(R.plurals.player_min_left, left, left), 12.sp, color = c.t2)
                    }
                }
                val meta = programMeta(prog, null)
                if (meta.isNotEmpty()) {
                    JText(meta, 12.sp, color = c.t2)
                }
                if (desc != null) {
                    Text(
                        desc,
                        style = textStyle(13.sp),
                        color = c.t2,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                JText(stringResource(R.string.player_no_details), 13.sp, color = c.t2)
            }
        }
    }
}

@Composable
private fun scheduleDayLabel(startMs: Long, nowMs: Long): String {
    val startCal = Calendar.getInstance().apply { timeInMillis = startMs }
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
    val startDay = startCal.get(Calendar.YEAR) * 400 + startCal.get(Calendar.DAY_OF_YEAR)
    val nowDay = nowCal.get(Calendar.YEAR) * 400 + nowCal.get(Calendar.DAY_OF_YEAR)
    return when (startDay - nowDay) {
        0 -> stringResource(R.string.time_today)
        1 -> stringResource(R.string.time_tomorrow)
        -1 -> stringResource(R.string.time_yesterday)
        else -> formatDay(startMs)
    }
}

@Composable
private fun PanelHint(col: BrowseCol, favourites: Boolean) {
    val c = Jtv.colors
    val items: List<Pair<String, String>> = when (col) {
        BrowseCol.Categories -> listOf(
            stringResource(R.string.player_key_up_down) to stringResource(R.string.player_hint_category),
            stringResource(R.string.player_key_ok_right) to stringResource(R.string.player_hint_channels),
            stringResource(R.string.player_key_back) to stringResource(R.string.player_hint_close),
        )
        BrowseCol.Channels -> listOf(
            stringResource(R.string.player_key_left) to stringResource(R.string.player_hint_categories),
            stringResource(R.string.player_key_right) to stringResource(R.string.player_hint_schedule),
            stringResource(R.string.player_key_up_down) to stringResource(R.string.player_hint_channel),
            stringResource(R.string.player_key_ok) to stringResource(R.string.player_hint_watch),
            if (favourites) stringResource(R.string.player_key_hold_ok) to stringResource(R.string.player_hint_menu)
            else stringResource(R.string.player_key_digits) to stringResource(R.string.player_hint_channel_number),
            stringResource(R.string.player_key_back) to stringResource(R.string.player_hint_close),
        )
        BrowseCol.Schedule -> listOf(
            stringResource(R.string.player_key_left_right) to stringResource(R.string.player_hint_programme),
            stringResource(R.string.player_key_up_down) to stringResource(R.string.player_hint_channel),
            stringResource(R.string.player_key_ok) to stringResource(R.string.player_hint_watch),
            if (favourites) stringResource(R.string.player_key_hold_ok) to stringResource(R.string.player_hint_menu)
            else stringResource(R.string.player_key_digits) to stringResource(R.string.player_hint_channel_number),
            stringResource(R.string.player_key_back) to stringResource(R.string.player_hint_close),
        )
    }
    KeyHint(items, keyColor = c.t2, color = c.t3)
}
