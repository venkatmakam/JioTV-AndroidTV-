package com.fenyx.jtv.data

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Earliest start and latest stop timestamps (epoch ms) stored in a playlist's SQLite EPG index. */
data class EpgBounds(val minStartMs: Long, val maxStopMs: Long)

/**
 * Per-playlist SQLite index for XMLTV guides (`<cacheDir>/epg_playlist_<id>.db`).
 *
 * Keeps the entire guide on disk (not in RAM), so multi-day / 70k+ programme XMLTV files use only a
 * few MB of memory while startup is instant and scrolling into any hour/day queries in milliseconds.
 */
object PlaylistEpgStore {
    private const val META_URL = "url"
    private const val META_UPDATED_AT = "updated_at"
    private const val META_MIN_START = "min_start"
    private const val META_MAX_STOP = "max_stop"
    private const val SCHEMA_VERSION = "1"
    private const val META_SCHEMA = "schema"

    private val openDbs = ConcurrentHashMap<String, SQLiteDatabase>()

    fun dbFile(cacheDir: File, playlistId: String): File =
        File(cacheDir, "${EpgRepository.PLAYLIST_EPG_PREFIX}$playlistId.db")

    private fun tempDbFile(cacheDir: File, playlistId: String): File =
        File(cacheDir, "${EpgRepository.PLAYLIST_EPG_PREFIX}$playlistId.db.tmp")

    @Synchronized
    fun close(playlistId: String) {
        openDbs.remove(playlistId)?.let { db ->
            try { if (db.isOpen) db.close() } catch (_: Exception) { }
        }
    }

    /** Deletes a playlist's DB and any leftover journal/temp files. */
    @Synchronized
    fun delete(cacheDir: File, playlistId: String) {
        close(playlistId)
        val base = dbFile(cacheDir, playlistId).name
        listOf("", "-journal", "-wal", "-shm", ".tmp", ".tmp-journal", ".tmp-wal", ".tmp-shm").forEach { suffix ->
            File(cacheDir, "$base$suffix").delete()
        }
    }

    @Synchronized
    private fun getReadable(cacheDir: File, playlistId: String): SQLiteDatabase? {
        openDbs[playlistId]?.let { if (it.isOpen) return it else openDbs.remove(playlistId) }
        val file = dbFile(cacheDir, playlistId)
        if (!file.exists()) return null
        return try {
            val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
            openDbs[playlistId] = db
            db
        } catch (_: Exception) {
            null
        }
    }

