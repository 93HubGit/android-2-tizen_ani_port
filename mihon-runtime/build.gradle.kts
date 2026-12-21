import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    android {
        namespace = "cc.anilife.mihon.runtime"
        compileSdk = 35
        minSdk = 22
        optimization.consumerKeepRules.publish = true
        optimization.consumerKeepRules.files("consumer-rules.pro")
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_1_8)
            // Retain DefaultImpls bridges used by already compiled legacy extensions.
            freeCompilerArgs.add("-jvm-default=enable")
            freeCompilerArgs.add("-Xcontext-parameters")
        }
    }
    sourceSets {
        androidMain {
            kotlin.srcDir("upstream/src")
            kotlin.srcDir("host")
            dependencies {
                api(libs.cloudstream.coroutines)
                api(libs.kotlinx.serialization.json)
                api(libs.mihon.rxjava)
                api(libs.mihon.injekt)
                api(libs.mihon.preference)
                api(libs.mihon.json.okio)
                api(libs.mihon.protobuf)
                api(libs.mihon.brotli)
                api(libs.mihon.zstd)
                api(libs.mihon.zstd.okio)
                api(libs.okhttp)
                api(libs.okio)
                api(libs.cloudstream.jsoup)
            }
        }
    }
}
