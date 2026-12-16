package com.anilili.data.extensions

import com.anilili.BuildConfig
import android.os.Build
import kotlinx.serialization.json.*

/** Public code identity only. Private values stay behind the live one-client Binder. */
internal class NativeSettingsLaunch(val code: NativePackageCode, val source: NativeSourceDescription,
    val host: String = settingsRuntimeHost(), val abi: String = settingsRuntimeAbi()) {
    init {
        require(code.packageKey == source.packageKey && code.nativeVersion == source.nativeVersion)
        require("settings" in source.capabilities)
        require(host == settingsRuntimeHost() && abi == settingsRuntimeAbi()) { "Native settings build changed" }
    }
    fun encode() = buildJsonObject {
        put("schema", 1); put("code", NativePackageCodec.code(code)); put("source", NativePackageCodec.source(source))
        put("host", host); put("abi", abi)
    }.also { require(extensionCanonical(it).size <= 32768) }
    override fun toString() = "NativeSettingsLaunch"
    companion object {
        fun decode(value: JsonObject): NativeSettingsLaunch {
            require(extensionCanonical(value).size <= 32768); value.fields("schema", "code", "source", "host", "abi")
            value.getValue("schema").extensionInteger(1, 1)
            return NativeSettingsLaunch(NativePackageCodec.code(value.getValue("code").extensionObject()),
                NativePackageCodec.source(value.getValue("source").extensionObject()), value.getValue("host").extensionString(256),
                value.getValue("abi").extensionString(64))
        }
    }
}

internal fun settingsRuntimeHost() = "${BuildConfig.APPLICATION_ID}:${BuildConfig.VERSION_CODE}:${BuildConfig.GIT_SHA}:settings"
internal fun settingsRuntimeAbi() = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
