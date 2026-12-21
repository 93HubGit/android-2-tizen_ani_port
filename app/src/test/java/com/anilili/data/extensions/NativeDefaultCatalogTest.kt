package com.anilili.data.extensions

import android.app.Application
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Shipped-data/authority checks; these do not execute real APKs or certify provider availability. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeDefaultCatalogTest {
    private fun bytes() = File("src/main/assets/extensions/native-defaults.json").readBytes()
    @Test fun actualReleasePinsExactPublicPackagesSignersAndStableOriginalRepositoryIdentities() {
        val catalog = NativeDefaultCatalog.parse(bytes())
        assertEquals(setOf("eu.kanade.tachiyomi.extension.all.mangadex", "eu.kanade.tachiyomi.extension.all.webtoons"),
            catalog.entries.map { it.code.nativeId }.toSet())
        assertEquals(69, catalog.entries.sumOf { it.offer.sources.size })
        assertTrue(catalog.entries.all { !it.compatible(22) && it.compatible(26) && it.compatible(35) })
        assertTrue(catalog.entries.all { it.archive.signers == listOf("9add655a78e96c4ec7a53ef89dccb557cb5d767489fac5e785d671a5a75d4da2") })
        assertTrue(catalog.entries.all { it.offer.repositoryUrl == "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.json" })
        val entry = catalog.entries.first()
        catalog.requireEntry(entry)
        assertTrue(runCatching { NativeDefaultCatalog.parse(bytes()).requireEntry(entry) }.isFailure)
        val archive = entry.archive
        val different = MihonArchive(NativeExtensionArtifact(archive.artifact.bytes, "a".repeat(64)), archive.packageName,
            archive.versionCode, archive.versionName, archive.library, archive.classes, archive.adult,
            archive.minSdk, archive.maxSdk, archive.signers)
        assertTrue(runCatching { entry.requireCode(NativePackageCode(entry.offer.repositoryUrl, different.packageName, true,
            different.artifact, different.classes.first(), different.versionCode, true, different)) }.isFailure)
    }
    @Test fun malformedDuplicateOrInconsistentReleaseEntriesCannotGrantDefaults() {
        val root = extensionJson(bytes(), 256 * 1024)
        val entries = root.getValue("packages").jsonArray
        val row = entries.first().jsonObject
        val archive = row.getValue("archive").jsonObject
        val invalid = listOf(
            root + ("packages" to JsonArray(listOf(row, row))),
            root + ("packages" to JsonArray(emptyList())),
            root + ("packages" to JsonArray(listOf(JsonObject(row + ("archive" to JsonObject(archive + ("versionName" to JsonPrimitive("1.6.999"))))))))
        )
        invalid.forEach { assertTrue(runCatching { NativeDefaultCatalog.parse(extensionCanonical(JsonObject(it))) }.isFailure) }
        assertTrue(runCatching { NativeDefaultCatalog.parse("{\"format\":1,\"format\":2}".toByteArray()) }.isFailure)
    }
    @Test fun knownIncompatibleDefaultsAreVisibleButUnreviewedPackagesDoNotInheritTheirAndroidRequirements() {
        val catalog = NativeDefaultCatalog.parse(bytes())
        val offer = catalog.entries.first().offer
        assertEquals("Requires Android API 26 or newer.", mihonOfferIncompatibility(offer, 22, catalog))
        assertNull(mihonOfferIncompatibility(offer, 26, catalog))
        assertNull(mihonOfferIncompatibility(offer, 22, null))
        fun changed(metadata: String = offer.metadataSha256, library: String = offer.declaredLibrary) = MihonExtensionOffer(
            offer.repositoryUrl, offer.packageName, offer.name, offer.versionCode, offer.versionName, library,
            offer.downloadUrl, offer.iconUrl, offer.visibility, metadata, offer.sources)
        assertNull(mihonOfferIncompatibility(changed(metadata = "a".repeat(64)), 22, catalog))
        assertEquals("Source API 1.7 is not supported.", mihonOfferIncompatibility(changed(library = "1.7"), 35, catalog))
        assertNotNull(mihonOfferIncompatibility(changed(library = "1.99999999999999999999999999"), 35, catalog))
    }
}