    private fun readMeta(db: SQLiteDatabase, key: String): String? = try {
        db.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    /** Metadata from the existing index, or null when missing/corrupt/old schema. */
    fun meta(cacheDir: File, playlistId: String): Triple<String, Long, EpgBounds?>? {
        val db = getReadable(cacheDir, playlistId) ?: return null
        if (readMeta(db, META_SCHEMA) != SCHEMA_VERSION) return null
        val url = readMeta(db, META_URL) ?: return null
        val updatedAt = readMeta(db, META_UPDATED_AT)?.toLongOrNull() ?: 0L
        val minStart = readMeta(db, META_MIN_START)?.toLongOrNull()
        val maxStop = readMeta(db, META_MAX_STOP)?.toLongOrNull()
        val bounds = if (minStart != null && maxStop != null && maxStop > minStart) EpgBounds(minStart, maxStop) else null
        return Triple(url, updatedAt, bounds)
    }

    /**
     * Streams programmes into a fresh temp DB inside one transaction, then atomically swaps it into
     * place. Calling [writer]'s lambda inserts one `(channelId, startMs, stopMs, title, desc, poster)` row.
     */
    fun replace(
        cacheDir: File,
        playlistId: String,
        url: String,
        updatedAtMs: Long,
        writer: (emit: (chId: String, startMs: Long, stopMs: Long, title: String, desc: String, poster: String?) -> Unit) -> Unit,
    ): EpgBounds? {
        val tmp = tempDbFile(cacheDir, playlistId)
        listOf("", "-journal", "-wal", "-shm").forEach { File(cacheDir, "${tmp.name}$it").delete() }

        var minStart = Long.MAX_VALUE
        var maxStop = Long.MIN_VALUE
        val db = SQLiteDatabase.openOrCreateDatabase(tmp, null)
        try {
            db.execSQL("CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
            db.execSQL(
                "CREATE TABLE prog (" +
                    "ch TEXT NOT NULL, " +
                    "start INTEGER NOT NULL, " +
                    "stop INTEGER NOT NULL, " +
                    "title TEXT NOT NULL, " +
                    "desc TEXT NOT NULL, " +
                    "poster TEXT)",
            )
            db.beginTransaction()
            val stmt: SQLiteStatement = db.compileStatement(
                "INSERT INTO prog (ch, start, stop, title, desc, poster) VALUES (?, ?, ?, ?, ?, ?)",
            )
            try {
                writer { chId, startMs, stopMs, title, desc, poster ->
                    stmt.bindString(1, chId)
                    stmt.bindLong(2, startMs)
                    stmt.bindLong(3, stopMs)
                    stmt.bindString(4, title)
                    stmt.bindString(5, desc)
                    if (poster != null) stmt.bindString(6, poster) else stmt.bindNull(6)
                    stmt.executeInsert()
                    if (startMs < minStart) minStart = startMs
                    if (stopMs > maxStop) maxStop = stopMs
                }
                stmt.close()
                db.execSQL("CREATE INDEX idx_prog_ch_time ON prog (ch, start, stop)")
                val metaStmt = db.compileStatement("INSERT INTO meta (k, v) VALUES (?, ?)")
                fun putMeta(k: String, v: String) {
                    metaStmt.bindString(1, k)
                    metaStmt.bindString(2, v)
                    metaStmt.executeInsert()
                }
                putMeta(META_SCHEMA, SCHEMA_VERSION)
                putMeta(META_URL, url)
                putMeta(META_UPDATED_AT, updatedAtMs.toString())
                if (minStart < Long.MAX_VALUE && maxStop > minStart) {
                    putMeta(META_MIN_START, minStart.toString())
                    putMeta(META_MAX_STOP, maxStop.toString())
                }
                metaStmt.close()
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (e: Exception) {
            try { db.close() } catch (_: Exception) { }
            tmp.delete()
            throw e
        }
        db.close()

        val target = dbFile(cacheDir, playlistId)
        synchronized(this) {
            close(playlistId)
            listOf("-journal", "-wal", "-shm").forEach { File(cacheDir, "${target.name}$it").delete() }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
        return if (minStart < Long.MAX_VALUE && maxStop > minStart) EpgBounds(minStart, maxStop) else null
    }

    /**
     * Queries programmes overlapping `[fromMs, toMs]` for [channelIds]. Passing null/empty
     * [channelIds] returns all channels in the playlist overlapping the window.
     */
    fun query(
        cacheDir: File,
        playlistId: String,
        channelIds: Collection<String>?,
        fromMs: Long,
        toMs: Long,
    ): Map<String, List<EpgProgram>> {
        val db = getReadable(cacheDir, playlistId) ?: return emptyMap()
        if (toMs <= fromMs) return emptyMap()
        val out = HashMap<String, MutableList<EpgProgram>>()
        try {
            if (channelIds.isNullOrEmpty()) {
                val args = arrayOf(fromMs.toString(), toMs.toString())
                db.rawQuery(
                    "SELECT ch, start, stop, title, desc, poster FROM prog " +
                        "WHERE stop > ? AND start < ? ORDER BY ch, start",
                    args,
                ).use { c ->
                    while (c.moveToNext()) {
                        val ch = c.getString(0)
                        out.getOrPut(ch) { mutableListOf() }.add(
                            EpgProgram(
                                title = c.getString(3),
                                description = c.getString(4),
                                startMs = c.getLong(1),
                                stopMs = c.getLong(2),
                                poster = if (c.isNull(5)) null else c.getString(5),
                            ),
                        )
                    }
                }
            } else {
                // Chunk IN clauses below SQLite's 999 bind-parameter limit.
                channelIds.chunked(400).forEach { chunk ->
                    val placeholders = chunk.joinToString(",") { "?" }
                    val args = Array(chunk.size + 2) { idx ->
                        when (idx) {
                            chunk.size -> fromMs.toString()
                            chunk.size + 1 -> toMs.toString()
                            else -> chunk[idx]
                        }
                    }
                    db.rawQuery(
                        "SELECT ch, start, stop, title, desc, poster FROM prog " +
                            "WHERE ch IN ($placeholders) AND stop > ? AND start < ? ORDER BY ch, start",
                        args,
                    ).use { c ->
                        while (c.moveToNext()) {
                            val ch = c.getString(0)
                            out.getOrPut(ch) { mutableListOf() }.add(
                                EpgProgram(
                                    title = c.getString(3),
                                    description = c.getString(4),
                                    startMs = c.getLong(1),
                                    stopMs = c.getLong(2),
                                    poster = if (c.isNull(5)) null else c.getString(5),
                                ),
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            return emptyMap()
        }
        return out
    }
}
