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
    val originalName: String = "",
    val folderPath: String = "",
    val hidden: Boolean = false,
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
    val info: WorkInfo = WorkInfo(title), val hasWorkActors: Boolean = false, val hidden: Boolean = false,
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
    SQLiteOpenHelper(context, "audio-journal.db", null, 10) {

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
        addWorkAssets(db)
        addWorkFolders(db)
        addHiddenItems(db)
        addFolderEditState(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) addAlbums(db)
        if (oldVersion < 3) addTrackHistory(db)
        if (oldVersion < 4) addTrackProgress(db)
        if (oldVersion < 5) addTrackOrder(db)
        if (oldVersion < 6) addWorkInfo(db)
        if (oldVersion < 7) addWorkAssets(db)
        if (oldVersion < 8) addWorkFolders(db)
        if (oldVersion < 9) addHiddenItems(db)
        if (oldVersion < 10) addFolderEditState(db)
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

    private fun addWorkAssets(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE tracks ADD COLUMN original_name TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE TABLE work_assets (album_id TEXT NOT NULL, relative_path TEXT NOT NULL, kind TEXT NOT NULL, file_name TEXT NOT NULL, PRIMARY KEY(album_id, relative_path))")
    }

    private fun addWorkFolders(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE tracks ADD COLUMN folder_path TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE TABLE work_folders (album_id TEXT NOT NULL, relative_path TEXT NOT NULL, PRIMARY KEY(album_id, relative_path))")
        val paths = db.rawQuery(
            "SELECT id, original_name FROM tracks WHERE album_id IS NOT NULL AND instr(original_name, '/') > 0", null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) to parentFolder(cursor.getString(1)))
            }
        }
        for ((id, path) in paths) {
            db.execSQL("UPDATE tracks SET folder_path = ? WHERE id = ?", arrayOf(path, id))
        }
    }

    private fun addHiddenItems(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE albums ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE tracks ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE work_assets ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE work_assets ADD COLUMN source_path TEXT")
        db.execSQL("UPDATE work_assets SET source_path = relative_path")
    }

    private fun addFolderEditState(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE tracks ADD COLUMN folder_edited INTEGER NOT NULL DEFAULT 0")
    }

    fun tracks(): List<Track> = readableDatabase.rawQuery(
        """SELECT id, title, artist, position, path, album_id, duration, completed, sort_rank, original_name, folder_path, hidden
            FROM tracks WHERE deleted = 0 ORDER BY rowid""", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(Track(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                    cursor.getLong(3), cursor.getString(4), cursor.getString(5), cursor.getLong(6),
                    cursor.getInt(7) != 0, if (cursor.isNull(8)) null else cursor.getLong(8), cursor.getString(9),
                    cursor.getString(10), cursor.getInt(11) != 0))
            }
        }
    }

    fun importAudio(uri: Uri, albumId: String?, folderName: String? = null): ImportResult {
        val resolver = context.contentResolver
        val source = canonicalDocument(uri)
        val existing = readableDatabase.rawQuery(
            "SELECT id, album_id, deleted FROM tracks WHERE source IN (?, ?)", arrayOf(source, uri.toString())
        ).use { if (it.moveToFirst()) Triple(it.getString(0), it.getString(1), it.getInt(2) != 0) else null }
        if (existing != null && !existing.third) {
            if (folderName != null) {
                val values = ContentValues().apply { put("original_name", folderName) }
                if (writableDatabase.update("tracks", values, "id = ? AND original_name = ''", arrayOf(existing.first)) > 0) {
                    libraryChanges.incrementAndGet()
                }
            }
            if (albumId != null && existing.second == null) {
                val values = ContentValues().apply {
                    put("album_id", albumId)
                    put("folder_path", parentFolder(folderName.orEmpty()))
                    putNull("sort_rank")
                }
                val moved = writableDatabase.update(
                    "tracks", values, "id = ? AND album_id IS NULL", arrayOf(existing.first)
                )
                if (moved > 0) {
                    libraryChanges.incrementAndGet()
                    return ImportResult.MOVED
                }
            }
            if (albumId != null && albumId == existing.second && !folderName.isNullOrBlank()) {
                val parent = parentFolder(folderName)
                val values = ContentValues().apply { put("folder_path", parent) }
                if (writableDatabase.update(
                    "tracks", values, "id = ? AND folder_edited = 0 AND folder_path <> ?", arrayOf(existing.first, parent)
                ) > 0) libraryChanges.incrementAndGet()
            }
            return ImportResult.SKIPPED
        }

        val originalName = folderName ?: resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
        val filename = originalName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "未命名音轨" }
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
                    put("hidden", 0)
                    put("path", file.name)
                    put("album_id", albumId)
                    put("original_name", originalName)
                    put("folder_path", if (albumId != null) parentFolder(folderName.orEmpty()) else "")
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
                put("original_name", originalName)
                put("folder_path", if (albumId != null) parentFolder(folderName.orEmpty()) else "")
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

    fun deleteTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val db = writableDatabase
        val removed = mutableListOf<Track>()
        val values = ContentValues().apply { put("deleted", 1) }
        db.beginTransaction()
        try {
            for (track in tracks) {
                if (db.update("tracks", values, "id = ? AND deleted = 0", arrayOf(track.id)) > 0) {
                    removed.add(track)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (removed.isNotEmpty()) {
            removed.forEach(::removeTrackFile)
            libraryChanges.incrementAndGet()
        }
    }

    private fun removeTrackFile(track: Track) {
        val original = file(track)
        original.delete()
        wavCacheFile(context.cacheDir, original).delete()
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

    fun unfinishedAlbumTrack(albumId: String, includeHidden: Boolean = false): String? = readableDatabase.rawQuery(
        """SELECT t.id FROM tracks t LEFT JOIN listening l ON t.id = l.track_id
            WHERE t.album_id = ? AND t.deleted = 0 AND t.position > 0
            AND (t.hidden = 0 OR ? = '1')
            GROUP BY t.id ORDER BY MAX(l.ended) DESC, t.rowid DESC LIMIT 1""",
        arrayOf(albumId, if (includeHidden) "1" else "0")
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
        "SELECT id, title, cover, actors, circle, purchase_date, platform, hidden FROM albums ORDER BY rowid DESC", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val title = cursor.getString(1)
                val info = WorkInfo(title, cursor.getString(3).orEmpty(), cursor.getString(4),
                    cursor.getString(5), cursor.getString(6))
                add(Album(cursor.getString(0), title, cursor.getString(2), info, !cursor.isNull(3), cursor.getInt(7) != 0))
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

    fun deleteAlbum(album: Album, removeTracks: Boolean = false) {
        val db = writableDatabase
        val files: List<WorkAsset>
        val audio: List<Track>
        db.beginTransaction()
        try {
            files = assets(album.id)
            audio = if (removeTracks) tracks().filter { it.albumId == album.id } else emptyList()
            val values = ContentValues().apply {
                putNull("album_id")
                put("folder_path", "")
                putNull("sort_rank")
                if (removeTracks) put("deleted", 1)
                if (album.hidden) put("hidden", 1)
            }
            db.update("tracks", values, "album_id = ?", arrayOf(album.id))
            db.delete("work_assets", "album_id = ?", arrayOf(album.id))
            db.delete("work_folders", "album_id = ?", arrayOf(album.id))
            db.delete("albums", "id = ?", arrayOf(album.id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        libraryChanges.incrementAndGet()
        album.cover?.let { coverFile(it).delete() }
        files.forEach { assetFile(it).delete() }
        audio.forEach(::removeTrackFile)
    }

    fun setAlbumHidden(id: String, hidden: Boolean) = setHidden("albums", "id = ?", arrayOf(id), hidden)
    fun setTrackHidden(id: String, hidden: Boolean) = setHidden("tracks", "id = ?", arrayOf(id), hidden)
    fun setAssetHidden(albumId: String, asset: WorkAsset, hidden: Boolean) =
        setHidden("work_assets", "album_id = ? AND file_name = ?", arrayOf(albumId, asset.fileName), hidden)

    private fun setHidden(table: String, where: String, args: Array<String>, hidden: Boolean) {
        val values = ContentValues().apply { put("hidden", if (hidden) 1 else 0) }
        if (writableDatabase.update(table, values, where, args) > 0) libraryChanges.incrementAndGet()
    }

    private fun assignTracks(db: SQLiteDatabase, ids: Collection<String>, albumId: String?) {
        ids.forEach { id ->
            db.execSQL("UPDATE tracks SET album_id = ?, sort_rank = NULL, folder_path = '' WHERE id = ? AND album_id IS NOT ?",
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

    fun discardEmptyImport(id: String, includeManual: Boolean = false) {
        val sourceCheck = if (includeManual) "" else " AND source IS NOT NULL"
        val deleted = writableDatabase.delete("albums",
            "id = ?$sourceCheck AND NOT EXISTS (SELECT 1 FROM tracks WHERE album_id = ?) AND NOT EXISTS (SELECT 1 FROM work_assets WHERE album_id = ?) AND NOT EXISTS (SELECT 1 FROM work_folders WHERE album_id = ?)",
            arrayOf(id, id, id, id))
        if (deleted > 0) libraryChanges.incrementAndGet()
    }

    fun coverFile(name: String): File = File(File(context.filesDir, "covers"), name)

    fun folders(albumId: String): List<String> = readableDatabase.query(
        "work_folders", arrayOf("relative_path"), "album_id = ?", arrayOf(albumId), null, null, "relative_path COLLATE NOCASE"
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    fun rememberFolders(albumId: String, paths: List<String>): Int {
        if (paths.isEmpty()) return 0
        val db = writableDatabase
        var added = 0
        db.beginTransaction()
        try {
            val exists = db.rawQuery("SELECT 1 FROM albums WHERE id = ?", arrayOf(albumId)).use { it.moveToFirst() }
            if (exists) for (path in paths) {
                val values = ContentValues().apply { put("album_id", albumId); put("relative_path", path) }
                if (db.insertWithOnConflict("work_folders", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) added++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (added > 0) libraryChanges.incrementAndGet()
        return added
    }

    fun renameFolder(albumId: String, current: String, name: String) {
        require(current.isNotEmpty())
        require(name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name) {
            "请输入有效的文件夹名称。"
        }
        val parent = parentFolder(current)
        val target = if (parent.isEmpty()) name else "$parent/$name"
        if (current == target) return

        val db = writableDatabase
        db.beginTransaction()
        try {
            val files = assets(albumId)
            val siblings = workFolderContents(parent, folders(albumId), tracks().filter { it.albumId == albumId }, files)
            require(current in siblings.directories) { "找不到这个文件夹。" }
            require(target !in siblings.directories && siblings.files.none { it.relativePath == target }) {
                "这个位置已有同名文件或文件夹。"
            }
            val args = arrayOf(target, current, albumId, current, current, current)
            db.execSQL("""UPDATE work_folders SET relative_path = ? || substr(relative_path, length(?) + 1)
                WHERE album_id = ? AND (relative_path = ? OR substr(relative_path, 1, length(?) + 1) = ? || '/')""", args)
            db.execSQL("""UPDATE tracks SET folder_path = ? || substr(folder_path, length(?) + 1), folder_edited = 1
                WHERE album_id = ? AND deleted = 0 AND (folder_path = ? OR substr(folder_path, 1, length(?) + 1) = ? || '/')""", args)
            db.execSQL("""UPDATE work_assets SET relative_path = ? || substr(relative_path, length(?) + 1),
                source_path = COALESCE(source_path, relative_path)
                WHERE album_id = ? AND (relative_path = ? OR substr(relative_path, 1, length(?) + 1) = ? || '/')""", args)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        libraryChanges.incrementAndGet()
    }

    fun recentAlbumId(): String? = readableDatabase.rawQuery(
        """SELECT a.id FROM listening AS l
            JOIN tracks AS t ON t.id = l.track_id
            JOIN albums AS a ON a.id = t.album_id
            WHERE t.hidden = 0 AND a.hidden = 0 AND t.deleted = 0
            ORDER BY l.started DESC, l.rowid DESC LIMIT 1""", null
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun assets(albumId: String): List<WorkAsset> = readableDatabase.query(
        "work_assets", arrayOf("relative_path", "file_name", "kind", "hidden"), "album_id = ?",
        arrayOf(albumId), null, null, "relative_path COLLATE NOCASE"
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(WorkAsset(cursor.getString(0), cursor.getString(1), AssetKind.valueOf(cursor.getString(2)), cursor.getInt(3) != 0))
            }
        }
    }

    fun assetFile(asset: WorkAsset) = File(File(context.filesDir, "work-assets"), asset.fileName)

    fun readScript(asset: WorkAsset): String {
        val file = assetFile(asset)
        if (file.length() > 4 * 1024 * 1024) throw IOException("文本文件太大")
        return decodeScript(file.readBytes())
    }

    fun importAsset(albumId: String, item: FolderFile): Boolean {
        val kind = assetKind(item.relativePath) ?: return false
        val db = writableDatabase
        val path = item.relativePath
        val alreadyAdded = db.rawQuery(
            "SELECT 1 FROM work_assets WHERE album_id = ? AND (relative_path = ? OR source_path = ?)",
            arrayOf(albumId, path, path)
        ).use { it.moveToFirst() }
        if (alreadyAdded) return false
        val asset = WorkAsset(path, UUID.randomUUID().toString(), kind)
        val file = assetFile(asset)
        var added = false
        try {
            file.parentFile?.mkdirs()
            context.contentResolver.openInputStream(item.uri)?.use { input ->
                file.outputStream().use { input.copyTo(it) }
            } ?: throw IOException("无法读取文件")
            db.beginTransaction()
            try {
                val exists = db.rawQuery("SELECT 1 FROM albums WHERE id = ?", arrayOf(albumId)).use { it.moveToFirst() }
                if (exists) {
                    val values = ContentValues().apply {
                        put("album_id", albumId)
                        put("relative_path", path)
                        put("file_name", asset.fileName)
                        put("kind", kind.name)
                    }
                    added = db.insertWithOnConflict("work_assets", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (error: Exception) {
            added = false
            throw error
        } finally {
            if (!added) file.delete()
        }
        if (added) libraryChanges.incrementAndGet()
        return added
    }

    fun useAssetAsCover(albumId: String, asset: WorkAsset) {
        val cover = writeCover(Uri.fromFile(assetFile(asset)))
        val db = writableDatabase
        val previous: String?
        try {
            db.beginTransaction()
            try {
                previous = db.rawQuery("SELECT cover FROM albums WHERE id = ?", arrayOf(albumId))
                    .use { if (it.moveToFirst()) it.getString(0) else null }
                val values = ContentValues().apply { put("cover", cover.name) }
                check(db.update("albums", values, "id = ?", arrayOf(albumId)) == 1)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (error: Exception) {
            cover.delete()
            throw error
        }
        previous?.let { coverFile(it).delete() }
        libraryChanges.incrementAndGet()
    }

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
            $visibleListening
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
        "SELECT l.started, l.ended $visibleListening",
        arrayOf(end.toString(), start.toString())
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getLong(1))
        }
    }

    private val visibleListening = """FROM listening l JOIN tracks t ON t.id = l.track_id
        LEFT JOIN albums a ON a.id = t.album_id
        WHERE l.started < CAST(? AS INTEGER) AND l.ended > CAST(? AS INTEGER)
        AND t.hidden = 0 AND COALESCE(a.hidden, 0) = 0"""
}
