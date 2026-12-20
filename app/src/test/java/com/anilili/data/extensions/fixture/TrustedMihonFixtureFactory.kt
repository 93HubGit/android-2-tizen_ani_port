package com.anilili.data.extensions.fixture

import android.app.Application
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.*
import kotlinx.serialization.json.*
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
            else -> listOf(MangaSource(), MangaSource(9_007_199_254_740_994L))
        }
    }
    class MangaSource(private val sourceId: Long = 9_007_199_254_740_993L) : Source {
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
