package com.anilili.data.remote

import java.io.IOException
import java.util.LinkedHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Studio membership only. Cache complete ID sets within the original visibility scope. */
internal class StudioMediaCatalog(
    private val post: suspend (String, JsonObject) -> String,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val maxPages: Int = 200,
    private val maxEntries: Int = 8,
    private val ttlMs: Long = 6 * 60 * 60 * 1000L,
) {
    private class Cached(val ids: List<Int>, val savedAt: Long)
    private data class Key(val studioId: Int, val scope: Any?) { override fun toString() = "StudioMembershipScope" }
    private val cache = LinkedHashMap<Key, Cached>(8, 0.75f, true)
    private val lock = Mutex()
    init { require(maxPages in 1..200 && maxEntries in 1..32 && ttlMs in 1..7 * 24 * 60 * 60 * 1000L) }

    suspend fun ids(studioId: Int, scope: Any? = null, refresh: Boolean = false, requireCurrent: () -> Unit = {}): List<Int> = lock.withLock {
        currentCoroutineContext().ensureActive()
        requireCurrent()
        require(studioId > 0)
        val key = Key(studioId, scope)
        val time = now()
        val old = cache.entries.iterator()
        while (old.hasNext()) if (time - old.next().value.savedAt !in 0 until ttlMs) old.remove()
        if (!refresh) cache[key]?.let { return@withLock it.ids }
        val ids = linkedSetOf<Int>()
        var next = 1
        while (next <= maxPages) {
            currentCoroutineContext().ensureActive()
            requireCurrent()
            // Keep the existing bounded 20-alias transport, but continue past its first500 titles.
            val pages = next..minOf(next + 19, maxPages)
            val fields = pages.joinToString("\n") { page ->
                "p$page: media(page: $page, perPage: 25, sort: [ID]) { pageInfo { currentPage hasNextPage } nodes { id } }"
            }
            val query = "query(\$studioId: Int!) { Studio(id: \$studioId) { id $fields } }"
            val response = post(query, buildJsonObject { put("studioId", studioId) })
            currentCoroutineContext().ensureActive()
            requireCurrent()
            if (response.length > 1024 * 1024) throw IOException("Studio catalogue response is too large")
            val root = Json.parseToJsonElement(response) as? JsonObject ?: incomplete()
            if (root["errors"]?.takeUnless { it == JsonNull }?.let { it !is JsonArray || it.isNotEmpty() } == true) incomplete()
            val studio = (root["data"] as? JsonObject)?.get("Studio") as? JsonObject ?: incomplete()
            if (integer(studio["id"]) != studioId) incomplete()
            for (page in pages) {
                val connection = studio["p$page"] as? JsonObject ?: incomplete()
                val info = connection["pageInfo"] as? JsonObject ?: incomplete()
                if (integer(info["currentPage"]) != page) incomplete()
                val more = (info["hasNextPage"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: incomplete()
                val nodes = connection["nodes"] as? JsonArray ?: incomplete()
                if (nodes.size > 25 || (more && nodes.isEmpty())) incomplete()
                val before = ids.size
                for (node in nodes) ids += integer((node as? JsonObject)?.get("id"))
                if (!more) {
                    currentCoroutineContext().ensureActive()
                    requireCurrent()
                    return@withLock ids.toList().also { complete ->
                        cache[key] = Cached(complete, now())
                        while (cache.size > maxEntries) cache.entries.iterator().also { it.next(); it.remove() }
                    }
                }
                if (ids.size == before) incomplete()
            }
            next = pages.last + 1
        }
        // A limit is an incomplete filter, not evidence that later titles do not exist.
        throw IOException("This studio exceeds the current catalogue pagination limit. Try another filter or retry later.")
    }

    private fun integer(value: JsonElement?): Int = (value as? JsonPrimitive)?.takeUnless { it.isString }
        ?.intOrNull?.takeIf { it > 0 } ?: incomplete()
    private fun incomplete(): Nothing = throw IOException("The studio catalogue could not be loaded completely. Please retry.")
}
