package com.anilili.data.extensions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The existing installer owns all execution, consent, staged settings and atomic publication. */
internal class NativeDefaultSetup(private val catalog: NativeDefaultCatalog,
    private val registry: ExtensionRepositoryRegistry, private val packages: NativePackageStore,
    private val installer: NativePackageInstaller, private val androidApi: Int,
    private val profile: String, private val requireCurrent: () -> Unit) {
    suspend fun run(): SourceDefaultSetupResult {
        var installed = 0; var retained = 0; var incompatible = 0; var pending = 0
        for ((_, entries) in catalog.allEntries.groupBy { it.code.engine to it.code.repositoryUrl }) {
            currentCoroutineContext().ensureActive(); requireCurrent()
            try {
                val first = entries.first()
                val repositoryLifecycle = when (first) {
                    is NativeDefaultEntry -> registry.addDefaultMihonRepository(MihonRepositoryCatalog(first.code.repositoryUrl,
                        "Release defaults", catalog.sha256, entries.map { (it as NativeDefaultEntry).offer }))?.lifecycle
                    is NativeVideoDefaultEntry -> registry.addDefaultCloudStreamRepository(first.repository)?.lifecycle
                }
                if (repositoryLifecycle == null) { retained += entries.size; continue }
                for (entry in entries) {
                    currentCoroutineContext().ensureActive(); requireCurrent()
                    if (!entry.compatible(androidApi)) { incompatible++; continue }
                    val parent = packages.parent(entry.code.packageKey)
                    // Device code belongs to the user/updater. Never downgrade, re-enable or reinstall.
                    if (parent != null && (!parent.active || parent.currentCode?.snapshotSha256 != entry.code.snapshotSha256)
                        || packages.hasProfileBinding(profile, entry.code.packageKey)) { retained++; continue }
                    try {
                        val approval = NativeDefaultApproval(catalog, entry, repositoryLifecycle, requireCurrent)
                        installer.reviewDefault(approval).use { review -> installer.approve(review) }
                        installed++
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { requireCurrent(); pending++ }
                    catch (_: LinkageError) { requireCurrent(); pending++ }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { requireCurrent(); pending++ }
        }
        requireCurrent()
        return SourceDefaultSetupResult(installed, retained, incompatible, pending)
    }
}

internal operator fun SourceDefaultSetupResult.plus(other: SourceDefaultSetupResult) = SourceDefaultSetupResult(
    installed + other.installed, retained + other.retained, incompatible + other.incompatible, pending + other.pending)
