package com.anilili.data.extensions

import android.app.Application
import com.anilili.data.model.MediaKind
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Contract fixtures only; provider websites, Android DEX and device reading remain tester-owned. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class MihonCatalogTest {
    private class Api : Source {
        override val id = 9_007_199_254_740_993L
        override val name = "Fixture"
        override val lang = "en"
        override var supportsLatest = true
        val filters = FilterList(Filter.Header("Source default"))
        var seenPage = 0; var seenQuery = ""; var seenFilters: FilterList? = null
        var details = SManga.create().apply { description = "Updated description" }
        var chapters = listOf(chapter("/chapter/12.25", 12.25f), chapter("/special", -1f))
        var receivedMemo: JsonObject? = null
        var detailsRequested = false; var chaptersRequested = false
        override fun getFilterList() = filters
        override suspend fun getPopularManga(page: Int): MangasPage { seenPage = page; return MangasPage(listOf(manga()), true) }
        override suspend fun getLatestUpdates(page: Int): MangasPage { seenPage = page; return MangasPage(listOf(manga()), false) }
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
            seenQuery = query; seenFilters = filters; return getPopularManga(page)
        }
        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
            receivedMemo = manga.memo; detailsRequested = fetchDetails; chaptersRequested = fetchChapters
            return SMangaUpdate(if (fetchDetails) details else manga, this.chapters)
        }
        override suspend fun getPageList(chapter: SChapter): List<Page> = error("Catalogue must not eagerly fetch page lists")
    }
    private companion object {
        fun manga() = SManga.create().apply {
            url = "/original"; title = "Original title"; genre = "Action, Comedy"; status = SManga.ONGOING
            memo = buildJsonObject { put("sourceId", 9_007_199_254_740_993L) }
        }
        fun chapter(path: String, number: Float, group: String = "Group") = SChapter.create().apply {
            url = path; name = "Chapter $number"; chapter_number = number; scanlator = group; date_upload = 1_800_000_000_123L
            memo = buildJsonObject { put("privateContext", "required:$path") }
        }
    }
    private fun source(id: String = "9007199254740993") = NativeSourceDescription("a".repeat(64), null,
        NativeMihonSelector("fixture.Factory", "fixture.Source", "Fixture", id, "en"), 7,
        setOf(MediaKind.MANGA, MediaKind.COMIC), listOf("en"), setOf("search", "detail", "chapters", "pages"), "unknown-conservative", "1.6.7")
    private fun origin(source: NativeSourceDescription) = SourceCatalogOrigin("https://repository.example/index.json", source, "viewer", "b".repeat(64))
    private fun args(vararg items: JsonElement) = JsonArray(items.toList())

    @Test fun cataloguePortReceiptMatchesItsPinnedBridgeAndActualTarget() {
        val root = Json.parseToJsonElement(File("src/main/assets/extensions/PREDECESSOR.json").readText()).jsonObject
        val receipt = root.getValue("mihonCatalogPorts").jsonArray.single().jsonObject
        assertEquals("7205a0dd04703cd2136627bcee46269e7004c8a0", receipt.getValue("upstreamBlob").jsonPrimitive.content)
        assertEquals(receipt.getValue("adaptedSha256").jsonPrimitive.content,
            extensionSha256(File(receipt.getValue("target").jsonPrimitive.content.removePrefix("app/")).readBytes()))
    }

    @Test fun searchUsesActualDefaultFiltersAndReturnsBoundedOwnedCatalogueMetadata() = runBlocking<Unit> {
        val api = Api(); val source = source()
        val raw = mihonCall(api, source, SourceMethod.SEARCH, args(JsonPrimitive(""), JsonPrimitive(3)))
        assertEquals(3, api.seenPage); assertEquals("", api.seenQuery); assertSame(api.filters, api.seenFilters)
        val result = decodeSourceMediaPage(origin(source), raw)
        assertEquals(true, result.hasMore); assertEquals("Original title", result.items.single().title)
        assertEquals(MediaKind.MANGA, result.items.single().ref.kind); assertNull(result.items.single().ref.format)
        assertNull(result.items.single().isAdult)
        assertEquals(manga().memo, MihonCatalogLocator.title(source, result.items.single().locator).manga.memo)
        assertTrue(runCatching { mihonCall(api, source("42"), SourceMethod.SEARCH, args(JsonPrimitive("q"), JsonPrimitive(1))) }.isFailure)
    }

    @Test fun latestIsExplicitAndUnsupportedOrChangedSectionsAreRejected() = runBlocking<Unit> {
        val api = Api(); val source = source()
        val info = mihonCall(api, source, SourceMethod.INFO, args()).jsonObject
        val sections = info.getValue("homeSections").jsonArray.map { it.jsonObject }
        assertEquals(listOf("Popular", "Latest"), sections.map { it.getValue("label").jsonPrimitive.content })
        assertTrue(sections.all { EXTENSION_HASH.matches(it.getValue("id").jsonPrimitive.content) })
        val options = args(buildJsonObject { put("section", sections.last().getValue("id")); put("page", 2) })
        assertEquals(false, decodeSourceMediaPage(origin(source), mihonCall(api, source, SourceMethod.POPULAR, options)).hasMore)
        assertEquals(2, api.seenPage); api.supportsLatest = false
        assertTrue(runCatching { mihonCall(api, source, SourceMethod.POPULAR, options) }.isFailure)
        assertTrue(runCatching { mihonCall(api, source, SourceMethod.POPULAR, args(buildJsonObject { put("section", "changed") })) }.isFailure)
    }

    @Test fun metadataOnlyDetailsKeepOriginalIdentityAndPassActualPrivateMangaAndChapterMemo() = runBlocking<Unit> {
        val api = Api(); val source = source(); val origin = origin(source)
        val original = decodeSourceMediaPage(origin, mihonCall(api, source, SourceMethod.SEARCH, args(JsonPrimitive("title"), JsonPrimitive(1)))).items.single()
        val detail = decodeSourceMediaDetail(origin, mihonCall(api, source, SourceMethod.DETAIL, args(JsonPrimitive(original.locator))), original.ref)
        assertEquals(original.ref.target, detail.item.ref.target); assertEquals("Original title", detail.item.title)
        assertEquals("Updated description", detail.description); assertEquals(manga().memo, api.receivedMemo)
        assertTrue(api.detailsRequested && api.chaptersRequested)
        val chapters = detail.units!!
        assertEquals(listOf("12.25", null), chapters.map { it.ordinal })
        assertEquals(listOf("/chapter/12.25", "/special"), chapters.map { MihonCatalogLocator.chapter(source, it.locator).url })
        assertEquals(api.chapters.first().memo, MihonCatalogLocator.chapter(source, chapters.first().locator).memo)
        val parent = requireNotNull(MihonCatalogLocator.chapterRequest(source, chapters.first().locator).parent)
        assertEquals(MihonModelCodec.mangaIdentity(manga()), parent.id)
        assertEquals("Updated description", parent.manga.description)
        assertFalse(chapters.first().toString().contains("privateContext"))
        assertTrue(runCatching { MihonCatalogLocator.chapter(source("42"), chapters.first().locator) }.isFailure)
    }

    @Test fun changingDisplayMemoAndDetailRequestUrlDoesNotRekeySavedTitlesOrChapters() = runBlocking<Unit> {
        val api = Api(); val source = source(); val origin = origin(source)
        val locator = MihonCatalogLocator.title(source, manga())
        val first = decodeSourceMediaDetail(origin, mihonCall(api, source, SourceMethod.DETAIL, args(JsonPrimitive(locator))))
        api.details = manga().apply { url = "/canonical-request"; title = "New display title"; memo = buildJsonObject { put("revision", 2) } }
        api.chapters = api.chapters.map { old -> SChapter.create().apply {
            copyFrom(old); name = "New chapter name"; memo = buildJsonObject { put("revision", 2) }
        } }
        val second = decodeSourceMediaDetail(origin, mihonCall(api, source, SourceMethod.DETAIL, args(JsonPrimitive(locator))), first.item.ref)
        assertEquals(first.item.ref.target, second.item.ref.target)
        assertEquals(first.units!!.map { it.unitId }, second.units!!.map { it.unitId })
        assertNotEquals(first.units.first().locator, second.units.first().locator)
        val again = decodeSourceMediaDetail(origin, mihonCall(api, source, SourceMethod.DETAIL, args(JsonPrimitive(second.item.locator))), first.item.ref)
        assertEquals(first.item.ref.target, again.item.ref.target)
        api.chapters = listOf(chapter("/chapter/12.25", 12.25f, "Other group"))
        val group = decodeSourceMediaUnits(origin, first.item.ref, mihonCall(api, source, SourceMethod.CHAPTERS, args(JsonPrimitive(locator))))
        assertNotEquals(first.units.first().unitId, group.single().unitId)
        assertFalse(api.detailsRequested); assertTrue(api.chaptersRequested)
    }

    @Test fun chapterContextKeepsExactParentMemoWithoutChangingLegacyChapterIdentity() = runBlocking<Unit> {
        val source = source(); val manga = manga(); val chapter = chapter("/chapter/12.25", 12.25f)
        val legacy = MihonCatalogLocator.chapter(source, chapter)
        assertNull(MihonCatalogLocator.chapterRequest(source, legacy).parent)
        val parent = MihonCatalogLocator.Title("c".repeat(64), manga)
        val locator = MihonCatalogLocator.chapter(source, chapter, parent)
        val restored = MihonCatalogLocator.chapterRequest(source, locator)
        val restoredParent = requireNotNull(restored.parent)
        assertEquals(manga.memo, restoredParent.manga.memo)
        assertEquals(parent.id, restoredParent.id)
        assertEquals(chapter.memo, restored.chapter.memo)
        assertEquals(chapter.url, restored.chapter.url)
        val origin = origin(source); val ref = origin.ref(MihonModelCodec.mangaIdentity(manga), MediaKind.MANGA, null)
        suspend fun unit(value: String) = decodeSourceMediaUnits(origin, ref, buildJsonArray { add(buildJsonObject {
            put("id", MihonModelCodec.chapterIdentity(chapter)); put("url", value); put("title", chapter.name)
        }) }).single()
        assertEquals(unit(legacy).unitId, unit(locator).unitId)
        val changedParent = extensionJson(locator.toByteArray(Charsets.UTF_8), 8192).let { row ->
            JsonObject(row + ("parent" to extensionJson(MihonCatalogLocator.title(source("42"), manga).toByteArray(Charsets.UTF_8), 8192)))
        }
        assertTrue(runCatching { MihonCatalogLocator.chapterRequest(source, changedParent.toString()) }.isFailure)
        assertFalse(restored.toString().contains("privateContext"))
    }
}
