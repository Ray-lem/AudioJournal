package local.audiojournal

import java.time.YearMonth
import java.time.ZoneId

internal fun listeningCalendar(
    month: YearMonth, zone: ZoneId, intervals: Iterable<Pair<Long, Long>>
): LongArray {
    val days = LongArray(month.lengthOfMonth())
    val boundaries = LongArray(days.size + 1) { index ->
        month.atDay(1).plusDays(index.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
    }
    for ((start, finish) in intervals) {
        var cursor = maxOf(start, boundaries.first())
        val end = minOf(finish, boundaries.last())
        while (cursor < end) {
            val match = boundaries.binarySearch(cursor)
            var day = if (match < 0) -match - 2 else match
            while (boundaries[day + 1] <= cursor) day++
            val segmentEnd = minOf(end, boundaries[day + 1])
            days[day] += segmentEnd - cursor
            cursor = segmentEnd
        }
    }
    return days
}

internal data class AlbumListening(val album: Album, val millis: Long)

internal fun topAlbums(tracks: List<TrackTime>, albums: List<Album>): List<AlbumListening> =
    tracks.filter { it.track.albumId != null }.groupBy { it.track.albumId }
        .let { grouped ->
            albums.mapNotNull { album ->
                grouped[album.id]?.let { AlbumListening(album, it.sumOf { time -> time.millis }) }
            }
        }.sortedWith(compareByDescending<AlbumListening> { it.millis }.thenBy { it.album.title }).take(3)
