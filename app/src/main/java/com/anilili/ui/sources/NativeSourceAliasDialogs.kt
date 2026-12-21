package com.anilili.ui.sources

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.anilili.data.extensions.*
import com.anilili.ui.dialogs.*

@Composable
internal fun NativeSourceAliasReview(primary: SourceInventoryItem, alternate: SourceInventoryItem,
    onDismiss: () -> Unit, onApprove: () -> Unit) {
    val keep = requireNotNull(primary.native); val other = requireNotNull(alternate.native)
    var confirmed by remember(primary.key, alternate.key) { mutableStateOf(false) }
    val allowed = alternate.nativeAlternatives.isEmpty() && nativeDuplicateSignature(keep) != null
        && nativeDuplicateSignature(keep) == nativeDuplicateSignature(other)
    MidnightConfirmDialog(onDismiss = onDismiss, kicker = "Source offers", title = "Group these identical native sources?",
        body = "Show one source row with ${keep.source.name} from the chosen origin. Each origin keeps its own enabled choice, approval, settings and saved media. Nothing is uninstalled or transferred.",
        confirmText = "Group sources", destructive = false, confirmEnabled = confirmed && allowed,
        onConfirm = onApprove, details = {
            Text("Chosen origin", style = MaterialTheme.typography.labelMedium); NativeAliasEvidence(keep)
            Text("Alternate origin", style = MaterialTheme.typography.labelMedium); NativeAliasEvidence(other)
            if (alternate.nativeAlternatives.isNotEmpty()) MidnightInlineNotice("Keep the already grouped source, or ungroup its alternate origins first.")
            MidnightSettingSwitchRow("I confirm these offers are equivalent", confirmed, { confirmed = it })
        })
}

@Composable
private fun NativeAliasEvidence(source: NativeInstalledPackage) {
    Text(source.parent.repositoryUrl, style = MaterialTheme.typography.bodySmall)
    Text("${source.source.version} · ${source.source.humanLanguages.joinToString()}", style = MaterialTheme.typography.bodySmall)
    source.parent.currentCode?.let { Text("Package SHA256: ${it.artifact.sha256}", style = MaterialTheme.typography.bodySmall) }
    (source.source.selector as? NativeMihonSelector)?.let { Text("Source ID: ${it.declaredId} · ${it.language}", style = MaterialTheme.typography.bodySmall) }
}

@Composable
internal fun NativeSourceOrigins(item: SourceInventoryItem, busy: Set<String>, vm: SourcesViewModel, onDismiss: () -> Unit) {
    val primary = requireNotNull(item.native)
    MidnightModal(onDismiss = onDismiss) {
        MidnightModalTitle("Sources", "Grouped source origins", "Browsing uses the chosen origin. Saved titles still open their exact original source. Ungroup an alternate to manage its independent choices.")
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Chosen origin", style = MaterialTheme.typography.labelMedium); NativeAliasEvidence(primary)
            item.nativeAlternatives.forEach { alternate ->
                Text("Alternate origin", style = MaterialTheme.typography.labelMedium); NativeAliasEvidence(alternate)
                MidnightQuietAction("Ungroup this origin", { vm.removeNativeAlias(primary, alternate) }, enabled = item.key !in busy)
            }
        }
        MidnightFilledAction("Done", onDismiss)
    }
}
