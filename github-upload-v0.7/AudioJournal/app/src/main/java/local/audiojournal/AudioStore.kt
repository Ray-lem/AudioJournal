package local.audiojournal

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val position: Long,
    val path: String,
    val albumId: String?,
    val duration: Long = 0L,
    val completed: Boolean = false,
    val sortRank: Long? = null,
)
data class TrackTime(val track: Track, val millis: Long)
data class WorkInfo(
    val title: String,
    val actors: String = "",
    val circle: String = "",
    val purchaseDate: String = "",
    val platform: String = "",
)
data class Album(
    val id: String, val title: String, val cover: String?,
    val info: WorkInfo = WorkInfo(title), val hasWorkActors: Boolean = false,
)
data class Hearing(val start: Long, val end: Long, val millis: Long)
enum class ImportResult { ADDED, MOVED, SKIPPED }

fun voiceActorNames(value: String): List<String> =
    value.split(';', '；').map(String::trim).filter(String::isNotBlank).distinct()

fun unfiledTracks(tracks: List<Track>, albums: List<Album>): List<Track> {
    val knownAlbums = albums.mapTo(HashSet()) { it.id }
    return tracks.filter { it.albumId == null || it.albumId !in knownAlbums }
}

fun orderedTracks(tracks: List<Track>, newestFirst: Boolean = false): List<Track> {
    val fallback = if (newestFirst) tracks.asReversed() else tracks
    return fallback.sortedWith(compareBy<Track> { it.sortRank == null }.thenBy { it.sortRank })
}

