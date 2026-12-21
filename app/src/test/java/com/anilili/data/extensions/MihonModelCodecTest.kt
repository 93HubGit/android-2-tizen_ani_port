package com.anilili.data.extensions

import android.app.Application
import eu.kanade.tachiyomi.source.model.*
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class MihonModelCodecTest {
    private fun manga() = SManga.create().apply {
        url = "/opaque-title"; title = "Original title"; thumbnail_url = "https://images.example/cover"
        author = "Author"; artist = "Artist"; description = "Line one\nLine two"; genre = "Action, Comedy"
        status = SManga.ONGOING; initialized = true; update_strategy = UpdateStrategy.ONLY_FETCH_ONCE
        memo = buildJsonObject { put("providerId", 9_007_199_254_740_993L); put("private", "request context") }
    }
    private fun chapter() = SChapter.create().apply {
        url = "/opaque-chapter"; name = "Chapter 12.25"; chapter_number = 12.25f
        date_upload = 1_800_000_000_123L; scanlator = "Group"
        memo = buildJsonObject { put("context", buildJsonObject { put("token", "private fixture") }) }
    }

    @Test fun pinnedConverterReceiptMatchesTheActualAdaptation() {
        val root = Json.parseToJsonElement(File("src/main/assets/extensions/PREDECESSOR.json").readText()).jsonObject
        val receipt = root.getValue("mihonModelPorts").jsonArray.single().jsonObject
        assertEquals("8b7b9be7adb1aaec78e68620db84bc29efed4bf3", receipt.getValue("upstreamBlob").jsonPrimitive.content)
        assertEquals(receipt.getValue("adaptedSha256").jsonPrimitive.content,
            extensionSha256(File(receipt.getValue("target").jsonPrimitive.content.removePrefix("app/")).readBytes()))
    }

    @Test fun mangaRoundTripRetainsMemoExactNumbersAndSourceContext() {
        val original = manga(); val locator = MihonModelCodec.manga(original)
        val restored = MihonModelCodec.manga(locator)
        assertEquals(locator, MihonModelCodec.manga(restored))
        assertEquals(original.memo, restored.memo)
        assertEquals("9007199254740993", restored.memo.getValue("providerId").jsonPrimitive.content)
        assertEquals(original.update_strategy, restored.update_strategy); assertEquals(original.initialized, restored.initialized)
        assertEquals(original.description, restored.description); assertEquals(original.genre, restored.genre)
        assertTrue(runCatching { MihonModelCodec.chapter(locator) }.isFailure)
    }

    @Test fun fractionalAndUnknownChapterNumbersRoundTripWithoutLosingPrivateMemo() {
        for (number in listOf(12.25f, 0f, -1f)) {
            val original = chapter().apply { chapter_number = number }
            val locator = MihonModelCodec.chapter(original); val restored = MihonModelCodec.chapter(locator)
            assertEquals(number, restored.chapter_number, 0f); assertEquals(original.memo, restored.memo)
            assertEquals(original.date_upload, restored.date_upload); assertEquals(original.scanlator, restored.scanlator)
            assertEquals(locator, MihonModelCodec.chapter(restored))
        }
        assertTrue(runCatching { MihonModelCodec.chapter(chapter().apply { chapter_number = Float.NaN }) }.isFailure)
    }

    @Test fun identityIgnoresMutableMetadataAndSeparatesOriginalLocatorsAndScanlators() {
        val title = manga(); val titleId = MihonModelCodec.mangaIdentity(title)
        title.title = "Updated display title"; title.memo = buildJsonObject { put("revision", 2) }
        assertEquals(titleId, MihonModelCodec.mangaIdentity(title))
        title.url = "/different-title"; assertNotEquals(titleId, MihonModelCodec.mangaIdentity(title))
        val unit = chapter(); val unitId = MihonModelCodec.chapterIdentity(unit)
        unit.name = "Updated name"; unit.chapter_number = 13f; unit.memo = buildJsonObject { put("revision", 2) }
        assertEquals(unitId, MihonModelCodec.chapterIdentity(unit))
        unit.scanlator = "Other group"; assertNotEquals(unitId, MihonModelCodec.chapterIdentity(unit))
        assertFalse(unitId.contains("opaque"))
    }

    @Test fun oversizedMalformedOrIncompleteStateIsRejectedWithoutTruncationOrGuessedIds() {
        val encoded = MihonModelCodec.manga(manga())
        for (invalid in listOf(encoded.replace("\"schema\":1", "\"schema\":2"),
            encoded.replace("\"schema\":1", "\"schema\":1,\"schema\":1"),
            encoded.replace("ONLY_FETCH_ONCE", "FUTURE_UNKNOWN"), encoded + " trailing")) {
            assertTrue(runCatching { MihonModelCodec.manga(invalid) }.isFailure)
        }
        assertTrue(runCatching { MihonModelCodec.manga(manga().apply { memo = buildJsonObject { put("large", "x".repeat(8192)) } }) }.isFailure)
        assertTrue(runCatching { MihonModelCodec.manga(SManga.create()) }.isFailure)
        assertTrue(runCatching { MihonModelCodec.mangaIdentity(manga().apply { url = "" }) }.isFailure)
        assertTrue(runCatching { MihonModelCodec.chapterIdentity(chapter().apply { scanlator = "\uD800" }) }.isFailure)
    }
}
