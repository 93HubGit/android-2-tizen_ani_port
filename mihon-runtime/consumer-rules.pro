# Downloaded extensions link to these names after application shrinking.
-keep class eu.kanade.tachiyomi.source.** { *; }
-keep class eu.kanade.tachiyomi.AppInfo { *; }
-keep class eu.kanade.tachiyomi.network.** { *; }
-keep class eu.kanade.tachiyomi.util.** { *; }
-keep class tachiyomi.core.util.lang.** { *; }
-keep class rx.** { *; }
-keep class uy.kohesive.injekt.** { *; }
-keep class androidx.preference.** { *; }
# Native extensions call the public compression bridge after app shrinking; JNI uses these names.
-keep class okhttp3.CompressionInterceptor* { *; }
-keep class okhttp3.Gzip { *; }
-keep class okhttp3.brotli.** { *; }
-keep class okhttp3.zstd.** { *; }
-keep class org.brotli.** { *; }
-keep class com.squareup.zstd.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod
