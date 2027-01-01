package com.fenyx.jtv.data

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * One past (or airing) programme to replay from Jio's catch-up CDN: the channel plus the guide
 * identifiers Jio's geturl needs (stream_type=Catchup). Built from the native guide only; XMLTV
 * programmes have no srno and can't be replayed.
 *
 * Serializable + primitive-only so it can ride on the TV [com.fenyx.jtv.Player] nav key and in the
 * phone/tablet player session's saved state.
 */
@Immutable
@Serializable
data class CatchupRequest(
    /** The logical channel id the guide used (the key into the guide data). */
    val channelId: String,
    /** Jio channel number: the `channel_id` geturl is asked for. */
    val channelNumber: Int,
    val srno: String,
    /** The programme's showId (sent to Jio as `programId`). */
    val showId: String,
    val startMs: Long,
    val stopMs: Long,
    val showtime: String,
    val title: String,
    /**
     * "Watch from the start" of a show that is still on: the end sent to geturl (Jio rejects a
     * future end, so it's "now - 1 min" when the request was made). 0 = a finished show (end = [stopMs]).
     */
    val untilMs: Long = 0L,
    /** Expanded M3U `catchup-source` URL for custom-playlist catch-up, "" for Jio catch-up. */
    val catchupUrl: String = "",
) {
    /** A start-over of the airing show: when the recording ends, the player goes back to live. */
    val isStartOver: Boolean get() = untilMs > 0

    fun toParams(): JioApiClient.CatchupParams = JioApiClient.CatchupParams(
        srno = srno, programId = showId, beginMs = startMs, endMs = if (isStartOver) untilMs else stopMs, showtime = showtime,
    )

    /** True when this request is for [p] (same channel guide entry). */
    fun isFor(p: EpgProgram): Boolean = p.startMs == startMs && (p.srno ?: "") == srno
}

object Catchup {
    /** Jio keeps catch-up for 7 days (the guide's offset=-1..-6 plus today). */
    const val WINDOW_MS = 7L * 24 * 60 * 60 * 1000

    /** Oldest day offset Jio's getepg serves for catch-up. */
    const val OLDEST_OFFSET = -6

    private const val DAY_MS = 24L * 60 * 60 * 1000
    private val UTC_FORMAT_TAG = Regex("""\$?\{utc:([^}]+)\}""")

    /**
     * Expands standard M3U `catchup-source` placeholders (`{utc}`, `{start}`, `{utcend}`, `{end}`,
     * `{lutc}`, `{duration}`, `{offset}`, `{timestamp}`, `$`-prefixed variants, `{Y}/{m}/{d}/{H}/{M}/{S}`,
     * and `{utc:<format>}`) into a playable URL.
     */
    fun expandCatchupUrl(
        template: String,
        startMs: Long,
        endMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val startSec = (startMs / 1000L).coerceAtLeast(0L)
        val endSec = (endMs / 1000L).coerceAtLeast(startSec)
        val nowSec = (nowMs / 1000L).coerceAtLeast(0L)
        val durationSec = (endSec - startSec).coerceAtLeast(60L)
        val offsetSec = (nowSec - startSec).coerceAtLeast(0L)

        var out = template.trim()
        // Custom UTC date-format placeholders like {utc:YYYYMMDDHHMMSS} or {utc:yyyy-MM-dd'T'HH:mm:ss'Z'}.
        out = UTC_FORMAT_TAG.replace(out) { m ->
            val pattern = m.groupValues[1]
                .replace("YYYY", "yyyy")
                .replace("DD", "dd")
            runCatching {
                java.text.SimpleDateFormat(pattern, java.util.Locale.ENGLISH).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }.format(java.util.Date(startMs))
            }.getOrDefault(startSec.toString())
        }

