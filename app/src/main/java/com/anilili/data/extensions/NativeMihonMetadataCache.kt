package com.anilili.data.extensions

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.anilili.data.storage.MediaDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal class NativeMihonRepositoryState(val url: String, val name: String?, val metadataSha256: String,
    val active: Boolean, val lifecycle: Long, val catalogRevision: Long, val refreshedAt: Long, val refreshFailed: Boolean) {
    override fun toString() = "NativeMihonRepositoryState"
}
internal class NativeMihonOfferState(val repository: NativeMihonRepositoryState, val offer: MihonExtensionOffer) {
    override fun toString() = "NativeMihonOfferState"
}

/** Mihon format operations within the existing device registry tables, lock and aggregate budgets. */
internal class NativeMihonMetadataCache(private val database: MediaDatabase, private val clock: () -> Long) {
    suspend fun get(address: String): NativeMihonRepositoryState? = database.registryTransaction {
        root(MihonRepositoryFormat.repositoryUrl(address))
    }
    /** Preserve live catalogs and removed-repository tombstones; bootstrap only a missing root. */
    suspend fun addDefault(catalog: MihonRepositoryCatalog): NativeMihonRepositoryState? {
        val old = get(catalog.url)
        if (old != null) return old.takeIf { it.active }
        return add(catalog, 0)
    }
    internal fun requireDefault(db: SQLiteDatabase, address: String, lifecycle: Long) = with(db) {
        val actual = requireNotNull(root(address)) { "Default Comics repository was removed" }
        check(actual.active && actual.lifecycle == lifecycle) { "Default Comics repository changed" }
    }
    suspend fun active(): List<NativeMihonRepositoryState> = database.registryTransaction {
        query("extension_native_repositories", null, "active=1 AND format='mihon'", null, null, null, "base_url").use { rows ->
            buildList { while (rows.moveToNext()) add(readRoot(rows)) }
        }
    }

    suspend fun add(catalog: MihonRepositoryCatalog, expectedLifecycle: Long): NativeMihonRepositoryState = write(catalog) { old ->
        check((old?.lifecycle ?: 0) == expectedLifecycle) { "Comics repository changed during review" }
        if (old?.active == true) old else NativeMihonRepositoryState(catalog.url, catalog.name, catalog.metadataSha256,
            true, next(old?.lifecycle ?: 0), next(old?.catalogRevision ?: 0), now(), false)
    }
    suspend fun refresh(expected: NativeMihonRepositoryState, catalog: MihonRepositoryCatalog): NativeMihonRepositoryState {
        require(catalog.url == expected.url)
        return write(catalog) { old ->
            requireCurrentRoot(old, expected)
            NativeMihonRepositoryState(catalog.url, catalog.name, catalog.metadataSha256, true, expected.lifecycle,
                next(expected.catalogRevision), now(), false)
        }
    }

    private suspend fun write(catalog: MihonRepositoryCatalog,
        prepare: (NativeMihonRepositoryState?) -> NativeMihonRepositoryState): NativeMihonRepositoryState {
        val checked = withContext(Dispatchers.Default) {
            val operation = currentCoroutineContext()
            var metadataBytes = 0L
            catalog.offers.map { offer ->
                operation.ensureActive()
                val bytes = extensionCanonical(MihonRepositoryCodec.offer(offer))
                require(bytes.size in 1..32768) { "Comics package metadata byte limit" }
                metadataBytes += bytes.size
                require(metadataBytes <= 32L * 1024 * 1024) { "Comics metadata cache byte limit" }
                val restored = MihonRepositoryCodec.offer(extensionJson(bytes, 32768))
                require(restored.repositoryUrl == catalog.url && restored.offerKey == offer.offerKey)
                Triple(restored, bytes, extensionSha256(bytes))
            }
        }
        val operation = currentCoroutineContext()
        return database.registryTransaction(write = true) {
            operation.ensureActive()
            val old = root(catalog.url)
            val state = prepare(old)
            if (state === old) return@registryTransaction state
            if (old == null) rawQuery("SELECT (SELECT COUNT(*) FROM extension_repositories)+(SELECT COUNT(*) FROM extension_native_repositories)", null).use {
                it.moveToFirst(); require(it.getLong(0) < 64) { "Repository history limit reached" }
            }
            save(state)
            insertWithOnConflict("extension_native_lists", null, ContentValues().apply {
                put("base_url", state.url); put("list_url", state.url); put("revision", state.catalogRevision)
                put("refreshed_at", state.refreshedAt); put("refresh_failed", 0)
            }, SQLiteDatabase.CONFLICT_IGNORE)
            update("extension_native_lists", ContentValues().apply {
                put("revision", state.catalogRevision); put("refreshed_at", state.refreshedAt); put("refresh_failed", 0)
            }, "base_url=? AND list_url=?", arrayOf(state.url, state.url))
            delete("extension_native_offers", "base_url=?", arrayOf(state.url))
            for ((offer, bytes, hash) in checked) {
                operation.ensureActive()
                insertOrThrow("extension_native_offers", null, ContentValues().apply {
                    put("base_url", state.url); put("list_url", state.url); put("offer_key", offer.offerKey)
                    put("package_key", offer.packageKey); put("display_name", offer.name)
                    put("payload", bytes.toString(Charsets.UTF_8)); put("payload_sha256", hash); put("byte_count", bytes.size)
                })
            }
            rawQuery("SELECT COUNT(*),COALESCE(SUM(byte_count),0) FROM extension_native_offers", null).use {
                it.moveToFirst(); require(it.getLong(0) <= 20_000 && it.getLong(1) <= 32L * 1024 * 1024) { "Native metadata cache limit reached" }
            }
            operation.ensureActive(); state
        }
    }

