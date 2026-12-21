package com.anilili.data.extensions

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException

internal data class SourceDefaultSetupResult(val installed: Int, val retained: Int, val incompatible: Int, val pending: Int)

/** Installs authenticated official offers lazily; it never executes source code or edits user choices. */
internal class SourceDefaultSetup(private val registry: ExtensionRepositoryRegistry, private val installer: SourcePackageInstaller,
    private val appVersionCode: Long, private val androidApi: Int, private val abi: String,
    private val requireCurrent: () -> Unit,
    private val official: ExtensionRepositoryTrust = ExtensionRepositoryTrust.Official) {
    suspend fun run(): SourceDefaultSetupResult {
        currentCoroutineContext().ensureActive(); requireCurrent()
        if (registry.addDefaultRepository(official) == null) return SourceDefaultSetupResult(0, 0, 0, 0)
        val snapshot = registry.refresh(official.baseUrl)
        requireCurrent()
        check(snapshot.repository.trust == official && !snapshot.stale)
        var installed = 0; var retained = 0; var incompatible = 0; var pending = 0
        // Feed parsing already bounds the complete inventory; the shared installer admits one/two jobs.
        for (source in snapshot.feed.packages) {
            currentCoroutineContext().ensureActive(); requireCurrent()
            if (source.compatibility(appVersionCode, androidApi, abi) != null) { incompatible++; continue }
            // Inactive rows are explicit removal tombstones. Active rows belong to the normal updater.
            if (registry.installationFor(official.baseUrl, source.identity) != null) { retained++; continue }
            try {
                installer.install(official.baseUrl, source.identity, source.entrySha256, background = true,
                    expectedInstallationLifecycle = 0, publicationGuard = requireCurrent)
                installed++
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { requireCurrent(); pending++ }
        }
        requireCurrent()
        return SourceDefaultSetupResult(installed, retained, incompatible, pending)
    }
}
