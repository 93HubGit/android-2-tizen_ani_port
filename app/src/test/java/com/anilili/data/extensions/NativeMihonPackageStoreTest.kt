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

/** Consent/storage fixtures only; no APK bytes, signatures, DEX or provider websites are executed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeMihonPackageStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val databaseName = "mihon-package-consent.db"
    private val repo = "https://repository.example/index.json"
    private var profile = "viewer"
    private val clock = 1_800_000_000L
    private lateinit var database: MediaDatabase
    private lateinit var metadata: NativeRepositoryMetadataStore
    private lateinit var preferences: NativeSourcePreferences
    private lateinit var store: NativePackageStore
    private lateinit var repository: NativeMihonRepositoryState
    private val declared = listOf("9007199254740993", "9007199254740994")
    @Before fun open() = runBlocking<Unit> {
        context.deleteDatabase(databaseName)
        context.getSharedPreferences(SecureTokenStore.PREFS_NAME, 0).edit().clear().commit()
        preferences = NativeSourcePreferences(context) { profile }
        reconnect(); repository = metadata.mihon.add(catalog(), 0)
    }
    private fun reconnect() {
        database = MediaDatabase(context, databaseName); metadata = NativeRepositoryMetadataStore(database) { clock }
        store = NativePackageStore(database, metadata, preferences) { clock }
    }
    @After fun close() { preferences.pause(); database.close(); context.deleteDatabase(databaseName) }
    private fun description(version: Int = 7) = MihonExtensionOffer(repo, "fixture.comics", "Fixture Comics", version,
        "1.6.$version", "1.6", "https://packages.example/fixture-$version.apk", null, "unknown-conservative",
        extensionSha256("offer:$version".toByteArray()), declared.map { MihonSourceOffer(it, "Same name", "en", null) })
    private fun catalog(version: Int = 7) = MihonRepositoryCatalog(repo, "Fixture", extensionSha256("catalog:$version".toByteArray()), listOf(description(version)))
    private fun comicsCode(version: Int = 7): NativePackageCode {
        val archive = MihonArchive(NativeExtensionArtifact(100, extensionSha256("apk:$version".toByteArray())), "fixture.comics", version,
            "1.6.$version", MihonLibraryVersion(1, 6), listOf("fixture.Factory"), false, 22, null, listOf("c".repeat(64)))
        return NativePackageCode(repo, archive.packageName, true, archive.artifact, archive.classes.first(), version, true, archive)
    }
    private suspend fun offer(version: Int = 7) = metadata.mihon.offer(repository, description(version).offerKey)
    private fun sources(code: NativePackageCode, ids: List<String> = declared, language: String = "en", visibility: String = "unknown-conservative") = ids.map {
        NativeSourceDescription(code.packageKey, null, NativeMihonSelector(code.entryClass, "fixture.Comics", "Same name", it, language),
            code.nativeVersion, setOf(MediaKind.MANGA, MediaKind.COMIC), listOf(language), setOf("search", "detail", "chapters", "pages"),
            visibility, code.mihonArchive!!.versionName)
    }
    private suspend fun install(code: NativePackageCode): NativeParentState = preferences.openStaged(profile, code.packageKey).use { staged ->
        val review = store.reviewMihon(staged, offer(code.nativeVersion!!), code)
        store.commit(store.approve(review), NativeProfileDiscovery(profile, code, review.stamp.configurationRevision, sources(code)))
    }

    @Test fun exactCodeNeedsExplicitConsentBeforeAFactoryGroupCanBeInstalledAndRestored() = runBlocking<Unit> {
        val code = comicsCode()
        preferences.openStaged(profile, code.packageKey).use { staged ->
            val review = store.reviewMihon(staged, offer(), code)
            assertTrue(store.installedSources(profile).isEmpty()); assertNull(store.parent(code.packageKey))
            val consent = store.approve(review)
            assertTrue(store.installedSources(profile).isEmpty()); store.requireConsent(consent)
            store.commit(consent, NativeProfileDiscovery(profile, code, review.stamp.configurationRevision, sources(code)))
            assertTrue(runCatching { store.requireConsent(consent) }.isFailure)
        }
        val installed = store.installedSources(profile)
        assertEquals(2, installed.size); assertEquals(2, installed.map { it.source.ownerKey }.distinct().size)
        assertTrue(installed.all { it.source.engine == "mihon" && it.source.visibility == "unknown-conservative" })
        assertEquals("1.6.7", installed.first().installation.version)
        val original = installed.map { it.source.sourceId }.toSet()
        database.close(); reconnect()
        assertEquals(original, store.installedSources(profile).map { it.source.sourceId }.toSet())
        assertEquals(code.mihonArchive!!.fingerprint, store.parent(code.packageKey)!!.currentCode!!.mihonArchive!!.fingerprint)
    }

    @Test fun undeclaredIdsLanguagesOrInventedSafeClassificationCannotCommitTheApprovedCode() = runBlocking<Unit> {
        val code = comicsCode()
        preferences.openStaged(profile, code.packageKey).use { staged ->
            val review = store.reviewMihon(staged, offer(), code); val consent = store.approve(review)
            for (invalid in listOf(sources(code, ids = listOf("42", declared.last())), sources(code, language = "fr"), sources(code, visibility = "general"))) {
                assertTrue(runCatching { store.commit(consent, NativeProfileDiscovery(profile, code, review.stamp.configurationRevision, invalid)) }.isFailure)
                assertNull(store.parent(code.packageKey)); assertTrue(store.installedSources(profile).isEmpty())
                store.requireConsent(consent)
            }
            store.commit(consent, NativeProfileDiscovery(profile, code, review.stamp.configurationRevision, sources(code)))
        }
    }

    @Test fun repositoryRefreshOrRemovalRetiresAnApprovedOfferBeforeCommit() = runBlocking<Unit> {
        val code = comicsCode()
        preferences.openStaged(profile, code.packageKey).use { staged ->
            val review = store.reviewMihon(staged, offer(), code); val consent = store.approve(review)
            repository = metadata.mihon.refresh(repository, catalog(8))
            assertTrue(runCatching { store.requireConsent(consent) }.isFailure)
            assertTrue(runCatching { store.commit(consent, NativeProfileDiscovery(profile, code, review.stamp.configurationRevision, sources(code))) }.isFailure)
            assertNull(store.parent(code.packageKey)); store.cancel(consent)
        }
        val next = comicsCode(8)
        preferences.openStaged(profile, next.packageKey).use { staged ->
            val review = store.reviewMihon(staged, offer(8), next); val consent = store.approve(review)
            metadata.mihon.remove(repository)
            assertTrue(runCatching { store.requireConsent(consent) }.isFailure)
            assertNull(store.parent(next.packageKey)); store.cancel(consent)
        }
    }

    @Test fun grantsStayWithTheOriginalProfileAndNewCodeKeepsPortableSourceIdsAfterFreshApproval() = runBlocking<Unit> {
        val old = comicsCode(); val parent = install(old); val oldIds = store.installedSources(profile).map { it.source.sourceId }.toSet()
        preferences.openStaged(profile, old.packageKey).use { staged ->
            assertTrue(runCatching { store.approveGranted(store.reviewMihon(staged, offer(), old)) }.isFailure)
        }
        preferences.openStaged(profile, old.packageKey).use { staged ->
            val review = store.reviewInstalled(staged, parent)
            store.commit(store.approveGranted(review), NativeProfileDiscovery(profile, old, review.stamp.configurationRevision, sources(old)))
        }
        profile = "other"
        preferences.openStaged(profile, old.packageKey).use { staged ->
            assertTrue(runCatching { store.approveGranted(store.reviewInstalled(staged, store.parent(old.packageKey)!!)) }.isFailure)
        }
        assertTrue(store.installedSources(profile).isEmpty()); profile = "viewer"
        repository = metadata.mihon.refresh(repository, catalog(8))
        val next = comicsCode(8)
        assertTrue(runCatching { preferences.openStaged(profile, old.packageKey).use { store.reviewMihon(it, offer(8), old) } }.isFailure)
        val updated = install(next)
        assertEquals(old.snapshotSha256, updated.previousSha256)
        assertEquals(oldIds, store.installedSources(profile).map { it.source.sourceId }.toSet())
        assertTrue(store.installedSources(profile).all { it.installation.version == "1.6.8" })
    }
}
