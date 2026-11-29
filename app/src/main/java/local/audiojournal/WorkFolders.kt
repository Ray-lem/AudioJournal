package local.audiojournal

import java.util.Locale

internal fun parentFolder(path: String): String = path.substringBeforeLast('/', "")

internal data class FolderContents(
    val directories: List<String>, val tracks: List<Track>, val files: List<WorkAsset>,
)

internal fun workFolderContents(
    directory: String, knownFolders: List<String>, tracks: List<Track>, files: List<WorkAsset>
): FolderContents {
    val prefix = if (directory.isEmpty()) "" else "$directory/"
    val directories = linkedSetOf<String>()
    val parents = knownFolders.asSequence() + tracks.asSequence().map { it.folderPath } +
        files.asSequence().map { parentFolder(it.relativePath) }
    for (path in parents) {
        if (!path.startsWith(prefix) || path.length <= prefix.length) continue
        val child = path.substring(prefix.length).substringBefore('/')
        if (child.isNotEmpty()) directories.add(prefix + child)
    }
    return FolderContents(
        directories.sortedBy { it.lowercase(Locale.ROOT) },
        tracks.filter { it.folderPath == directory },
        files.filter { parentFolder(it.relativePath) == directory },
    )
}

internal fun audioFileType(name: String): String {
    val suffix = name.substringAfterLast('.', "").uppercase(Locale.ROOT)
    return if (suffix in setOf("MP3", "WAV", "FLAC", "M4A", "AAC", "OGG", "OPUS", "AMR", "AIFF", "AIF", "WMA", "ALAC", "MKA")) suffix else ""
}
