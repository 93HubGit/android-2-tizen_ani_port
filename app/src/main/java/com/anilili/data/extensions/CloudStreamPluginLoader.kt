@file:OptIn(com.lagradost.cloudstream3.InternalAPI::class, com.lagradost.cloudstream3.Prerelease::class)

package com.anilili.data.extensions

import android.content.Context
import android.content.res.Resources
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.extractorApis
import dalvik.system.DexClassLoader
import java.io.Closeable
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * A call-scoped trusted-code host, not installation or publisher approval. Production callers
 * must provide encrypted profile/package context and a current registry/consent check. Nothing
 * invokes this host from startup or inventory. Native code retains application permissions.
 */
internal class CloudStreamPluginLoader(
    private val files: NativeExtensionFiles,
    context: Context,
    private val classLoader: (File, ClassLoader) -> ClassLoader = { archive, parent ->
        val optimized = File(context.codeCacheDir.canonicalFile, "native-extensions").absoluteFile
        check((optimized.isDirectory || optimized.mkdirs()) && optimized.canonicalFile == optimized)
        DexClassLoader(archive.path, optimized.path, null, parent)
    },
    private val resources: (Context, File) -> Resources = { owner, archive ->
        @Suppress("DEPRECATION")
        val info = requireNotNull(owner.packageManager.getPackageArchiveInfo(archive.path, 0)?.applicationInfo) {
            "Native package resources are unavailable"
        }
        info.sourceDir = archive.path; info.publicSourceDir = archive.path
        owner.packageManager.getResourcesForApplication(info)
    },
) {
    internal class Loaded internal constructor(private val providers: List<MainAPI>) {
        /** Bundle identity plus all selector fields must match; never fall back to another name. */
        fun source(className: String, name: String, mainUrl: String): MainAPI = requireNotNull(providers.singleOrNull {
            it.javaClass.name == className && it.name == name && it.mainUrl == mainUrl
        }) { "The reviewed native source is unavailable or ambiguous" }
        override fun toString(): String = "LoadedCloudStreamPlugin"
    }

    suspend fun <T> withPlugin(archive: CloudStreamArchive, packageOwner: String, sourceContext: Context,
        requireCurrent: suspend () -> Unit, network: OkHttpClient? = null, action: suspend (Loaded) -> T): T {
        val invoke: suspend () -> T = {
            withContext(Dispatchers.IO) {
                require(EXTENSION_HASH.matches(packageOwner))
                requireCurrent()
                val file = files.verifiedFile(archive.artifact)
                requireCurrent(); currentCoroutineContext().ensureActive()
                val loader = classLoader(file, requireNotNull(Plugin::class.java.classLoader))
                val token = "$packageOwner:${UUID.randomUUID()}"
                val before = APIHolder.allProviders.withLock { APIHolder.allProviders.toSet() }
                val beforeExtractors = extractorApis.withLock { extractorApis.toSet() }
                var instance: BasePlugin? = null
                var failure: Throwable? = null
                try {
                    val type = loader.loadClass(archive.pluginClassName)
                    require(type.classLoader === loader && BasePlugin::class.java.isAssignableFrom(type)) { "Native plugin class differs from the reviewed archive" }
                    requireCurrent(); currentCoroutineContext().ensureActive()
                    val pluginInstance = type.getDeclaredConstructor().newInstance() as BasePlugin
                    instance = pluginInstance
                    pluginInstance.filename = token
                    if (archive.requiresResources) {
                        val plugin = requireNotNull(pluginInstance as? Plugin) { "Native plugin cannot receive its resources" }
                        plugin.resources = resources(sourceContext, file)
                    }
                    requireCurrent(); currentCoroutineContext().ensureActive()
                    if (pluginInstance is Plugin) pluginInstance.load(sourceContext) else pluginInstance.load()
                    requireCurrent(); currentCoroutineContext().ensureActive()
                    val providers = APIHolder.allProviders.withLock { APIHolder.allProviders.filter { it.sourcePlugin == token }.toList() }
                    require(providers.size <= 128 && extractorApis.withLock { extractorApis.count { it.sourcePlugin == token } } <= 256) { "Native registration limit" }
                    action(Loaded(providers)).also { requireCurrent(); currentCoroutineContext().ensureActive() }
                } catch (error: Throwable) { failure = error; throw error }
                finally {
                    withContext(NonCancellable) {
                        try { instance?.beforeUnload() }
                        catch (cleanup: Throwable) { failure?.addSuppressed(cleanup) ?: throw cleanup }
                        finally {
                            // Also retire partial constructor/load registrations from this classloader.
                            val owned = APIHolder.allProviders.withLock { APIHolder.allProviders.filter {
                                it.sourcePlugin == token || it !in before && it.javaClass.classLoader === loader
                            }.toList() }
                            owned.forEach(APIHolder::removePluginMapping)
                            APIHolder.allProviders.removeAll(owned.toSet())
                            val extractors = extractorApis.withLock { extractorApis.filter {
                                it.sourcePlugin == token || it !in beforeExtractors && it.javaClass.classLoader === loader
                            }.toList() }
                            extractorApis.removeAll(extractors.toSet())
                            (loader as? Closeable)?.close()
                        }
                    }
                }
            }
        }
        return if (network == null) CloudStreamApp.withPluginContext(sourceContext, invoke)
            else CloudStreamApp.withPluginNetwork(sourceContext, network, invoke)
    }
}
