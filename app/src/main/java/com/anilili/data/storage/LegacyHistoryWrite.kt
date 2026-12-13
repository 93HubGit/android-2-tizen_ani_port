package com.anilili.data.storage

import com.anilili.data.library.*
import com.anilili.data.model.legacyAndroidAnimeRef
import com.anilili.data.privacy.IncognitoMode
import kotlinx.serialization.json.*

/** Explicit replacement for playback start/manual edits; ticks use checkpointLegacyEpisode. */
internal fun MediaDatabase.Transaction.upsertLegacyHistory(
    account: AccountScope, entry: HistoryEntry, automatic: Boolean, privateSession: Boolean, preserveClocks: Boolean = false,
): Boolean {
    requireLocalMutation(); requireAccountScope(account)
    if (automatic && (privateSession || IncognitoMode.on)) return false
    val state = legacyLibraryState()
    val previousHistory = state.history.firstOrNull { it.anilistId == entry.anilistId }
    val ref = legacyAndroidAnimeRef(entry.anilistId)
    val key = "${ref.kind}:${ref.mediaKey}"
    val previous = entity(LocalCollection.LIBRARY, key)?.value.orEmpty()
    val ordinal = legacyOrdinal(entry.episodeNumber)
    val now = System.currentTimeMillis()
    val resumes = linkedMapOf<String, Pair<Double, EpisodeResume>>()
    entry.resumePoints.forEach { (raw, clock) ->
        val number = raw.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid legacy resume key")
        require(resumes.put(legacyOrdinal(number), number to clock) == null) { "Ambiguous legacy resume keys" }
    }
    require(entry.positionMs in 0..MAX_JSON_INTEGER && entry.durationMs in 0..MAX_JSON_INTEGER)
    val display = resumes.values.filter { it.second.positionMs > 0 && !entry.isEpisodeWatched(it.first) }
        .sortedByDescending { it.first }.take(MAX_RESUME_POINTS).map { legacyOrdinal(it.first) }.toSet()
    if (ordinal !in resumes) resumes[ordinal] = entry.episodeNumber to EpisodeResume(entry.positionMs, entry.durationMs)
    put(LocalEntity(LocalCollection.LIBRARY, JsonObject(previous - "legacyWatchedBefore" + buildJsonObject {
        put("ref", previous["ref"] ?: storageJson.encodeToJsonElement(ref))
        put("title", entry.title); put("poster", entry.cover?.let(::JsonPrimitive) ?: JsonNull)
        put("currentUnitId", "legacy-episode:$ordinal"); put("updatedAt", now)
        entry.inferredWatchedBefore?.let { put("legacyWatchedBefore", legacyOrdinal(it)) }
    })))
    val numbers = entry.watchedEpisodes + entry.unwatchedEpisodes + resumes.values.map { it.first } +
        previousHistory?.watchedEpisodes.orEmpty() + previousHistory?.unwatchedEpisodes.orEmpty() +
        previousHistory?.resumePoints.orEmpty().keys.map { it.toDouble() }
    for (number in numbers) {
        val unitOrdinal = legacyOrdinal(number)
        val unitId = "legacy-episode:$unitOrdinal"
        val old = entity(LocalCollection.PROGRESS, "$key:unit:$unitId")?.value.orEmpty()
        put(LocalEntity(LocalCollection.PROGRESS, JsonObject(old + buildJsonObject {
            put("ref", old["ref"] ?: previous["ref"] ?: storageJson.encodeToJsonElement(ref))
            put("unitId", unitId); put("displayOrdinal", unitOrdinal); put("completed", number in entry.watchedEpisodes); put("updatedAt", now)
            resumes[unitOrdinal]?.second?.let { clock ->
                put("positionMs", if (preserveClocks) old["positionMs"] ?: JsonPrimitive(clock.positionMs) else JsonPrimitive(clock.positionMs))
                put("durationMs", if (preserveClocks) old["durationMs"] ?: JsonPrimitive(clock.durationMs) else JsonPrimitive(clock.durationMs))
            }
        })))
        put(legacyLocalRow("unit", entry.anilistId) {
            put("unitId", unitId); put("watched", number in entry.watchedEpisodes); put("unwatched", number in entry.unwatchedEpisodes)
            put("resumeKey", if (unitOrdinal in display) JsonPrimitive(unitOrdinal) else JsonNull)
        })
    }
    put(legacyLocalRow("history", entry.anilistId) {
        put("title", entry.title); put("poster", entry.cover?.let(::JsonPrimitive) ?: JsonNull)
        put("episodeTitle", entry.episodeTitle?.let(::JsonPrimitive) ?: JsonNull)
        put("provider", entry.provider); put("category", entry.category); put("fromRemote", entry.fromRemote)
        put("position", 0); put("updatedAt", now)
    })
    val ordered = sortHistoryLatestFirst(listOf(entry.copy(updatedAt = now)) + state.history.filter { it.anilistId != entry.anilistId })
    val retained = ordered.take(LibraryStore.MAX_HISTORY)
    for ((position, row) in retained.withIndex()) {
        val metadata = requireNotNull(entity(LocalCollection.ANIME_LOCAL, "history:${row.anilistId}"))
        put(LocalEntity(metadata.collection, JsonObject(metadata.value + ("position" to JsonPrimitive(position)))))
    }
    val evicted = ordered.drop(LibraryStore.MAX_HISTORY).map { it.anilistId }.toSet()
    if (evicted.isNotEmpty()) removeLegacyHistory(account, evicted)
    remove(LocalCollection.ANIME_LOCAL, "dismissal:${entry.anilistId}")
    return true
}
