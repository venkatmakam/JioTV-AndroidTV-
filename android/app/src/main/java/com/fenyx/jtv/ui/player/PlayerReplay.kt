package com.fenyx.jtv.ui.player

import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.data.Catchup
import com.fenyx.jtv.data.CatchupRequest
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.CustomPlaylist
import com.fenyx.jtv.data.EpgProgram
import com.fenyx.jtv.data.JioClock
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JText
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.formatDay
import com.fenyx.jtv.ui.components.formatTime
import com.fenyx.jtv.ui.components.textStyle
import java.util.Calendar
import java.util.TimeZone

// ───────────────────────── Catch-up (replay) in the player ─────────────────────────

/**
 * The programme the player is replaying (Jio catch-up), or null while live. Provided by the player
 * around its overlays, so the strap, the phone page and the mini player show "Replay · …" instead of
 * the live show and its progress.
 */
internal val LocalReplay = compositionLocalOf<CatchupRequest?> { null }

/** [p] is the programme being replayed right now. */
@Composable
internal fun isReplaying(p: EpgProgram?): Boolean {
    val r = LocalReplay.current ?: return false
    return p != null && r.isFor(p)
}

/** "Wed, 1 Oct · 8:00 PM – 9:00 PM". */
internal fun replayWhen(startMs: Long, stopMs: Long): String =
    "${formatDay(startMs)} · ${formatTime(startMs)} – ${formatTime(stopMs)}"

/** "Replay · Wed, 1 Oct · 8:00 PM – 9:00 PM" (under the show title). */
@Composable
internal fun replayStatus(p: EpgProgram): String = stringResource(R.string.player_replay_status, replayWhen(p.startMs, p.stopMs))

/** "Replay · Morning news · Wed, 1 Oct · 8:00 PM" (one line, where the title isn't shown separately). */
@Composable
internal fun replayLine(p: EpgProgram): String =
    stringResource(R.string.player_replay_line, p.title, formatDay(p.startMs), formatTime(p.startMs))

/** The guide entry for a request when the guide doesn't have it (any more). */
internal fun CatchupRequest.asProgram(): EpgProgram =
    EpgProgram(title, "", startMs, stopMs, srno, showId, showtime, catchup = true)

/** Saves a [CatchupRequest] as primitives (player state survives leaving for Settings / rotation). */
internal val CatchupRequestSaver = Saver<CatchupRequest?, Any>(
    save = { r -> ArrayList(catchupToList(r)) },
    restore = { v -> catchupFromList(v as List<*>) },
)

/** The inverse of the saver's list (also used by the phone/tablet player session). */
internal fun catchupToList(r: CatchupRequest?): List<Any?> =
    if (r == null) emptyList() else listOf(r.channelId, r.channelNumber, r.srno, r.showId, r.startMs, r.stopMs, r.showtime, r.title, r.untilMs, r.catchupUrl)

internal fun catchupFromList(l: List<*>): CatchupRequest? {
    if (l.size < 8) return null
    return runCatching {
        CatchupRequest(
            channelId = l[0] as String, channelNumber = l[1] as Int, srno = l[2] as String, showId = l[3] as String,
            startMs = l[4] as Long, stopMs = l[5] as Long, showtime = l[6] as String, title = l[7] as String,
            untilMs = l.getOrNull(8) as? Long ?: 0L,
            catchupUrl = l.getOrNull(9) as? String ?: "",
        )
    }.getOrNull()
}

/**
 * Shown when a replayed programme reaches its end: one sentence and up to two buttons
 * ("Watch next programme" when Jio can replay it, and "Go live"). Same look as the error panel.
 */
@Composable
internal fun ReplayEndPanel(
    finished: String,
    next: EpgProgram?,
    firstFocus: FocusRequester,
    touch: Boolean,
    onNext: () -> Unit,
    onLive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Jtv.colors
    val h = if (touch) 56.dp else 44.dp
    Column(
        modifier.widthIn(max = 640.dp).clip(RoundedCornerShape(8.dp)).background(StrapBg).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.player_replay_ended, finished), style = textStyle(22.sp, FontWeight.SemiBold), color = c.tx,
            textAlign = TextAlign.Center, maxLines = 2,
        )
        if (next != null) {
            Spacer(Modifier.height(6.dp))
            JText(stringResource(R.string.player_replay_next, next.title, formatTime(next.startMs)), 16.sp, color = c.t2, maxLines = 2)
        }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (next != null) {
                JtvButton(stringResource(R.string.player_watch_next), onNext, Modifier.focusRequester(firstFocus), primary = true, minHeight = h, fontSize = 18.sp)
                JtvButton(stringResource(R.string.player_go_live), onLive, minHeight = h, fontSize = 18.sp)
            } else {
                JtvButton(stringResource(R.string.player_go_live), onLive, Modifier.focusRequester(firstFocus), primary = true, minHeight = h, fontSize = 18.sp)
            }
        }
    }
}

