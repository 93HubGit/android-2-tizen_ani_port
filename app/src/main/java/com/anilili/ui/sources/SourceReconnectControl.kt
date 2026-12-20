package com.anilili.ui.sources

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.anilili.data.AppGraph
import com.anilili.data.extensions.*
import com.anilili.data.library.SavedSourceItem
import com.anilili.data.profiles.Profiles
import com.anilili.data.storage.AccountScope
import com.anilili.ui.dialogs.MidnightSettingRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SourceReconnectControl(source: InstalledExtensionSource, item: SourceMediaItem, saved: SavedSourceItem,
    enabled: Boolean, account: AccountScope?) {
    val profile by Profiles.activeId.collectAsState()
    var saving by remember(item, saved, account) { mutableStateOf(false) }
    var done by remember(item, saved, account) { mutableStateOf(false) }
    var message by remember(item, saved, account) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val matches = source.ownerKey == saved.ownerKey && item.ref.target == saved.item.ref.target &&
        item.profileId == saved.item.profileId && account?.profileId == item.profileId && (profile ?: "default") == item.profileId
    MidnightSettingRow(if (done) "Reconnected to saved title" else "Reconnect saved title",
        description = when {
            done -> "Return to My List to continue. Your saved progress is unchanged."
            !matches -> "This result does not match your saved title. Choose another result."
            else -> "Use this source's current connection for your saved title. Your lists and progress stay unchanged."
        }, enabled = enabled && matches && !saving && !done, busy = saving, showChevron = false,
        onClick = {
            val captured = account
            if (captured != null && enabled && matches && !saving && !done) {
                saving = true; message = null
                scope.launch {
                    try {
                        AppGraph.requireReadingAccount(captured)
                        AppGraph.sourceSessions.resourceAuthority(source, item.profileId, requireNotNull(item.configurationSha256))
                        AppGraph.sourceLibrary.reconnect(captured, source, saved, item)
                        AppGraph.requireReadingAccount(captured)
                        done = true
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { message = "This title could not be reconnected. Reopen it from My List and try again." }
                    finally { saving = false }
                }
            }
        })
    message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}
