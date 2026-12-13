package com.anilili.data.storage

import com.anilili.data.library.CustomListOps

/** Provider tokens/transient views and launcher effects remain with the caller after commit. */
internal fun MediaDatabase.Transaction.clearLegacyTrackerState(account: AccountScope): Boolean {
    requireLocalMutation(); requireAccountScope(account)
    val state = legacyLibraryState()
    var changed = replaceLegacyRemoteCache(account, emptyList(), emptyList())
    state.dismissals.forEach { if (remove(LocalCollection.ANIME_LOCAL, "dismissal:${it.anilistId}")) changed = true }
    state.pendingSavedSync.forEach { if (remove(LocalCollection.ANIME_LOCAL, "pending:$it")) changed = true }
    val seeded = state.history.filter { it.fromRemote }.map { it.anilistId }.toSet()
    if (seeded.isNotEmpty() && removeLegacyHistory(account, seeded).isNotEmpty()) changed = true
    var ops = CustomListOps()
    state.customLists.forEach { list ->
        ops = ops.created(list.name)
        list.entries.filter { it.anilistId > 0 }.forEach { ops = ops.added(list.name, it.anilistId) }
    }
    if (ops != state.customListOps) { writeListOps(state.customListOps, ops); changed = true }
    return changed
}
