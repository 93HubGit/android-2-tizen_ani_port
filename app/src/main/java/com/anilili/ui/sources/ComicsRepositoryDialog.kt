package com.anilili.ui.sources

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.anilili.data.extensions.*
import com.anilili.ui.dialogs.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AddComicsRepositoryDialog(vm: SourcesViewModel, onDismiss: () -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    var proposal by remember { mutableStateOf<NativeMihonRepositoryProposal?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    MidnightModal(onDismiss = onDismiss) {
        MidnightModalTitle("Sources", "Add Comics repository", "Mihon-compatible repository metadata. Adding a repository does not install or approve its packages.")
        SourceManagementField("Repository JSON URL", address, { address = it.take(512); proposal = null; failed = false })
        proposal?.catalog?.let { review ->
            Text(review.name ?: "Comics repository", style = MaterialTheme.typography.titleMedium)
            Text(review.url, style = MaterialTheme.typography.bodySmall)
            Text("${review.offers.size} packages", style = MaterialTheme.typography.bodyMedium)
        }
        if (failed) MidnightInlineNotice("Repository could not be reviewed. Check its public HTTPS JSON URL.", tone = MidnightNoticeTone.ERROR)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        MidnightFilledAction(if (proposal == null) "Review repository" else "Add repository", {
            val reviewed = proposal
            if (reviewed != null) { vm.addComicsRepository(reviewed); onDismiss() }
            else {
                val requested = address; loading = true; failed = false
                scope.launch {
                    try { val result = vm.reviewComicsRepository(requested); if (address == requested) proposal = result }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { if (address == requested) failed = true }
                    finally { loading = false }
                }
            }
        }, enabled = !loading && address.isNotBlank())
        MidnightQuietAction("Cancel", onDismiss)
    }
}

private class ComicsPackagePage(val items: List<MihonExtensionOffer>, val failed: Boolean)

@Composable
internal fun ComicsRepositoryPackagesDialog(repository: NativeMihonRepositoryState, revision: Long, busy: Set<String>,
    vm: SourcesViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val defaults by produceState<NativeDefaultCatalog?>(null, context) {
        value = try { NativeDefaultCatalog.load(context) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null } // APK inspection remains mandatory even without a display hint.
    }
    var offset by rememberSaveable(repository.url, repository.catalogRevision) { mutableIntStateOf(0) }
    val page by produceState<ComicsPackagePage?>(null, repository.url, offset, revision) {
        value = null
        value = try { ComicsPackagePage(vm.comicsOffers(repository.url, offset), false) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { ComicsPackagePage(emptyList(), true) }
    }
    MidnightModal(onDismiss = onDismiss) {
        MidnightModalTitle("Comics repository", repository.name ?: "Comics packages", "Packages run with app permissions. Review exact bytes and source identities before approving installation.")
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (page == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (page?.failed == true) item { MidnightInlineNotice("Package cache could not be read. Refresh the repository to recover.", tone = MidnightNoticeTone.ERROR) }
            if (page?.items?.isEmpty() == true && page?.failed == false) item { Text("No packages on this page.") }
            items(page?.items.orEmpty(), key = { it.offerKey }) { offer ->
                val incompatible = mihonOfferIncompatibility(offer, android.os.Build.VERSION.SDK_INT, defaults)
                Text(offer.name, style = MaterialTheme.typography.titleMedium)
                Text("Version ${offer.versionName} · ${offer.sources.size} sources", style = MaterialTheme.typography.bodySmall)
                Text(offer.sources.map { it.language }.distinct().sorted().joinToString(), style = MaterialTheme.typography.bodySmall)
                Text(offer.packageName, style = MaterialTheme.typography.bodySmall)
                if (incompatible != null) MidnightInlineNotice(incompatible)
                MidnightQuietAction("Review package", { vm.reviewComicsPackage(repository, offer) },
                    enabled = incompatible == null && offer.packageKey !in busy && repository.url !in busy)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MidnightQuietAction("Previous", { offset = (offset - 50).coerceAtLeast(0) }, enabled = offset > 0 && page != null)
            MidnightQuietAction("Next", { offset += 50 }, enabled = page?.items?.size == 50 && offset < 20_000)
        }
        MidnightFilledAction("Done", onDismiss)
    }
}
