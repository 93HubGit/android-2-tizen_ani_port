package com.anilili.data.settings

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import java.io.File
import com.anilili.data.auth.SecureTokenStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [22, 35], manifest = Config.NONE, application = Application::class)
class SourceSettingsStoreTest {
    @Before @After fun resetProcessLifetimeSettingsWorkers() = runBlocking<Unit> {
        // Each method models a fresh process; the singleton's collectors otherwise outlive its test Application.
        val workers = ReflectionHelpers.getStaticField<CoroutineScope>(SettingsStore::class.java, "scope")
        withTimeout(5000) { workers.coroutineContext[Job]!!.children.toList().forEach { it.cancelAndJoin() } }
        ReflectionHelpers.getStaticField<MutableStateFlow<Boolean>>(SettingsStore::class.java, "loaded").value = false
    }

    @Test fun contentModeIsDurableBackedUpAndRejectsRetiredProfilesAndFailedWrites() = runBlocking<Unit> {
        SettingsStore.init(RuntimeEnvironment.getApplication())
        withTimeout(5000) { SettingsStore.awaitLoaded() }
        assertEquals(ContentSelection(), SettingsStore.contentSelection.value)
        val selection = ContentSelection(ContentMode.MOVIE_TV, com.anilili.data.model.MediaKind.TV)
        val profile = com.anilili.data.profiles.Profiles.activeId.value ?: "default"
        SettingsStore.setContentSelection(selection, profile)
        val backup = SettingsStore.backupSettings()
        assertEquals(JsonPrimitive("movie_tv"), backup["content_mode"])
        assertEquals(JsonPrimitive("TV"), backup["content_streaming_kind"])
        assertTrue(runCatching { SettingsStore.setContentSelection(ContentSelection(ContentMode.COMICS), "retired-$profile") }.isFailure)
        assertEquals(backup, SettingsStore.backupSettings())
        SettingsStore.restoreSettings(JsonObject(emptyMap()))
        withTimeout(5000) { SettingsStore.contentSelection.first { it == ContentSelection() } }
        SettingsStore.restoreSettings(backup)
        withTimeout(5000) { SettingsStore.contentSelection.first { it == selection } }
        val comics = ContentSelection(ContentMode.COMICS, comicFormat = ComicFormat.MANHWA)
        SettingsStore.setContentSelection(comics, profile)
        val reading = SettingsStore.backupSettings()
        assertEquals(JsonPrimitive("comics"), reading["content_mode"])
        assertEquals(JsonPrimitive("MANHWA"), reading["content_comic_format"])
        assertNull(reading["content_streaming_kind"])
        withTimeout(5000) { SettingsStore.contentSelection.first { it == comics } }
        val originalStore = ReflectionHelpers.getStaticField<DataStore<Preferences>>(SettingsStore::class.java, "store")
        val failing = object : DataStore<Preferences> by originalStore {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = throw java.io.IOException("fixture")
        }
        ReflectionHelpers.setStaticField(SettingsStore::class.java, "store", failing)
        try {
            assertTrue(runCatching { SettingsStore.setContentSelection(ContentSelection(ContentMode.ANIME), profile) }.isFailure)
            assertEquals(comics, SettingsStore.contentSelection.value)
        } finally { ReflectionHelpers.setStaticField(SettingsStore::class.java, "store", originalStore) }
        assertEquals(reading, SettingsStore.backupSettings())
        for (legacy in listOf("manga", "manhwa", "comics_webtoon")) {
            SettingsStore.restoreSettings(buildJsonObject {
                put("content_mode", legacy); put("content_streaming_kind", "TV"); put("content_comic_format", "MANHWA")
            })
            withTimeout(5000) { SettingsStore.contentSelection.first { it == ContentSelection(ContentMode.COMICS) } }
        }
        SettingsStore.restoreSettings(reading)
        withTimeout(5000) { SettingsStore.contentSelection.first { it == comics } }
        SettingsStore.restoreSettings(buildJsonObject { put("content_mode", "novel") })
        withTimeout(5000) { SettingsStore.contentSelection.first { it == ContentSelection() } }
    }
    @Test fun concurrentEditorsAndStaleProfilesCannotOverwriteEncryptedConfiguration() = runBlocking<Unit> {
        SettingsStore.init(RuntimeEnvironment.getApplication())
        withTimeout(5000) { SettingsStore.awaitLoaded() }
        val origin = "https://editing-fixture.example/extensions/"
        val identity = "quickjs:fixture-source"
        val before = JsonObject(emptyMap())
        val first = buildJsonObject { put("token", "private-first") }
        val second = buildJsonObject { put("token", "private-second") }
        SettingsStore.setExtensionSourceConfiguration(origin, identity, before)
        val results = listOf(first, second).map { next -> async(Dispatchers.Default) {
            try { SettingsStore.setExtensionSourceConfiguration(origin, identity, next, before, "default"); true }
            catch (_: IllegalStateException) { false }
        } }.awaitAll()
        assertEquals(1, results.count { it })
        val accepted = if (results[0]) first else second
        assertEquals(accepted, SettingsStore.extensionSourceConfiguration(origin, identity))
        try {
            SettingsStore.setExtensionSourceConfiguration(origin, identity, before, accepted, "another-profile")
            fail("Stale profile settings accepted")
        } catch (_: IllegalStateException) { }
        assertEquals(accepted, SettingsStore.extensionSourceConfiguration(origin, identity))
    }

