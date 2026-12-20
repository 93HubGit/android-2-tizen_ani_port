package com.anilili.data.extensions

import android.app.Application
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class MihonRepositoryFormatTest {
    private val address = "https://repository.example/catalog/index.json"
    private val packageName = "eu.kanade.tachiyomi.extension.en.fixture"
    private fun source(id: JsonPrimitive = JsonPrimitive("9124545289113350724"), modern: Boolean = true, language: String = "en") = buildJsonObject {
        put("id", id); put("name", "Shared display name")
        put(if (modern) "language" else "lang", language)
        put(if (modern) "homeUrl" else "baseUrl", "https://comics.example/")
    }
    private fun modern(sources: List<JsonElement> = listOf(source())) = buildJsonObject {
        put("name", "Fixture"); put("packageName", packageName)
        put("resources", buildJsonObject {
            put("apkUrl", "https://download.example/fixture.apk?temporary=private-fixture")
            put("jarUrl", "https://download.example/fixture.jar")
            put("iconUrl", "https://images.example/fixture.png")
        })
        put("versionCode", "106001"); put("versionName", "1.6.1"); put("extensionLib", "1.6")
        put("contentWarning", "CONTENT_WARNING_MIXED"); put("sources", JsonArray(sources))
    }
    private fun legacy() = buildJsonObject {
        put("name", "Fixture"); put("pkg", packageName); put("apk", "tachiyomi-en.fixture-v1.4.7.apk")
        put("lang", "en"); put("code", 7); put("version", "1.4.7"); put("nsfw", 0)
        put("sources", JsonArray(listOf(source(JsonPrimitive(9124545289113350724L), modern = false))))
    }
    private fun envelope(rows: List<JsonElement>) = buildJsonObject {
        put("name", "Fixture repository"); put("signingKey", "unverified-feed-declaration")
        put("extensionList", buildJsonObject { put("extensions", JsonArray(rows)) })
    }
    private suspend fun parse(rows: List<JsonElement>, url: String = address, modern: Boolean = true) =
        MihonRepositoryFormat.catalog(url, (if (modern) envelope(rows) else JsonArray(rows)).toString().toByteArray())

    @Test fun currentAndLegacyFeedsRetainExactLongIdsLanguagesAndPackageVersions() = runBlocking<Unit> {
        val current = parse(listOf(modern(listOf(source(), source(JsonPrimitive("2311891545723109443"), language = "pt-BR"))))).offers.single()
        assertEquals(packageName, current.packageName); assertEquals(106001, current.versionCode)
        assertEquals("1.6", current.declaredLibrary); assertEquals(listOf("en", "pt-BR"), current.sources.map { it.language })
        assertEquals(listOf("9124545289113350724", "2311891545723109443"), current.sources.map { it.id })
        val old = parse(listOf(legacy()), modern = false).offers.single()
        assertEquals("9124545289113350724", old.sources.single().id)
        assertEquals("1.4", old.declaredLibrary); assertEquals(7, old.versionCode)
        assertEquals("https://repository.example/catalog/apk/tachiyomi-en.fixture-v1.4.7.apk", old.downloadUrl)
        assertFalse(current.toString().contains("private-fixture")); assertFalse(current.sources.first().toString().contains("comics.example"))
        assertTrue(EXTENSION_HASH.matches(current.sources.first().homeUrlSha256!!))
    }

    @Test fun futureLibraryVersionsAreMetadataNotRoundedOrAssumedExecutable() = runBlocking<Unit> {
        val row = JsonObject(modern() + ("extensionLib" to JsonPrimitive("1.10")))
        assertEquals("1.10", parse(listOf(row)).offers.single().declaredLibrary)
        assertNotEquals("1.1", parse(listOf(row)).offers.single().declaredLibrary)
    }

    @Test fun duplicateOffersCollapseButConflictingPackagesAndPublishersRemainSeparate() = runBlocking<Unit> {
        val row = modern()
        val changed = JsonObject(row + ("versionCode" to JsonPrimitive("106002")))
        val catalog = parse(listOf(row, row, changed))
        assertEquals(2, catalog.offers.size)
        assertEquals(1, catalog.offers.map { it.packageKey }.distinct().size)
        assertEquals(2, catalog.offers.map { it.offerKey }.distinct().size)
        val fork = parse(listOf(row), "https://other.example/catalog/index.json").offers.single()
        assertNotEquals(catalog.offers.first().packageKey, fork.packageKey)
        assertEquals(catalog.offers.first().sources.single().collisionKey, fork.sources.single().collisionKey)
        val homonym = JsonObject(row + ("sources" to JsonArray(listOf(source(JsonPrimitive("7"))))))
        assertNotEquals(fork.sources.single().collisionKey, parse(listOf(homonym)).offers.single().sources.single().collisionKey)
    }

    @Test fun contentWarningsStayAttributedDeclarationsAndMissingFlagsStayUnknown() = runBlocking<Unit> {
        val row = modern()
        for ((warning, expected) in listOf("CONTENT_WARNING_SAFE" to "general", "CONTENT_WARNING_NSFW" to "adult",
            "CONTENT_WARNING_MIXED" to "unknown-conservative", "FUTURE_WARNING" to "unknown-conservative")) {
            assertEquals(expected, parse(listOf(JsonObject(row + ("contentWarning" to JsonPrimitive(warning))))).offers.single().visibility)
        }
        assertEquals("unknown-conservative", parse(listOf(JsonObject(row - "contentWarning"))).offers.single().visibility)
        assertEquals("unknown-conservative", parse(listOf(legacy()), modern = false).offers.single().visibility)
        assertEquals("adult", parse(listOf(JsonObject(legacy() + ("nsfw" to JsonPrimitive(1)))), modern = false).offers.single().visibility)
    }

    @Test fun repeatedSourceIdsAndLossyOrMalformedNumbersCannotBecomeBindings() = runBlocking<Unit> {
        assertTrue(runCatching { parse(listOf(modern(listOf(source(), source(language = "es"))))) }.isFailure)
        for (id in listOf(JsonPrimitive("9223372036854775808"), JsonPrimitive("0"), JsonPrimitive("-0"),
            JsonPrimitive("01"), JsonPrimitive("9.124545289113350724E18"), JsonPrimitive(1.5), JsonPrimitive(true))) {
            assertTrue("ID $id", runCatching { parse(listOf(modern(listOf(source(id))))) }.isFailure)
        }
        for (code in listOf(JsonPrimitive("2147483648"), JsonPrimitive("0"), JsonPrimitive("-1"), JsonPrimitive("106001.0"))) {
            assertTrue(runCatching { parse(listOf(JsonObject(modern() + ("versionCode" to code)))) }.isFailure)
        }
    }

    @Test fun legacyFileNamesAndModernDownloadLocationsCannotEscapeTheirOwners() = runBlocking<Unit> {
        for (file in listOf("../outside.apk", "nested/fixture.apk", "https://other.example/a.apk", "fixture.apk?key=secret", "fixture.jar")) {
            assertTrue(runCatching { parse(listOf(JsonObject(legacy() + ("apk" to JsonPrimitive(file)))), modern = false) }.isFailure)
        }
        for (url in listOf("http://download.example/a.apk", "https://127.0.0.1/a.apk", "file:///a.apk", "https://user:secret@download.example/a.apk")) {
            val resources = JsonObject(modern().getValue("resources").jsonObject + ("apkUrl" to JsonPrimitive(url)))
            assertTrue(runCatching { parse(listOf(JsonObject(modern() + ("resources" to resources)))) }.isFailure)
        }
        assertTrue(runCatching { parse(listOf(modern()), "$address?token=secret") }.isFailure)
    }

    @Test fun duplicateJsonKeysTrailingDataAndPartialCataloguesAreRejected() = runBlocking<Unit> {
        val valid = envelope(listOf(modern())).toString()
        for (text in listOf("$valid {}", valid.replace("\"versionCode\":\"106001\"", "\"versionCode\":\"106001\",\"versionCode\":\"1\""),
            "{\"extensionList\":{\"extensions\":null}}", "[{}]")) {
            assertTrue(runCatching { MihonRepositoryFormat.catalog(address, text.toByteArray()) }.isFailure)
        }
        assertTrue(runCatching { parse(listOf(modern(), JsonObject(modern() - "sources"))) }.isFailure)
    }

    @Test fun largeCataloguesUseTheirOwnBoundWithoutRaisingCloudStreamLimits() = runBlocking<Unit> {
        val bytes = (" ".repeat(1024 * 1024) + envelope(listOf(modern())).toString()).toByteArray()
        assertEquals(1, MihonRepositoryFormat.catalog(address, bytes).offers.size)
        assertTrue(runCatching { MihonRepositoryFormat.catalog(address, ByteArray(MihonRepositoryFormat.MAX_METADATA + 1)) }.isFailure)
        assertTrue(runCatching { parse(List(5001) { modern() }) }.isFailure)
        assertTrue(runCatching { parse(listOf(modern(List(257) { source(JsonPrimitive((it + 1).toString())) }))) }.isFailure)
    }
}
