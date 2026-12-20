package com.anilili.data.extensions

import android.app.Application
import com.anilili.data.auth.SecureTokenStore
import com.anilili.data.storage.MediaDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLClassLoader
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Real staging/consent/child-JVM factory/group flow; synthetic APK metadata, no ART/signature claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeMihonInstallerTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefix = "com.anilili.data.extensions.fixture.TrustedMihonFixtureFactory"
    private val repo = "https://repository.example/index.json"
    private val pkg = "fixture.comics"
    private val packageKey get() = mihonPackageKey(repo, pkg)
    private var profile = "viewer"
    private var loads = 0
    private var downloads = 0
    private var version = 7
    private lateinit var database: MediaDatabase
    private lateinit var registry: ExtensionRepositoryRegistry
    private lateinit var preferences: NativeSourcePreferences
    private lateinit var packages: NativePackageStore
    private lateinit var installer: NativePackageInstaller
    private lateinit var files: NativeExtensionFiles
    private lateinit var repository: NativeMihonRepositoryState
    private lateinit var offer: NativeMihonOfferState
    private val calls = OkHttpClient.Builder().addInterceptor { chain ->
        downloads++
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
            .body(archive(version).toResponseBody()).build()
    }.build()

    @Before fun open() = runBlocking<Unit> {
        context.deleteDatabase("mihon-installer.db")
        context.getSharedPreferences(SecureTokenStore.PREFS_NAME, 0).edit().clear().commit()
        database = MediaDatabase(context, "mihon-installer.db"); registry = ExtensionRepositoryRegistry(database)
        preferences = NativeSourcePreferences(context) { profile }; packages = registry.nativePackages(preferences)
        files = NativeExtensionFiles(context)
        repository = registry.addMihonRepository(catalog(), 0)
        offer = registry.reviewMihonOffer(repository, description().offerKey)
        val loader = MihonPluginLoader(files, context, classLoader = { file, parent ->
            loads++
            object : URLClassLoader(arrayOf(file.toURI().toURL()), parent) {
                override fun loadClass(name: String, resolve: Boolean): Class<*> {
                    if (!name.startsWith(prefix)) return super.loadClass(name, resolve)
                    return (findLoadedClass(name) ?: findClass(name)).also { if (resolve) resolveClass(it) }
                }
            }
        })
        val inspector = MihonArchiveInspector(context, { file ->
            val code = ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry("AndroidManifest.xml")).bufferedReader().use { it.readText().toInt() } }
            MihonApkMetadata(pkg, code.toLong(), "1.6.$code", null, true, prefix, 0, 22, null, listOf("c".repeat(64)))
        })
        installer = NativePackageInstaller(registry, packages, SourcePackageInstaller(registry, true, 7, 22, "armeabi-v7a"),
            preferences, files, NativePackageClient(files, calls), CloudStreamPluginLoader(files, context),
            mihonLoader = loader, mihonInspector = inspector) { profile }
    }
    @After fun close() {
        preferences.pause(); database.close(); context.deleteDatabase("mihon-installer.db")
        com.anilili.data.extensions.fixture.MihonFixtureCapture.application = null
        val root = File(context.noBackupFilesDir, "native-extensions")
        root.listFiles()?.forEach { assertTrue(it.delete()) }; if (root.exists()) assertTrue(root.delete())
        calls.dispatcher.cancelAll(); calls.connectionPool.evictAll()
    }
    private fun archive(code: Int): ByteArray = ByteArrayOutputStream().also { output -> JarOutputStream(output).use { jar ->
        for ((path, content) in nativeFixtureClasses(javaClass.classLoader!!, prefix)) {
            jar.putNextEntry(JarEntry(path)); jar.write(content); jar.closeEntry()
        }
        jar.putNextEntry(JarEntry("AndroidManifest.xml")); jar.write(code.toString().toByteArray()); jar.closeEntry()
        jar.putNextEntry(JarEntry("classes.dex")); jar.write("synthetic-not-DEX".toByteArray()); jar.closeEntry()
    } }.toByteArray()
    private fun description() = MihonExtensionOffer(repo, pkg, "Fixture Comics", version, "1.6.$version", "1.6",
        "https://packages.example/fixture-$version.apk", null, "unknown-conservative",
        extensionSha256("offer:$version".toByteArray()), listOf("9007199254740993", "9007199254740994").map {
            MihonSourceOffer(it, "Fixture", "en", null)
        })
    private fun catalog() = MihonRepositoryCatalog(repo, "Fixture", extensionSha256("catalog:$version".toByteArray()), listOf(description()))
    private suspend fun refresh() {
        repository = registry.refreshMihonRepository(repository, catalog())
        offer = registry.reviewMihonOffer(repository, description().offerKey)
    }

    @Test fun byteReviewDoesNotExecuteAndDeclineRemovesTheStagedArchive() = runBlocking<Unit> {
        val review = installer.review(offer)
        assertEquals(0, loads); assertEquals(1, downloads); assertNull(packages.parent(packageKey))
        assertEquals("Fixture Comics", review.name); assertEquals("mihon", review.code.engine)
        assertNotNull(review.staged); review.close()
        assertTrue(File(context.noBackupFilesDir, "native-extensions").listFiles()!!.isEmpty())
        assertTrue(runCatching { installer.approve(review) }.isFailure); assertEquals(0, loads)
    }

    @Test fun actualFactoryUsesDeclaredIdsWithoutDuplicateClassChoicesOrLostVersionNames() = runBlocking<Unit> {
        val discovery = installer.discoverApproved(installer.review(offer))
        assertEquals(1, loads); assertTrue(packages.installedSources(profile).isEmpty())
        assertTrue(discovery.discovery.requiredChoices.isEmpty())
        assertTrue(runCatching { discovery.discovery.finish(mapOf("invented" to "identity")) }.isFailure)
        val parent = installer.commit(discovery)
        assertEquals("mihon", parent.currentCode!!.engine)
        val installed = packages.installedSources(profile)
        assertEquals(2, installed.size); assertEquals(2, installed.map { it.source.ownerKey }.distinct().size)
        assertEquals(setOf("9007199254740993", "9007199254740994"), installed.map { (it.source.selector as NativeMihonSelector).declaredId }.toSet())
        assertTrue(installed.all { it.source.nativeVersionName == "1.6.7" && it.source.visibility == "unknown-conservative" })
        assertEquals(1, loads); assertEquals(1, downloads)
    }

    @Test fun staleRepositoryAndChangedProfileRejectBeforeAnyCodeExecution() = runBlocking<Unit> {
        val stale = installer.review(offer)
        refresh()
        assertTrue(runCatching { installer.approve(stale) }.isFailure); assertEquals(0, loads)
        val moved = installer.review(offer)
        profile = "other"
        assertTrue(runCatching { installer.approve(moved) }.isFailure); assertEquals(0, loads)
        assertNull(packages.parent(packageKey))
    }

    @Test fun retainedCodeRediscoveryAndRollbackNeedNoDownloadAndKeepProfileLocalGrants() = runBlocking<Unit> {
        val first = installer.approve(installer.review(offer))
        val ids = packages.installedSources(profile).map { it.source.sourceId }
        val rediscovered = installer.rediscoverInstalled(installer.reviewInstalled(first))
        installer.commit(rediscovered)
        assertEquals(1, downloads)
        profile = "other"
        val other = installer.reviewInstalled(requireNotNull(packages.parent(packageKey)))
        val before = loads
        assertTrue(runCatching { installer.rediscoverInstalled(other) }.isFailure); assertEquals(before, loads)
        profile = "viewer"
        version = 8; refresh()
        val updated = installer.approve(installer.review(offer))
        assertEquals(ids, packages.installedSources(profile).map { it.source.sourceId })
        assertEquals(8, updated.currentCode!!.nativeVersion)
        val rolledBack = installer.approve(installer.reviewInstalled(updated, rollback = true))
        assertEquals(7, rolledBack.currentCode!!.nativeVersion); assertEquals(2, downloads)
        assertEquals(ids, packages.installedSources(profile).map { it.source.sourceId })
    }
}
