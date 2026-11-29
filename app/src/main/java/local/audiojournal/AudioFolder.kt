package local.audiojournal

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.util.Locale

data class AudioFolder(val title: String, val files: List<Uri>)

fun readAudioFolder(resolver: ContentResolver, tree: Uri): AudioFolder {
    val rootId = DocumentsContract.getTreeDocumentId(tree)
    val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
    val title = resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?.takeIf { it.isNotBlank() } ?: "导入的作品"

    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
    val audioExtensions = setOf(
        "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "amr", "aiff", "aif", "wma", "alac", "mka"
    )
    val pending = ArrayDeque<Pair<String, String>>()
    val visited = mutableSetOf<String>()
    val files = mutableListOf<Pair<String, Uri>>()
    pending.add(rootId to "")
    while (pending.isNotEmpty()) {
        val (id, path) = pending.removeFirst()
        if (!visited.add(id)) continue
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        resolver.query(children, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val childId = cursor.getString(0)
                val name = cursor.getString(1) ?: childId
                val mime = cursor.getString(2).orEmpty()
                if (mime == Document.MIME_TYPE_DIR) {
                    pending.add(childId to "$path$name/")
                } else if (mime.startsWith("audio/") || name.substringAfterLast('.', "")
                        .lowercase(Locale.ROOT) in audioExtensions) {
                    files.add("$path$name" to DocumentsContract.buildDocumentUriUsingTree(tree, childId))
                }
            }
        } ?: if (id == rootId) throw IOException("无法打开所选文件夹") else Unit
    }
    val digits = Regex("[0-9]+")
    fun sortKey(value: String) = digits.replace(value.lowercase(Locale.ROOT)) { it.value.padStart(12, '0') }
    return AudioFolder(title, files.sortedBy { sortKey(it.first) }.map { it.second })
}