    suspend fun remove(expected: NativeMihonRepositoryState) = database.registryTransaction(write = true) {
        val old = current(expected)
        save(NativeMihonRepositoryState(old.url, old.name, old.metadataSha256, false, next(old.lifecycle),
            next(old.catalogRevision), old.refreshedAt, false))
        delete("extension_native_lists", "base_url=?", arrayOf(old.url))
    }
    suspend fun failed(expected: NativeMihonRepositoryState) = database.registryTransaction(write = true) {
        val old = current(expected)
        save(NativeMihonRepositoryState(old.url, old.name, old.metadataSha256, true, old.lifecycle, old.catalogRevision, old.refreshedAt, true))
        update("extension_native_lists", ContentValues().apply { put("refresh_failed", 1) }, "base_url=?", arrayOf(old.url))
    }
    suspend fun page(address: String, offset: Int = 0, limit: Int = 50): List<MihonExtensionOffer> {
        require(offset in 0..5000 && limit in 1..100)
        val url = MihonRepositoryFormat.repositoryUrl(address)
        return database.registryTransaction {
            val repository = current(requireNotNull(root(url)?.takeIf { it.active }) { "Comics repository is unavailable" })
            query("extension_native_offers", null, "base_url=?", arrayOf(url), null, null,
                "display_name COLLATE NOCASE,package_key,offer_key", "$offset,$limit").use { rows ->
                buildList { while (rows.moveToNext()) add(readOffer(repository, rows)) }
            }
        }
    }
    suspend fun offer(expected: NativeMihonRepositoryState, key: String): NativeMihonOfferState {
        require(EXTENSION_HASH.matches(key))
        return database.registryTransaction {
            val repository = current(expected)
            NativeMihonOfferState(repository, readOffer(repository, key))
        }
    }
    suspend fun requireCurrent(expected: NativeMihonOfferState) = database.registryTransaction { requireCurrent(this, expected) }
    internal fun requireCurrent(db: SQLiteDatabase, expected: NativeMihonOfferState) = with(db) {
        val repository = current(expected.repository)
        val actual = readOffer(repository, expected.offer.offerKey)
        check(extensionCanonical(MihonRepositoryCodec.offer(actual)).contentEquals(extensionCanonical(MihonRepositoryCodec.offer(expected.offer)))) {
            "Comics package metadata changed during review"
        }
    }
    private fun SQLiteDatabase.readOffer(repository: NativeMihonRepositoryState, key: String): MihonExtensionOffer =
        query("extension_native_offers", null, "base_url=? AND list_url=? AND offer_key=?", arrayOf(repository.url, repository.url, key), null, null, null).use {
            require(it.count == 1 && it.moveToFirst()) { "Comics package is missing or ambiguous" }; readOffer(repository, it)
        }
    private fun readOffer(repository: NativeMihonRepositoryState, row: Cursor): MihonExtensionOffer {
        require(row.text("base_url") == repository.url && row.text("list_url") == repository.url)
        val bytes = row.text("payload").toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..32768 && bytes.size.toLong() == row.number("byte_count", 1, 32768)
            && extensionSha256(bytes) == row.text("payload_sha256")) { "Damaged Comics package metadata" }
        return MihonRepositoryCodec.offer(extensionJson(bytes, 32768)).also {
            require(it.repositoryUrl == repository.url && it.packageKey == row.text("package_key")
                && it.offerKey == row.text("offer_key") && it.name == row.text("display_name")) { "Comics package headers disagree" }
        }
    }
    private fun requireCurrentRoot(actual: NativeMihonRepositoryState?, expected: NativeMihonRepositoryState) =
        check(actual != null && actual.active && actual.url == expected.url && actual.lifecycle == expected.lifecycle
            && actual.catalogRevision == expected.catalogRevision && actual.metadataSha256 == expected.metadataSha256) { "Comics repository is no longer current" }
    private fun SQLiteDatabase.current(expected: NativeMihonRepositoryState): NativeMihonRepositoryState =
        requireNotNull(root(expected.url)).also { actual ->
            requireCurrentRoot(actual, expected)
            query("extension_native_lists", arrayOf("revision"), "base_url=? AND list_url=?", arrayOf(actual.url, actual.url), null, null, null).use {
                require(it.count == 1 && it.moveToFirst() && it.number("revision") == actual.catalogRevision) { "Comics catalog generation is damaged" }
            }
        }
    private fun SQLiteDatabase.root(url: String): NativeMihonRepositoryState? =
        query("extension_native_repositories", null, "base_url=?", arrayOf(url), null, null, null).use {
            if (it.moveToFirst()) readRoot(it) else null
        }
    private fun readRoot(row: Cursor): NativeMihonRepositoryState {
        require(row.text("format") == "mihon") { "Repository belongs to another format" }
        val bytes = row.text("payload").toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..65536 && extensionSha256(bytes) == row.text("payload_sha256")) { "Damaged Comics repository metadata" }
        val payload = extensionJson(bytes, 65536).also { it.fields("engine", "url", "name", "metadataSha256") }
        require(payload.getValue("engine").extensionString(32) == "mihon")
        val url = payload.getValue("url").extensionString(512)
        val name = payload.getValue("name").let { if (it == JsonNull) null else it.extensionString(256) }
        val hash = payload.getValue("metadataSha256").extensionString(64, EXTENSION_HASH)
        MihonRepositoryCatalog(url, name, hash, emptyList())
        require(url == row.text("base_url"))
        return NativeMihonRepositoryState(url, name, hash, row.flag("active"), row.number("lifecycle"), row.number("catalog_revision"),
            row.number("refreshed_at"), row.flag("refresh_failed"))
    }
    private fun SQLiteDatabase.save(state: NativeMihonRepositoryState) {
        val bytes = extensionCanonical(buildJsonObject {
            put("engine", "mihon"); put("url", state.url); put("name", state.name?.let(::JsonPrimitive) ?: JsonNull); put("metadataSha256", state.metadataSha256)
        })
        val values = ContentValues().apply {
            put("base_url", state.url); put("format", "mihon"); put("active", if (state.active) 1 else 0)
            put("lifecycle", state.lifecycle); put("catalog_revision", state.catalogRevision); put("refreshed_at", state.refreshedAt)
            put("refresh_failed", if (state.refreshFailed) 1 else 0); put("payload", bytes.toString(Charsets.UTF_8)); put("payload_sha256", extensionSha256(bytes))
        }
        if (update("extension_native_repositories", values, "base_url=?", arrayOf(state.url)) == 0)
            insertOrThrow("extension_native_repositories", null, values)
    }
    private fun Cursor.text(key: String): String = getString(getColumnIndexOrThrow(key))
    private fun Cursor.number(key: String, minimum: Long = 1, maximum: Long = MAX_EXTENSION_INTEGER): Long =
        getLong(getColumnIndexOrThrow(key)).also { require(it in minimum..maximum) }
    private fun Cursor.flag(key: String) = number(key, 0, 1) == 1L
    private fun next(value: Long) = (value + 1).also { require(it in 1..MAX_EXTENSION_INTEGER) }
    private fun now() = clock().also { require(it in 1..MAX_EXTENSION_INTEGER) }
}
