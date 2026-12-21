package com.anilili.data.extensions

import android.app.Application
import com.anilili.data.auth.SecureTokenStore
import com.anilili.data.model.MediaKind
import com.anilili.data.storage.MediaDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Registry/consent metadata fixtures; these do not execute or authenticate real APKs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeMihonAliasesTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val databaseName = "native-source-aliases.db"
    private var profile = "viewer"
    private lateinit var database: MediaDatabase
    private lateinit var metadata: NativeRepositoryMetadataStore
    private lateinit var preferences: NativeSourcePreferences
    private lateinit var store: NativePackageStore
    private val clock = 1_800_000_000L

    @Before fun open() {
        context.deleteDatabase(databaseName)
        context.getSharedPreferences(SecureTokenStore.PREFS_NAME, 0).edit().clear().commit()
        preferences = NativeSourcePreferences(context) { profile }; reconnect()
    }
    private fun reconnect() {
        database = MediaDatabase(context, databaseName)
        metadata = NativeRepositoryMetadataStore(database) { clock }
        store = NativePackageStore(database, metadata, preferences) { clock }
    }
    @After fun close() { preferences.pause(); database.close(); context.deleteDatabase(databaseName) }

    private suspend fun install(origin: String, artifact: String = "same-apk", language: String = "en",
        declared: String = "9007199254740993"): NativeInstalledPackage {
        val repository = "https://$origin.example/index.json"
        val offer = MihonExtensionOffer(repository, "fixture.comics", "Same name", 7, "1.6.7", "1.6",
            "https://packages.example/fixture.apk", null, "unknown-conservative", extensionSha256(origin.toByteArray()),
            listOf(MihonSourceOffer(declared, "Same name", language, null)))
        val catalog = metadata.mihon.add(MihonRepositoryCatalog(repository, origin,
            extensionSha256("catalog:$origin".toByteArray()), listOf(offer)), 0)
        val archive = MihonArchive(NativeExtensionArtifact(100, extensionSha256(artifact.toByteArray())), "fixture.comics", 7,
            "1.6.7", MihonLibraryVersion(1, 6), listOf("fixture.Factory"), false, 22, null, listOf("c".repeat(64)))
        val code = NativePackageCode(repository, archive.packageName, true, archive.artifact, archive.classes.first(), 7, true, archive)
        val source = NativeSourceDescription(code.packageKey, null,
            NativeMihonSelector(code.entryClass, "fixture.Comics", "Same name", declared, language), 7,
            setOf(MediaKind.MANGA, MediaKind.COMIC), listOf(language), setOf("search", "detail", "chapters", "pages"),
            "unknown-conservative", "1.6.7")
        preferences.openStaged(profile, code.packageKey).use { staged ->
            val review = store.reviewMihon(staged, metadata.mihon.offer(catalog, offer.offerKey), code)
            store.commit(store.approve(review), NativeProfileDiscovery(profile, code, review.stamp.configurationRevision, listOf(source)))
        }
        return store.load(profile, source.ownerKey)
    }
    private fun inventory(installed: List<NativeInstalledPackage>, aliases: Map<String, String> = emptyMap()) =
        sourceInventory(emptyList(), emptyList(), emptyMap(), false, installed, aliases).filter { it.native != null }

    @Test fun explicitGroupingPersistsWithoutChangingOriginalOwnersOrPrivateMemoAndCanBeUndone() = runBlocking<Unit> {
        val first = install("first"); val second = install("second")
        preferences.open(profile, first.source.packageKey).use { it.runtimePreferences("memo").edit().putString("value", "first-only").commit() }
        preferences.open(profile, second.source.packageKey).use { it.runtimePreferences("memo").edit().putString("value", "second-only").commit() }
        val before = listOf(first, second)
        assertEquals(2, inventory(before).size)
        assertEquals(listOf(second.installation.ownerKey), possibleSourceDuplicates(inventory(before)).getValue(first.installation.ownerKey).map { it.key })
        store.approveSourceAlias(first, second)
        assertEquals(mapOf(second.installation.ownerKey to first.installation.ownerKey), store.reviewedSourceAliases(profile))
        // The same table still exposes only signed aliases to the signed installer.
        assertTrue(ExtensionRepositoryRegistry(database).reviewedSourceAliases().isEmpty())
        database.close(); reconnect()
        val originals = store.installedSources(profile)
        val grouped = inventory(originals, store.reviewedSourceAliases(profile)).single()
        assertEquals(first.installation.ownerKey, grouped.key)
        assertEquals(listOf(second.installation.ownerKey), grouped.nativeAlternatives.map { it.installation.ownerKey })
        assertTrue(grouped.matches(SourceCategory.MANGA, "second.example", true, "en"))
        for (original in before) {
            val actual = store.load(profile, original.installation.ownerKey)
            assertEquals(original.installation, actual.installation); assertEquals(original.authoritySha256, actual.authoritySha256)
            preferences.open(profile, actual.source.packageKey).use {
                assertEquals(if (actual.installation.ownerKey == first.installation.ownerKey) "first-only" else "second-only",
                    it.runtimePreferences("memo").getString("value", null))
            }
        }
        store.removeSourceAlias(store.load(profile, first.installation.ownerKey), store.load(profile, second.installation.ownerKey))
        assertTrue(store.reviewedSourceAliases(profile).isEmpty()); assertEquals(2, inventory(store.installedSources(profile)).size)
    }

    @Test fun equalNamesWithDifferentCodeLanguageOrDeclaredIdentityCannotBeGrouped() = runBlocking<Unit> {
        val primary = install("first")
        val candidates = listOf(install("different-code", artifact = "different-apk"),
            install("different-language", language = "ko"), install("different-id", declared = "9007199254740994"))
        assertTrue(possibleSourceDuplicates(inventory(listOf(primary) + candidates)).isEmpty())
        for (candidate in candidates) assertTrue(runCatching { store.approveSourceAlias(primary, candidate) }.isFailure)
        assertTrue(store.reviewedSourceAliases(profile).isEmpty())
    }

    @Test fun settingsChangesInvalidateGroupingAndStaleApprovalInsteadOfTransferringIt() = runBlocking<Unit> {
        val first = install("first"); val second = install("second")
        store.approveSourceAlias(first, second)
        preferences.open(profile, second.source.packageKey, NativePreferencePurpose.USER_SETTINGS).use {
            assertTrue(it.getSharedPreferences("source_9007199254740993", 0).edit().putString("language", "changed").commit())
        }
        assertTrue(store.reviewedSourceAliases(profile).isEmpty())
        assertEquals(2, inventory(store.installedSources(profile), store.reviewedSourceAliases(profile)).size)
        assertTrue(runCatching { store.approveSourceAlias(first, second) }.isFailure)
        assertEquals(first.authoritySha256, store.load(profile, first.installation.ownerKey).authoritySha256)
    }

    @Test fun profileChangesAndPackageRemovalCannotReuseAnotherOwnersReview() = runBlocking<Unit> {
        val first = install("first"); val second = install("second")
        store.approveSourceAlias(first, second)
        preferences.pause(); profile = "other"; preferences.resume()
        assertTrue(store.reviewedSourceAliases(profile).isEmpty())
        assertTrue(runCatching { store.approveSourceAlias(first, second) }.isFailure)
        preferences.pause(); profile = "viewer"; preferences.resume()
        assertEquals(1, store.reviewedSourceAliases(profile).size)
        store.uninstall(second.parent)
        assertTrue(store.reviewedSourceAliases(profile).isEmpty())
        assertTrue(runCatching { store.approveSourceAlias(first, second) }.isFailure)
        assertEquals(first.authoritySha256, store.load(profile, first.installation.ownerKey).authoritySha256)
    }

    @Test fun groupingNeverSilentlyReparentsExistingGroupsOrCreatesChains() = runBlocking<Unit> {
        val first = install("first"); val second = install("second"); val third = install("third")
        store.approveSourceAlias(first, second)
        assertTrue(runCatching { store.approveSourceAlias(second, third) }.isFailure)
        assertTrue(runCatching { store.approveSourceAlias(third, first) }.isFailure)
        store.approveSourceAlias(first, third)
        assertEquals(setOf(second.installation.ownerKey, third.installation.ownerKey), store.reviewedSourceAliases(profile).keys)
        assertEquals(2, inventory(store.installedSources(profile), store.reviewedSourceAliases(profile)).single().nativeAlternatives.size)
    }
}
