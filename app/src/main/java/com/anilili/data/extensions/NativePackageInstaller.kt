package com.anilili.data.extensions

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

/** A review owns staged bytes/private settings, but grants no code execution until approve. */
internal class NativeInstallReview internal constructor(internal val owner: NativePackageInstaller,
    internal val candidate: NativeCloudStreamCandidate?, internal val review: NativeCodeReview,
    internal val mihonCandidate: NativeMihonCandidate? = null, internal val background: Boolean = false) : Closeable {
    init { require(candidate == null || mihonCandidate == null) }
    private val claimed = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    val code get() = review.code
    val name get() = candidate?.offer?.name ?: mihonCandidate?.offer?.name ?: code.nativeId
    internal val staged get() = candidate?.staged ?: mihonCandidate?.staged
    internal fun claim(expected: NativePackageInstaller) {
        check(owner === expected && !closed.get() && claimed.compareAndSet(false, true)) { "Native review was retired or consumed" }
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        owner.discard(review)
        try { try { candidate?.close() } finally { mihonCandidate?.close() } } finally { review.context.close() }
    }
    override fun toString() = "NativeInstallReview"
}

/** Retains the original staged settings/consent while UI chooses identities; contains no SDK objects.
 * The UI owner must await cancel on dismissal, including route/profile disposal.
 */
internal class NativeDiscoveryReview internal constructor(internal val owner: NativePackageInstaller,
    internal val installation: NativeInstallReview, internal val consent: NativeCodeConsent, val discovery: NativeDiscoveryDraft,
    private val mutation: Closeable? = null) {
    private val claimed = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    val code get() = installation.code
    internal fun claim(expected: NativePackageInstaller) {
        check(owner === expected && !closed.get() && claimed.compareAndSet(false, true)) { "Native discovery was retired or consumed" }
    }
    suspend fun cancel() {
        if (!closed.compareAndSet(false, true)) return
        withContext(NonCancellable) { try { owner.cancel(consent) } finally {
            try { installation.close() } finally { mutation?.close() }
        } }
    }
    override fun toString() = "NativeDiscoveryReview"
}

