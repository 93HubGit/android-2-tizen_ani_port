package com.anilili.data.storage

import com.anilili.data.library.WatchlistEntry
import com.anilili.data.model.legacyAndroidAnimeRef
import kotlinx.serialization.json.*

/** Queue delivery before returning; external work follows the successful commit. */
internal fun MediaDatabase.Transaction.changeLegacySaves(
    account: AccountScope, additions: List<WatchlistEntry>, removals: Set<Int>, queueDelivery: Boolean,
): Set<Int> {
    requireLocalMutation(); requireAccountScope(account)
    require(additions.none { it.anilistId in removals })
    val state = legacyLibraryState()
    val existingIds = state.watchlist.map { it.anilistId }.toSet()
    val added = additions.distinctBy { it.anilistId }.filter { it.anilistId !in existingIds }
    val removed = removals.intersect(existingIds)
    val changed = added.map { it.anilistId }.toSet() + removed
    if (changed.isEmpty()) return emptySet()
    val now = System.currentTimeMillis()
    for (id in removed) {
        val ref = legacyAndroidAnimeRef(id)
        val library = requireNotNull(entity(LocalCollection.LIBRARY, "${ref.kind}:${ref.mediaKey}"))
        remove(LocalCollection.ANIME_LOCAL, "saved:$id")
        put(LocalEntity(library.collection, JsonObject(library.value - "savedAt" + ("updatedAt" to JsonPrimitive(now)))))
    }
    for (entry in added) {
        val ref = legacyAndroidAnimeRef(entry.anilistId)
        val previous = entity(LocalCollection.LIBRARY, "${ref.kind}:${ref.mediaKey}")?.value.orEmpty()
        put(LocalEntity(LocalCollection.LIBRARY, JsonObject(previous + buildJsonObject {
            put("ref", previous["ref"] ?: storageJson.encodeToJsonElement(ref))
            put("title", entry.title); put("poster", entry.cover?.let(::JsonPrimitive) ?: JsonNull)
            put("savedAt", now); put("updatedAt", now)
        })))
        put(legacyLocalRow("saved", entry.anilistId) {
            put("title", entry.title); put("poster", entry.cover?.let(::JsonPrimitive) ?: JsonNull)
            put("format", entry.format?.let(::JsonPrimitive) ?: JsonNull); put("averageScore", entry.averageScore?.let(::JsonPrimitive) ?: JsonNull)
            put("position", 0)
        })
    }
    val ordered = added + state.watchlist.filter { it.anilistId !in removed }
    for ((position, entry) in ordered.withIndex()) {
        val row = requireNotNull(entity(LocalCollection.ANIME_LOCAL, "saved:${entry.anilistId}"))
        put(LocalEntity(row.collection, JsonObject(row.value + ("position" to JsonPrimitive(position)))))
    }
    if (queueDelivery) {
        var position = state.pendingSavedSync.maxOfOrNull {
            requireNotNull(entity(LocalCollection.ANIME_LOCAL, "pending:$it")).value.getValue("position").jsonPrimitive.int
        } ?: -1
        for (id in changed.filter { it > 0 && it !in state.pendingSavedSync }) {
            check(position < Int.MAX_VALUE) { "Local saved delivery order is full" }
            put(legacyLocalRow("pending", id) { put("position", ++position) })
        }
    }
    return changed
}

/** A late acknowledgment cannot settle the opposite current saved choice. */
internal fun MediaDatabase.Transaction.settleLegacySaves(account: AccountScope, delivered: Map<Int, Boolean>): Set<Int> {
    requireLocalMutation(); requireAccountScope(account)
    require(delivered.keys.all { it > 0 })
    val state = legacyLibraryState()
    val saved = state.watchlist.map { it.anilistId }.toSet()
    val settled = state.pendingSavedSync.filter { id -> delivered[id] == (id in saved) }.toSet()
    settled.forEach { remove(LocalCollection.ANIME_LOCAL, "pending:$it") }
    return settled
}
