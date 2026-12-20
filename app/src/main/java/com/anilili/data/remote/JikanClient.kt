package com.anilili.data.remote

import com.anilili.data.model.ContentClassification
import com.anilili.data.model.reportedContentClassification
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Jikan (MyAnimeList) episode filler flags and exact-title catalogue content advisories.
 */
class JikanClient(
    private val client: OkHttpClient,
    private val json: Json,
) {
    private val ratingClient = client.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES)
        .authenticator(okhttp3.Authenticator.NONE).proxyAuthenticator(okhttp3.Authenticator.NONE)
        .followRedirects(false).followSslRedirects(false).callTimeout(10, TimeUnit.SECONDS).build()

    /** MAL's own catalogue advisory; it is not proof of an MPA/broadcaster certification. */
    suspend fun contentClassification(malId: Int): ContentClassification? = withContext(Dispatchers.IO) {
        require(malId > 0)
        val request = Request.Builder().url("https://api.jikan.moe/v4/anime/$malId").header("Accept", "application/json").build()
        ratingClient.newCall(request).readCancellable { response ->
            if (response.code == 404) return@readCancellable null
            if (response.code != 200 || response.request.url != request.url) throw IOException("Content rating metadata unavailable")
            val body = response.body
            require(body.contentLength() <= MAX_RATING_BYTES)
            val output = ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer, 0, minOf(buffer.size, MAX_RATING_BYTES + 1 - output.size()))
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    require(output.size() <= MAX_RATING_BYTES)
                }
            }
            val data = json.parseToJsonElement(output.toString("UTF-8")).jsonObject["data"]?.jsonObject
                ?: throw IOException("Content rating metadata missing")
            val id = data["mal_id"]?.jsonPrimitive
            require(id != null && !id.isString && id.intOrNull == malId) { "Content rating title mismatch" }
            val rating = data["rating"]?.jsonPrimitive
            require(rating == null || rating.isString || rating.contentOrNull == null)
            reportedContentClassification(rating?.contentOrNull, "MyAnimeList", "catalogue-advisory")
                ?.takeIf { it.label in setOf("G", "PG", "PG-13", "R", "R+", "Rx") }
        }
    }
    /**
     * Episode numbers marked as filler on MAL. Empty when the title has none.
     *
     * Throws when any page fails rather than answering with what it has: the answer is cached for a
     * week, and a Jikan outage (it answers 504 whenever MAL refuses it) used to be stored as
     * "no filler" — or as the first page's fillers only — for that whole week.
     */
    fun fillerEpisodes(malId: Int): Set<Int> {
        val fillers = mutableSetOf<Int>()
        var page = 1
        while (page <= MAX_PAGES) {
            // Jikan allows three requests a second; a long series is a dozen pages back to back.
            if (page > 1) Thread.sleep(PAGE_SPACING_MS)
            val request = Request.Builder()
                .url("https://api.jikan.moe/v4/anime/$malId/episodes?page=$page")
                .header("Accept", "application/json")
                .build()
            val root = client.newCall(request).execute().use { response ->
                // MAL has no episode list for this id: an answer, not a failure.
                if (response.code == 404) return fillers
                if (!response.isSuccessful) error("Jikan HTTP ${response.code}")
                json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
            }
            val episodes = root["data"]?.jsonArray ?: break
            episodes.forEach { element ->
                val episode = element.jsonObject
                if (episode["filler"]?.jsonPrimitive?.booleanOrNull == true) {
                    episode["mal_id"]?.jsonPrimitive?.intOrNull?.let(fillers::add)
                }
            }
            val hasNext = root["pagination"]?.jsonObject
                ?.get("has_next_page")?.jsonPrimitive?.booleanOrNull ?: false
            if (!hasNext) break
            page++
        }
        return fillers
    }

    private companion object {
        const val MAX_RATING_BYTES = 512 * 1024
        // 100 episodes per page; 15 pages covers the longest running series that matter.
        const val MAX_PAGES = 15
        const val PAGE_SPACING_MS = 400L
    }
}
