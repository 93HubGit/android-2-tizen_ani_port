package com.anilili.data.extensions

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

/** A review owns staged bytes/private settings, but grants no code execution until approve. */
internal class NativeInstallReview internal constructor(internal val owner: NativePackageInstaller,
    internal val candidate: NativeCloudStreamCandidate, internal val review: NativeCodeReview) : Closeable {
    private val claimed = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    val code get() = review.code
    val name get() = candidate.offer.name
    internal fun claim(expected: NativePackageInstaller) {
        check(owner === expected && !closed.get() && claimed.compareAndSet(false, true)) { "Native review was retired or consumed" }
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        owner.discard(review)
        try { candidate.close() } finally { review.context.close() }
    }
    override fun toString() = "NativeInstallReview"
}

/** Shared admission, exact-byte consent, private discovery and atomic registry publication. */
internal class NativePackageInstaller(private val registry: ExtensionRepositoryRegistry, private val packages: NativePackageStore,
    private val admission: SourcePackageInstaller, private val preferences: NativeSourcePreferences,
    private val files: NativeExtensionFiles, private val client: NativePackageClient, private val loader: CloudStreamPluginLoader,
    private val activeProfile: () -> String) {
    internal fun discard(review: NativeCodeReview) = packages.discard(review)

    suspend fun review(offer: NativeRepositoryOfferState): NativeInstallReview {
        var prepared: NativeInstallReview? = null
        try { return admission.nativeWork(offer.offer.packageKey) {
            val profile = activeProfile()
            packages.collectFiles(files)
            packages.recoverSettings(profile, offer.offer.packageKey)
            val context = preferences.openStaged(profile, offer.offer.packageKey)
            var candidate: NativeCloudStreamCandidate? = null
            try {
                val downloaded = client.cloudStream(offer.offer) {
                    check(profile == activeProfile()); context.requireCurrent(); registry.requireCurrentCloudStreamOffer(offer)
                }
                candidate = downloaded
                val archive = downloaded.archive
                val code = NativePackageCode(offer.offer.repositoryUrl, offer.offer.internalName, offer.offer.explicitPackageIdentity,
                    archive.artifact, archive.pluginClassName, archive.pluginVersion, archive.requiresResources)
                val codeReview = packages.review(context, offer, code)
                NativeInstallReview(this, downloaded, codeReview).also { prepared = it }
            } catch (failure: Throwable) {
                try { candidate?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                try { context.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                throw failure
            }
        } } catch (failure: Throwable) {
            try { prepared?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    /** UI must display exact bytes/hash, source origin and app-permission warning before this action. */
    suspend fun approve(review: NativeInstallReview, discriminators: Map<String, String> = emptyMap()): NativeParentState {
        review.claim(this)
        var consent: NativeCodeConsent? = null
        var failure: Throwable? = null
        try { return admission.nativeWork(review.code.packageKey) {
            require(discriminators.size <= 128)
            val choices = discriminators.toMap()
            val context = review.review.context
            context.requireStamp(review.review.stamp); context.rebaseStagedBeforeExecution()
            val approved = packages.approve(review.review).also { consent = it }
            packages.requireConsent(approved)
            files.commit(review.candidate.staged)
            val code = review.code
            val archive = CloudStreamArchive.inspect(files, code.artifact, code.entryClass, code.nativeVersion)
            require(archive.requiresResources == code.requiresResources)
            NativeSourceNetwork(context).use { network ->
                val discovery = loader.withPlugin(archive, code.packageKey, context,
                    requireCurrent = { context.requireStamp(review.review.stamp); packages.requireConsent(approved) }, network = network.client) { loaded ->
                    NativeProfileDiscovery(review.review.stamp.profileId, code, review.review.stamp.configurationRevision,
                        loaded.describe(code, choices))
                }
                packages.commit(approved, discovery)
            }
        } } catch (error: Throwable) { failure = error; throw error }
        finally { withContext(NonCancellable) {
            try { consent?.let { packages.cancel(it) } }
            catch (cleanup: Throwable) { if (failure != null) failure.addSuppressed(cleanup) else throw cleanup }
            finally { review.close() }
        } }
    }
}
