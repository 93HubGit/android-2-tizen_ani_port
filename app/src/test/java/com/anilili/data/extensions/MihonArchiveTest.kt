package com.anilili.data.extensions

import android.app.Application
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Synthetic archive/metadata only: no class loading, real APK signature or ART claims. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class MihonArchiveTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val pkg = "eu.kanade.tachiyomi.extension.en.fixture"
    private lateinit var files: NativeExtensionFiles
    @Before fun open() { files = NativeExtensionFiles(context) }
    @After fun clean() {
        val root = File(context.noBackupFilesDir, "native-extensions")
        root.listFiles()?.forEach { assertTrue(it.delete()) }
        if (root.exists()) assertTrue(root.delete())
    }
    private fun apk(manifestSize: Int = 8, dex: Boolean = true, entry: String = "AndroidManifest.xml"): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { archive ->
            archive.putNextEntry(ZipEntry(entry)); archive.write(ByteArray(manifestSize)); archive.closeEntry()
            if (dex) { archive.putNextEntry(ZipEntry("classes.dex")); archive.write("synthetic-not-DEX".toByteArray()); archive.closeEntry() }
        }
    }.toByteArray()
    private fun offer(library: String = "1.6", version: String = "1.6.1") = MihonExtensionOffer(
        "https://repository.example/index.json", pkg, "Fixture", 106001, version, library,
        "https://download.example/fixture.apk", null, "unknown-conservative", "a".repeat(64),
        listOf(MihonSourceOffer("9124545289113350724", "Fixture", "en", null)))
    private fun info(packageName: String = pkg, code: Long = 106001, version: String = "1.6.1", classes: String = ".Factory;fixture.Other",
        feature: Boolean = true, min: Int = 22, max: Int? = null, signers: List<String> = listOf("b".repeat(64)), libraryOverride: String? = null) =
        MihonApkMetadata(packageName, code, version, libraryOverride, feature, classes, 0, min, max, signers)
    private suspend fun inspect(data: MihonApkMetadata, offer: MihonExtensionOffer = offer(), sdk: Int = 35): MihonArchive =
        files.stageUnreviewed { apk().inputStream() }.use { stage -> MihonArchiveInspector(context, { data }, sdk).staged(files, stage, offer) }

    @Test fun boundedMetadataReviewRetainsFactoryDeclarationsWithoutPublishingOrLoadingCode() = runBlocking<Unit> {
        files.stageUnreviewed { apk().inputStream() }.use { stage ->
            var reads = 0
            val inspector = MihonArchiveInspector(context, { reads++; info() }, 35)
            val archive = inspector.staged(files, stage, offer())
            assertEquals(listOf("$pkg.Factory", "fixture.Other"), archive.classes)
            assertEquals(1, reads); assertEquals(stage.artifact, archive.artifact)
            assertEquals(MihonLibraryVersion(1, 6), archive.library)
            assertTrue(EXTENSION_HASH.matches(archive.fingerprint))
            assertTrue(runCatching { files.verifiedFile(archive.artifact) }.isFailure)
        }
    }

    @Test fun archiveBudgetsRunBeforeAndroidMetadataParsing() = runBlocking<Unit> {
        var reads = 0
        val inspector = MihonArchiveInspector(context, { reads++; info() }, 35)
        for (bytes in listOf(apk(dex = false), apk(manifestSize = 512 * 1024 + 1), apk(entry = "../AndroidManifest.xml"))) {
            files.stageUnreviewed { bytes.inputStream() }.use { stage ->
                assertTrue(runCatching { inspector.staged(files, stage, offer()) }.isFailure)
            }
        }
        assertEquals(0, reads)
    }

    @Test fun packageVersionFeatureAndDeclaredClassConflictsAreRejected() = runBlocking<Unit> {
        for (data in listOf(info(packageName = "other.package"), info(code = 106002), info(version = "1.6.2"), info(feature = false),
            info(classes = ".Factory;$pkg.Factory"), info(classes = "../outside"), info(classes = ""), info(signers = emptyList()))) {
            assertTrue(runCatching { inspect(data) }.isFailure)
        }
    }

    @Test fun sdkRequirementsAndLibraryTuplesAreActualCompatibilityGates() = runBlocking<Unit> {
        assertTrue(runCatching { inspect(info(min = 26), sdk = 22) }.isFailure)
        assertTrue(runCatching { inspect(info(max = 30), sdk = 35) }.isFailure)
        assertTrue(runCatching { inspect(info(min = -1)) }.isFailure)
        assertNotEquals(MihonLibraryVersion.parse("1.10"), MihonLibraryVersion.parse("1.1"))
        assertFalse(MihonLibraryVersion.parse("1.10").supported)
        assertTrue(runCatching { inspect(info(version = "1.10.1"), offer("1.10", "1.10.1")) }.isFailure)
        assertTrue(runCatching { inspect(info(version = "1.4.1"), offer("1.4", "1.4.1")) }.isFailure)
        assertEquals(MihonLibraryVersion(1, 6), inspect(info(version = "custom", libraryOverride = "1.6"), offer(version = "custom")).library)
    }

    @Test fun installedMetadataIsRevalidatedAgainstTheExactReviewedFingerprint() = runBlocking<Unit> {
        var current = info()
        val inspector = MihonArchiveInspector(context, { current }, 35)
        val stage = files.stageUnreviewed { apk().inputStream() }
        val expected = inspector.staged(files, stage, offer())
        stage.use { files.commit(it) }
        assertEquals(expected.fingerprint, inspector.installed(files, expected, offer()).fingerprint)
        assertEquals(expected.fingerprint, inspector.installed(files, expected).fingerprint)
        current = info(classes = ".DifferentFactory")
        assertTrue(runCatching { inspector.installed(files, expected, offer()) }.isFailure)
    }
}
