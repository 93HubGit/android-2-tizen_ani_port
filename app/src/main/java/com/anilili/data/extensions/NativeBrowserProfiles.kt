package com.anilili.data.extensions

import android.content.ContentValues
import com.anilili.data.storage.MediaDatabase
import com.anilili.data.storage.validateLocalId
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface NativeBrowserProfileAccess {
    fun names(): List<String>
    fun delete(name: String)
}

internal class NativeBrowserProfile(val name: String, val profile: String, val packageKey: String) {
    init {
        validateLocalId(profile); require(EXTENSION_HASH.matches(packageKey))
        require(NativeBrowserProfiles.scopedName(name) && name.startsWith("anilife_sdk_${nativeSettingsBrowserDomain(profile, packageKey)}_"))
    }
    override fun toString() = "NativeBrowserProfile"
}

/** Public cleanup receipts in the existing registry. These rows cannot approve or execute code. */
internal class NativeBrowserProfiles(private val database: MediaDatabase) {
    suspend fun records(profile: String? = null): List<NativeBrowserProfile> {
        profile?.let(::validateLocalId)
        return database.nativeBrowserCacheTransaction {
            query("extension_native_browser_profiles", arrayOf("name", "profile_id", "package_key"),
                profile?.let { "profile_id=?" }, profile?.let { arrayOf(it) }, null, null, "name", "65").use { rows ->
                require(rows.count <= 64) { "Native browser ownership limit" }
                buildList { while (rows.moveToNext()) add(NativeBrowserProfile(rows.getString(0), rows.getString(1), rows.getString(2))) }
            }
        }
    }

    private suspend fun record(record: NativeBrowserProfile) = database.nativeBrowserCacheTransaction {
        rawQuery("SELECT COUNT(*) FROM extension_native_browser_profiles", null).use {
            it.moveToFirst(); require(it.getInt(0) < 64) { "Native browser ownership needs recovery" }
        }
        insertOrThrow("extension_native_browser_profiles", null, ContentValues().apply {
            put("name", record.name); put("profile_id", record.profile); put("package_key", record.packageKey)
        })
    }

    private suspend fun forget(record: NativeBrowserProfile) = database.nativeBrowserCacheTransaction {
        delete("extension_native_browser_profiles", "name=? AND profile_id=? AND package_key=?",
            arrayOf(record.name, record.profile, record.packageKey)); Unit
    }

    /** Caller publishes into its compensation handle before any WebView creation can begin. */
    suspend fun reserve(stamp: NativePreferenceStamp, platform: NativeBrowserProfileAccess, limit: Int,
        requireOwner: () -> Unit, publish: (NativeBrowserProfile) -> Unit) = gate.withLock {
        require(limit in 1..4); requireOwner()
        val rows = records()
        val names = platform.names().filter(::managedName).toSet()
        require(names.size <= 32) { "Private browser cache needs recovery" }
        for (name in (names + rows.map { it.name }).filterNot { it in active }) {
            if (erase(platform, name)) rows.filter { it.name == name }.forEach { forget(it) }
        }
        require(platform.names().count(::managedName) < 16) { "Private browser cache needs recovery" }
        require(active.size < limit) { "Private browser concurrency limit" }
        requireOwner()
        val allocation = NativeBrowserProfile("anilife_sdk_${nativeSettingsBrowserDomain(stamp.profileId, stamp.packageKey)}_${UUID.randomUUID()}",
            stamp.profileId, stamp.packageKey)
        record(allocation)
        requireOwner()
        check(active.add(allocation.name))
        try { publish(allocation) }
        catch (failure: Throwable) { active.remove(allocation.name); throw failure }
    }

    /** A failed platform deletion keeps its durable owner for recovery/profile removal. */
    suspend fun retire(name: String, platform: NativeBrowserProfileAccess): Boolean = gate.withLock {
        require(managedName(name)); active.remove(name)
        if (!erase(platform, name)) return@withLock false
        records().filter { it.name == name }.forEach { forget(it) }
        true
    }

    suspend fun removeInactive(profile: String, requireInactive: () -> Unit,
        platform: () -> NativeBrowserProfileAccess?): Int = gate.withLock {
        requireInactive()
        val rows = records(profile)
        if (rows.isEmpty()) return@withLock 0
        val access = requireNotNull(platform()) { "Native browser data needs a supported WebView before profile removal" }
        rows.forEach { row ->
            requireInactive(); check(row.name !in active) { "Close native source browsers before profile removal" }
            check(erase(access, row.name)) { "Native browser data could not be removed" }
            requireInactive(); forget(row)
        }
        rows.size
    }

    private fun erase(platform: NativeBrowserProfileAccess, name: String): Boolean {
        require(managedName(name))
        return try {
            if (name in platform.names()) platform.delete(name)
            name !in platform.names()
        } catch (_: IllegalStateException) { false }
    }

    companion object {
        private val gate = Mutex()
        private val active = mutableSetOf<String>()
        private const val UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
        private val scoped = Regex("anilife_sdk_[0-9a-f]{64}_$UUID_PATTERN")
        private val legacy = Regex("anilife_sdk_$UUID_PATTERN")
        fun scopedName(name: String) = scoped.matches(name)
        fun managedName(name: String) = scopedName(name) || legacy.matches(name)
    }
}