/** Shared admission, exact-byte consent, private discovery and atomic registry publication. */
internal class NativePackageInstaller(private val registry: ExtensionRepositoryRegistry, private val packages: NativePackageStore,
    private val admission: SourcePackageInstaller, private val preferences: NativeSourcePreferences,
    private val files: NativeExtensionFiles, private val client: NativePackageClient, private val loader: CloudStreamPluginLoader,
    private val recovery: NativeRuntimeRecovery? = null,
    private val mihonLoader: MihonPluginLoader? = null,
    private val mihonInspector: MihonArchiveInspector? = null,
    private val activeProfile: () -> String) {
    internal fun discard(review: NativeCodeReview) = packages.discard(review)
    internal suspend fun cancel(consent: NativeCodeConsent) = packages.cancel(consent)

    /** Unattended approval is limited to the immutable shipped manifest, never a live feed. */
    suspend fun reviewDefault(approval: NativeDefaultApproval): NativeInstallReview {
        val entry = approval.entry
        var prepared: NativeInstallReview? = null
        try { return admission.nativeWork(entry.code.packageKey, background = true) {
            approval.check(entry.code)
            val profile = activeProfile()
            packages.collectFiles(files, recovery); packages.recoverSettings(profile, entry.code.packageKey)
            val context = preferences.openStaged(profile, entry.code.packageKey)
            var candidate: Closeable? = null
            var codeReview: NativeCodeReview? = null
            try {
                val current: suspend () -> Unit = {
                    check(profile == activeProfile()); context.requireCurrent(); approval.check(entry.code)
                }
                when (entry) {
                    is NativeDefaultEntry -> {
                        requireNotNull(mihonLoader)
                        val downloaded = client.mihon(entry.offer, requireNotNull(mihonInspector), current).also { candidate = it }
                        val archive = downloaded.archive
                        val code = NativePackageCode(entry.offer.repositoryUrl, archive.packageName, true, archive.artifact,
                            archive.classes.first(), archive.versionCode, true, archive)
                        entry.requireCode(code)
                        val reviewed = packages.reviewDefault(context, approval, code).also { codeReview = it }
                        NativeInstallReview(this, null, reviewed, downloaded, background = true).also { prepared = it }
                    }
                    is NativeVideoDefaultEntry -> {
                        val downloaded = client.cloudStream(entry.offer, current).also { candidate = it }
                        val archive = downloaded.archive
                        val code = NativePackageCode(entry.code.repositoryUrl, entry.code.nativeId, true, archive.artifact,
                            archive.pluginClassName, archive.pluginVersion, archive.requiresResources)
                        entry.requireCode(code)
                        val reviewed = packages.reviewDefault(context, approval, code).also { codeReview = it }
                        NativeInstallReview(this, downloaded, reviewed, background = true).also { prepared = it }
                    }
                }
            } catch (failure: Throwable) {
                codeReview?.let { packages.discard(it) }
                try { candidate?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                try { context.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                throw failure
            }
        } } catch (failure: Throwable) {
            try { prepared?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    suspend fun review(offer: NativeMihonOfferState): NativeInstallReview {
        val inspector = requireNotNull(mihonInspector) { "Comics package review is unavailable" }
        requireNotNull(mihonLoader) { "Comics package loading is unavailable" }
        var prepared: NativeInstallReview? = null
        try { return admission.nativeWork(offer.offer.packageKey) {
            val profile = activeProfile()
            packages.collectFiles(files, recovery); packages.recoverSettings(profile, offer.offer.packageKey)
            val context = preferences.openStaged(profile, offer.offer.packageKey)
            var candidate: NativeMihonCandidate? = null
            var codeReview: NativeCodeReview? = null
            try {
                val downloaded = client.mihon(offer.offer, inspector) {
                    check(profile == activeProfile()); context.requireCurrent(); registry.requireCurrentMihonOffer(offer)
                }.also { candidate = it }
                val archive = downloaded.archive
                val code = NativePackageCode(offer.repository.url, archive.packageName, true, archive.artifact,
                    archive.classes.first(), archive.versionCode, true, archive)
                val reviewed = packages.reviewMihon(context, offer, code).also { codeReview = it }
                NativeInstallReview(this, null, reviewed, downloaded).also { prepared = it }
            } catch (failure: Throwable) {
                codeReview?.let { packages.discard(it) }
                try { candidate?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                try { context.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                throw failure
            }
        } } catch (failure: Throwable) {
            try { prepared?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    suspend fun review(offer: NativeRepositoryOfferState): NativeInstallReview {
        var prepared: NativeInstallReview? = null
        try { return admission.nativeWork(offer.offer.packageKey) {
            val profile = activeProfile()
            packages.collectFiles(files, recovery)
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

    suspend fun reviewInstalled(expected: NativeParentState, rollback: Boolean = false): NativeInstallReview {
        var prepared: NativeInstallReview? = null
        try { return admission.nativeWork(expected.packageKey) {
            val profile = activeProfile()
            packages.collectFiles(files, recovery); packages.recoverSettings(profile, expected.packageKey)
            val context = preferences.openStaged(profile, expected.packageKey)
            var codeReview: NativeCodeReview? = null
            try {
                val reviewed = packages.reviewInstalled(context, expected, rollback).also { codeReview = it }
                val code = reviewed.code
                inspectInstalled(code)
                packages.requireReview(reviewed)
                NativeInstallReview(this, null, reviewed).also { prepared = it }
            } catch (failure: Throwable) {
                codeReview?.let { packages.discard(it) }
                try { context.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                throw failure
            }
        } } catch (failure: Throwable) {
            try { prepared?.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    /** UI must display exact bytes/hash, source origin and app-permission warning before this action. */
    suspend fun discoverApproved(review: NativeInstallReview): NativeDiscoveryReview = discover(review, false, false)

    /** Settings rediscovery may reuse the original profile's persisted exact-code grant. */
    suspend fun rediscoverInstalled(review: NativeInstallReview): NativeDiscoveryReview = discover(review, true, false)

    /** Separate explicit repair action; normal install/update never replaces damaged immutable bytes. */
    suspend fun repairAndDiscoverApproved(review: NativeInstallReview): NativeDiscoveryReview = discover(review, false, true)

    private suspend fun discover(review: NativeInstallReview, existingGrant: Boolean, repair: Boolean): NativeDiscoveryReview {
        review.claim(this)
        var consent: NativeCodeConsent? = null
        var prepared: NativeDiscoveryReview? = null
        var mutation: Closeable? = null
        var failure: Throwable? = null
        try { return admission.nativeWork(review.code.packageKey, background = review.background) {
            val context = review.review.context
            context.requireStamp(review.review.stamp)
            if (review.code.engine == "mihon") mutation = preferences.freezePackage(context)
            context.rebaseStagedBeforeExecution()
            val approved = (if (existingGrant) packages.approveGranted(review.review) else packages.approve(review.review)).also { consent = it }
            packages.requireConsent(approved)
            val staged = review.staged
            if (repair) files.repair(requireNotNull(staged) { "Repair needs reviewed replacement bytes" }) {
                // File admission -> registry, matching stage/commit ordering. GC only try-locks file admission.
                runBlocking(Dispatchers.IO) { packages.requireRuntimeIdle(review.code.artifact) }
            }
            else if (staged != null) files.commit(staged)
            val code = review.code
            NativeSourceNetwork(context).use { network ->
                val current: suspend () -> Unit = { context.requireStamp(review.review.stamp); packages.requireConsent(approved) }
                val discovery = if (code.engine == "mihon") {
                    val archive = requireNotNull(mihonInspector).installed(files, requireNotNull(code.mihonArchive))
                    requireNotNull(mihonLoader).withSources(archive, code.packageKey, context, network, current) { loaded ->
                        val declaredVisibility = (review.review.mihonOffer?.offer ?: (review.review.releaseDefault?.entry as? NativeDefaultEntry)?.offer)?.visibility
                        val visibility = when {
                            archive.adult == true || declaredVisibility == "adult" -> "adult"
                            archive.adult == false && declaredVisibility == "general" -> "general"
                            else -> "unknown-conservative"
                        }
                        NativeDiscoveryDraft(code, loaded.describe(code, visibility))
                    }
                } else {
                    val archive = CloudStreamArchive.inspect(files, code.artifact, code.entryClass, code.nativeVersion)
                    require(archive.requiresResources == code.requiresResources)
                    loader.withPlugin(archive, code.packageKey, context, requireCurrent = current, network = network.client,
                        browser = NativeSourceBrowserFactory(context, browserProfiles = packages.browserProfiles)) { loaded -> loaded.discover(code) }
                }
                NativeDiscoveryReview(this@NativePackageInstaller, review, approved, discovery, mutation).also { prepared = it }
            }
        } } catch (error: Throwable) {
            failure = error
            // Prompt cancellation can discard the completed admission result.
            try { prepared?.cancel() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            throw error
        }
        finally { withContext(NonCancellable) {
            if (prepared == null) {
                try { consent?.let { packages.cancel(it) } }
                catch (cleanup: Throwable) { if (failure != null) failure.addSuppressed(cleanup) else throw cleanup }
                finally { try { review.close() } finally { mutation?.close() } }
            }
        } }
    }

    private suspend fun inspectInstalled(code: NativePackageCode) {
        if (code.engine == "mihon") {
            requireNotNull(mihonLoader) { "Comics package loading is unavailable" }
            requireNotNull(mihonInspector).installed(files, requireNotNull(code.mihonArchive))
        } else {
            val archive = CloudStreamArchive.inspect(files, code.artifact, code.entryClass, code.nativeVersion)
            require(archive.requiresResources == code.requiresResources)
        }
    }

    /** Final identity choice action. No repeated download or SDK execution. */
    suspend fun commit(review: NativeDiscoveryReview, discriminators: Map<String, String> = emptyMap()): NativeParentState {
        require(review.owner === this)
        // Invalid/missing choices leave the dialog and consent available for correction.
        val sources = review.discovery.finish(discriminators.toMap())
        review.claim(this)
        var failure: Throwable? = null
        try { return admission.nativeWork(review.code.packageKey, background = review.installation.background) {
            val original = review.installation.review
            original.context.requireStamp(original.stamp); packages.requireConsent(review.consent)
            packages.commit(review.consent, NativeProfileDiscovery(original.stamp.profileId, original.code,
                original.stamp.configurationRevision, sources))
        } } catch (error: Throwable) { failure = error; throw error }
        finally {
            try { review.cancel() } catch (cleanup: Throwable) { if (failure != null) failure.addSuppressed(cleanup) else throw cleanup }
        }
    }

    suspend fun approve(review: NativeInstallReview, discriminators: Map<String, String> = emptyMap()): NativeParentState {
        val discovered = discoverApproved(review)
        var failure: Throwable? = null
        try { return commit(discovered, discriminators) }
        catch (error: Throwable) { failure = error; throw error }
        finally {
            try { discovered.cancel() } catch (cleanup: Throwable) { if (failure != null) failure.addSuppressed(cleanup) else throw cleanup }
        }
    }
}
