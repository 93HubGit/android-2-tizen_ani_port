package com.anilili.data.extensions

import android.app.Application
import com.anilili.data.auth.SecureTokenStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class NativeMihonCacheTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private var profile = "viewer"
    private val first = "a".repeat(64)
    private val second = "b".repeat(64)
    private lateinit var preferences: NativeSourcePreferences
    @Before fun open() {
        context.getSharedPreferences(SecureTokenStore.PREFS_NAME, 0).edit().clear().commit()
        preferences = NativeSourcePreferences(context) { profile }
    }
    @After fun close() {
        preferences.pause()
        val root = File(context.cacheDir.canonicalFile, "native-mihon-source")
        if (root.exists()) root.walkBottomUp().forEach { check(it.delete()) }
    }
    private suspend fun cache(key: String): File = preferences.open(profile, key).use { owner -> NativeSourceNetwork(owner).use { network ->
        withNativeMihonBindings(owner, network) { Injekt.get<Application>().cacheDir }
    } }

    @Test fun sdkFilterCachesPersistOnlyInsideTheirOriginalProfileAndPackageNamespace() = runBlocking<Unit> {
        val original = cache(first)
        assertNotEquals(context.cacheDir.canonicalFile, original)
        File(original, "filters-fixture").writeText("original-profile-data")
        assertEquals(original, cache(first))
        val otherPackage = cache(second)
        assertNotEquals(original, otherPackage); assertFalse(File(otherPackage, "filters-fixture").exists())
        profile = "other"
        val otherProfile = cache(first)
        assertNotEquals(original, otherProfile); assertFalse(File(otherProfile, "filters-fixture").exists())
        profile = "viewer"
        assertEquals("original-profile-data", File(cache(first), "filters-fixture").readText())
        assertTrue(original.canonicalPath.startsWith(File(context.cacheDir.canonicalFile, "native-mihon-source").canonicalPath + File.separator))
        assertFalse(original.name.contains(profile)); assertFalse(original.name.contains(first))
    }

    @Test fun aRetiredSdkApplicationCannotBorrowANewBindingEvenWhileItsOriginalContextIsOpen() = runBlocking<Unit> {
        preferences.open(profile, first).use { owner -> NativeSourceNetwork(owner).use { network ->
            val original = withNativeMihonBindings(owner, network) {
                Injekt.get<Application>().also { assertSame(it, it.applicationContext); assertTrue(it.cacheDir.isDirectory) }
            }
            owner.requireCurrent()
            assertTrue(runCatching { original.cacheDir }.isFailure)
            withNativeMihonBindings(owner, network) {
                assertTrue(Injekt.get<Application>().cacheDir.isDirectory)
                assertTrue(runCatching { original.cacheDir }.isFailure)
            }
        } }
    }

    @Test fun cacheSymlinksAreRejectedBeforeReturningAnotherOwnersPath() = runBlocking<Unit> {
        val original = cache(first)
        val elsewhere = java.nio.file.Files.createTempDirectory("mihon-cache-outside").toFile()
        try {
            check(original.delete())
            java.nio.file.Files.createSymbolicLink(original.toPath(), elsewhere.toPath())
            assertTrue(runCatching { cache(first) }.isFailure)
        } finally {
            java.nio.file.Files.deleteIfExists(original.toPath()); check(elsewhere.delete())
        }
    }
}
