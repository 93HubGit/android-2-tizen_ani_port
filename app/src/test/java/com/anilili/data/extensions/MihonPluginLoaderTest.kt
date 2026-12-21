package com.anilili.data.extensions

import android.app.Application
import com.anilili.data.auth.SecureTokenStore
import com.anilili.data.extensions.fixture.MihonFixtureCapture
import com.anilili.data.extensions.fixture.TrustedMihonFixtureFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLClassLoader
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Real child-loaded JVM classes and private SDK bindings; not Android APK/signature/ART proof. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class MihonPluginLoaderTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val prefix = "com.anilili.data.extensions.fixture.TrustedMihonFixtureFactory"
    private lateinit var files: NativeExtensionFiles
    private lateinit var preferences: NativeSourcePreferences
    private var profile = "viewer"
    private var valid = true
    @Before fun open() {
        context.getSharedPreferences(SecureTokenStore.PREFS_NAME, 0).edit().clear().commit()
        files = NativeExtensionFiles(context); preferences = NativeSourcePreferences(context) { profile }
        MihonFixtureCapture.application = null; MihonFixtureCapture.foreign = null; MihonFixtureCapture.idOverride = null
    }
    @After fun close() {
        preferences.pause(); MihonFixtureCapture.application = null; MihonFixtureCapture.foreign = null; MihonFixtureCapture.idOverride = null
        val root = File(context.noBackupFilesDir, "native-extensions")
        root.listFiles()?.forEach { assertTrue(it.delete()) }; if (root.exists()) assertTrue(root.delete())
    }
    private suspend fun fixtureArchive(entry: String = prefix): MihonArchive {
        val bytes = ByteArrayOutputStream().also { output -> JarOutputStream(output).use { jar ->
            for ((path, content) in nativeFixtureClasses(javaClass.classLoader!!, prefix)) {
                jar.putNextEntry(JarEntry(path)); jar.write(content); jar.closeEntry()
            }
        } }.toByteArray()
        val artifact = NativeExtensionArtifact(bytes.size.toLong(), extensionSha256(bytes))
        files.stage(artifact) { bytes.inputStream() }.use { files.commit(it) }
        return MihonArchive(artifact, "fixture.comics", 7, "1.6.7", MihonLibraryVersion(1, 6), listOf(entry), null, 22, null, listOf("c".repeat(64)))
    }
    private fun packageCode(archive: MihonArchive) = NativePackageCode("https://repository.example/index.json", archive.packageName, true,
        archive.artifact, archive.classes.first(), archive.versionCode, true, archive)
    private fun loader(childFirst: Boolean = true, closed: () -> Unit = {}) = MihonPluginLoader(files, context, classLoader = { file, parent ->
        object : URLClassLoader(arrayOf(file.toURI().toURL()), parent) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (!childFirst || !name.startsWith(prefix)) return super.loadClass(name, resolve)
                return (findLoadedClass(name) ?: findClass(name)).also { if (resolve) resolveClass(it) }
            }
            override fun close() { try { super.close() } finally { closed() } }
        }
    })
    private suspend fun current() { check(valid) }
    private fun configure(code: NativePackageCode, label: String = "Fixture", mode: String = "normal") {
        preferences.open(profile, code.packageKey, NativePreferencePurpose.USER_SETTINGS).use {
            it.getSharedPreferences("mihon_fixture", 0).edit().putString("label", label).putString("mode", mode).commit()
        }
    }

    @Test fun sourceConstructionAndScopedHostReceiptsMatchTheActualAdapter() {
        val receipt = Json.parseToJsonElement(File("src/main/assets/extensions/PREDECESSOR.json").readText()).jsonObject
        val ports = receipt.getValue("mihonLoaderPorts").jsonArray.map { it.jsonObject }
        assertEquals(2, ports.size)
        assertTrue(ports.any { it["upstreamBlob"]?.jsonPrimitive?.content == "85950652862e3e9d6a7bc1a9e2d7b2fa8fb943db" })
        assertTrue(ports.any { it["upstreamCommit"]?.jsonPrimitive?.content == "e485a3d481c9c19ba905721fb06974dcbac32877" })
        for (port in ports) {
            assertEquals("app/src/main/java/com/anilili/data/extensions/MihonPluginLoader.kt", port.getValue("target").jsonPrimitive.content)
            assertEquals(port.getValue("adaptedSha256").jsonPrimitive.content,
                extensionSha256(File(port.getValue("target").jsonPrimitive.content.removePrefix("app/")).readBytes()))
        }
    }

    @Test fun separatePackageLoadsDoNotBlockBehindAnotherPackagesRetainedSdkScope() = runBlocking<Unit> {
        val archive = fixtureArchive(); val primary = packageCode(archive)
        val fork = NativePackageCode("https://fork.example/index.json", archive.packageName, true,
            archive.artifact, archive.classes.first(), archive.versionCode, true, archive)
        configure(primary, "Primary"); configure(fork, "Fork")
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val loader = loader()
        val first = async {
            preferences.open(profile, primary.packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
                loader.withSources(archive, primary.packageKey, owner, network, ::current) { loaded ->
                    entered.complete(Unit); release.await()
                    assertEquals("Primary", loaded.describe(primary, "unknown-conservative").first().name)
                }
            } }
        }
        try {
            withTimeout(10_000) { entered.await() }
            withTimeout(10_000) {
                preferences.open(profile, fork.packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
                    loader.withSources(archive, fork.packageKey, owner, network, ::current) { loaded ->
                        assertEquals("Fork", loaded.describe(fork, "unknown-conservative").first().name)
                    }
                } }
            }
        } finally { release.complete(Unit); first.await() }
    }

    @Test fun actualFactoryAndDirectSourceSelectExactLongIdsAndRetireEscapedHandles() = runBlocking<Unit> {
        val archive = fixtureArchive(); val code = packageCode(archive); configure(code)
        var escaped: MihonPluginLoader.Loaded? = null; var description: NativeSourceDescription? = null; var closes = 0
        preferences.open(profile, code.packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            loader(closed = { closes++ }).withSources(archive, code.packageKey, owner, network, ::current) { loaded ->
                escaped = loaded
                val described = loaded.describe(code, "unknown-conservative"); description = described.first()
                assertEquals(listOf("9007199254740993", "9007199254740994"), described.map { (it.selector as NativeMihonSelector).declaredId })
                assertEquals(2, described.map { it.sourceId }.distinct().size)
                assertEquals("Fixture", loaded.withSource(described.last()) { it.getPopularManga(1).mangas.single().title })
                MihonFixtureCapture.idOverride = 42
                assertTrue(runCatching { loaded.withSource(described.first()) { it.name } }.isFailure)
                MihonFixtureCapture.idOverride = null
            }
            assertTrue(runCatching { escaped!!.describe(code, "unknown-conservative") }.isFailure)
            assertTrue(runCatching { escaped!!.withSource(description!!) { it.name } }.isFailure)
        } }
        assertEquals(1, closes)
        val direct = fixtureArchive(prefix + "\$MangaSource"); val directCode = packageCode(direct)
        preferences.open(profile, directCode.packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            loader().withSources(direct, directCode.packageKey, owner, network, ::current) { loaded ->
                assertEquals(1, loaded.describe(directCode, "unknown-conservative").size)
            }
        } }
    }

    @Test fun ownedApplicationAndPreferencesDoNotBorrowTheNextProfilesBinding() = runBlocking<Unit> {
        val archive = fixtureArchive(); val code = packageCode(archive)
        suspend fun read(label: String, old: Application? = null): Application {
            configure(code, label)
            preferences.open(profile, code.packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
                loader().withSources(archive, code.packageKey, owner, network, ::current) { loaded ->
                    if (old != null) assertTrue(runCatching { old.getSharedPreferences("mihon_fixture", 0).getString("label", null) }.isFailure)
                    assertTrue(loaded.describe(code, "unknown-conservative").all { it.name == label })
                }
            } }
            return requireNotNull(MihonFixtureCapture.application)
        }
        val original = read("First"); profile = "other"; read("Second", original); profile = "viewer"; read("First", original)
    }

    @Test fun emptyOversizedDuplicateAndForeignFactoryOutputsFailWithoutLeakingTheLoader() = runBlocking<Unit> {
        val archive = fixtureArchive(); val code = packageCode(archive)
        MihonFixtureCapture.foreign = TrustedMihonFixtureFactory.MangaSource(7)
        for (mode in listOf("empty", "large", "duplicate", "foreign")) {
            configure(code, mode = mode); var closes = 0; var called = false
            preferences.open(profile, code.packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
                assertTrue(runCatching { loader(closed = { closes++ }).withSources(archive, code.packageKey, owner, network, ::current) { called = true } }.isFailure)
            } }
            assertFalse(called); assertEquals(1, closes)
        }
        configure(code)
        preferences.open(profile, code.packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            assertTrue(runCatching { loader(childFirst = false).withSources(archive, code.packageKey, owner, network, ::current) { fail("Parent class was admitted") } }.isFailure)
        } }
    }

    @Test fun changedAuthorityIsCheckedBeforeSelectedCodeIsInvoked() = runBlocking<Unit> {
        val archive = fixtureArchive(); val code = packageCode(archive); configure(code)
        var invoked = false
        preferences.open(profile, code.packageKey).use { owner -> NativeSourceNetwork(owner).use { network ->
            assertTrue(runCatching { loader().withSources(archive, code.packageKey, owner, network, ::current) { loaded ->
                val source = loaded.describe(code, "unknown-conservative").first(); valid = false
                assertTrue(runCatching { loaded.withSource(source) { invoked = true } }.isFailure)
            } }.isFailure)
        } }
        assertFalse(invoked)
    }
}
