package com.anilili.data.extensions.fixture

import android.app.Application
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.*
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.ForwardingSource
import okio.buffer
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** These compiled classes are copied into a real JVM JAR, then loaded by a separate child loader. */
class TrustedMihonFixtureFactory : SourceFactory {
    override fun createSources(): List<Source> {
        val application = Injekt.get<Application>()
        MihonFixtureCapture.application = application
        return when (application.getSharedPreferences("mihon_fixture", 0).getString("mode", "normal")) {
            "empty" -> emptyList()
            "duplicate" -> listOf(MangaSource(), MangaSource())
            "foreign" -> listOf(requireNotNull(MihonFixtureCapture.foreign))
            "large" -> List(129) { MangaSource(it + 1L) }
            "images" -> listOf(ImageSource(), MangaSource(9_007_199_254_740_994L))
            "settings" -> listOf(SettingsSource(), MangaSource(9_007_199_254_740_994L))
            else -> listOf(MangaSource(), MangaSource(9_007_199_254_740_994L))
        }
    }
    class ImageSource : HttpSource() {
        private val delegate = MangaSource()
        private var manga: String? = null
        override val id get() = delegate.id
        override val name get() = delegate.name
        override val lang = "en"
        override val supportsLatest = false
        override val baseUrl = "https://images.example"
        override suspend fun getPopularManga(page: Int) = delegate.getPopularManga(page)
        override suspend fun getLatestUpdates(page: Int) = delegate.getLatestUpdates(page)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) = delegate.getSearchManga(page, query, filters)
        override suspend fun getMangaUpdate(value: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
            manga = value.url
            return delegate.getMangaUpdate(value, chapters, fetchDetails, fetchChapters)
        }
        class ImagePage(index: Int, url: String, image: String?, val nonce: String) : Page(index, url, image)
        override suspend fun getPageList(chapter: SChapter): List<Page> {
            check(manga != null && chapter.memo["manga"] == JsonPrimitive(manga))
            val revision = MihonFixtureCapture.imageRevision
            val pages = listOf(ImagePage(99, "$baseUrl/page/a", if (revision == 0) null else "$baseUrl/image/a?revision=$revision", "alpha"),
                ImagePage(3, "$baseUrl/page/b", "$baseUrl/image/b?revision=$revision", "beta"))
            return if (MihonFixtureCapture.reversePages) pages.reversed() else pages
        }
        override suspend fun getImageUrl(page: Page): String {
            MihonFixtureCapture.imageUrlsResolved.incrementAndGet()
            MihonFixtureCapture.imageEntered?.complete(Unit); MihonFixtureCapture.imageGate?.await()
            return "$baseUrl/image/a"
        }
        override fun imageRequest(page: Page): Request {
            val original = page as ImagePage
            return Request.Builder().url(requireNotNull(original.imageUrl))
                .header("X-Fixture-Page", original.nonce).post(original.nonce.toRequestBody()).build()
        }
        override val client by lazy { super.client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            MihonFixtureCapture.imageRequests.add("${request.method}:${request.url.encodedPath}:${request.header("X-Fixture-Page")}")
            val body = MihonFixtureCapture.imageBytes.toResponseBody("image/png".toMediaType())
            val input = object : ForwardingSource(body.source()) {
                private var closed = false
                override fun close() { if (!closed) { closed = true; MihonFixtureCapture.imageBodiesClosed.incrementAndGet() }; super.close() }
            }.buffer()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(object : ResponseBody() {
                    override fun contentType() = body.contentType()
                    override fun contentLength() = body.contentLength()
                    override fun source() = input
                }).build()
        }.build() }
    }
    class SettingsSource : MangaSource(), ConfigurableSource {
        override fun setupPreferenceScreen(screen: androidx.preference.PreferenceScreen) {
            val prefs = getSourcePreferences()
            screen.addPreference(androidx.preference.EditTextPreference(screen.context).apply {
                key = "setting"; title = "Fixture setting"
                onPreferenceChangeListener = androidx.preference.Preference.OnPreferenceChangeListener { _, value ->
                    check(Injekt.get<Application>().getSharedPreferences("source_${this@SettingsSource.id}", 0).getString("existing", null) == "original")
                    prefs.edit().putString("callback", "owned").commit()
                    value != "reject"
                }
                summaryProvider = androidx.preference.Preference.SummaryProvider<androidx.preference.EditTextPreference> {
                    Injekt.get<Application>().getSharedPreferences("source_${this@SettingsSource.id}", 0).getString("existing", null)
                }
            })
        }
    }
    open class MangaSource(private val sourceId: Long = 9_007_199_254_740_993L) : Source {
        private var calls = 0
        override val id get() = MihonFixtureCapture.idOverride ?: sourceId
        override val name get() = Injekt.get<Application>().getSharedPreferences("mihon_fixture", 0).getString("label", "Fixture")!!
        override val lang = "en"
        override val supportsLatest = false
        override suspend fun getPopularManga(page: Int): MangasPage {
            val call = ++calls
            return MangasPage(listOf(SMangaImpl().apply {
                title = name; url = "/manga/$page"; memo = buildJsonObject { put("fixtureContext", true); put("calls", call) }
            }), false)
        }
        override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
            if (query == "fixture-failure") error("Fixture source failure")
            MihonFixtureCapture.searchEntered?.complete(Unit)
            MihonFixtureCapture.searchGate?.await()
            return getPopularManga(page)
        }
        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
            check(manga.memo["fixtureContext"] == JsonPrimitive(true))
            val details = manga.copy().apply { if (fetchDetails) description = "Owned source details" }
            val updated = if (fetchChapters) listOf(SChapter.create().apply {
                url = manga.url + "/chapter-1.5"; name = "Chapter 1.5"; chapter_number = 1.5f
                memo = buildJsonObject { put("manga", manga.url) }
            }) else chapters
            return SMangaUpdate(details, updated)
        }
        override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()
    }
}
