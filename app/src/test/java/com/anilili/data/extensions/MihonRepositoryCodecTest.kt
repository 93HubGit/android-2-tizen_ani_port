package com.anilili.data.extensions

import android.app.Application
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class MihonRepositoryCodecTest {
    private val repository = "https://repository.example/index.json"
    private fun sample(repo: String = repository, library: String = "1.6", visibility: String = "unknown-conservative") =
        MihonExtensionOffer(repo, "fixture.comics", "Fixture", 7, "1.6.7", library, "https://packages.example/fixture.apk", null,
            visibility, "a".repeat(64), listOf(MihonSourceOffer("9007199254740993", "Fixture", "en", "b".repeat(64)),
                MihonSourceOffer(Long.MIN_VALUE.toString(), "Fixture", "pt-BR", null)))

    @Test fun snapshotsKeepOriginalOfferProvenanceLongIdsLanguagesAndUnknownClassification() {
        val original = sample()
        val bytes = extensionCanonical(MihonRepositoryCodec.offer(original))
        val restored = MihonRepositoryCodec.offer(extensionJson(bytes, 32768))
        assertArrayEquals(bytes, extensionCanonical(MihonRepositoryCodec.offer(restored)))
        assertEquals(original.packageKey, restored.packageKey); assertEquals(original.offerKey, restored.offerKey)
        assertEquals(original.metadataSha256, restored.metadataSha256)
        assertEquals(listOf("9007199254740993", Long.MIN_VALUE.toString()), restored.sources.map { it.id })
        assertEquals(listOf("en", "pt-BR"), restored.sources.map { it.language })
        assertEquals("unknown-conservative", restored.visibility); assertNull(restored.iconUrl)
        val fork = sample(repo = "https://fork.example/index.json")
        assertNotEquals(original.packageKey, fork.packageKey)
        assertEquals(original.sources.map { it.collisionKey }, fork.sources.map { it.collisionKey })
    }

    @Test fun futureLibraryMetadataIsRetainedWithoutClaimingExecutableCompatibility() {
        val restored = MihonRepositoryCodec.offer(MihonRepositoryCodec.offer(sample(library = "1.10")))
        assertEquals("1.10", restored.declaredLibrary)
        assertFalse(MihonLibraryVersion.parse(restored.declaredLibrary).supported)
    }

    @Test fun malformedSnapshotsCannotBecomeRegistryOffers() {
        val encoded = MihonRepositoryCodec.offer(sample())
        val invalid = listOf(
            encoded + ("engine" to JsonPrimitive("cloudstream")), encoded + ("package" to JsonPrimitive("../fixture")),
            encoded + ("downloadUrl" to JsonPrimitive("https://localhost/fixture.apk")), encoded + ("versionCode" to JsonPrimitive(0)),
            encoded + ("visibility" to JsonPrimitive("unknown")), encoded + ("metadataSha256" to JsonPrimitive("changed")),
            encoded + ("sources" to JsonArray(List(2) { encoded.getValue("sources").jsonArray.first() })),
            encoded + ("sources" to JsonArray(emptyList())), encoded + ("extraAuthority" to JsonPrimitive(true)), encoded - "iconUrl")
        for (item in invalid) assertTrue(runCatching { MihonRepositoryCodec.offer(JsonObject(item)) }.isFailure)
        val first = encoded.getValue("sources").jsonArray.first().jsonObject
        for (id in listOf(JsonPrimitive("01"), JsonPrimitive("-0"), JsonPrimitive(9007199254740993L))) {
            val item = JsonObject(encoded + ("sources" to JsonArray(listOf(JsonObject(first + ("id" to id))))))
            assertTrue(runCatching { MihonRepositoryCodec.offer(item) }.isFailure)
        }
    }
}
