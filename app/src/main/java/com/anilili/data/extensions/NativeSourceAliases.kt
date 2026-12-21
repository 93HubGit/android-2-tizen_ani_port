package com.anilili.data.extensions

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.anilili.data.storage.MediaDatabase
import com.anilili.data.storage.validateLocalId
import kotlinx.serialization.json.*
import kotlinx.coroutines.CancellationException

/** Display grouping only. Source execution, code grants, credentials and saved identities stay put. */
internal fun nativeDuplicateSignature(value: NativeInstalledPackage): String? {
    val code = value.parent.currentCode ?: return null
    return extensionSha256(extensionCanonical(buildJsonArray {
        add(value.profileId); add(value.source.engine); add(code.artifact.sha256); add(code.artifact.bytes)
        add(value.source.selector.fingerprint); add(value.source.nativeVersion); add(JsonPrimitive(value.source.nativeVersionName))
        add(JsonArray(value.source.contentKinds.map { JsonPrimitive(it.name) }.sortedBy { it.content }))
        add(JsonArray(value.source.humanLanguages.sorted().map(::JsonPrimitive)))
        add(JsonArray(value.source.capabilities.sorted().map(::JsonPrimitive))); add(value.source.visibility)
    }))
}

internal object NativeSourceAliasFormat {
    const val NAME = "anilife.native-source-alias.v1"
    class Review(val profile: String, val from: String, val to: String, val primary: JsonObject, val alternate: JsonObject)
    fun key(profile: String, from: String): String = extensionSha256(extensionCanonical(buildJsonArray {
        add(NAME); add(profile); add(from)
    }))
    fun read(row: Cursor): Review {
        fun text(name: String) = row.getString(row.getColumnIndexOrThrow(name))
        val raw = text("review_json").toByteArray(Charsets.UTF_8)
        require(raw.size <= 32768 && extensionSha256(raw) == text("review_sha256")) { "Damaged source grouping review" }
        val value = extensionJson(raw, 32768)
        value.fields("format", "profile", "from", "to", "approvedAt", "primary", "alternate")
        require(value["format"] == JsonPrimitive(NAME))
        val profile = value.getValue("profile").extensionString(128).also(::validateLocalId)
        val from = value.getValue("from").extensionString(64, EXTENSION_HASH)
        val to = value.getValue("to").extensionString(64, EXTENSION_HASH)
        require(from != to && key(profile, from) == text("offer_key") && to == text("owner_key"))
        value.getValue("approvedAt").extensionInteger(0)
        return Review(profile, from, to, value.getValue("primary").extensionObject(), value.getValue("alternate").extensionObject())
    }
}

