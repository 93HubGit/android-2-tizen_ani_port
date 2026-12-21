package com.anilili.data.settings

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SourceDefaultSetupPreferencesTest {
    @Test fun explicitSetupOptOutSurvivesTypedRestoreWithoutChangingOptionalModesOrDisabledSources() {
        val key = booleanPreferencesKey("extension_default_setup_v1")
        assertTrue(key in SettingsStore.backupKeys)
        val disabled = "a".repeat(64)
        val restored = buildJsonObject {
            put(key.name, false); put("extension_disabled_sources_v1", disabled)
            put("content_movies_tv_enabled", false); put("content_comics_enabled", false)
        }
        val prefs = mutablePreferencesOf()
        SettingsStore.applyRestoredSettings(prefs, restored)
        assertEquals(false, prefs[key])
        assertEquals(disabled, prefs[stringPreferencesKey("extension_disabled_sources_v1")])
        assertEquals(false, prefs[booleanPreferencesKey("content_movies_tv_enabled")])
        assertEquals(false, prefs[booleanPreferencesKey("content_comics_enabled")])
        assertEquals(JsonPrimitive(false), SettingsStore.approvedBackupSettings(restored)[key.name])
        assertTrue(runCatching { SettingsStore.validateBackupSettings(buildJsonObject { put(key.name, "false") }) }.isFailure)
    }
}