/** Remembered catch-up position so the user can resume right where they left off. */
@Immutable
internal data class SavedReplay(
    val channelId: String,
    val group: String?,
    val index: Int,
    val req: CatchupRequest,
    val positionMs: Long,
    /** False after an explicit "Go live", so Previous channel returns to live instead of re-entering replay. */
    val resumeOnPrevious: Boolean = true,
)

/**
 * Confirmation shown when an action would interrupt catch-up replay (zap keys, Previous channel,
 * number entry, or mapped Guide/Search screen exits). Default focus stays safely on "Keep watching".
 */
@Composable
internal fun CatchupConfirmDialog(
    onKeepWatching: () -> Unit,
    onChangeChannel: () -> Unit,
    modifier: Modifier = Modifier,
    messageRes: Int = R.string.player_catchup_leave_message,
    confirmLabelRes: Int = R.string.player_catchup_change_channel,
) {
    val c = Jtv.colors
    val keepFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { keepFocus.requestFocus() }.getOrNull()
    }
    val h = if (Jtv.isTv) 44.dp else 52.dp
    Column(
        modifier
            .widthIn(max = 560.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(StrapBg)
            .border(1.dp, c.line, RoundedCornerShape(10.dp))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.player_catchup_leave_title),
            style = textStyle(22.sp, FontWeight.Bold),
            color = c.tx,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(messageRes),
            style = textStyle(15.sp),
            color = c.t2,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            JtvButton(
                stringResource(R.string.player_catchup_keep_watching),
                onKeepWatching,
                Modifier.focusRequester(keepFocus),
                primary = true,
                minHeight = h,
                fontSize = 16.sp,
            )
            JtvButton(
                stringResource(confirmLabelRes),
                onChangeChannel,
                minHeight = h,
                fontSize = 16.sp,
            )
        }
    }
}

private fun dayBounds(nowMs: Long, offset: Int): Pair<Long, Long> {
    val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, offset)
    }
    val start = cal.timeInMillis
    cal.add(Calendar.DAY_OF_YEAR, 1)
    return start to cal.timeInMillis
}

/**
 * Right-side in-player catch-up panel: day selector (Today .. up to 7 days back), optional Resume
 * / Watch live rows, airing "Watch from start", and past replayable shows (newest first).
 */