    @Test fun persistsChoicesAndProtectsSecrets() = runBlocking<Unit> {
        // shortcut: pre-26 DataStore needs POSIX rename replacement; Linux CI covers it until Windows supports it.
        assumeFalse("Windows renameTo cannot replace the existing pre-26 DataStore file",
            Build.VERSION.SDK_INT < 26 && File.separatorChar == '\\')
        val context = RuntimeEnvironment.getApplication()
        SettingsStore.init(context)
        withTimeout(5000) { SettingsStore.awaitLoaded() }
        val first = "1".repeat(64)
        val second = "2".repeat(64)
        val origin = "https://primary-fixture.example/extensions/"
        val mirror = "https://mirror-fixture.example/extensions/"
        val identity = "quickjs:fixture-source"
        assertTrue(SettingsStore.isExtensionSourceEnabled(first))
        SettingsStore.setExtensionSourceEnabled(first, false)
        SettingsStore.setExtensionSourcePriority(listOf(second, first))
        assertFalse("Disabled source was re-enabled after changing priority", SettingsStore.isExtensionSourceEnabled(first))
        assertTrue(SettingsStore.isExtensionSourceEnabled(second))
        val sourceSettings = buildJsonObject { put("apiKey", "private-source-config-fixture"); put("language", "en") }
        SettingsStore.setExtensionSourceConfiguration(origin, identity, sourceSettings)
        try {
            SettingsStore.setExtensionSourceConfiguration(origin, identity, buildJsonObject { put("apiKey", "x".repeat(32768)) })
            fail("Oversized configuration was stored")
        } catch (_: IllegalArgumentException) { }
        assertEquals(sourceSettings, SettingsStore.extensionSourceConfiguration(origin, identity))
        assertEquals(JsonObject(emptyMap()), SettingsStore.extensionSourceConfiguration(mirror, identity))
        val backup = SettingsStore.backupSettings()
        assertEquals(JsonPrimitive(first), backup["extension_disabled_sources_v1"])
        assertEquals(JsonPrimitive("$second,$first"), backup["extension_source_priority_v1"])
        assertFalse(backup.toString().contains("private-source-config-fixture"))
        assertFalse(backup.keys.any { it.startsWith("extension_source_config_") })
        val auth = context.getSharedPreferences(SecureTokenStore.PREFS_NAME, Context.MODE_PRIVATE)
        assertFalse(auth.getString(SettingsStore.extensionConfigurationSlot(origin, identity), "")!!.contains("private-source-config-fixture"))
        SettingsStore.setExtensionSourceEnabled(first, true)
        assertTrue(SettingsStore.isExtensionSourceEnabled(first))
        SettingsStore.restoreSettings(backup)
        assertFalse(SettingsStore.isExtensionSourceEnabled(first))
        assertEquals(sourceSettings, SettingsStore.extensionSourceConfiguration(origin, identity))
    }
}
