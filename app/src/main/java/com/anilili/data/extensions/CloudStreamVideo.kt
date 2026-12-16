@file:OptIn(com.lagradost.cloudstream3.Prerelease::class, com.lagradost.cloudstream3.InternalAPI::class, kotlin.uuid.ExperimentalUuidApi::class)

package com.anilili.data.extensions

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkPlayList
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl

private class NativeVideoLink(val value: JsonObject, val drm: SourceVideoDrm?, val parts: List<SourceVideoPart>, val audio: List<SourceVideoAudioTrack>)

/** Typed SDK conversion retains subtitle headers outside the script JSON contract. */
internal suspend fun cloudStreamVideo(api: MainAPI, arguments: JsonArray): List<SourceVideoSource> {
    require(arguments.size in 1..2)
    val locator = arguments[0].extensionString(8192)
    val data = CloudStreamLocator.unit(locator)
    val audio = CloudStreamLocator.unitAudio(locator)
    val requested = arguments.getOrNull(1)?.extensionObject()?.sourceText("category", 3)
    require(requested == null || requested in setOf("sub", "dub"))
    require(audio == null || requested == null || requested == audio) { "Native unit audio selection changed" }
    val operation = currentCoroutineContext()
    val lock = Any()
    val links = mutableListOf<NativeVideoLink>()
    val subtitles = mutableListOf<SourceVideoSubtitle>()
    var finished = false
    var bytes = 0L
    fun account(value: JsonElement) {
        bytes += extensionCanonical(value).size
        require(bytes <= 4L * 1024 * 1024) { "Native video metadata limit" }
    }
    val ok = api.loadLinks(data, false, { subtitle -> synchronized(lock) {
        operation.ensureActive(); check(!finished); require(subtitles.size < 256)
        val url = subtitle.url.also { require(it.length <= 8192); requireSourceUrl(it.toHttpUrl()) }
        val language = JsonPrimitive(subtitle.lang).extensionString(128)
        val rawHeaders = JsonObject(subtitle.headers.orEmpty().toMap().mapValues { JsonPrimitive(it.value) })
        val headers = sourceRequestHeaders(rawHeaders)
        account(buildJsonObject { put("url", url); put("lang", language); put("headers", rawHeaders) })
        subtitles += SourceVideoSubtitle(url, language, null, null, null, false, headers)
    } }, { link -> synchronized(lock) {
        operation.ensureActive(); check(!finished); require(links.size < 500)
        val drm = (link as? DrmExtractorLink)?.let {
            val uuid = java.util.UUID.fromString(it.uuid.toString())
            val license = it.licenseUrl
            if (!license.isNullOrBlank()) {
                require(it.kid.isNullOrBlank() && it.key.isNullOrBlank()) { "Native DRM specifies conflicting inline and license delivery" }
                SourceLicenseDrm.fromNative(uuid, license, it.getAllHeaders(), it.keyRequestParameters)
            } else SourceInlineClearKey.fromNative(uuid, it.kid, it.key, it.kty, it.keyRequestParameters)
        }
        require(link.type in setOf(ExtractorLinkType.M3U8, ExtractorLinkType.DASH, ExtractorLinkType.VIDEO)) { "Native stream needs additional typed capabilities" }
        val commonHeaders = sourceRequestHeaders(JsonObject(link.getAllHeaders().toMap().mapValues { JsonPrimitive(it.value) }))
        val parts = (link as? ExtractorLinkPlayList)?.playlist?.let { playlist ->
            require(playlist.size in 1..128)
            playlist.map { SourceVideoPart(it.url, it.durationUs, commonHeaders) }
        }.orEmpty()
        require(link.audioTracks.size <= 16)
        val audioTracks = link.audioTracks.toList().map { track ->
            SourceVideoAudioTrack(track.url, sourceRequestHeaders(JsonObject(track.headers.orEmpty().toMap().mapValues { JsonPrimitive(it.value) })))
        }
        account(buildJsonObject {
            put("parts", JsonArray(parts.map { buildJsonObject { put("url", it.url); put("durationUs", it.durationUs) } }))
            put("audio", JsonArray(audioTracks.map { track -> buildJsonObject {
                put("url", track.url); put("headers", JsonObject(track.headers.names().associateWith { JsonPrimitive(track.headers.values(it).joinToString(", ")) }))
            } }))
        })
        val row = buildJsonObject {
            put("url", parts.firstOrNull()?.url ?: link.url); put("label", link.name); audio?.let { put("kind", it) }
            if (link.quality > 0 && link.quality != 400) put("quality", "${link.quality}p")
            put("container", when (link.type) { ExtractorLinkType.M3U8 -> "hls"; ExtractorLinkType.DASH -> "dash"; else -> "mp4" })
            put("headers", JsonObject(link.getAllHeaders().toMap().mapValues { JsonPrimitive(it.value) }))
        }
        account(row); bytes += drm?.metadataBytes ?: 0L; require(bytes <= 4L * 1024 * 1024) { "Native video metadata limit" }
        links += NativeVideoLink(row, drm, parts, audioTracks)
    } })
    operation.ensureActive()
    val snapshot = synchronized(lock) {
        finished = true
        check(ok || links.isNotEmpty()) { "Native source could not resolve playback" }
        require(links.size.toLong() * subtitles.size + links.sumOf { it.parts.size.toLong() + it.audio.size } <= 2000) { "Native video reference limit" }
        Triple(JsonArray(links.map { it.value }), subtitles.toList(), links.toList())
    }
    return decodeSourceVideoSources(snapshot.first).mapIndexed { index, video ->
        SourceVideoSource(video.url, video.quality, video.label, video.container, video.headers, video.audio,
            video.audioLanguage, snapshot.second, video.subtitleSkewSeconds, video.subtitleSkewAfterSeconds,
            snapshot.third[index].drm, snapshot.third[index].parts, snapshot.third[index].audio)
    }
}
