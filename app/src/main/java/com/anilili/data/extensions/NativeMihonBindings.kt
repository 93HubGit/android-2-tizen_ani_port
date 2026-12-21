/*
 * Copyright 2015 Javier Tomás
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Adapted from the Aniyomi/Mihon host registration. See PREDECESSOR.json.
 */
package com.anilili.data.extensions

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import java.io.File
import cc.anilife.mihon.runtime.MihonSourceBindings
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.OkHttpClient
import uy.kohesive.injekt.api.addSingleton

/** Existing private owner adapter; execution admission and package consent remain caller responsibilities. */
@OptIn(ExperimentalSerializationApi::class)
internal suspend fun <T> withNativeMihonBindings(owner: NativeSourcePreferences.NativePreferenceContext,
    network: NativeSourceNetwork, userAgent: String = "Anilife Sources", client: OkHttpClient = network.client,
    action: suspend () -> T): T {
    val namespace = owner.stamp().let { nativeMihonCacheNamespace(it.profileId, it.packageKey) }
    return withMihonPrivateBindings(owner, owner, namespace, network, userAgent, client, action)
}

internal fun nativeMihonCacheNamespace(profile: String, packageKey: String): String {
    com.anilili.data.storage.validateLocalId(profile); require(EXTENSION_HASH.matches(packageKey))
    return extensionSha256(extensionCanonical(JsonArray(listOf("mihon-cache-v1", profile, packageKey).map(::JsonPrimitive))))
}

/** The checked Binder context is a live view of the same original USER_SETTINGS owner. */
internal suspend fun <T> withNativeMihonSettingsBindings(owner: NativeSettingsPrivateContext, namespace: String,
    network: NativeSourceNetwork, action: suspend () -> T): T =
    withMihonPrivateBindings(owner, owner, namespace, network, "Anilife Sources", network.client, action)

@OptIn(ExperimentalSerializationApi::class)
private suspend fun <T> withMihonPrivateBindings(context: Context, owner: NativePrivateAccess, namespace: String,
    network: NativeSourceNetwork, userAgent: String, client: OkHttpClient, action: suspend () -> T): T {
    require(EXTENSION_HASH.matches(namespace) && context.applicationContext === owner)
    val original = network.client
    require(client.cookieJar === original.cookieJar && client.dispatcher === original.dispatcher
        && client.connectionPool === original.connectionPool && client.dns === original.dns
        && client.cache === original.cache && client.proxy === original.proxy && client.proxySelector === original.proxySelector
        && client.followRedirects == original.followRedirects && client.followSslRedirects == original.followSslRedirects
        && client.callTimeoutMillis in 1..original.callTimeoutMillis
        && client.connectTimeoutMillis in 1..original.connectTimeoutMillis
        && client.readTimeoutMillis in 1..original.readTimeoutMillis
        && client.authenticator === original.authenticator && client.proxyAuthenticator === original.proxyAuthenticator
        && client.interceptors.take(original.interceptors.size) == original.interceptors
        && client.networkInterceptors.take(original.networkInterceptors.size) == original.networkInterceptors) {
        "Comics transport must retain its original private owner"
    }
    return MihonSourceBindings.withBindings(owner::requireCurrent, {
        addSingleton<Application>(MihonSourceApplication(context, namespace))
        addSingleton(NetworkHelper(context, client, userAgent, network::clearCookies))
        addSingleton(Json { ignoreUnknownKeys = true; explicitNulls = false })
        addSingleton<ProtoBuf>(ProtoBuf)
    }, action)
}

/** SDK preferences and cache keep their original owner. Other native APIs retain app permissions. */
private class MihonSourceApplication(private val owner: Context, private val cacheNamespace: String) : Application() {
    private val requireCurrent = MihonSourceBindings.ownedGuard()
    init { attachBaseContext(owner) }
    override fun getApplicationContext(): Context { requireCurrent(); return this }
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        requireCurrent()
        return owner.getSharedPreferences(name, mode)
    }
    override fun getCacheDir(): File {
        requireCurrent()
        val base = owner.cacheDir.canonicalFile
        val root = File(base, "native-mihon-source")
        val scoped = File(root, cacheNamespace)
        check(root.canonicalFile == root.absoluteFile && scoped.canonicalFile == scoped.absoluteFile) { "Source cache path escaped its owner" }
        check((root.isDirectory || root.mkdir()) && (scoped.isDirectory || scoped.mkdir())) { "Source cache directory is unavailable" }
        check(root.canonicalFile == root.absoluteFile && scoped.canonicalFile == scoped.absoluteFile) { "Source cache path changed" }
        requireCurrent(); return scoped
    }
}
