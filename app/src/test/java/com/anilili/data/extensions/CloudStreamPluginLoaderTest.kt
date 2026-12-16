package com.anilili.data.extensions

import android.app.Application
import android.content.Context
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.utils.extractorApis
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

/** Actual host lifetime/selection with JVM bytecode; Android DEX loading remains tester-owned. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class CloudStreamPluginLoaderTest {
    private lateinit var context: Context
    private lateinit var files: NativeExtensionFiles
    private lateinit var root: File
    private val prefix = "com.anilili.data.extensions.fixture.TrustedNativeFixturePlugin"
    private val packageOwner = "c".repeat(64)
    private val unrelated = object : MainAPI() {
        override var name = "Shared display name"
        override var mainUrl = "https://unrelated.example.invalid"
    }
    private fun prefs() = context.getSharedPreferences("native_fixture", Context.MODE_PRIVATE)

    @Before fun open() {
        context = RuntimeEnvironment.getApplication()
        files = NativeExtensionFiles(context)
        root = File(context.noBackupFilesDir, "native-extensions")
        prefs().edit().clear().putBoolean("valid", true).commit()
        APIHolder.allProviders.add(unrelated); APIHolder.addPluginMapping(unrelated)
    }
    @After fun clean() {
        assertTrue(APIHolder.allProviders.withLock { APIHolder.allProviders.any { it === unrelated } })
        assertFalse(APIHolder.allProviders.withLock { APIHolder.allProviders.any { it.javaClass.name.startsWith(prefix) } })
        assertFalse(APIHolder.apis.withLock { APIHolder.apis.any { it.javaClass.name.startsWith(prefix) } })
        assertFalse(extractorApis.withLock { extractorApis.any { it.javaClass.name.startsWith(prefix) } })
        APIHolder.allProviders.remove(unrelated); APIHolder.removePluginMapping(unrelated)
        root.listFiles()?.forEach { assertTrue(it.delete()) }
        if (root.exists()) assertTrue(root.delete())
    }

    private suspend fun archive(resources: Boolean = false): CloudStreamArchive {
        val bytes = ByteArrayOutputStream().also { output ->
            JarOutputStream(output).use { jar ->
                for (name in listOf(prefix, "$prefix\$First", "$prefix\$Second", "$prefix\$Extractor")) {
                    val path = name.replace('.', '/') + ".class"
                    jar.putNextEntry(JarEntry(path))
                    requireNotNull(javaClass.classLoader!!.getResourceAsStream(path)).use { it.copyTo(jar) }
                    jar.closeEntry()
                }
                jar.putNextEntry(JarEntry("manifest.json"))
                jar.write("""{"pluginClassName":"$prefix","version":7,"requiresResources":$resources}""".toByteArray())
                jar.closeEntry()
            }
        }.toByteArray()
        val artifact = NativeExtensionArtifact(bytes.size.toLong(), extensionSha256(bytes))
        files.stage(artifact) { bytes.inputStream() }.use { files.commit(it) }
        return CloudStreamArchive.inspect(files, artifact, prefix, 7)
    }

    private fun loader(): CloudStreamPluginLoader = CloudStreamPluginLoader(files, context,
        classLoader = { file, parent ->
            object : URLClassLoader(arrayOf(file.toURI().toURL()), parent) {
                override fun loadClass(name: String, resolve: Boolean): Class<*> {
                    if (!name.startsWith(prefix)) return super.loadClass(name, resolve)
                    return (findLoadedClass(name) ?: findClass(name)).also { if (resolve) resolveClass(it) }
                }
            }
        }, resources = { owner, _ -> owner.resources })

    private suspend fun current() { check(prefs().getBoolean("valid", false)) { "fixture authority retired" } }

    @Test fun nativeHostAdaptationsRetainTheirPinnedProvenance() {
        val receipt = Json.parseToJsonElement(File("src/main/assets/extensions/PREDECESSOR.json").readText()).jsonObject
        val ports = receipt.getValue("nativeEnginePorts").jsonArray.filter {
            it.jsonObject.getValue("target").jsonPrimitive.content in setOf(
                "app/src/main/java/com/anilili/data/extensions/CloudStreamArchive.kt",
                "app/src/main/java/com/anilili/data/extensions/CloudStreamPluginLoader.kt")
        }
        assertEquals(2, ports.size)
        for (raw in ports) {
            val row = raw.jsonObject
            assertEquals("15a7c68803c3f3cf6d9ba4e58975daf8929fd147", row.getValue("upstreamBlob").jsonPrimitive.content)
            val target = row.getValue("target").jsonPrimitive.content.removePrefix("app/")
            assertEquals(row.getValue("adaptedSha256").jsonPrimitive.content, extensionSha256(File(target).readBytes()))
        }
    }

    @Test fun verifiedBundleSelectsExactProviderAndCleansAllOwnedRegistrations() = runBlocking<Unit> {
        loader().withPlugin(archive(), packageOwner, context, ::current) { loaded ->
            val first = loaded.source("$prefix\$First", "Shared display name", "https://first.example.invalid")
            assertNotSame(javaClass.classLoader, first.javaClass.classLoader)
            assertTrue(first.search("fixture-query")!!.isEmpty())
            assertTrue(runCatching { loaded.source("$prefix\$First", "Shared display name", "https://second.example.invalid") }.isFailure)
            assertTrue(runCatching { loaded.source("missing.Provider", "Shared display name", unrelated.mainUrl) }.isFailure)
        }
        assertEquals(1, prefs().getInt("unloads", 0))
    }

    @Test fun resourceBindingPrecedesThePluginLoad() = runBlocking<Unit> {
        prefs().edit().putBoolean("needs_resources", true).commit()
        loader().withPlugin(archive(resources = true), packageOwner, context, ::current) { loaded ->
            assertNotNull(loaded.source("$prefix\$First", "Shared display name", "https://first.example.invalid"))
        }
        assertEquals(1, prefs().getInt("unloads", 0))
    }

    @Test fun partialLoadFailureAndLostAuthorityCannotPublishAProvider() = runBlocking<Unit> {
        val archive = archive()
        for (scenario in listOf("throw_load", "invalidate_on_load")) {
            prefs().edit().clear().putBoolean("valid", true).putBoolean(scenario, true).commit()
            var published = false
            assertTrue(runCatching {
                loader().withPlugin(archive, packageOwner, context, ::current) { published = true }
            }.isFailure)
            assertFalse(published); assertEquals(1, prefs().getInt("unloads", 0))
            assertFalse(APIHolder.allProviders.withLock { APIHolder.allProviders.any { it.javaClass.name.startsWith(prefix) } })
        }
    }

    @Test fun retiredAuthorityBlocksBothInitializationAndComputedResults() = runBlocking<Unit> {
        val archive = archive()
        var created = false
        val forbidden = CloudStreamPluginLoader(files, context, classLoader = { _, _ -> created = true; error("must not initialize") })
        prefs().edit().putBoolean("valid", false).commit()
        assertTrue(runCatching { forbidden.withPlugin(archive, packageOwner, context, ::current) {} }.isFailure)
        assertFalse(created)
        prefs().edit().putBoolean("valid", true).commit()
        var computed = false
        assertTrue(runCatching {
            loader().withPlugin(archive, packageOwner, context, ::current) {
                computed = true; prefs().edit().putBoolean("valid", false).commit(); "must not publish"
            }
        }.isFailure)
        assertTrue(computed); assertEquals(1, prefs().getInt("unloads", 0))
    }

    @Test fun cancellationAndUnloadFailureStillRetireOnlyThisBundle() = runBlocking<Unit> {
        val archive = archive()
        val entered = CompletableDeferred<Unit>()
        val task = launch {
            loader().withPlugin(archive, packageOwner, context, ::current) { entered.complete(Unit); awaitCancellation() }
        }
        withTimeout(5000) { entered.await() }; task.cancelAndJoin()
        assertEquals(1, prefs().getInt("unloads", 0))
        prefs().edit().putBoolean("throw_unload", true).commit()
        assertTrue(runCatching { loader().withPlugin(archive, packageOwner, context, ::current) {} }.isFailure)
        assertEquals(2, prefs().getInt("unloads", 0))
    }

    @Test fun tamperedCodeOrParentClassSubstitutionNeverRunsThePlugin() = runBlocking<Unit> {
        val archive = archive()
        val parentOnly = CloudStreamPluginLoader(files, context, classLoader = { _, parent -> object : ClassLoader(parent) {} })
        assertTrue(runCatching { parentOnly.withPlugin(archive, packageOwner, context, ::current) {} }.isFailure)
        assertEquals(0, prefs().getInt("unloads", 0))
        val file = files.verifiedFile(archive.artifact)
        assertTrue(file.setWritable(true)); file.writeBytes(ByteArray(archive.artifact.bytes.toInt()))
        assertTrue(file.setReadOnly())
        assertTrue(runCatching { loader().withPlugin(archive, packageOwner, context, ::current) {} }.isFailure)
        assertEquals(0, prefs().getInt("unloads", 0))
    }

    @Test fun constructorSdkClassesAndDuplicateExistingObjectsRestoreExactRegistryOnSuccessOrFailure() = runBlocking<Unit> {
        val archive = archive()
        val providers = APIHolder.allProviders.withLock { APIHolder.allProviders.toList() }
        val mapped = APIHolder.apis.withLock { APIHolder.apis.toList() }
        val map = APIHolder.apiMap?.toMap()
        val extractors = extractorApis.withLock { extractorApis.toList() }
        val owners = (providers + mapped).map { it.sourcePlugin }
        val extractorOwners = extractors.map { it.sourcePlugin }
        for (constructorFailure in listOf(false, true)) {
            prefs().edit().putBoolean("constructor_parent", true).putBoolean("throw_constructor", constructorFailure).commit()
            val result = runCatching { loader().withPlugin(archive, packageOwner, context, ::current) {} }
            assertEquals(constructorFailure, result.isFailure)
            val after = APIHolder.allProviders.withLock { APIHolder.allProviders.toList() }
            val afterMapped = APIHolder.apis.withLock { APIHolder.apis.toList() }
            val afterExtractors = extractorApis.withLock { extractorApis.toList() }
            assertEquals(providers.size, after.size); providers.zip(after).forEach { (a, b) -> assertSame(a, b) }
            assertEquals(mapped.size, afterMapped.size); mapped.zip(afterMapped).forEach { (a, b) -> assertSame(a, b) }
            assertEquals(extractors.size, afterExtractors.size); extractors.zip(afterExtractors).forEach { (a, b) -> assertSame(a, b) }
            assertEquals(owners, (providers + mapped).map { it.sourcePlugin })
            assertEquals(extractorOwners, extractors.map { it.sourcePlugin }); assertEquals(map, APIHolder.apiMap)
        }
    }
}
