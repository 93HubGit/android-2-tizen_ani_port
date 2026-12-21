package com.anilili.data.extensions

import kotlinx.coroutines.CancellationException

/** A proposal is inventory review only. It is never an executable package approval. */
internal class NativeRepositoryProposal internal constructor(
    val manifest: CloudStreamRepositoryManifest,
    internal val expectedLifecycle: Long,
) { override fun toString() = "NativeRepositoryProposal" }

internal class NativeMihonRepositoryProposal internal constructor(val catalog: MihonRepositoryCatalog,
    internal val expectedLifecycle: Long) { override fun toString() = "NativeMihonRepositoryProposal" }

/** Foreground, one-request-at-a-time native inventory; all persistence belongs to the registry. */
internal class NativeRepositoryInventory(
    private val registry: ExtensionRepositoryRegistry,
    private val client: NativeRepositoryMetadataClient = NativeRepositoryMetadataClient(),
) {
    suspend fun reviewMihon(address: String): NativeMihonRepositoryProposal {
        val url = MihonRepositoryFormat.repositoryUrl(address)
        val before = registry.mihonRepository(url)
        return NativeMihonRepositoryProposal(client.mihonCatalog(url), before?.lifecycle ?: 0)
    }
    suspend fun add(proposal: NativeMihonRepositoryProposal): NativeMihonRepositoryState =
        registry.addMihonRepository(proposal.catalog, proposal.expectedLifecycle)

    suspend fun refresh(repository: NativeMihonRepositoryState): NativeMihonRepositoryState = try {
        registry.refreshMihonRepository(repository, client.mihonCatalog(repository.url))
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: Exception) {
        try { registry.mihonRefreshFailed(repository) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
        throw failure
    }

    suspend fun review(address: String): NativeRepositoryProposal {
        val url = CloudStreamRepositoryFormat.repositoryUrl(address)
        val before = registry.cloudStreamRepository(url)
        val manifest = client.cloudStreamManifest(url)
        return NativeRepositoryProposal(manifest, before?.lifecycle ?: 0)
    }

    suspend fun add(proposal: NativeRepositoryProposal): NativeRepositoryState =
        registry.addCloudStreamRepository(proposal.manifest, proposal.expectedLifecycle)

    suspend fun refresh(repository: NativeRepositoryState): NativeRepositoryState = try {
        val manifest = client.cloudStreamManifest(repository.manifest.url)
        registry.refreshCloudStreamRepository(repository, manifest)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: Exception) {
        // A late failure must not damage a newer successful refresh or a removed repository.
        try { registry.cloudStreamRefreshFailed(repository) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
        throw failure
    }

    suspend fun refreshList(repository: NativeRepositoryState, address: String) {
        val before = registry.cloudStreamList(repository, address)
        try {
            val offers = client.cloudStreamPlugins(repository.manifest, before.url)
            registry.cacheCloudStreamOffers(before, offers)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            try { registry.cloudStreamRefreshFailed(before) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
            throw failure
        }
    }
}
