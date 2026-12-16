package com.anilili.data.extensions

import android.app.Application
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeRuntimeRecoveryTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val root get() = File(context.noBackupFilesDir, "native-runtime")
    private val caches get() = File(context.codeCacheDir, "native-runtime")
    private val packageKey = "a".repeat(64)
    private val artifact = NativeExtensionArtifact(100, "b".repeat(64))
    private fun owner(host: String = "fixture-host", abi: String = "armeabi-v7a") = NativeRuntimeRecovery(context, host, abi)
    @After fun clean() {
        for (directory in listOf(root, caches, File(context.cacheDir, "outside-native-fixture"))) {
            if (directory.exists()) directory.walkBottomUp().forEach { check(it.delete()) }
        }
    }
    /** Recreate only the durable receipt after a clean close, modelling process-local state loss. */
    private fun interrupted(storage: NativeRuntimeRecovery = owner()): Pair<File, File> {
        val load = storage.begin(packageKey, artifact)
        val marker = requireNotNull(root.listFiles()).single { it.extension == "json" }
        val bytes = marker.readBytes(); val cache = load.optimizedDirectory
        load.close(); marker.writeBytes(bytes)
        return marker to cache
    }

    @Test fun cleanReturnRetiresOnlyItsReceiptAndReusesItsOwnedOptimizedCache() {
        val storage = owner()
        val cache = storage.begin(packageKey, artifact).use {
            assertTrue(root.listFiles()!!.isNotEmpty())
            File(it.optimizedDirectory, "optimized.dex").writeText("fixture")
            assertTrue(runCatching { storage.begin(packageKey, artifact) }.isFailure)
            assertTrue(runCatching { storage.recover(packageKey, artifact) }.isFailure)
            it.optimizedDirectory
        }
        assertTrue(root.listFiles()!!.isEmpty())
        storage.begin(packageKey, artifact).use { assertEquals(cache, it.optimizedDirectory); assertTrue(File(cache, "optimized.dex").exists()) }
        assertFalse(storage.recover(packageKey, artifact))
    }

    @Test fun interruptedLoadBlocksImplicitRetryAndExplicitRecoveryPreservesOtherCodeAndCaches() {
        val (marker, cache) = interrupted()
        File(cache, "optimized.dex").writeText("broken-runtime-fixture")
        val other = owner("next-host").begin(packageKey, artifact).use { it.optimizedDirectory }
        val retained = File(other, "optimized.dex").apply { writeText("other-build-fixture") }
        val code = File(context.noBackupFilesDir, "retained-native-byte-fixture").apply { writeText("immutable-code-fixture") }
        try {
            val restarted = owner()
            assertTrue(runCatching { restarted.begin(packageKey, artifact) }.isFailure)
            assertTrue(marker.exists()); assertTrue(restarted.recover(packageKey, artifact))
            assertFalse(marker.exists()); assertFalse(cache.exists())
            assertEquals("other-build-fixture", retained.readText()); assertEquals("immutable-code-fixture", code.readText())
            restarted.begin(packageKey, artifact).close()
        } finally { check(code.delete()) }
    }

    @Test fun hostAbiAndArtifactAreSeparateRecoveryDomains() {
        val (marker, cache) = interrupted()
        File(cache, "optimized.dex").writeText("old")
        assertFalse(owner("other-host").recover(packageKey, artifact))
        assertFalse(owner(abi = "arm64-v8a").recover(packageKey, artifact))
        assertFalse(owner().recover(packageKey, NativeExtensionArtifact(100, "c".repeat(64))))
        assertTrue(marker.exists()); assertTrue(cache.exists())
        assertTrue(owner().recover(packageKey, artifact))
    }

    @Test fun damagedOrOversizedReceiptIsPreservedAndCannotAuthorizeCacheDeletion() {
        val (marker, cache) = interrupted()
        val original = marker.readBytes()
        for (bad in listOf("{}".toByteArray(), ByteArray(4097) { ' '.code.toByte() })) {
            marker.writeBytes(bad)
            assertTrue(runCatching { owner().begin(packageKey, artifact) }.isFailure)
            assertTrue(runCatching { owner().recover(packageKey, artifact) }.isFailure)
            assertArrayEquals(bad, marker.readBytes()); assertTrue(cache.exists())
        }
        marker.writeBytes(original); assertTrue(owner().recover(packageKey, artifact))
    }

    @Test fun symlinkOrUnknownCacheTreeCannotEscapeOwnedRecovery() {
        val (marker, cache) = interrupted()
        val outside = File(context.cacheDir, "outside-native-fixture").apply { mkdirs() }
        val retained = File(outside, "keep").apply { writeText("outside-fixture") }
        val link = File(cache, "foreign")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertTrue(runCatching { owner().recover(packageKey, artifact) }.isFailure)
        assertTrue(marker.exists()); assertEquals("outside-fixture", retained.readText())
        Files.delete(link.toPath()); assertTrue(owner().recover(packageKey, artifact))
        assertEquals("outside-fixture", retained.readText())
    }

    @Test fun changedReceiptDuringCloseRetiresTheLiveLeaseAndPreservesEvidenceForExplicitRecovery() {
        val storage = owner(); val load = storage.begin(packageKey, artifact)
        val marker = root.listFiles()!!.single { it.extension == "json" }; val original = marker.readBytes()
        marker.writeText("{}")
        assertTrue(runCatching { load.close() }.isFailure)
        assertEquals("{}", marker.readText())
        marker.writeBytes(original)
        assertTrue(storage.recover(packageKey, artifact))
    }
}
