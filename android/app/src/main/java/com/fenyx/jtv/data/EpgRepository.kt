package com.fenyx.jtv.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.GZIPInputStream

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Immutable
data class EpgProgram(
    val title: String,
    val description: String,
    val startMs: Long,
    val stopMs: Long,
    val srno: String? = null,
    val showId: String? = null,
    val showtime: String? = null,
    val catchup: Boolean = false,
    // Native-guide extras (null for XMLTV). Kept small: cast is trimmed, the poster is a short path.
    /** Episode synopsis, only when it differs from [description]. */
    val episodeDesc: String? = null,
    /** "Series", "Movie", "Sports", "News"... */
    val category: String? = null,
    /** First genre only, e.g. "Sitcom". */
    val genre: String? = null,
    /** Age rating: "U", "UA" or "A". */
    val rating: String? = null,
    /** Up to four names, roles stripped, joined with ", ". */
    val cast: String? = null,
    val director: String? = null,
    /** Episode number, null when the guide has none. */
    val episodeNum: Int? = null,
    /** Show picture path from Jio's guide ("epgdata/….jpg") or a full XMLTV icon URL; see [posterUrl]. */
    val poster: String? = null,
) {
    /** The show picture (16:9, served at 1920×1080: always load with a small decode size). */
    val posterUrl: String? get() = poster?.takeIf { it.isNotBlank() }?.let {
        if (it.startsWith("http://", true) || it.startsWith("https://", true)) it
        else "https://jiotvimages.cdn.jio.com/dare_images/shows/$it"
    }
}

enum class EpgSyncStatus {
    IDLE, DOWNLOADING, EXTRACTING, PARSING, COMPLETED, ERROR
}

class EpgRepository(private val context: Context) {

    companion object {
        const val PLAYLIST_EPG_PREFIX = "epg_playlist_"
        private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")
        private const val TWELVE_HOURS_MS = 12 * 60 * 60 * 1000L

        internal fun normalizeChannelName(name: String): String =
            name.lowercase(Locale.ROOT).replace(NON_ALNUM, " ").trim()

        /**
         * Parses an XMLTV stream and indexes programmes by each matching [Channel.id] from [channels].
         * Matches `<programme channel="...">` by exact `epgId`, case-insensitive `epgId`, XMLTV
         * `<channel><display-name>` mapped to `channel.name`, or normalized `channel.name`.
         */
        internal fun parsePlaylistXmltv(
            input: java.io.InputStream,
            channels: List<Channel>,
            nowMs: Long = System.currentTimeMillis(),
            dateFormat: SimpleDateFormat = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ENGLISH),
        ): Map<String, List<EpgProgram>> {
            val epgMap = mutableMapOf<String, MutableList<EpgProgram>>()
            val pastCutoff = nowMs - 2 * 60 * 60 * 1000L
            val futureCutoff = nowMs + 12 * 60 * 60 * 1000L
            streamPlaylistXmltv(
                input = input,
                channels = channels,
                minStopMs = pastCutoff,
                maxStartMs = futureCutoff,
                dateFormat = dateFormat,
            ) { chId, startMs, stopMs, title, desc, poster ->
                epgMap.getOrPut(chId) { mutableListOf() }.add(
                    EpgProgram(title, desc, startMs, stopMs, poster = poster),
                )
            }
            epgMap.values.forEach { list -> list.sortBy { it.startMs } }
            return epgMap
        }

        /**
         * Parses an XMLTV `start`/`stop` timestamp ("yyyyMMddHHmmss Z", e.g. "20260711183000 +0530")
         * to epoch millis, returning 0 for a null/blank/malformed value. The [SimpleDateFormat] is
         * passed in (not created here) because it is not thread-safe and the parse loop reuses a single
         * instance — so this stays allocation-free on the hot path while remaining unit-testable.
         */
        /** A trimmed string field, or null when it is missing, blank or JSON null. */
        internal fun jsonText(obj: org.json.JSONObject, key: String): String? {
            if (!obj.has(key) || obj.isNull(key)) return null
            return obj.optString(key, "").trim().takeIf { it.isNotEmpty() && it != "null" }
        }

