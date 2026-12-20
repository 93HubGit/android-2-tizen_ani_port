@file:Suppress("DEPRECATION")

package com.anilili.data.extensions

import android.app.Application
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.model.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import rx.Observable
import rx.subscriptions.Subscriptions

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class MihonSourceApiTest {
    private fun manga() = SManga.create().apply {
        url = "/series/exact"; title = "Fixture"; memo = buildJsonObject { put("fixture", "private-title-state") }
    }
    private fun chapter() = SChapter.create().apply {
        url = "/chapter/exact"; name = "Extra 1.5"; chapter_number = 1.5f
        memo = buildJsonObject { put("fixture", "private-chapter-state") }
    }

    private open inner class LegacyFixture : CatalogueSource {
        override val id = 9124545289113350724L
        override val name = "Fixture"
        override val lang = "en"
        override val supportsLatest = true
        override fun fetchPopularManga(page: Int): Observable<MangasPage> = Observable.just(MangasPage(listOf(manga()), page == 1))
        override fun fetchLatestUpdates(page: Int): Observable<MangasPage> = fetchPopularManga(page)
        override fun fetchSearchManga(page: Int, query: String, filters: FilterList): Observable<MangasPage> = fetchPopularManga(page)
        override fun fetchMangaDetails(manga: SManga): Observable<SManga> = Observable.just(manga.copy().apply { description = "Details" })
        override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> = Observable.just(listOf(chapter()))
        override fun fetchPageList(chapter: SChapter): Observable<List<Page>> = Observable.just(listOf(Page(9, imageUrl = "https://images.example/first.png"), Page(0, "/second")))
    }

    @Test fun legacyRxSourcesKeepTheirCombinedUpdateFlagsMemoAndFractionalChapters() = runBlocking<Unit> {
        val source = LegacyFixture()
        val original = manga(); val existing = listOf(chapter())
        val noFetch = source.getMangaUpdate(original, existing, fetchDetails = false, fetchChapters = false)
        assertSame(original, noFetch.manga); assertSame(existing, noFetch.chapters)
        val result = source.getMangaUpdate(original, existing, fetchDetails = true, fetchChapters = true)
        assertEquals("Details", result.manga.description); assertEquals(original.memo, result.manga.memo)
        assertEquals(1.5f, result.chapters.single().chapter_number)
        assertEquals(existing.single().memo, result.chapters.single().memo)
        assertEquals("/chapter/exact", result.chapters.single().url)
        val pages = source.getPageList(result.chapters.single())
        assertEquals(listOf(9, 0), pages.map { it.index }); assertNull(pages[1].imageUrl)
    }

    @Test fun modernFactorySourcesUseSuspendCallsWithoutRequiringLegacyOverrides() = runBlocking<Unit> {
        fun modern(language: String, sourceId: Long) = object : Source {
            override val id = sourceId
            override val name = "Shared name"
            override val lang = language
            override val supportsLatest = true
            override fun getFilterList() = FilterList(object : Filter.CheckBox("Default on", true) {})
            override suspend fun getPopularManga(page: Int) = MangasPage(listOf(manga()), page == 1)
            override suspend fun getLatestUpdates(page: Int) = getPopularManga(page)
            override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
                check((filters.single() as Filter.CheckBox).state)
                check(query == "fixture")
                return getPopularManga(page)
            }
            override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) =
                SMangaUpdate(manga, if (fetchChapters) listOf(chapter()) else chapters)
            override suspend fun getPageList(chapter: SChapter) = listOf(Page(0, imageUrl = "https://images.example/page.png"))
        }
        val factory = object : SourceFactory {
            override fun createSources() = listOf(modern("en", 9124545289113350724L), modern("es", 2311891545723109443L))
        }
        val sources = factory.createSources()
        assertEquals(listOf("en", "es"), sources.map { it.lang })
        assertEquals(listOf(9124545289113350724L, 2311891545723109443L), sources.map { it.id })
        for (source in sources) {
            assertTrue(source.getSearchManga(1, "fixture", source.getFilterList()).hasNextPage)
            assertFalse(source.getLatestUpdates(2).hasNextPage)
            assertEquals("/series/exact", source.getPopularManga(1).mangas.single().url)
            assertEquals(1, source.getPageList(chapter()).size)
        }
    }

    @Test fun cancellingALegacySourceUnsubscribesInsteadOfLeavingItsOperationAlive() = runBlocking<Unit> {
        val subscribed = AtomicBoolean()
        val unsubscribed = AtomicBoolean()
        val source = object : LegacyFixture() {
            override fun fetchSearchManga(page: Int, query: String, filters: FilterList): Observable<MangasPage> = Observable.create { subscriber ->
                subscribed.set(true)
                subscriber.add(Subscriptions.create { unsubscribed.set(true) })
            }
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { source.getSearchManga(1, "fixture", source.getFilterList()) }
        assertTrue(subscribed.get()); assertFalse(job.isCompleted)
        job.cancelAndJoin()
        assertTrue(unsubscribed.get()); assertTrue(job.isCancelled)
    }

    @Test fun sourceFailuresPropagateInsteadOfBeingReportedAsSuccessfulEmptyPages() = runBlocking<Unit> {
        val failure = IllegalStateException("fixture source failed")
        val source = object : LegacyFixture() {
            override fun fetchPopularManga(page: Int): Observable<MangasPage> = Observable.error(failure)
        }
        val actual = runCatching { source.getPopularManga(1) }.exceptionOrNull()
        assertTrue(actual is IllegalStateException)
        assertEquals(failure.message, actual!!.message)
        // Coroutine stack recovery may copy the exception while retaining its original cause.
        assertTrue(actual === failure || actual.cause === failure)
        // Keep Kotlin's compatibility bridges for plugins built before JVM default methods.
        assertNotNull(Class.forName("eu.kanade.tachiyomi.source.Source\$DefaultImpls")
            .getDeclaredMethod("getLang", Source::class.java))
    }

    @Test fun everyImportedApiAndLicenceMatchesItsPinnedOriginalReceipt() {
        val root = generateSequence(File(".").canonicalFile) { it.parentFile }.first { File(it, "mihon-runtime/UPSTREAM.json").isFile }
        val manifest = Json.parseToJsonElement(File(root, "mihon-runtime/UPSTREAM.json").readText()).jsonObject
        assertEquals("af188c7e581e71fdb0599ac6962f1a7269f36101", manifest.getValue("upstreamCommit").jsonPrimitive.content)
        val rows = manifest.getValue("files").jsonArray
        assertEquals(34, rows.size)
        rows.forEach { value ->
            val row = value.jsonObject
            assertTrue(EXTENSION_HASH.matches(row.getValue("originalSha256").jsonPrimitive.content))
            assertEquals(row.getValue("adaptedSha256").jsonPrimitive.content,
                extensionSha256(File(root, row.getValue("target").jsonPrimitive.content).readBytes()))
        }
    }
}