class AudioStore(private val context: Context) :
    SQLiteOpenHelper(context, "audio-journal.db", null, 6) {

    companion object {
        private val libraryChanges = AtomicLong()
        private val progressChanges = AtomicLong()
        val libraryRevision get() = libraryChanges.get()
        val progressRevision get() = progressChanges.get()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE tracks (
                id TEXT PRIMARY KEY, source TEXT UNIQUE NOT NULL, title TEXT NOT NULL,
                artist TEXT NOT NULL, position INTEGER NOT NULL DEFAULT 0, path TEXT NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE listening (
                track_id TEXT NOT NULL, started INTEGER NOT NULL, ended INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX listening_started ON listening(started)")
        addAlbums(db)
        addTrackHistory(db)
        addTrackProgress(db)
        addTrackOrder(db)
        addWorkInfo(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) addAlbums(db)
        if (oldVersion < 3) addTrackHistory(db)
        if (oldVersion < 4) addTrackProgress(db)
        if (oldVersion < 5) addTrackOrder(db)
        if (oldVersion < 6) addWorkInfo(db)
    }

    private fun addAlbums(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE albums (id TEXT PRIMARY KEY, title TEXT NOT NULL, cover TEXT, source TEXT UNIQUE)")
        db.execSQL("ALTER TABLE tracks ADD COLUMN album_id TEXT REFERENCES albums(id)")
        db.execSQL("CREATE INDEX tracks_album ON tracks(album_id)")
    }

    private fun addTrackHistory(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE tracks ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX listening_track_start ON listening(track_id, started DESC)")
    }

    private fun addTrackProgress(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE tracks ADD COLUMN duration INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE tracks ADD COLUMN completed INTEGER NOT NULL DEFAULT 0")
    }

    private fun addTrackOrder(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE tracks ADD COLUMN sort_rank INTEGER")
    }

    private fun addWorkInfo(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE albums ADD COLUMN actors TEXT")
        db.execSQL("ALTER TABLE albums ADD COLUMN circle TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE albums ADD COLUMN purchase_date TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE albums ADD COLUMN platform TEXT NOT NULL DEFAULT ''")
    }

    fun tracks(): List<Track> = readableDatabase.rawQuery(
        """SELECT id, title, artist, position, path, album_id, duration, completed, sort_rank
            FROM tracks WHERE deleted = 0 ORDER BY rowid""", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(Track(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                    cursor.getLong(3), cursor.getString(4), cursor.getString(5), cursor.getLong(6),
                    cursor.getInt(7) != 0, if (cursor.isNull(8)) null else cursor.getLong(8)))
            }
        }
    }

    fun importAudio(uri: Uri, albumId: String?): ImportResult {
        val resolver = context.contentResolver
        val source = canonicalDocument(uri)
        val existing = readableDatabase.rawQuery(
            "SELECT id, album_id, deleted FROM tracks WHERE source IN (?, ?)", arrayOf(source, uri.toString())
        ).use { if (it.moveToFirst()) Triple(it.getString(0), it.getString(1), it.getInt(2) != 0) else null }
        if (existing != null && !existing.third) {
            if (albumId != null && existing.second == null) {
                val values = ContentValues().apply { put("album_id", albumId); putNull("sort_rank") }
                val moved = writableDatabase.update(
                    "tracks", values, "id = ? AND album_id IS NULL", arrayOf(existing.first)
                )
                if (moved > 0) {
                    libraryChanges.incrementAndGet()
                    return ImportResult.MOVED
                }
            }
            return ImportResult.SKIPPED
        }

        val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "未命名音轨"
        val id = existing?.first ?: UUID.randomUUID().toString()
        val audioDir = File(context.filesDir, "audio").apply { mkdirs() }
        val file = File(audioDir, UUID.randomUUID().toString())
        try {
            resolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IOException("无法打开音频")
            if (existing != null) {
                val values = ContentValues().apply {
                    put("deleted", 0)
                    put("path", file.name)
                    put("album_id", albumId)
                    putNull("sort_rank")
                }
                check(writableDatabase.update("tracks", values, "id = ? AND deleted = 1", arrayOf(id)) == 1)
                libraryChanges.incrementAndGet()
                return ImportResult.ADDED
            }
            val metadata = MediaMetadataRetriever()
            val (title, artist, duration) = try {
                runCatching {
                    metadata.setDataSource(file.absolutePath)
                    Triple(
                        metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim(),
                        metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim(),
                        metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    )
                }.getOrDefault(Triple("", "", 0L))
            } finally {
                metadata.release()
            }
            val values = ContentValues().apply {
                put("id", id)
                put("source", source)
                put("title", title.ifBlank { filename })
                put("artist", artist)
                put("path", file.name)
                put("album_id", albumId)
                put("duration", duration.coerceAtLeast(0))
            }
            writableDatabase.insertOrThrow("tracks", null, values)
            libraryChanges.incrementAndGet()
            return ImportResult.ADDED
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    fun file(track: Track): File = File(File(context.filesDir, "audio"), track.path)

    fun deleteTrack(track: Track) {
        val values = ContentValues().apply { put("deleted", 1) }
        val removed = writableDatabase.update(
            "tracks", values, "id = ? AND deleted = 0", arrayOf(track.id)
        )
        if (removed > 0) {
            libraryChanges.incrementAndGet()
            file(track).delete()
        }
    }

    fun trackHistory(id: String): List<Hearing> = readableDatabase.rawQuery(
        "SELECT started, ended FROM listening WHERE track_id = ? ORDER BY started DESC", arrayOf(id)
    ).use { cursor ->
        val sessions = mutableListOf<Hearing>()
        while (cursor.moveToNext()) {
            val start = cursor.getLong(0)
            val end = cursor.getLong(1)
            val previous = sessions.lastOrNull()
            if (previous != null && previous.start - end in -250L..250L) {
                sessions[sessions.lastIndex] = Hearing(start, maxOf(end, previous.end), previous.millis + end - start)
            } else {
                sessions.add(Hearing(start, end, end - start))
            }
        }
        sessions
    }

    fun unfinishedAlbumTrack(albumId: String): String? = readableDatabase.rawQuery(
        """SELECT t.id FROM tracks t LEFT JOIN listening l ON t.id = l.track_id
            WHERE t.album_id = ? AND t.deleted = 0 AND t.position > 0
            GROUP BY t.id ORDER BY MAX(l.ended) DESC, t.rowid DESC LIMIT 1""", arrayOf(albumId)
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun updateTrack(id: String, title: String, voiceActors: String) {
        val values = ContentValues().apply {
            put("title", title.trim())
            put("artist", voiceActorNames(voiceActors).joinToString("; "))
        }
        if (writableDatabase.update("tracks", values, "id = ?", arrayOf(id)) > 0) {
            libraryChanges.incrementAndGet()
        }
    }

    fun albums(): List<Album> = readableDatabase.rawQuery(
        "SELECT id, title, cover, actors, circle, purchase_date, platform FROM albums ORDER BY rowid DESC", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val title = cursor.getString(1)
                val info = WorkInfo(title, cursor.getString(3).orEmpty(), cursor.getString(4),
                    cursor.getString(5), cursor.getString(6))
                add(Album(cursor.getString(0), title, cursor.getString(2), info, !cursor.isNull(3)))
            }
        }
    }

    fun importedAlbum(source: String): String? = readableDatabase.rawQuery(
        "SELECT id FROM albums WHERE source = ?", arrayOf(source)
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun newAlbum(title: String, trackIds: Collection<String> = emptyList(), source: String? = null): String {
        val db = writableDatabase
        val id = UUID.randomUUID().toString()
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("id", id)
                put("title", title.trim())
                put("source", source)
            }
            db.insertOrThrow("albums", null, values)
            assignTracks(db, trackIds, id)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        libraryChanges.incrementAndGet()
        return id
    }

    fun saveWork(
        album: Album?, info: WorkInfo, trackIds: List<String>, cover: Uri?, syncActors: Boolean
    ): String {
        val db = writableDatabase
        val id = album?.id ?: UUID.randomUUID().toString()
        val image = cover?.let(::writeCover)
        var previous: String? = null
        try {
            db.beginTransaction()
            try {
                val actors = voiceActorNames(info.actors).joinToString("; ")
                val values = ContentValues().apply {
                    put("title", info.title.trim())
                    put("actors", actors)
                    put("circle", info.circle.trim())
                    put("purchase_date", info.purchaseDate)
                    put("platform", info.platform.trim())
                    image?.let { put("cover", it.name) }
                }
                if (album == null) {
                    values.put("id", id)
                    db.insertOrThrow("albums", null, values)
                    assignTracks(db, trackIds, id)
                } else {
                    if (image != null) {
                        previous = db.rawQuery("SELECT cover FROM albums WHERE id = ?", arrayOf(id))
                            .use { if (it.moveToFirst()) it.getString(0) else null }
                    }
                    check(db.update("albums", values, "id = ?", arrayOf(id)) == 1)
                }
                if (syncActors) {
                    val credits = ContentValues().apply { put("artist", actors) }
                    db.update("tracks", credits, "album_id = ? AND deleted = 0", arrayOf(id))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (failure: Exception) {
            image?.delete()
            throw failure
        }
        previous?.let { coverFile(it).delete() }
        libraryChanges.incrementAndGet()
        return id
    }

    fun moveTracks(ids: Collection<String>, albumId: String?) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            assignTracks(db, ids, albumId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        libraryChanges.incrementAndGet()
    }

    fun deleteAlbum(album: Album) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply { putNull("album_id"); putNull("sort_rank") }
            db.update("tracks", values, "album_id = ?", arrayOf(album.id))
            db.delete("albums", "id = ?", arrayOf(album.id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        libraryChanges.incrementAndGet()
        album.cover?.let { coverFile(it).delete() }
    }

    private fun assignTracks(db: SQLiteDatabase, ids: Collection<String>, albumId: String?) {
        ids.forEach { id ->
            db.execSQL("UPDATE tracks SET album_id = ?, sort_rank = NULL WHERE id = ? AND album_id IS NOT ?",
                arrayOf(albumId, id, albumId))
        }
    }

    fun reorderTracks(albumId: String?, orderedIds: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val scope = if (albumId == null) {
                "(album_id IS NULL OR NOT EXISTS (SELECT 1 FROM albums WHERE albums.id = tracks.album_id))"
            } else {
                "album_id = ?"
            }
            orderedIds.forEachIndexed { index, id ->
                val values = ContentValues().apply { put("sort_rank", index) }
                val arguments = if (albumId == null) arrayOf(id) else arrayOf(id, albumId)
                db.update("tracks", values, "id = ? AND deleted = 0 AND $scope", arguments)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        libraryChanges.incrementAndGet()
    }

    fun discardEmptyImport(id: String) {
        val deleted = writableDatabase.delete("albums",
            "id = ? AND source IS NOT NULL AND NOT EXISTS (SELECT 1 FROM tracks WHERE album_id = ?)",
            arrayOf(id, id))
        if (deleted > 0) libraryChanges.incrementAndGet()
    }

    fun coverFile(name: String): File = File(File(context.filesDir, "covers"), name)

    fun decodeCover(uri: Uri): Bitmap {
        val resolver = context.contentResolver
        return if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val edge = maxOf(info.size.width, info.size.height)
                if (edge > 800) {
                    decoder.setTargetSize((info.size.width * 800L / edge).toInt().coerceAtLeast(1),
                        (info.size.height * 800L / edge).toInt().coerceAtLeast(1))
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            var sample = 1
            while (maxOf(options.outWidth, options.outHeight) / sample > 800) sample *= 2
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: throw IOException("无法读取图片")
        }
    }

    private fun writeCover(uri: Uri): File {
        val bitmap = decodeCover(uri)
        val file = coverFile("${UUID.randomUUID()}.jpg")
        try {
            file.parentFile?.mkdirs()
            file.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) throw IOException("封面保存失败")
            }
            return file
        } catch (failure: Exception) {
            file.delete()
            throw failure
        } finally {
            bitmap.recycle()
        }
    }

    private fun canonicalDocument(uri: Uri): String = runCatching {
        DocumentsContract.buildDocumentUri(requireNotNull(uri.authority),
            DocumentsContract.getDocumentId(uri)).toString()
    }.getOrDefault(uri.toString())

    fun markCurrentTrack(id: String) {
        context.getSharedPreferences("player", Context.MODE_PRIVATE)
            .edit().putString("current-track", id).apply()
    }

    fun currentTrackId(): String? =
        context.getSharedPreferences("player", Context.MODE_PRIVATE)
            .getString("current-track", null)

    fun resolveTrackDurations() {
        for (track in tracks().filter { it.duration == 0L }) {
            val metadata = MediaMetadataRetriever()
            val duration = try {
                runCatching {
                    metadata.setDataSource(file(track).absolutePath)
                    metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                }.getOrNull()
            } finally {
                runCatching { metadata.release() }
            }
            if (duration != null && duration > 0) {
                val values = ContentValues().apply { put("duration", duration) }
                if (writableDatabase.update("tracks", values, "id = ? AND duration = 0", arrayOf(track.id)) > 0) {
                    progressChanges.incrementAndGet()
                }
            }
        }
    }

    fun record(id: String, start: Long, end: Long, position: Long?, duration: Long? = null, completed: Boolean = false) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (end > start) {
                val values = ContentValues().apply {
                    put("track_id", id)
                    put("started", start)
                    put("ended", end)
                }
                db.insertOrThrow("listening", null, values)
            }
            if (position != null || (duration ?: 0) > 0 || completed) {
                val values = ContentValues().apply {
                    position?.let { put("position", it) }
                    duration?.takeIf { it > 0 }?.let { put("duration", it) }
                    if (completed) put("completed", 1)
                }
                db.update("tracks", values, "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (position != null || (duration ?: 0) > 0 || completed) progressChanges.incrementAndGet()
    }

    fun stats(start: Long, end: Long): List<TrackTime> {
        // Count only the part of each playback interval inside this calendar month.
        val sql = """SELECT t.id, t.title, t.artist, t.position, t.path, t.album_id,
            SUM(MIN(l.ended, CAST(? AS INTEGER)) - MAX(l.started, CAST(? AS INTEGER))) AS total
            FROM listening l JOIN tracks t ON t.id = l.track_id
            WHERE l.started < CAST(? AS INTEGER) AND l.ended > CAST(? AS INTEGER)
            GROUP BY t.id ORDER BY total DESC"""
        return readableDatabase.rawQuery(
            sql, arrayOf(end.toString(), start.toString(), end.toString(), start.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val track = Track(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                        cursor.getLong(3), cursor.getString(4), cursor.getString(5))
                    add(TrackTime(track, cursor.getLong(6)))
                }
            }
        }
    }

    fun listeningIntervals(start: Long, end: Long): List<Pair<Long, Long>> = readableDatabase.rawQuery(
        """SELECT started, ended FROM listening
            WHERE started < CAST(? AS INTEGER) AND ended > CAST(? AS INTEGER)""",
        arrayOf(end.toString(), start.toString())
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getLong(1))
        }
    }
}