        /** `showGenre` is an array (["Sitcom"]); a string is accepted too. First entry only. */
        internal fun firstGenre(obj: org.json.JSONObject): String? {
            val arr = obj.optJSONArray("showGenre")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val g = arr.optString(i, "").trim()
                    if (g.isNotEmpty() && g != "null") return g
                }
                return null
            }
            return jsonText(obj, "showGenre")?.trim('[', ']', ' ')?.split(',')?.firstOrNull()
                ?.trim(' ', '\'', '"')?.takeIf { it.isNotEmpty() }
        }

        private val ROLE = Regex("\\([^)]*\\)")

        /** "Name (Role),Name (Role),..." -> "Name, Name, Name, Name" (first four, roles dropped). */
        internal fun shortCast(raw: String?): String? = shortNames(raw?.replace(ROLE, ""), 4)

        internal fun shortNames(raw: String?, max: Int): String? {
            if (raw.isNullOrBlank()) return null
            return raw.split(',').asSequence().map { it.trim() }.filter { it.isNotEmpty() }
                .distinct().take(max).joinToString(", ").takeIf { it.isNotEmpty() }
        }

        internal fun parseXmltvMillis(value: String?, fmt: SimpleDateFormat): Long {
            if (value.isNullOrBlank()) return 0
            return try { fmt.parse(value)?.time ?: 0 } catch (e: Exception) { 0 }
        }

        /**
         * Allocation-free XMLTV timestamp parser for `"yyyyMMddHHmmss +HHMM"` / `"-HHMM"` (falls
         * back to [SimpleDateFormat] only for unusual formats). ~50-100x faster than [SimpleDateFormat]
         * on large 70k+ programme XMLTV files.
         */
        internal fun parseXmltvMillisFast(value: String?, fallback: SimpleDateFormat? = null): Long {
            if (value == null) return 0L
            val len = value.length
            if (len >= 20) {
                fun d(i: Int): Int {
                    val ch = value[i]
                    return if (ch in '0'..'9') ch - '0' else -1
                }
                val y = d(0) * 1000 + d(1) * 100 + d(2) * 10 + d(3)
                val mo = d(4) * 10 + d(5)
                val day = d(6) * 10 + d(7)
                val h = d(8) * 10 + d(9)
                val min = d(10) * 10 + d(11)
                val sec = d(12) * 10 + d(13)
                val signChar = value[15]
                val tzH = d(16) * 10 + d(17)
                val tzM = d(18) * 10 + d(19)
                if (value[14] == ' ' && (signChar == '+' || signChar == '-') &&
                    y >= 1970 && mo in 1..12 && day in 1..31 &&
                    h in 0..23 && min in 0..59 && sec in 0..59 &&
                    tzH in 0..23 && tzM in 0..59 &&
                    d(0) >= 0 && d(4) >= 0 && d(6) >= 0 && d(8) >= 0 &&
                    d(10) >= 0 && d(12) >= 0 && d(16) >= 0 && d(18) >= 0
                ) {
                    val days = daysFromCivil(y, mo, day)
                    val utcSec = days * 86_400L + h * 3_600L + min * 60L + sec
                    val offsetSec = (tzH * 3_600L + tzM * 60L) * (if (signChar == '+') 1L else -1L)
                    return (utcSec - offsetSec) * 1000L
                }
            }
            return parseXmltvMillis(value, fallback ?: SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ENGLISH))
        }

        /** Howard Hinnant's civil-to-days formula (1970-01-01 -> 0). */
        private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
            val y = year.toLong() - if (month <= 2) 1L else 0L
            val era = (if (y >= 0L) y else y - 399L) / 400L
            val yoe = y - era * 400L
            val m = month.toLong()
            val doy = (153L * (m + if (m > 2L) -3L else 9L) + 2L) / 5L + day.toLong() - 1L
            val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
            return era * 146_097L + doe - 719_468L
        }

        /**
         * Streams an XMLTV input, matching `<programme channel="...">` against [channels] (exact
         * `epgId`, case-insensitive `epgId`, `<channel><display-name>`, or normalized channel name),
         * and invokes [onMatch] for every programme overlapping `[minStopMs, maxStartMs]`.
         * Skips parsing timestamps/text for unmatched channels so huge XMLTV files parse quickly.
         */
        internal fun streamPlaylistXmltv(
            input: java.io.InputStream,
            channels: List<Channel>,
            minStopMs: Long = Long.MIN_VALUE,
            maxStartMs: Long = Long.MAX_VALUE,
            dateFormat: SimpleDateFormat = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ENGLISH),
            onMatch: (chId: String, startMs: Long, stopMs: Long, title: String, desc: String, poster: String?) -> Unit,
        ) {
            if (channels.isEmpty()) return
            val exactIds = HashMap<String, MutableList<String>>()
            val lowerIds = HashMap<String, MutableList<String>>()
            val byName = HashMap<String, MutableList<String>>()
            for (ch in channels) {
                val epgId = ch.epgId.trim()
                if (epgId.isNotEmpty()) {
                    exactIds.getOrPut(epgId) { mutableListOf() }.add(ch.id)
                    lowerIds.getOrPut(epgId.lowercase(Locale.ROOT)) { mutableListOf() }.add(ch.id)
                }
                val norm = normalizeChannelName(ch.name)
                if (norm.isNotEmpty()) {
                    byName.getOrPut(norm) { mutableListOf() }.add(ch.id)
                }
            }

            val xmlIdByDisplayName = HashMap<String, MutableSet<String>>()
            val resolvedCache = HashMap<String, List<String>>()

            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = true
            val xpp = factory.newPullParser()
            xpp.setInput(input, null)

            var eventType = xpp.eventType
            var inChannel = false
            var inProgramme = false
            var currentChannelId: String? = null
            var currentTargets: List<String> = emptyList()
            var currentStartMs = 0L
            var currentStopMs = 0L
            var currentTag = ""
            val titleBuf = StringBuilder()
            val descBuf = StringBuilder()
            val displayNameBuf = StringBuilder()
            var currentIcon: String? = null

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val name = xpp.name
                        currentTag = name
                        when (name) {
                            "channel" -> {
                                inChannel = true
                                currentChannelId = xpp.getAttributeValue(null, "id")?.trim()
                            }
                            "display-name" -> if (inChannel) displayNameBuf.setLength(0)
                            "programme" -> {
                                inProgramme = true
                                val xmlId = xpp.getAttributeValue(null, "channel")?.trim()
                                currentChannelId = xmlId
                                val targets = if (xmlId.isNullOrEmpty()) emptyList() else {
                                    resolvedCache.getOrPut(xmlId) {
                                        exactIds[xmlId]
                                            ?: lowerIds[xmlId.lowercase(Locale.ROOT)]
                                            ?: xmlIdByDisplayName[xmlId]?.toList()
                                            ?: byName[normalizeChannelName(xmlId)]
                                            ?: emptyList()
                                    }
                                }
                                currentTargets = targets
                                currentIcon = null
                                if (targets.isNotEmpty()) {
                                    currentStartMs = parseXmltvMillisFast(xpp.getAttributeValue(null, "start"), dateFormat)
                                    currentStopMs = parseXmltvMillisFast(xpp.getAttributeValue(null, "stop"), dateFormat)
                                    if (currentStopMs <= minStopMs || currentStartMs >= maxStartMs || currentStopMs <= currentStartMs) {
                                        currentTargets = emptyList()
                                    } else {
                                        titleBuf.setLength(0)
                                        descBuf.setLength(0)
                                    }
                                }
                            }
                            "title" -> if (inProgramme && currentTargets.isNotEmpty()) titleBuf.setLength(0)
                            "desc" -> if (inProgramme && currentTargets.isNotEmpty()) descBuf.setLength(0)
                            "icon" -> if (inProgramme && currentTargets.isNotEmpty() && currentIcon == null) {
                                currentIcon = xpp.getAttributeValue(null, "src")?.trim()?.takeIf { it.isNotEmpty() }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val text = xpp.text
                        if (!text.isNullOrEmpty()) {
                            when {
                                inProgramme && currentTargets.isNotEmpty() && currentTag == "title" -> titleBuf.append(text)
                                inProgramme && currentTargets.isNotEmpty() && currentTag == "desc" -> descBuf.append(text)
                                inChannel && currentTag == "display-name" -> displayNameBuf.append(text)
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = xpp.name
                        when {
                            name == "display-name" && inChannel -> {
                                val xmlId = currentChannelId
                                val norm = normalizeChannelName(displayNameBuf.toString())
                                if (!xmlId.isNullOrEmpty() && norm.isNotEmpty()) {
                                    byName[norm]?.let { matches ->
                                        xmlIdByDisplayName.getOrPut(xmlId) { LinkedHashSet() }.addAll(matches)
                                    }
                                }
                                displayNameBuf.setLength(0)
                            }
                            name == "channel" -> {
                                inChannel = false
                                currentChannelId = null
                            }
                            name == "programme" -> {
                                if (currentTargets.isNotEmpty()) {
                                    val title = titleBuf.toString().trim()
                                    if (title.isNotEmpty()) {
                                        val desc = descBuf.toString().trim()
                                        for (targetId in currentTargets) {
                                            onMatch(targetId, currentStartMs, currentStopMs, title, desc, currentIcon)
                                        }
                                    }
                                }
                                inProgramme = false
                                currentChannelId = null
                                currentTargets = emptyList()
                                currentIcon = null
                            }
                        }
                        if (name == currentTag) currentTag = ""
                    }
                }
                eventType = xpp.next()
            }
        }

        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val IST_OFFSET_MS = (5 * 60 + 30) * 60 * 1000L

        /** Days since the epoch on the India calendar (Jio's guide days are IST days). */
        internal fun istDay(ms: Long): Long = Math.floorDiv(ms + IST_OFFSET_MS, DAY_MS)

        /**
         * The IST day a one-day guide covers, by its middle programme (the first show often starts
         * before midnight), or null when empty.
         */
        internal fun guideDay(programs: List<EpgProgram>): Long? =
            programs.sortedBy { it.startMs }.getOrNull(programs.size / 2)?.let { istDay(it.startMs) }
    }

    private val TAG = "EpgRepository"
    private val cacheFileName = "epg_cache.xml"
    // NOTE: SimpleDateFormat is NOT thread-safe. getEpgData can run concurrently (auto-fetch when EPG
    // mode is enabled + a manual "Refresh EPG" from Settings), so each parse creates its own formatter
    // instead of sharing one instance, which previously could corrupt parsed times or throw.

    private val _syncStatus = MutableStateFlow(EpgSyncStatus.IDLE)
    val syncStatus: StateFlow<EpgSyncStatus> = _syncStatus

    private fun downloadXmltvToFile(urlStr: String, cacheFile: File): Boolean {
        Log.d(TAG, "Downloading EPG from ${urlStr.substringBefore('?')}") // the query can hold an Xtream login
        _syncStatus.value = EpgSyncStatus.DOWNLOADING
        var connection: HttpURLConnection? = null
        return try {
            var redirectCount = 0
            var currentUrlStr = urlStr

            while (redirectCount < 5) {
                val url = URL(currentUrlStr)
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0")

                val responseCode = conn.responseCode
                if (responseCode == HttpURLConnection.HTTP_MOVED_PERM ||
                    responseCode == HttpURLConnection.HTTP_MOVED_TEMP ||
                    responseCode == 307 || responseCode == 308) {
                    val location = conn.getHeaderField("Location")
                    // Release the intermediate connection before following the redirect, otherwise
                    // each hop leaks a socket (real cost on a low-RAM TV over a chain of shorteners).
                    conn.disconnect()
                    if (location == null) break
                    currentUrlStr = URL(url, location).toString()
                    redirectCount++
                } else {
                    connection = conn
                    break
                }
            }

            if (connection != null && connection.responseCode in 200..299) {
                // Detect gzip by the actual content (magic bytes 0x1f 0x8b) rather than the URL
                // suffix. URL shorteners / redirects (e.g. the default short.gy link) often resolve
                // to a path that doesn't end in ".gz", which previously left the gzip bytes stored
                // raw and made parsing silently fail.
                val buffered = java.io.BufferedInputStream(connection.inputStream)
                buffered.mark(2)
                val b1 = buffered.read()
                val b2 = buffered.read()
                buffered.reset()
                val isGzip = b1 == 0x1f && b2 == 0x8b
                val inputStream: java.io.InputStream = if (isGzip) {
                    _syncStatus.value = EpgSyncStatus.EXTRACTING
                    GZIPInputStream(buffered)
                } else {
                    buffered
                }
                inputStream.use { input -> cacheFile.writeAtomically { input.copyTo(it) } }
                Log.d(TAG, "EPG downloaded and saved (gzip=$isGzip)")
                true
            } else {
                Log.e(TAG, "Failed to download EPG: ${connection?.responseCode}")
                _syncStatus.value = EpgSyncStatus.ERROR
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error downloading EPG", e)
            _syncStatus.value = EpgSyncStatus.ERROR
            false
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Downloads EPG if missing, older than 12 hours, or forceRefresh is true, then parses it.
     * Returns a map of channel_id to a list of EpgProgram.
     */
    suspend fun getEpgData(urlStr: String, forceRefresh: Boolean = false): Map<String, List<EpgProgram>> = withContext(Dispatchers.IO) {
        val cacheDir = context.getExternalFilesDir(null) ?: context.cacheDir
        val cacheFile = File(cacheDir, cacheFileName)

        if (forceRefresh || !cacheFile.exists() || (System.currentTimeMillis() - cacheFile.lastModified() > TWELVE_HOURS_MS)) {
            downloadXmltvToFile(urlStr, cacheFile)
        }

        if (!cacheFile.exists()) {
            if (_syncStatus.value != EpgSyncStatus.ERROR) _syncStatus.value = EpgSyncStatus.IDLE
            return@withContext emptyMap()
        }

        Log.d(TAG, "Parsing EPG data")
        _syncStatus.value = EpgSyncStatus.PARSING
        val epgMap = mutableMapOf<String, MutableList<EpgProgram>>()
        val dateFormat = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ENGLISH)
        try {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = true
            val xpp = factory.newPullParser()
            val fis = FileInputStream(cacheFile)
            xpp.setInput(fis, null)

            var eventType = xpp.eventType
            var currentChannel: String? = null
            var currentStartMs: Long = 0
            var currentStopMs: Long = 0
            var currentTitle = ""
            var currentDesc = ""
            var currentIcon: String? = null
            var currentTag = ""

            val nowMs = System.currentTimeMillis()

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        currentTag = xpp.name
                        if (xpp.name == "programme") {
                            currentChannel = xpp.getAttributeValue(null, "channel")
                            val startStr = xpp.getAttributeValue(null, "start")
                            val stopStr = xpp.getAttributeValue(null, "stop")
                            
                            currentStartMs = parseXmltvMillis(startStr, dateFormat)
                            currentStopMs = parseXmltvMillis(stopStr, dateFormat)
                            currentTitle = ""
                            currentDesc = ""
                            currentIcon = null
                        } else if (xpp.name == "icon" && currentChannel != null && currentIcon == null) {
                            currentIcon = xpp.getAttributeValue(null, "src")?.trim()?.takeIf { it.isNotEmpty() }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val text = xpp.text.trim()
                        if (text.isNotEmpty()) {
                            if (currentTag == "title") {
                                currentTitle = text
                            } else if (currentTag == "desc") {
                                currentDesc = text
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (xpp.name == "programme") {
                            // Only keep programs within a ±window to save memory on low-end devices
                            // Past: ended within last 2 hours. Future: starts within next 12 hours.
                            val pastCutoff = nowMs - 2 * 60 * 60 * 1000L
                            val futureCutoff = nowMs + 12 * 60 * 60 * 1000L
                            val ch = currentChannel
                            if (ch != null && currentStopMs > pastCutoff && currentStartMs < futureCutoff) {
                                val program = EpgProgram(currentTitle, currentDesc, currentStartMs, currentStopMs, poster = currentIcon)
                                epgMap.getOrPut(ch) { mutableListOf() }.add(program)
                            }
                            currentChannel = null
                            currentIcon = null
                            currentTag = ""
                        }
                    }
                }
                eventType = xpp.next()
            }
            fis.close()
            Log.d(TAG, "EPG parsing completed. Channels mapped: ${epgMap.size}")
            
            // Sort programs by start time
            epgMap.values.forEach { list ->
                list.sortBy { it.startMs }
            }
            _syncStatus.value = EpgSyncStatus.COMPLETED
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing EPG", e)
            _syncStatus.value = EpgSyncStatus.ERROR
        }

        return@withContext epgMap
    }

    /**
     * Downloads (if missing, stale, or URL changed) and indexes a custom playlist's **entire** XMLTV
     * guide into [PlaylistEpgStore] (SQLite). On subsequent app launches with a fresh DB, returns
     * immediately without re-downloading or re-parsing. Returns the stored [EpgBounds] (if any).
     */
    suspend fun syncPlaylistEpg(
        playlistId: String,
        urlStr: String,
        channels: List<Channel>,
        forceRefresh: Boolean = false,
    ): EpgBounds? = withContext(Dispatchers.IO) {
        val trimmedUrl = urlStr.trim()
        if (trimmedUrl.isBlank() || channels.isEmpty()) return@withContext null

        val cacheDir = context.getExternalFilesDir(null) ?: context.cacheDir
        val existingMeta = PlaylistEpgStore.meta(cacheDir, playlistId)
        val sameUrl = existingMeta?.first == trimmedUrl
        val freshDb = sameUrl && (System.currentTimeMillis() - existingMeta!!.second <= TWELVE_HOURS_MS)

        if (!forceRefresh && freshDb) {
            _syncStatus.value = EpgSyncStatus.COMPLETED
            return@withContext existingMeta?.third
        }

        val xmlFile = File(cacheDir, "$PLAYLIST_EPG_PREFIX$playlistId.xml")
        val ok = downloadXmltvToFile(trimmedUrl, xmlFile)
        if (!ok) {
            if (!sameUrl) return@withContext null
            // Fall back to existing indexed DB when refresh fails on the same URL.
            return@withContext existingMeta?.third
        }

        Log.d(TAG, "Indexing full EPG data for playlist $playlistId")
        _syncStatus.value = EpgSyncStatus.PARSING
        val startedAt = System.currentTimeMillis()
        return@withContext try {
            var count = 0
            val mappedChannels = HashSet<String>()
            val bounds = PlaylistEpgStore.replace(cacheDir, playlistId, trimmedUrl, startedAt) { emit ->
                java.io.BufferedInputStream(FileInputStream(xmlFile), 64 * 1024).use { bis ->
                    streamPlaylistXmltv(bis, channels) { chId, startMs, stopMs, title, desc, poster ->
                        emit(chId, startMs, stopMs, title, desc, poster)
                        mappedChannels.add(chId)
                        count++
                    }
                }
            }
            // Remove the raw XML and legacy marker once safely indexed in SQLite to save TV storage.
            xmlFile.delete()
            File(cacheDir, "$PLAYLIST_EPG_PREFIX$playlistId.url").delete()
            val elapsedMs = System.currentTimeMillis() - startedAt
            Log.d(TAG, "Playlist $playlistId EPG indexed in ${elapsedMs}ms: ${mappedChannels.size} channels, $count programmes")
            _syncStatus.value = EpgSyncStatus.COMPLETED
            bounds
        } catch (e: Exception) {
            Log.e(TAG, "Error indexing EPG for playlist $playlistId", e)
            _syncStatus.value = EpgSyncStatus.ERROR
            if (sameUrl) existingMeta?.third else null
        }
    }

    /** Fast indexed query against [PlaylistEpgStore] for a time window (for initial load & scrolling). */
    suspend fun queryPlaylistEpgWindow(
        playlistId: String,
        channelIds: Collection<String>?,
        fromMs: Long,
        toMs: Long,
    ): Map<String, List<EpgProgram>> = withContext(Dispatchers.IO) {
        val cacheDir = context.getExternalFilesDir(null) ?: context.cacheDir
        PlaylistEpgStore.query(cacheDir, playlistId, channelIds, fromMs, toMs)
    }

    /**
     * Downloads and parses an XMLTV guide for a single custom playlist, keeping only programmes
     * that match [channels] (by `tvg-id` or display name) and storing them under each [Channel.id].
     */
    suspend fun getPlaylistEpgData(
        playlistId: String,
        urlStr: String,
        channels: List<Channel>,
        forceRefresh: Boolean = false,
    ): Map<String, List<EpgProgram>> = withContext(Dispatchers.IO) {
        val bounds = syncPlaylistEpg(playlistId, urlStr, channels, forceRefresh)
        if (bounds == null && _syncStatus.value == EpgSyncStatus.ERROR) return@withContext emptyMap()
        val now = System.currentTimeMillis()
        queryPlaylistEpgWindow(playlistId, null, now - 6 * 60 * 60 * 1000L, now + 24 * 60 * 60 * 1000L)
    }

    /**
     * Jio's guide for the IST day [offset] days from today, or empty. Jio's CDN sometimes answers with
     * another day: then refetch once past the CDN cache, and after midnight (Jio's own day lags) try its
     * next offset. A guide that still covers the wrong day is dropped, never returned as this one.
     */
    suspend fun getNativeEpgForChannel(channelId: String, offset: Int = 0): List<EpgProgram> {
        val day = istDay(JioClock.nowMs()) + offset
        val first = fetchNativeEpg(channelId, offset, bust = false)
        if (first.isEmpty() || guideDay(first) == day) return first
        val busted = fetchNativeEpg(channelId, offset, bust = true)
        if (guideDay(busted) == day) return busted
        if (guideDay(busted) == day - 1) {
            val next = fetchNativeEpg(channelId, offset + 1, bust = false)
            if (guideDay(next) == day) return next
        }
        Log.w(TAG, "Guide for $channelId offset $offset covers day ${guideDay(busted)}, not $day; dropped")
        return emptyList()
    }

    private suspend fun fetchNativeEpg(channelId: String, offset: Int, bust: Boolean): List<EpgProgram> = withContext(Dispatchers.IO) {
        if (CustomPlaylist.isCustom(channelId)) return@withContext emptyList() // own playlist: Jio has no guide for it
        var connection: HttpURLConnection? = null
        try {
            val buster = if (bust) "&_=${System.currentTimeMillis()}" else ""
            val url = URL("https://jiotvapi.cdn.jio.com/apis/v1.3/getepg/get?offset=$offset&channel_id=$channelId&langId=6$buster")
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.setRequestProperty("User-Agent", "okhttp/4.12.0")
            connection.setRequestProperty("appname", "RJIL_JioTV")
            connection.setRequestProperty("os", "android")
            connection.setRequestProperty("devicetype", "phone")
            if (connection.responseCode in 200..299) {
                val isGzip = "gzip".equals(connection.contentEncoding, ignoreCase = true)
                val rawStream = connection.inputStream
                val stream = if (isGzip && rawStream != null) GZIPInputStream(rawStream) else rawStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                val json = org.json.JSONObject(text)
                val epgArray = json.optJSONArray("epg") ?: return@withContext emptyList()
                val programs = mutableListOf<EpgProgram>()
                // The same category/genre/cast/director repeats on every slot of a channel: share one
                // String instance per distinct value so a day of programmes stays light.
                val pool = HashMap<String, String>()
                fun shared(v: String?): String? = v?.let { pool.getOrPut(it) { it } }
                for (i in 0 until epgArray.length()) {
                    val obj = epgArray.getJSONObject(i)
                    val title = obj.optString("showname", "")
                    val desc = obj.optString("description", "")
                    val startMs = obj.optLong("startEpoch", 0)
                    val stopMs = obj.optLong("endEpoch", 0)
                    val srno = if (obj.has("srno")) obj.optString("srno") else null
                    val showId = if (obj.has("showId")) obj.optString("showId") else null
                    val showtime = if (obj.has("showtime")) obj.optString("showtime") else null
                    val catchup = obj.optBoolean("isCatchupAvailable", false)
                    if (title.isNotEmpty() && startMs > 0 && stopMs > 0) {
                        programs.add(
                            EpgProgram(
                                title, desc, startMs, stopMs, srno, showId, showtime, catchup,
                                episodeDesc = jsonText(obj, "episode_desc")?.takeIf { it != desc.trim() },
                                category = shared(jsonText(obj, "showCategory")),
                                genre = shared(firstGenre(obj)),
                                rating = shared(jsonText(obj, "pcr")),
                                cast = shared(shortCast(jsonText(obj, "starCast"))),
                                director = shared(shortNames(jsonText(obj, "director"), 3)),
                                episodeNum = obj.opt("episode_num")?.toString()?.trim()?.toIntOrNull()?.takeIf { it > 0 },
                                poster = jsonText(obj, "episodePoster") ?: jsonText(obj, "episodeThumbnail"),
                            )
                        )
                    }
                }
                return@withContext programs
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch native EPG for $channelId", e)
        } finally {
            connection?.disconnect()
        }
        return@withContext emptyList()
    }
}
