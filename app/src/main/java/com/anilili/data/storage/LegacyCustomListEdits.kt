package com.anilili.data.storage

import com.anilili.data.library.*
import com.anilili.data.model.legacyAndroidAnimeRef
import java.util.UUID
import kotlinx.serialization.json.*

private fun legacyListName(raw: String): String? = normalizedListName(raw)?.takeIf {
    it.none(Char::isISOControl) && Charsets.UTF_8.newEncoder().canEncode(it)
}

private fun MediaDatabase.Transaction.legacyList(state: LegacyLibraryState, name: String): LocalEntity? {
    if (state.customLists.none { listKey(it.name) == listKey(name) }) return null
    return editableListRows().single { listKey(it.value.getValue("name").jsonPrimitive.content) == listKey(name) }
}

private fun MediaDatabase.Transaction.writeListOps(previous: CustomListOps, next: CustomListOps) {
    val rows = legacyCustomListOpRows(next)
    val keys = rows.map { it.key }.toSet()
    legacyCustomListOpRows(previous).filter { it.key !in keys }.forEach { remove(it.collection, it.key) }
    rows.forEach { put(it) }
}

internal fun MediaDatabase.Transaction.createLegacyList(account: AccountScope, rawName: String): String? {
    requireLocalMutation(); requireAccountScope(account)
    val state = legacyLibraryState()
    val name = legacyListName(rawName) ?: return null
    val parents = editableListRows()
    if (parents.any { listKey(it.value.getValue("name").jsonPrimitive.content) == listKey(name) }) return null
    check(parents.size < 20_000) { "Too many lists" }
    val now = System.currentTimeMillis(); val id = UUID.randomUUID().toString()
    parents.forEachIndexed { index, row -> put(LocalEntity(row.collection, JsonObject(row.value + ("position" to JsonPrimitive(index + 1))))) }
    put(LocalEntity(LocalCollection.LIST, buildJsonObject {
        put("id", id); put("name", name); put("position", 0); put("createdAt", now); put("updatedAt", now)
    }))
    put(legacyLocalRow("list-alias", parentId = id) { put("name", name); put("position", 0) })
    writeListOps(state.customListOps, state.customListOps.created(name))
    return name
}

internal fun MediaDatabase.Transaction.renameLegacyList(account: AccountScope, from: String, rawTo: String): String? {
    requireLocalMutation(); requireAccountScope(account)
    val state = legacyLibraryState(); val parent = legacyList(state, from) ?: return null
    val to = legacyListName(rawTo) ?: return null
    val oldName = parent.value.getValue("name").jsonPrimitive.content
    if (to == oldName) return to
    if (editableListRows().any { it.key != parent.key && listKey(it.value.getValue("name").jsonPrimitive.content) == listKey(to) }) return null
    var ops = state.customListOps.deleted(oldName).created(to)
    state.customLists.single { listKey(it.name) == listKey(oldName) }.entries.filter { it.anilistId > 0 }.forEach { ops = ops.added(to, it.anilistId) }
    put(LocalEntity(parent.collection, JsonObject(parent.value + buildJsonObject { put("name", to); put("updatedAt", System.currentTimeMillis()) })))
    writeListOps(state.customListOps, ops)
    return to
}

internal fun MediaDatabase.Transaction.deleteLegacyList(account: AccountScope, name: String): Boolean {
    requireLocalMutation(); requireAccountScope(account)
    val state = legacyLibraryState(); val parent = legacyList(state, name) ?: return false
    remove(LocalCollection.LIST, parent.key)
    writeListOps(state.customListOps, state.customListOps.deleted(parent.value.getValue("name").jsonPrimitive.content))
    return true
}

internal fun MediaDatabase.Transaction.setLegacyListMember(account: AccountScope, name: String, entry: WatchlistEntry,
    member: Boolean, keepEmptyMalList: Boolean): Boolean {
    requireLocalMutation(); requireAccountScope(account)
    val state = legacyLibraryState(); val parent = legacyList(state, name) ?: return false
    val ref = legacyAndroidAnimeRef(entry.anilistId); val key = "${parent.key}:${ref.kind}:${ref.mediaKey}"
    if ((entity(LocalCollection.LIST_MEMBER, key) != null) == member) return false
    val canonicalName = parent.value.getValue("name").jsonPrimitive.content
    val now = System.currentTimeMillis()
    if (member) {
        val members = editableListRows(parent.key); check(members.size < 20_000) { "This list is too large to edit" }
        val libraryKey = "${ref.kind}:${ref.mediaKey}"
        val library = entity(LocalCollection.LIBRARY, libraryKey)
        if (library == null) put(LocalEntity(LocalCollection.LIBRARY, buildJsonObject {
            put("ref", storageJson.encodeToJsonElement(ref)); put("title", entry.title); put("poster", entry.cover?.let(::JsonPrimitive) ?: JsonNull)
        }))
        members.forEachIndexed { index, row -> put(LocalEntity(row.collection, JsonObject(row.value + ("position" to JsonPrimitive(index + 1))))) }
        put(LocalEntity(LocalCollection.LIST_MEMBER, buildJsonObject {
            put("parentId", parent.key); put("ref", library?.value?.getValue("ref") ?: storageJson.encodeToJsonElement(ref))
            put("position", 0); put("addedAt", now); put("updatedAt", now)
        }))
        put(legacyLocalRow("member", entry.anilistId, parent.key) {
            put("title", entry.title); put("poster", entry.cover?.let(::JsonPrimitive) ?: JsonNull)
            put("format", entry.format?.let(::JsonPrimitive) ?: JsonNull); put("averageScore", entry.averageScore?.let(::JsonPrimitive) ?: JsonNull)
        })
    } else {
        remove(LocalCollection.LIST_MEMBER, key); remove(LocalCollection.ANIME_LOCAL, "member:${parent.key}:${entry.anilistId}")
    }
    var ops = when {
        entry.anilistId <= 0 -> state.customListOps
        member -> state.customListOps.added(canonicalName, entry.anilistId)
        else -> state.customListOps.removed(canonicalName, entry.anilistId)
    }
    if (!member && keepEmptyMalList && state.customLists.single { listKey(it.name) == listKey(canonicalName) }.entries.all { it.anilistId == entry.anilistId }) {
        ops = ops.created(canonicalName)
    }
    writeListOps(state.customListOps, ops)
    return true
}

internal fun MediaDatabase.Transaction.settleLegacyListOps(account: AccountScope, sent: CustomListOps, kept: CustomListOps): Boolean {
    requireLocalMutation(); requireAccountScope(account)
    val previous = legacyLibraryState().customListOps
    val next = previous.minus(sent, kept)
    if (next == previous) return false
    writeListOps(previous, next)
    return true
}
