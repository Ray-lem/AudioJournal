package local.audiojournal

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.Locale

enum class AssetKind { IMAGE, PDF, CAPTION }
data class WorkAsset(val relativePath: String, val fileName: String, val kind: AssetKind, val hidden: Boolean = false) {
    val title get() = relativePath.substringAfterLast('/')
}

fun assetKind(path: String): AssetKind? {
    val extension = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when {
        extension in setOf("jpg", "jpeg", "png", "webp") -> AssetKind.IMAGE
        extension == "pdf" -> AssetKind.PDF
        extension == "vtt" -> AssetKind.CAPTION
        extension in setOf("srt", "lrc", "ass", "ssa", "txt") &&
            path.substringBeforeLast('/', "").split('/').any { it.equals("script", true) || it.equals("scripts", true) } ->
            AssetKind.CAPTION
        else -> null
    }
}

internal data class Cue(val start: Long, val end: Long, val text: String)
// File type detection runs during import. Initialize subtitle patterns only when they are needed.
private object SubtitlePatterns {
    val lrcTag = Regex("""\[(\d{1,3}:\d{2}(?:[.,]\d{1,3})?)\]""")
    val timedArrow = Regex("""^\s*(\S+)\s*-->\s*(\S+).*""")
    val markup = Regex("""<[^>]*>|\{\\[^}]*\}""")
    val languageSuffix = Regex("""[ ._\-](zh(?:[-_]?(?:cn|tw|hans|hant))?|ja|jp|en|chs|cht|中文|日文|字幕|简中|繁中)$""", RegexOption.IGNORE_CASE)
    val leadingIndex = Regex("""^\s*(?:track\s*)?0*(\d{1,4})(?=$|[^0-9])""", RegexOption.IGNORE_CASE)
    val audioSuffix = Regex("""\.(mp3|flac|wav|ogg|opus|m4a|aac)$""", RegexOption.IGNORE_CASE)
}

internal fun decodeScript(bytes: ByteArray): String {
    if (bytes.size >= 2 && ((bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) ||
            (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()))) {
        return bytes.toString(Charsets.UTF_16).removePrefix("\uFEFF")
    }
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        bytes.toString(Charset.forName("windows-31j"))
    }
}

private fun timestamp(text: String): Long? {
    val parts = text.replace(',', '.').split(':')
    if (parts.size !in 2..3) return null
    val seconds = parts.last().toBigDecimalOrNull()?.movePointRight(3)?.toLong() ?: return null
    val minutes = parts[parts.lastIndex - 1].toLongOrNull() ?: return null
    val hours = if (parts.size == 3) parts[0].toLongOrNull() ?: return null else 0
    if (seconds !in 0 until 60_000 || minutes < 0 || hours < 0) return null
    return hours * 3_600_000 + minutes * 60_000 + seconds
}

internal fun parseCaptions(input: String, fileName: String): List<Cue> {
    val (lrcTag, timedArrow, markup) = Triple(SubtitlePatterns.lrcTag, SubtitlePatterns.timedArrow, SubtitlePatterns.markup)
    val lines = input.removePrefix("\uFEFF").split(Regex("\\r\\n|\\n|\\r"))
    fun clean(text: String) = markup.replace(text, "").replace("\\N", "\n").replace("\\n", "\n")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").trim()
    val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val cues = mutableListOf<Cue>()
    if (extension == "ass" || extension == "ssa") {
        for (line in lines) {
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val fields = line.substringAfter(':').split(',', limit = 10)
            if (fields.size != 10) continue
            val start = timestamp(fields[1].trim()) ?: continue
            val end = timestamp(fields[2].trim()) ?: continue
            val text = clean(fields[9])
            if (end > start && text.isNotEmpty()) cues.add(Cue(start, end, text))
        }
    } else {
        var i = 0
        while (i < lines.size) {
            val match = timedArrow.matchEntire(lines[i++]) ?: continue
            val start = timestamp(match.groupValues[1])
            val end = timestamp(match.groupValues[2])
            val body = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank() && !timedArrow.matches(lines[i])) body.add(lines[i++])
            val text = clean(body.joinToString("\n"))
            if (start != null && end != null && end > start && text.isNotEmpty()) cues.add(Cue(start, end, text))
        }
        if (cues.isEmpty()) {
            val stamps = lines.flatMap { line ->
                val text = clean(lrcTag.replace(line, ""))
                if (text.isEmpty()) emptyList()
                else lrcTag.findAll(line).mapNotNull { timestamp(it.groupValues[1])?.let { time -> time to text } }.toList()
            }.sortedBy { it.first }
            val moments = stamps.groupBy({ it.first }, { it.second }).entries.toList()
            moments.forEachIndexed { index, value ->
                cues.add(Cue(value.key, moments.getOrNull(index + 1)?.key ?: (value.key + 8_000),
                    value.value.distinct().joinToString("\n")))
            }
        }
    }
    return cues.sortedBy { it.start }
}

internal fun cueAt(cues: List<Cue>, position: Long): String? =
    cues.lastOrNull { position >= it.start && position < it.end }?.text

internal fun matchingVtt(track: Track, tracks: List<Track>, assets: List<WorkAsset>): List<WorkAsset> {
    val subtitles = assets.filter { it.kind == AssetKind.CAPTION && it.title.endsWith(".vtt", true) }
    fun stem(name: String) = Normalizer.normalize(name.substringAfterLast('/').substringBeforeLast('.'), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).trim()
    fun key(name: String) = SubtitlePatterns.audioSuffix.replace(SubtitlePatterns.languageSuffix.replace(stem(name), ""), "")
        .filter { it.isLetterOrDigit() }
    fun aliases(item: Track) = listOf(item.originalName, item.title).filter { it.isNotBlank() }.map(::key).filter { it.isNotBlank() }
    val aliases = aliases(track)
    val exact = subtitles.filter { key(it.title) in aliases }
    if (exact.isNotEmpty()) {
        val directory = track.folderPath.substringAfterLast('/')
        val plain = stem(track.originalName.ifBlank { track.title })
        return exact.sortedWith(compareByDescending<WorkAsset> { asset ->
            directory.isNotBlank() && asset.relativePath.substringBeforeLast('/', "").split('/').any {
                it.equals(directory, true)
            }
        }.thenByDescending { stem(it.title) == plain })
    }
    fun number(name: String) = SubtitlePatterns.leadingIndex.find(stem(name))?.groupValues?.get(1)?.toIntOrNull()
    val prefix = number(track.originalName.ifBlank { track.title })
    if (prefix != null && tracks.count { number(it.originalName.ifBlank { it.title }) == prefix } == 1) {
        val numbered = subtitles.filter { number(it.title) == prefix }
        if (numbered.isNotEmpty()) return numbered
    }
    return if (tracks.size == 1 && subtitles.size == 1) subtitles else emptyList()
}
