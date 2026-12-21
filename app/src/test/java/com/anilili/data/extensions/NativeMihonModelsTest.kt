package com.anilili.data.extensions

import android.app.Application
import com.anilili.data.model.MediaKind
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeMihonModelsTest {
    private val repository = "https://repository.example/index.json"
    private fun comicsCode(version: Int = 7, repo: String = repository, entry: String = "fixture.Factory", adult: Boolean? = null): NativePackageCode {
        val archive = MihonArchive(NativeExtensionArtifact(100, "a".repeat(64)), "fixture.comics", version, "1.6.$version",
            MihonLibraryVersion(1, 6), listOf(entry), adult, 22, null, listOf("c".repeat(64)))
        return NativePackageCode(repo, archive.packageName, true, archive.artifact, entry, version, true, archive)
    }
    private fun source(code: NativePackageCode = comicsCode(), id: String = "9007199254740993", language: String = "en",
        name: String = "Original", implementation: String = "fixture.Comics", entry: String = code.entryClass,
        visibility: String = "unknown-conservative", version: String = requireNotNull(code.mihonArchive).versionName) =
        NativeSourceDescription(code.packageKey, null, NativeMihonSelector(entry, implementation, name, id, language), code.nativeVersion,
            setOf(MediaKind.MANGA, MediaKind.COMIC), listOf(language), setOf("search", "detail", "chapters", "pages"), visibility, version)

    @Test fun updatesRenamesAndFactoryRefactorsPreserveDeclaredIdentityAndPortableProgressTarget() {
        val first = comicsCode(); val updated = comicsCode(8, entry = "fixture.NewFactory")
        val before = source(first); val after = source(updated, name = "Renamed", implementation = "fixture.NewComics")
        assertEquals(first.packageKey, updated.packageKey)
        assertNotEquals(first.snapshotSha256, updated.snapshotSha256)
        assertEquals(before.sourceId, after.sourceId); assertEquals(before.ownerKey, after.ownerKey)
        assertNotEquals(before.selector.fingerprint, after.selector.fingerprint)
        assertEquals(SourceCatalogOrigin(repository, before).ref("opaque-title", MediaKind.COMIC, "MANHWA"),
            SourceCatalogOrigin(repository, after).ref("opaque-title", MediaKind.COMIC, "MANHWA"))
        assertEquals("1.6.8", after.version)
        assertNotEquals(before.sourceId, source(first, id = "9007199254740992").sourceId)
        assertNotEquals(before.sourceId, source(first, language = "fr").sourceId)
        assertNotEquals(before.sourceId, source(comicsCode(repo = "https://fork.example/index.json")).sourceId)
    }

    @Test fun reviewedArchiveAndFactorySourcesRoundTripWithoutLosingLongIdsOrUnknownContent() {
        val code = comicsCode(); val first = source(code); val second = source(code, id = Long.MIN_VALUE.toString(), language = "pt-BR")
        val discovery = NativeProfileDiscovery("viewer", code, 4, listOf(first, second))
        val bytes = extensionCanonical(NativePackageCodec.discovery(discovery))
        val restored = NativePackageCodec.discovery(extensionJson(bytes, 256 * 1024))
        assertArrayEquals(bytes, extensionCanonical(NativePackageCodec.discovery(restored)))
        assertEquals(code.snapshotSha256, restored.code.snapshotSha256)
        assertEquals(code.mihonArchive!!.fingerprint, restored.code.mihonArchive!!.fingerprint)
        assertEquals(listOf("9007199254740993", Long.MIN_VALUE.toString()), restored.sources.map { (it.selector as NativeMihonSelector).declaredId })
        assertEquals(listOf("unknown-conservative", "unknown-conservative"), restored.sources.map { it.visibility })
        assertNull(restored.code.mihonArchive!!.adult)
        assertFalse(discovery.toString().contains("viewer")); assertFalse(first.selector.toString().contains("Original"))
    }

    @Test fun discoveryRejectsDuplicateDeclaredIdsUnreviewedEntriesChangedVersionAndInventedSafeFlags() {
        val code = comicsCode(); val first = source(code)
        assertTrue(runCatching { NativeProfileDiscovery("viewer", code, 0, listOf(first, source(code, language = "fr"))) }.isFailure)
        assertTrue(runCatching { NativeProfileDiscovery("viewer", code, 0, listOf(source(code, entry = "fixture.Unreviewed"))) }.isFailure)
        assertTrue(runCatching { NativeProfileDiscovery("viewer", code, 0, listOf(source(code, version = "1.6.8"))) }.isFailure)
        assertTrue(runCatching { NativeProfileDiscovery("viewer", code, 0, listOf(source(code, visibility = "general"))) }.isFailure)
        for (adult in listOf(true, false)) {
            val reviewed = comicsCode(adult = adult)
            NativeProfileDiscovery("viewer", reviewed, 0, listOf(source(reviewed, visibility = if (adult) "adult" else "general")))
        }
        // A legacy package's zero flag must not upgrade an unknown repository declaration to general.
        val legacy = comicsCode(adult = false)
        NativeProfileDiscovery("viewer", legacy, 0, listOf(source(legacy)))
        NativeProfileDiscovery("viewer", code, 0, listOf(source(code, visibility = "adult")))
        val adult = comicsCode(adult = true)
        assertTrue(runCatching { NativeProfileDiscovery("viewer", adult, 0, listOf(source(adult, visibility = "general"))) }.isFailure)
        val streaming = NativeSourceDescription(code.packageKey, null, NativeCloudStreamSelector("fixture.Provider", "Same name", "b".repeat(64)),
            code.nativeVersion, setOf(MediaKind.ANIME), listOf("en"), setOf("search"), "general")
        assertTrue(runCatching { NativeProfileDiscovery("viewer", code, 0, listOf(streaming)) }.isFailure)
    }

    @Test fun malformedSelectorsAndEngineConfusionCannotRestoreAnExecutableBinding() {
        for (id in listOf("0", "-0", "+1", "01", "9223372036854775808", "9007199254740993.0"))
            assertTrue(runCatching { NativeMihonSelector("fixture.Factory", "fixture.Comics", "Fixture", id, "en") }.isFailure)
        val code = comicsCode(); val encoded = NativePackageCodec.code(code)
        assertTrue(runCatching { NativePackageCodec.code(JsonObject(encoded + ("engine" to JsonPrimitive("cloudstream")))) }.isFailure)
        assertTrue(runCatching { NativePackageCodec.code(JsonObject(encoded - "mihon")) }.isFailure)
        assertTrue(runCatching { NativePackageCodec.code(JsonObject(encoded + ("nativeId" to JsonPrimitive("fixture.other")))) }.isFailure)
        val item = NativePackageCodec.source(source(code))
        assertTrue(runCatching { NativePackageCodec.source(JsonObject(item + ("engine" to JsonPrimitive("cloudstream")))) }.isFailure)
        assertTrue(runCatching { NativePackageCodec.source(JsonObject(item + ("capabilities" to JsonArray(listOf(JsonPrimitive("streams")))))) }.isFailure)
        val archive = MihonArchiveCodec.encode(code.mihonArchive!!)
        for (bad in listOf(JsonPrimitive("true"), JsonPrimitive(1)))
            assertTrue(runCatching { MihonArchiveCodec.decode(JsonObject(archive + ("adult" to bad))) }.isFailure)
        assertTrue(runCatching { MihonArchiveCodec.decode(JsonObject(archive + ("signers" to JsonArray(emptyList())))) }.isFailure)
    }
}
