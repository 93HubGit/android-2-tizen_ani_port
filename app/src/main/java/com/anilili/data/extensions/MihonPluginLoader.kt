/*
 * Portions Copyright 2015 Javier Tomás
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use those portions except in compliance with the License.
 * You may obtain a copy at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed
 * under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR
 * CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 * Anilife host integration uses the repository licence. See PREDECESSOR.json.
 */
package com.anilili.data.extensions

import android.content.Context
import android.os.Build
import cc.anilife.mihon.runtime.MihonSourceBindings
import com.anilili.data.model.MediaKind
import dalvik.system.DexClassLoader
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.ConfigurableSource
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Exact reviewed classes in the existing private owner. Native code retains app permissions.
 * This neither installs nor approves code; the injected classloader is trusted JVM test routing.
 */
internal class MihonPluginLoader(private val files: NativeExtensionFiles, context: Context,
    private val classLoader: ((File, ClassLoader) -> ClassLoader)? = null,
    private val recovery: NativeRuntimeRecovery = NativeRuntimeRecovery(context)) {
    // Recovery owns one optimized-cache load per artifact. No profile/context is retained here.
    private class LoadSlot(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val admission = Mutex()
    private val managed = mutableMapOf<String, LoadSlot>()
    internal class Bound(val entryClass: String, val source: Source, val selector: NativeMihonSelector)
    internal class Loaded internal constructor(private val archive: MihonArchive, private val packageOwner: String,
        private val sources: List<Bound>, private val requireOwned: () -> Unit, private val requireCurrent: suspend () -> Unit) {
        fun describe(code: NativePackageCode, visibility: String): List<NativeSourceDescription> {
            requireOwned()
            require(code.engine == "mihon" && code.packageKey == packageOwner && code.artifact == archive.artifact
                && code.mihonArchive?.fingerprint == archive.fingerprint)
            val result = sources.map { bound -> NativeSourceDescription(packageOwner, null, bound.selector, archive.versionCode,
                setOf(MediaKind.MANGA, MediaKind.COMIC), listOf(bound.selector.language),
                setOf("search", "detail", "chapters", "pages") + if (bound.source is ConfigurableSource) setOf("settings") else emptySet(),
                visibility, archive.versionName) }
            NativeProfileDiscovery("validation", code, 0, result)
            requireOwned(); return result
        }
        suspend fun <T> withSource(source: NativeSourceDescription, action: suspend (Source) -> T): T {
            requireOwned(); requireCurrent()
            val selector = requireNotNull(source.selector as? NativeMihonSelector) { "Native source belongs to another engine" }
            require(source.packageKey == packageOwner && source.nativeVersion == archive.versionCode && source.nativeVersionName == archive.versionName)
            val selected = requireNotNull(sources.singleOrNull { it.selector.fingerprint == selector.fingerprint }) { "Approved Comics source binding changed" }
            require(snapshot(selected.entryClass, selected.source).fingerprint == selector.fingerprint) { "Comics source identity changed during loading" }
            return action(selected.source).also { requireCurrent(); requireOwned(); currentCoroutineContext().ensureActive() }
        }
        override fun toString() = "MihonLoadedSources"
    }

    suspend fun <T> withSources(archive: MihonArchive, packageOwner: String, owner: NativeSourcePreferences.NativePreferenceContext,
        network: NativeSourceNetwork, requireCurrent: suspend () -> Unit, action: suspend (Loaded) -> T): T {
        require(owner.stamp().packageKey == packageOwner)
        return withPrivateSources(archive, packageOwner, owner, requireCurrent,
            { operation -> withNativeMihonBindings(owner, network, action = operation) }, action)
    }

    suspend fun <T> withSettingsSources(archive: MihonArchive, packageOwner: String, owner: NativeSettingsPrivateContext,
        namespace: String, network: NativeSourceNetwork, requireCurrent: suspend () -> Unit, action: suspend (Loaded) -> T): T =
        withPrivateSources(archive, packageOwner, owner, requireCurrent,
            { operation -> withNativeMihonSettingsBindings(owner, namespace, network, operation) }, action)

    private suspend fun <T> withPrivateSources(archive: MihonArchive, packageOwner: String, owner: NativePrivateAccess,
        requireCurrent: suspend () -> Unit, bind: suspend (suspend () -> T) -> T, action: suspend (Loaded) -> T): T =
        withManagedLoad(packageOwner, archive.artifact) {
        withContext(Dispatchers.IO) {
            require(EXTENSION_HASH.matches(packageOwner))
            require(Build.VERSION.SDK_INT >= archive.minSdk && (archive.maxSdk == null || Build.VERSION.SDK_INT <= archive.maxSdk)) {
                "Comics package does not support this Android version"
            }
            requireCurrent(); owner.requireCurrent(); currentCoroutineContext().ensureActive()
            val lease = files.pin(archive.artifact)
            var load: NativeRuntimeRecovery.Load? = null
            var loader: ClassLoader? = null
            var failure: Throwable? = null
            try {
                bind {
                    requireCurrent(); currentCoroutineContext().ensureActive()
                    val parent = requireNotNull(Source::class.java.classLoader)
                    load = if (classLoader == null) recovery.begin(packageOwner, archive.artifact) else null
                    val activeLoader = classLoader?.invoke(lease.file, parent)
                        ?: DexClassLoader(lease.file.path, requireNotNull(load).optimizedDirectory.path, null, parent)
                    loader = activeLoader
                    require(activeLoader !== parent) { "Comics package requires its own classloader" }
                    val owned = AtomicBoolean(true)
                    val binding = MihonSourceBindings.ownedGuard()
                    val guard = { check(owned.get()) { "Comics source scope has ended" }; binding() }
                    try {
                        val sources = mutableListOf<Bound>()
                        for (entry in archive.classes) {
                            requireCurrent(); guard(); currentCoroutineContext().ensureActive()
                            val type = activeLoader.loadClass(entry)
                            require(type.classLoader === activeLoader && (Source::class.java.isAssignableFrom(type)
                                || SourceFactory::class.java.isAssignableFrom(type))) { "Comics class differs from the reviewed source declaration" }
                            val instance = try { type.getDeclaredConstructor().newInstance() }
                                catch (wrapped: InvocationTargetException) { throw wrapped.targetException }
                            requireCurrent(); guard(); currentCoroutineContext().ensureActive()
                            val created: List<*> = when (instance) {
                                is Source -> listOf(instance)
                                is SourceFactory -> instance.createSources()
                                else -> error("Unsupported Comics entry class")
                            }
                            require(created.size <= 128 && sources.size + created.size <= 128) { "Comics factory source limit" }
                            for (source in created) {
                                requireCurrent(); guard(); currentCoroutineContext().ensureActive()
                                require(source is Source && source.javaClass.classLoader === activeLoader) { "Comics factory returned an unowned source" }
                                sources += Bound(entry, source, snapshot(entry, source))
                            }
                        }
                        require(sources.isNotEmpty() && sources.map { it.selector.declaredId }.distinct().size == sources.size) { "Missing or ambiguous Comics source IDs" }
                        action(Loaded(archive, packageOwner, sources.toList(), guard, requireCurrent)).also { requireCurrent(); guard(); currentCoroutineContext().ensureActive() }
                    } finally { owned.set(false) }
                }
            } catch (error: Throwable) {
                failure = error
                when (error) {
                    is LinkageError, is ReflectiveOperationException -> throw IOException("Comics package requires an unavailable source API", error)
                    else -> throw error
                }
            } finally {
                withContext(NonCancellable) {
                    var cleanupFailure: Throwable? = null
                    for (resource in listOf(loader as? Closeable, load, lease)) try { resource?.close() }
                    catch (cleanup: Throwable) {
                        val previous = failure ?: cleanupFailure
                        if (previous == null) cleanupFailure = cleanup else if (previous !== cleanup) previous.addSuppressed(cleanup)
                    }
                    if (failure == null) cleanupFailure?.let { throw it }
                }
            }
        }
    }

    private suspend fun <T> withManagedLoad(packageOwner: String, artifact: NativeExtensionArtifact, action: suspend () -> T): T {
        val key = "$packageOwner:${artifact.sha256}"
        val slot = admission.withLock {
            require(key in managed || managed.size < 32) { "Comics load admission limit" }
            managed.getOrPut(key) { LoadSlot() }.also { it.users++ }
        }
        try { return slot.mutex.withLock { action() } }
        finally { withContext(NonCancellable) { admission.withLock {
            check(slot.users > 0); slot.users--
            if (slot.users == 0) { check(managed[key] === slot); managed.remove(key) }
        } } }
    }
    private companion object {
        fun snapshot(entry: String, source: Source) = NativeMihonSelector(entry, source.javaClass.name, source.name, source.id.toString(), source.lang)
    }
}
