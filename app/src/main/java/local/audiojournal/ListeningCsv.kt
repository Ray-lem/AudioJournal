package local.audiojournal

import java.io.Writer
import java.time.YearMonth

fun voiceActorStats(tracks: List<TrackTime>): Map<String, List<TrackTime>> =
    tracks.flatMap { track ->
        voiceActorNames(track.track.artist).ifEmpty { listOf("") }.map { it to track }
    }.groupBy({ it.first }, { it.second })

fun writeListeningCsv(
    output: Writer, month: YearMonth, tracks: List<TrackTime>, albums: Map<String, String>
) {
    // The UTF-8 BOM lets spreadsheet applications open Chinese and Japanese names directly.
    output.write("\uFEFF")
    fun row(vararg columns: Any) {
        val line = columns.joinToString(",") { value ->
            if (value is Number) value.toString() else {
                val text = value.toString()
                val first = text.trimStart().firstOrNull()
                val safe = if (first in listOf('=', '+', '-', '@')) "'$text" else text
                "\"" + safe.replace("\"", "\"\"") + "\""
            }
        }
        output.write(line + "\r\n")
    }
    row("月份", "统计类型", "作品", "音轨", "声优", "收听秒数")
    fun seconds(millis: Long) = millis.toBigDecimal().movePointLeft(3)
    row(month, "月度总计", "", "", "", seconds(tracks.sumOf { it.millis }))
    tracks.forEach { entry ->
        row(month, "按音轨", entry.track.albumId?.let(albums::get).orEmpty(), entry.track.title,
            voiceActorNames(entry.track.artist).joinToString("；"), seconds(entry.millis))
    }
    voiceActorStats(tracks).forEach { (name, items) ->
        row(month, "按声优", "", "", name, seconds(items.sumOf { it.millis }))
    }
}