/** Reuses the existing registry alias table; no source/credential store or execution remapping. */
internal class NativeSourceAliases(private val database: MediaDatabase, private val preferences: NativeSourcePreferences,
    private val clock: () -> Long, private val load: (SQLiteDatabase, String, String) -> NativeInstalledPackage) {
    private fun current(db: SQLiteDatabase, expected: NativeInstalledPackage): NativeInstalledPackage {
        preferences.requireActiveProfile(expected.profileId)
        return load(db, expected.profileId, expected.installation.ownerKey).also {
            check(it.authoritySha256 == expected.authoritySha256 && it.installation == expected.installation)
            check(preferences.configuration(it.profileId, it.source.packageKey) == it.configurationRevision) { "Rediscover changed source settings before grouping" }
        }
    }
    private fun stamp(value: NativeInstalledPackage): JsonObject = buildJsonObject {
        put("owner", value.installation.ownerKey); put("authority", value.authoritySha256)
        put("artifact", requireNotNull(value.parent.currentCode).artifact.sha256)
        put("configuration", value.configurationRevision); put("selector", value.source.selector.fingerprint)
    }

    suspend fun reviewed(profile: String): Map<String, String> = database.registryTransaction {
        preferences.requireActiveProfile(profile)
        approved(this, profile).also { preferences.requireActiveProfile(profile) }
    }

    private fun approved(db: SQLiteDatabase, profile: String): Map<String, String> {
        val values = linkedMapOf<String, String>()
        val loaded = mutableMapOf<String, NativeInstalledPackage?>()
        fun source(key: String): NativeInstalledPackage? = loaded.getOrPut(key) {
            try { load(db, profile, key).let { current(db, it) } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        }
        db.query("extension_source_aliases", null, null, null, null, null, null).use { rows ->
            require(rows.count <= 4096) { "Source grouping limit" }
            while (rows.moveToNext()) {
                val raw = rows.getString(rows.getColumnIndexOrThrow("review_json")).toByteArray(Charsets.UTF_8)
                if (extensionJson(raw, 32768)["format"] != JsonPrimitive(NativeSourceAliasFormat.NAME)) continue
                val review = NativeSourceAliasFormat.read(rows)
                if (review.profile != profile) continue
                val keep = source(review.to) ?: continue
                val alternate = source(review.from) ?: continue
                if (stamp(keep) != review.primary || stamp(alternate) != review.alternate) continue
                if (nativeDuplicateSignature(keep) != nativeDuplicateSignature(alternate) || nativeDuplicateSignature(keep) == null) continue
                values[review.from] = review.to
            }
        }
        // A group has one explicit owner. Do not resolve hidden chains/cycles into a new owner.
        return values.filterValues { it !in values }
    }

    suspend fun approve(primary: NativeInstalledPackage, alternate: NativeInstalledPackage) = database.registryTransaction(write = true) {
        require(primary.profileId == alternate.profileId && primary.installation.ownerKey != alternate.installation.ownerKey)
        val keep = current(this, primary); val duplicate = current(this, alternate)
        val signature = requireNotNull(nativeDuplicateSignature(keep))
        require(signature == nativeDuplicateSignature(duplicate)) { "Different native source implementations remain separate" }
        val before = approved(this, keep.profileId)
        require(keep.installation.ownerKey !in before && duplicate.installation.ownerKey !in before
            && duplicate.installation.ownerKey !in before.values) { "Source grouping changed; review it again" }
        val key = NativeSourceAliasFormat.key(keep.profileId, duplicate.installation.ownerKey)
        rawQuery("SELECT COUNT(*) FROM extension_source_aliases WHERE offer_key<>?", arrayOf(key)).use {
            it.moveToFirst(); require(it.getInt(0) < 4096) { "Source grouping limit" }
        }
        val review = extensionCanonical(buildJsonObject {
            put("format", NativeSourceAliasFormat.NAME); put("profile", keep.profileId)
            put("from", duplicate.installation.ownerKey); put("to", keep.installation.ownerKey); put("approvedAt", clock())
            put("primary", stamp(keep)); put("alternate", stamp(duplicate))
        })
        require(review.size <= 32768)
        insertWithOnConflict("extension_source_aliases", null, ContentValues().apply {
            put("offer_key", key); put("owner_key", keep.installation.ownerKey)
            put("review_json", review.toString(Charsets.UTF_8)); put("review_sha256", extensionSha256(review))
        }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
        preferences.requireActiveProfile(keep.profileId)
        keep.installation.ownerKey
    }

    suspend fun remove(primary: NativeInstalledPackage, alternate: NativeInstalledPackage) = database.registryTransaction(write = true) {
        require(primary.profileId == alternate.profileId)
        current(this, primary); current(this, alternate)
        val key = NativeSourceAliasFormat.key(primary.profileId, alternate.installation.ownerKey)
        query("extension_source_aliases", null, "offer_key=?", arrayOf(key), null, null, null).use {
            check(it.moveToFirst()) { "Source grouping is no longer current" }
            val review = NativeSourceAliasFormat.read(it)
            check(review.profile == primary.profileId && review.to == primary.installation.ownerKey
                && review.from == alternate.installation.ownerKey && review.primary == stamp(primary) && review.alternate == stamp(alternate))
        }
        delete("extension_source_aliases", "offer_key=?", arrayOf(key))
        preferences.requireActiveProfile(primary.profileId)
    }
}
