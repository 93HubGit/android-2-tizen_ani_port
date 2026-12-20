package com.anilili.data.extensions

import android.app.Application
import android.content.Context
import com.anilili.data.storage.MediaDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeMihonMetadataCacheTest {
    private lateinit var context: Context
    private lateinit var database: MediaDatabase
    private lateinit var registry: ExtensionRepositoryRegistry
    private val name = "mihon-repository-metadata.db"
    private val url = "https://repository.example/index.json"
    private val now = 1_800_000_000L
    @Before fun open() {
        context = RuntimeEnvironment.getApplication(); context.deleteDatabase(name)
        database = MediaDatabase(context, name); registry = ExtensionRepositoryRegistry(database, clock = { now })
    }
    @After fun close() { database.close(); context.deleteDatabase(name) }
    private fun reopen() {
        database.close(); database = MediaDatabase(context, name); registry = ExtensionRepositoryRegistry(database, clock = { now })
    }
    private fun catalog(count: Int = 3, version: Int = 1, address: String = url, failSecond: Boolean = false): MihonRepositoryCatalog =
        MihonRepositoryCatalog(address, "Fixture", extensionSha256("catalog:$version".toByteArray()), (1..count).map { n ->
            MihonExtensionOffer(address, "fixture.comics$n", if (failSecond && n == 2) "Failure" else "Fixture${n.toString().padStart(4, '0')}",
                version, "1.6.$version", "1.6", "https://packages.example/fixture$n-$version.apk", null, "unknown-conservative",
                extensionSha256("$n:$version".toByteArray()), listOf(MihonSourceOffer((9_007_199_254_740_993L + n).toString(), "Comics$n", "en", null)))
        })

    @Test fun inventoryPersistsAndPagesInTheSharedRegistryWithoutInstallLibraryOrCloudWrites() = runBlocking<Unit> {
        val before = database.changes.value; val libraryBefore = database.libraryChanges.value
        val original = catalog(137); val state = registry.addMihonRepository(original, 0)
        assertEquals(original.offers.take(50).map { it.offerKey }, registry.mihonOffers(url).map { it.offerKey })
        assertEquals(original.offers.drop(50).take(50).map { it.offerKey }, registry.mihonOffers(url, 50).map { it.offerKey })
        assertEquals(37, registry.mihonOffers(url, 100).size)
        val reviewed = registry.reviewMihonOffer(state, original.offers.first().offerKey)
        registry.requireCurrentMihonOffer(reviewed)
        assertEquals("9007199254740994", reviewed.offer.sources.single().id)
        assertEquals("unknown-conservative", reviewed.offer.visibility)
        assertTrue(database.changes.value > before); assertEquals(libraryBefore, database.libraryChanges.value)
        database.registryTransaction {
            for (table in listOf("extension_installations", "extension_native_packages", "sync_outbox"))
                rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
        reopen()
        assertEquals(state.metadataSha256, registry.mihonRepository(url)!!.metadataSha256)
        assertEquals(1, registry.mihonRepositories().size); assertTrue(registry.cloudStreamRepositories().isEmpty())
        registry.requireCurrentMihonOffer(reviewed)
        assertTrue(runCatching { registry.mihonOffers(url, -1) }.isFailure)
    }

    @Test fun refreshRemoveAndReaddFenceEveryOldOfferWithoutResurrectingInventory() = runBlocking<Unit> {
        val firstCatalog = catalog(); val first = registry.addMihonRepository(firstCatalog, 0)
        val oldOffer = registry.reviewMihonOffer(first, firstCatalog.offers.first().offerKey)
        val changed = registry.refreshMihonRepository(first, catalog(version = 2))
        assertTrue(changed.catalogRevision > first.catalogRevision)
        assertTrue(runCatching { registry.requireCurrentMihonOffer(oldOffer) }.isFailure)
        assertTrue(runCatching { registry.mihonRefreshFailed(first) }.isFailure)
        assertFalse(registry.mihonRepository(url)!!.refreshFailed)
        registry.mihonRefreshFailed(changed)
        assertTrue(registry.mihonRepository(url)!!.refreshFailed)
        val current = registry.reviewMihonOffer(changed, catalog(version = 2).offers.first().offerKey)
        registry.removeMihonRepository(changed)
        assertTrue(registry.mihonRepositories().isEmpty())
        assertTrue(runCatching { registry.requireCurrentMihonOffer(current) }.isFailure)
        assertTrue(runCatching { registry.refreshMihonRepository(changed, catalog(version = 3)) }.isFailure)
        val removed = registry.mihonRepository(url)!!
        assertFalse(removed.active)
        assertTrue(runCatching { registry.addMihonRepository(catalog(), changed.lifecycle) }.isFailure)
        val readded = registry.addMihonRepository(catalog(), removed.lifecycle)
        assertTrue(readded.lifecycle > removed.lifecycle)
        assertTrue(runCatching { registry.requireCurrentMihonOffer(oldOffer) }.isFailure)
    }

    @Test fun failedReplacementRollsBackHeaderGenerationAndAllOfferRowsTogether() = runBlocking<Unit> {
        val original = catalog(); val state = registry.addMihonRepository(original, 0)
        val reviewed = registry.reviewMihonOffer(state, original.offers.first().offerKey)
        database.registryTransaction(write = true) {
            execSQL("CREATE TRIGGER fixture_reject_mihon BEFORE INSERT ON extension_native_offers WHEN NEW.display_name='Failure' BEGIN SELECT RAISE(ABORT,'fixture rejection'); END")
        }
        assertTrue(runCatching { registry.refreshMihonRepository(state, catalog(version = 2, failSecond = true)) }.isFailure)
        val after = registry.mihonRepository(url)!!
        assertEquals(state.catalogRevision, after.catalogRevision); assertEquals(state.metadataSha256, after.metadataSha256)
        assertEquals(original.offers.map { it.offerKey }, registry.mihonOffers(url).map { it.offerKey })
        registry.requireCurrentMihonOffer(reviewed)
    }

    @Test fun forksRemainDistinctWhileSourceCollisionsAreOnlyReviewGroups() = runBlocking<Unit> {
        val original = catalog(); val fork = catalog(address = "https://fork.example/index.json")
        registry.addMihonRepository(original, 0); registry.addMihonRepository(fork, 0)
        val first = registry.mihonOffers(url).first(); val second = registry.mihonOffers(fork.url).first()
        assertNotEquals(first.packageKey, second.packageKey); assertNotEquals(first.offerKey, second.offerKey)
        assertEquals(first.sources.single().collisionKey, second.sources.single().collisionKey)
        assertTrue(registry.installedSources().isEmpty())
    }

    @Test fun corruptedListOrPayloadCannotBeReviewedAsCurrentMetadata() = runBlocking<Unit> {
        val original = catalog(); val state = registry.addMihonRepository(original, 0)
        val reviewed = registry.reviewMihonOffer(state, original.offers.first().offerKey)
        database.registryTransaction(write = true) {
            execSQL("UPDATE extension_native_lists SET revision=revision+1 WHERE base_url=?", arrayOf(url))
        }
        assertTrue(runCatching { registry.requireCurrentMihonOffer(reviewed) }.isFailure)
        val repaired = registry.refreshMihonRepository(state, catalog(version = 2))
        database.registryTransaction(write = true) {
            execSQL("UPDATE extension_native_offers SET payload='{}' WHERE base_url=?", arrayOf(url))
        }
        assertTrue(runCatching { registry.mihonOffers(url) }.isFailure)
        assertTrue(runCatching { registry.reviewMihonOffer(repaired, catalog(version = 2).offers.first().offerKey) }.isFailure)
    }

    @Test fun otherFormatsCannotBeOverwrittenAndRepositoryHistoryUsesTheSharedLimit() = runBlocking<Unit> {
        for (n in 0 until 64) {
            val address = if (n == 0) url else "https://repository.example/repo$n.json"
            val manifest = CloudStreamRepositoryFormat.manifest(address, buildJsonObject {
                put("name", "Streaming$n"); put("pluginLists", JsonArray(emptyList()))
            }.toString().toByteArray())
            registry.addCloudStreamRepository(manifest, 0)
        }
        assertTrue(runCatching { registry.addMihonRepository(catalog(), 0) }.isFailure)
        assertEquals("Streaming0", registry.cloudStreamRepository(url)!!.manifest.name)
        assertTrue(runCatching { registry.addMihonRepository(catalog(address = "https://extra.example/index.json"), 0) }.isFailure)
        assertEquals(64, registry.cloudStreamRepositories().size); assertTrue(registry.mihonRepositories().isEmpty())
    }
}