@Composable
internal fun CatchupPanel(
    channel: Channel?,
    epg: EpgSource,
    savedReplay: SavedReplay?,
    actions: PlayerActions,
    touch: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Jtv.colors
    val rowH = if (touch) 64.dp else 56.dp
    val now = JioClock.nowMs()
    val currentReplay = LocalReplay.current
    var dayOffset by remember(channel?.id) { mutableIntStateOf(0) }
    val oldestOffset = remember(channel?.id, channel?.catchupSource, channel?.catchupDays) {
        if (channel != null && channel.catchupSource.isNotBlank() && channel.catchupDays > 0) {
            -(channel.catchupDays - 1).coerceIn(0, 6)
        } else Catchup.OLDEST_OFFSET
    }
    val dayOffsets = remember(oldestOffset) { (0 downTo oldestOffset).toList() }
    val (dayStart, dayEnd) = remember(now / 60_000L, dayOffset) { dayBounds(now, dayOffset) }

    val programs = if (channel != null) epg.programs(channel.id, always = true) else null
    LaunchedEffect(channel?.id, dayOffset) {
        if (channel == null) return@LaunchedEffect
        if (CustomPlaylist.isCustom(channel.id)) {
            epg.loadWindow(listOf(channel), dayStart, dayEnd)
        } else if (dayOffset < 0) {
            epg.loadPastDay(channel.id, dayOffset)
        }
    }

    val dayShows = remember(channel, programs, dayStart, dayEnd, now / 60_000L) {
        if (channel == null || programs.isNullOrEmpty()) emptyList()
        else programs
            .filter { p -> p.startMs >= dayStart && p.startMs < dayEnd }
            .filter { p -> Catchup.isReplayable(channel, p, now) || Catchup.startOver(channel, p, now) != null }
            .sortedByDescending { it.startMs }
    }

    val showResume = channel != null && savedReplay != null &&
        savedReplay.channelId == channel.id &&
        (currentReplay == null || currentReplay.startMs != savedReplay.req.startMs || currentReplay.srno != savedReplay.req.srno)
    val showLive = currentReplay != null
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(channel?.id) {
        if (touch) return@LaunchedEffect
        withFrameNanos { }
        runCatching { firstFocus.requestFocus() }.getOrNull()
    }

    Column(modifier) {
        JText(stringResource(R.string.player_catchup), 22.sp, weight = FontWeight.Bold)
        if (channel != null) {
            JText(
                shownNumber(channel).let { if (it > 0) "$it  ${channel.name}" else channel.name },
                16.sp,
                color = c.t2,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.height(14.dp))

        // Day selector chips (Today, Yesterday, older days)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            itemsIndexed(dayOffsets, key = { _, off -> off }) { idx, off ->
                val selected = off == dayOffset
                val (ds, _) = remember(now / 60_000L, off) { dayBounds(now, off) }
                val label = when (off) {
                    0 -> stringResource(R.string.player_catchup_today)
                    -1 -> stringResource(R.string.player_catchup_yesterday)
                    else -> formatDay(ds)
                }
                JtvClickable(
                    onClick = { dayOffset = off },
                    modifier = (if (idx == 0 && !showResume && !showLive) Modifier.focusRequester(firstFocus) else Modifier)
                        .heightIn(min = 36.dp)
                        .border(1.dp, if (selected) c.acc else c.line, RoundedCornerShape(18.dp)),
                    shape = RoundedCornerShape(18.dp),
                    container = if (selected) c.acc.copy(alpha = 0.2f) else Color.Transparent,
                    focusedContainer = c.inv,
                ) { focused ->
                    Text(
                        label,
                        style = textStyle(14.sp, if (selected) FontWeight.SemiBold else FontWeight.Normal),
                        color = when {
                            focused -> c.invTx
                            selected -> c.acc
                            else -> c.tx
                        },
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            if (showResume && savedReplay != null) {
                item(key = "resume") {
                    OptionRow(
                        stringResource(R.string.player_catchup_resume, savedReplay.req.title, formatClock(savedReplay.positionMs)),
                        "",
                        rowH,
                        Modifier.focusRequester(firstFocus),
                    ) {
                        actions.playCatchup(savedReplay.req, savedReplay.positionMs)
                        onClose()
                    }
                }
            }
            if (showLive) {
                item(key = "watch_live") {
                    OptionRow(
                        stringResource(R.string.player_catchup_watch_live),
                        stringResource(R.string.common_live),
                        rowH,
                        if (!showResume) Modifier.focusRequester(firstFocus) else Modifier,
                    ) {
                        actions.goLive()
                        onClose()
                    }
                }
            }

            if (programs == null) {
                item(key = "loading") {
                    Text(
                        stringResource(R.string.player_catchup_loading),
                        style = textStyle(15.sp),
                        color = c.t2,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
            } else if (dayShows.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.player_catchup_empty),
                        style = textStyle(15.sp),
                        color = c.t2,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
            } else {
                items(dayShows, key = { p -> "${p.startMs}_${p.srno.orEmpty()}" }) { p ->
                    val airing = p.startMs <= now && now < p.stopMs
                    val active = currentReplay?.isFor(p) == true
                    val req = if (channel == null) null
                    else if (airing) Catchup.startOver(channel, p, now)
                    else Catchup.request(channel, p, now)
                    val tag = when {
                        active -> stringResource(R.string.player_catchup_playing)
                        airing -> stringResource(R.string.player_catchup_from_start)
                        else -> ""
                    }
                    JtvClickable(
                        onClick = {
                            if (req != null) {
                                actions.playCatchup(req, 0L)
                                onClose()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = rowH),
                        container = if (active) c.acc.copy(alpha = 0.14f) else Color.Transparent,
                    ) { focused ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp).align(Alignment.CenterStart),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    p.title,
                                    style = textStyle(16.sp, FontWeight.SemiBold),
                                    color = if (focused) c.invTx else c.tx,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${formatTime(p.startMs)} – ${formatTime(p.stopMs)}",
                                    style = textStyle(13.sp),
                                    color = if (focused) c.invTx.copy(alpha = 0.8f) else c.t2,
                                    maxLines = 1,
                                )
                            }
                            if (tag.isNotEmpty()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    tag,
                                    style = textStyle(12.sp, FontWeight.SemiBold),
                                    color = if (focused) c.invTx else c.acc,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
            if (touch) {
                item(key = "close") { OptionRow(stringResource(R.string.common_close), "", 52.dp) { onClose() } }
            }
        }
    }
}
