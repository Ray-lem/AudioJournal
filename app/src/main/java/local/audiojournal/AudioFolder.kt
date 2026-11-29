package local.audiojournal

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import java.io.IOException
import java.util.Locale

data class FolderFile(val relativePath: String, val uri: Uri)
data class AudioFolder(val title: String, val files: List<FolderFile>, val attachments: List<FolderFile>,
    val unreadableFolders: Int = 0, val folders: List<String> = emptyList())

private val audioExtensions = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "amr",
    "aiff", "aif", "wma", "alac", "mka")
private val scriptExtensions = setOf("srt", "vtt", "lrc", "ass", "ssa", "txt")
private val digits = Regex("[0-9]+")
private fun sortKey(value: String) = digits.replace(value.lowercase(Locale.ROOT)) { it.value.padStart(12, '0') }
private fun isAudio(name: String, mime: String) = mime.startsWith("audio/") ||
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in audioExtensions

private data class FolderChild(val id: String, val name: String, val mime: String)

private fun readChildren(resolver: ContentResolver, children: Uri): List<FolderChild> {
    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
    var failure: Exception? = null
    for (projection in listOf(columns, null)) {
        try {
            return resolver.query(children, projection, null, null, null)?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
                val name = cursor.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
                val mime = cursor.getColumnIndex(Document.COLUMN_MIME_TYPE)
                buildList {
                    while (cursor.moveToNext()) {
                        val childId = cursor.getString(id) ?: continue
                        val childName = if (name >= 0) cursor.getString(name) else null
                        val childMime = if (mime >= 0) cursor.getString(mime) else null
                        add(FolderChild(childId, childName ?: childId.substringAfterLast('/'), childMime.orEmpty()))
                    }
                }
            } ?: throw IOException("文件提供方没有返回目录列表")
        } catch (error: Exception) {
            if (error is SecurityException) throw error
            failure = error
        }
    }
    throw IOException("无法列出文件夹", failure)
}

fun readAudioFolder(resolver: ContentResolver, tree: Uri): AudioFolder {
    val rootId = DocumentsContract.getTreeDocumentId(tree)
    val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
    val title = runCatching {
        resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: rootId.substringAfterLast('/').substringAfterLast(':')
            .takeUnless { it.isBlank() || it.all(Char::isDigit) } ?: "导入的作品"
    val pending = ArrayDeque<Pair<String, String>>()
    val visited = mutableSetOf<String>()
    val files = mutableListOf<FolderFile>()
    val attachments = mutableListOf<FolderFile>()
    val folders = mutableListOf<String>()
    var unreadable = 0
    pending.add(rootId to "")
    while (pending.isNotEmpty()) {
        val (id, path) = pending.removeFirst()
        if (!visited.add(id)) continue
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val entries = try {
            readChildren(resolver, children)
        } catch (error: Exception) {
            if (id == rootId) throw error
            unreadable++
            continue
        }
        for ((childId, name, mime) in entries) {
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, childId)
            val type = mime.ifBlank { runCatching { resolver.getType(uri) }.getOrNull().orEmpty() }
            if (type == Document.MIME_TYPE_DIR) {
                folders.add("$path$name")
                pending.add(childId to "$path$name/")
            } else if (isAudio(name, type)) {
                files.add(FolderFile("$path$name", uri))
            } else if (assetKind("$path$name") != null) {
                attachments.add(FolderFile("$path$name", uri))
            }
        }
    }
    return AudioFolder(title, files.sortedBy { sortKey(it.relativePath) },
        attachments.sortedBy { sortKey(it.relativePath) }, unreadable, folders.sortedBy(::sortKey))
}

fun readSelectedWorkFiles(resolver: ContentResolver, uris: List<Uri>, title: String): AudioFolder {
    val files = mutableListOf<FolderFile>()
    val attachments = mutableListOf<FolderFile>()
    for (uri in uris.distinct()) {
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: continue
        val mime = runCatching { resolver.getType(uri) }.getOrNull().orEmpty()
        val path = if (name.substringAfterLast('.', "").lowercase(Locale.ROOT) in scriptExtensions) "script/$name" else name
        if (isAudio(name, mime)) files.add(FolderFile(name, uri))
        else if (assetKind(path) != null) attachments.add(FolderFile(path, uri))
    }
    return AudioFolder(title, files.sortedBy { sortKey(it.relativePath) },
        attachments.sortedBy { sortKey(it.relativePath) })
}