        val utcCal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = startMs
        }
        fun two(n: Int) = if (n < 10) "0$n" else n.toString()

        val replacements = arrayOf(
            "\${start}" to startSec.toString(),
            "\${timestamp}" to startSec.toString(),
            "\${utc}" to startSec.toString(),
            "\${end}" to endSec.toString(),
            "\${utcend}" to endSec.toString(),
            "\${lutc}" to nowSec.toString(),
            "\${duration}" to durationSec.toString(),
            "\${offset}" to offsetSec.toString(),
            "{start}" to startSec.toString(),
            "{timestamp}" to startSec.toString(),
            "{utc}" to startSec.toString(),
            "{end}" to endSec.toString(),
            "{utcend}" to endSec.toString(),
            "{lutc}" to nowSec.toString(),
            "{duration}" to durationSec.toString(),
            "{offset}" to offsetSec.toString(),
            "{Y}" to utcCal.get(java.util.Calendar.YEAR).toString(),
            "{m}" to two(utcCal.get(java.util.Calendar.MONTH) + 1),
            "{d}" to two(utcCal.get(java.util.Calendar.DAY_OF_MONTH)),
            "{H}" to two(utcCal.get(java.util.Calendar.HOUR_OF_DAY)),
            "{M}" to two(utcCal.get(java.util.Calendar.MINUTE)),
            "{S}" to two(utcCal.get(java.util.Calendar.SECOND)),
        )
        for ((k, v) in replacements) {
            if (out.contains(k)) out = out.replace(k, v)
        }
        return out
    }

    /**
     * True when [p] on [ch] can be replayed:
     * - Custom M3U channel with `catchup-source`: started within `catchup-days` (default 7 days).
     * - Jio channel: both channel and programme carry Jio's catch-up flag, has `srno`, started within 7 days.
     */
    fun isReplayable(ch: Channel, p: EpgProgram, now: Long): Boolean {
        if (p.startMs > now || p.stopMs <= p.startMs) return false
        if (ch.catchupSource.isNotBlank()) {
            val days = if (ch.catchupDays > 0) ch.catchupDays else 7
            val windowMs = days.toLong() * DAY_MS
            return now - p.startMs <= windowMs
        }
        return ch.isCatchup && p.catchup && !p.srno.isNullOrBlank() && now - p.startMs <= WINDOW_MS
    }

    /** A finished programme that can't be replayed (shown dimmed, "Not available to replay"). */
    fun isPastNotReplayable(ch: Channel, p: EpgProgram, now: Long): Boolean =
        p.stopMs <= now && !isReplayable(ch, p, now)

    fun request(ch: Channel, p: EpgProgram, now: Long = System.currentTimeMillis()): CatchupRequest? {
        if (!isReplayable(ch, p, now)) return null
        val customUrl = if (ch.catchupSource.isNotBlank()) {
            expandCatchupUrl(ch.catchupSource, p.startMs, p.stopMs, now)
        } else ""
        return CatchupRequest(
            channelId = ch.id,
            channelNumber = ch.channelNumber,
            srno = p.srno.orEmpty(),
            showId = p.showId.orEmpty(),
            startMs = p.startMs,
            stopMs = p.stopMs,
            showtime = p.showtime.orEmpty(),
            title = p.title,
            catchupUrl = customUrl,
        )
    }

    /** Jio needs the show to have run a little before it has a recording to serve. */
    const val START_OVER_MIN_RUN_MS = 2L * 60 * 1000

    /** Jio rejects a geturl end in the future; it serves the recording up to a minute ago. */
    const val START_OVER_LAG_MS = 60_000L

    /**
     * "Watch from the start" for [p] while it is on: a replay from its start up to a minute ago, or
     * null when it can't be replayed or began less than [START_OVER_MIN_RUN_MS] ago.
     */
    fun startOver(ch: Channel, p: EpgProgram, now: Long = JioClock.nowMs()): CatchupRequest? {
        if (now >= p.stopMs || now - p.startMs < START_OVER_MIN_RUN_MS) return null
        val endMs = now - START_OVER_LAG_MS
        val req = request(ch, p, now) ?: return null
        val customUrl = if (ch.catchupSource.isNotBlank()) {
            expandCatchupUrl(ch.catchupSource, p.startMs, endMs, now)
        } else ""
        return req.copy(untilMs = endMs, catchupUrl = customUrl)
    }

    /**
     * [req] on [ch], another language copy of its channel: every copy has the same shows at the same times, under
     * its own ids. [programs] is that copy's guide. Null when the show isn't there or can't be replayed.
     */
    fun onSibling(req: CatchupRequest, ch: Channel, programs: List<EpgProgram>, now: Long = JioClock.nowMs()): CatchupRequest? {
        val p = programs.filter { it.title.equals(req.title, ignoreCase = true) && kotlin.math.abs(it.startMs - req.startMs) <= 2 * 60_000L }
            .minByOrNull { kotlin.math.abs(it.startMs - req.startMs) } ?: return null
        return request(ch, p, now)?.copy(channelId = req.channelId, untilMs = req.untilMs)
    }

    /** [onSibling], asking Jio for the copy's guide of that day. */
    suspend fun onSibling(context: android.content.Context, req: CatchupRequest, ch: Channel): CatchupRequest? {
        if (ch.channelNumber == req.channelNumber) return req
        if (!ch.isCatchup) return null
        val now = JioClock.nowMs()
        val day = dayOffset(req.startMs, now, java.util.TimeZone.getTimeZone("Asia/Kolkata"))
        return onSibling(req, ch, EpgRepository(context).getNativeEpgForChannel(ch.channelNumber.toString(), day), now)
    }

    /** The programme right after [after] in [programs] (sorted by start), or null. */
    fun nextProgramme(programs: List<EpgProgram>, after: CatchupRequest): EpgProgram? =
        programs.firstOrNull { it.startMs >= after.stopMs - 60_000 && it.startMs > after.startMs }

    /**
     * Day offset (as Jio's getepg `offset`) of [t] relative to [now] in the device's time zone:
     * 0 = today, -1 = yesterday… Clamped to Jio's catch-up range.
     */
    fun dayOffset(t: Long, now: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Int {
        fun day(ms: Long): Long = Math.floorDiv(ms + tz.getOffset(ms), 24L * 60 * 60 * 1000)
        return (day(t) - day(now)).toInt().coerceIn(OLDEST_OFFSET, 0)
    }
}
