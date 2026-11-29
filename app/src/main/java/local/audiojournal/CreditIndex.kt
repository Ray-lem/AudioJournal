package local.audiojournal

import java.util.Locale

internal fun workVoiceActors(work: Album, tracks: List<Track>): List<String> =
    if (work.hasWorkActors) voiceActorNames(work.info.actors)
    else tracks.flatMap { voiceActorNames(it.artist) }.distinct()

internal data class CreditEntry(
    val name: String, val works: List<Album>, val unfiled: List<Track>,
    val listeningMillis: Long,
) {
    fun matches(query: String): Boolean =
        name.contains(query.trim(), ignoreCase = true)
}

internal fun creditIndex(
    works: List<Album>, tracks: List<Track>, history: List<TrackTime>, circles: Boolean
): List<CreditEntry> {
    val worksById = works.associateBy { it.id }
    val groupedTracks = tracks.groupBy { it.albumId }
    val times = history.associate { it.track.id to it.millis }
    val credited = mutableMapOf<String, CreditAccumulator>()
    fun entry(name: String) = credited.getOrPut(name.lowercase(Locale.ROOT)) {
        CreditAccumulator(name)
    }
    val workNames = works.associate { work ->
        val names = if (circles) listOf(work.info.circle.trim()).filter { it.isNotEmpty() }
        else workVoiceActors(work, groupedTracks[work.id].orEmpty())
        names.forEach { entry(it).works.add(work) }
        work.id to names
    }
    for (track in tracks) {
        val work = track.albumId?.let(worksById::get)
        val names = if (circles) work?.let { workNames[it.id] }.orEmpty()
        else voiceActorNames(track.artist).ifEmpty { work?.let { workNames[it.id] }.orEmpty() }
        names.distinctBy { it.lowercase(Locale.ROOT) }.forEach { name ->
            val row = entry(name)
            if (work != null) row.works.add(work) else row.unfiled.add(track)
            row.listening += times[track.id] ?: 0L
        }
    }
    return credited.values.map {
        CreditEntry(it.name, it.works.toList(), it.unfiled.toList(), it.listening)
    }.sortedWith(compareByDescending<CreditEntry> { it.listeningMillis }.thenBy { it.name })
}

private class CreditAccumulator(val name: String) {
    val works = linkedSetOf<Album>()
    val unfiled = mutableListOf<Track>()
    var listening = 0L
}

internal fun trackLength(millis: Long): String {
    if (millis <= 0L) return "—:—"
    val seconds = millis / 1000
    val minutes = seconds / 60
    val tail = (seconds % 60).toString().padStart(2, '0')
    return if (minutes < 60) "$minutes:$tail"
    else "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}:$tail"
}
