package com.anilili.data.extensions

import android.annotation.SuppressLint

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.FrameLayout
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.fragment.app.FragmentActivity
import androidx.activity.OnBackPressedCallback
import cc.anilife.mihon.runtime.MihonSourceBindings
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

/** A fresh process per source settings visit; no application graph or copied preference database. */
class NativeSettingsActivity : FragmentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val dismissed = CompletableDeferred<Unit>()
    private val connected = CompletableDeferred<Unit>()
    private var privateContext: NativeSettingsPrivateContext? = null
    private var client: NativeSettingsBinderClient? = null
    private var runner: Job? = null
    private var bound = false
    private var ownsProcess = false
    private var finished = false
    private lateinit var status: TextView
    private var mihonCallbacks: MihonSourceBindings.CallbackScope? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) { connected.complete(Unit) }
        override fun onServiceDisconnected(name: ComponentName?) { requestClose() }
        override fun onBindingDied(name: ComponentName?) { requestClose() }
        override fun onNullBinding(name: ComponentName?) { requestClose() }
    }

    override fun getApplicationContext(): Context = privateContext ?: super.getApplicationContext()
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
        privateContext?.getSharedPreferences(name, mode) ?: super.getSharedPreferences(name, mode)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Native fragments/callbacks must never be restored without a fresh checked capability.
        super.onCreate(null)
        val process = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName() else
            (getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.runningAppProcesses
                ?.singleOrNull { it.pid == Process.myPid() }?.processName
        if (process != "$packageName:native_settings" || !claimed.compareAndSet(false, true)) {
            finished = true; super.finish(); return
        }
        ownsProcess = true
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = requestClose()
        })
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
        }
        status = TextView(this).apply { text = "Opening source settings…"; gravity = Gravity.CENTER }
        val close = Button(this).apply { text = "Close"; setOnClickListener { requestClose() } }
        layout.addView(status); layout.addView(close); setContentView(layout); close.requestFocus()
        runner = scope.launch {
            var transport: NativeSettingsBinderClient? = null
            var remote: NativeSettingsPrivateContext? = null
            try {
                // Recreated screens must start from Sources with fresh approval, never saved code.
                check(savedInstanceState == null)
                val binder = requireNotNull(intent.extras?.getBinder(EXTRA_CAPABILITY))
                bound = bindService(Intent(this@NativeSettingsActivity, NativeSettingsOwnerService::class.java), connection,
                    Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
                check(bound); withTimeout(15_000) { connected.await() }
                val owner = NativeSettingsBinderClient(binder, {
                    privateContext?.retire()
                    Handler(Looper.getMainLooper()).post { requestClose() }
                }).also { transport = it; client = it }
                val launch = withContext(Dispatchers.IO) { NativeSettingsLaunch.decode(owner.descriptor()) }
                configureNativeSettingsBrowser(this@NativeSettingsActivity, launch.browserDomain)
                val context = NativeSettingsPrivateContext(this@NativeSettingsActivity, owner).also { remote = it; privateContext = it }
                val files = NativeExtensionFiles(context)
                val recovery = NativeRuntimeRecovery(context, launch.host, launch.abi)
                val loader = CloudStreamPluginLoader(files, context, recovery = recovery)
                val cookies = NativeSettingsCookieAccess(context, context)
                NativeSourceNetwork(cookies).use { network ->
                    if (launch.source.engine == "mihon") {
                        val archive = MihonArchiveInspector(context).installed(files, requireNotNull(launch.code.mihonArchive))
                        MihonPluginLoader(files, context, recovery = recovery).withSettingsSources(archive, launch.code.packageKey,
                            context, requireNotNull(launch.mihonCacheNamespace), network, { context.requireCurrent() }) { loaded ->
                            loaded.withSource(launch.source) { api ->
                                val configurable = requireNotNull(api as? eu.kanade.tachiyomi.source.ConfigurableSource)
                                withContext(Dispatchers.Main.immediate) {
                                    val callbacks = MihonSourceBindings.callbackScope()
                                    setTheme(com.anilili.R.style.Theme_Anilife_SourcePreferences)
                                    val themed = androidx.appcompat.view.ContextThemeWrapper(context, com.anilili.R.style.Theme_Anilife_SourcePreferences)
                                    val fragment = MihonSettingsFragment().apply { privateContext = themed; source = configurable; this.owner = callbacks }
                                    val container = FrameLayout(this@NativeSettingsActivity).apply { id = android.view.View.generateViewId() }
                                    layout.addView(container, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                                    try {
                                        mihonCallbacks = callbacks
                                        callbacks.call { supportFragmentManager.beginTransaction().replace(container.id, fragment).commitNow() }
                                        val visit = nativeSettingsCookieVisit(context, context)
                                        status.text = if (visit == null) "${launch.source.name} · Private browser login transfer is unavailable on this device." else launch.source.name
                                        callbacks.call { fragment.listView?.requestFocus() }
                                        val show: suspend () -> Unit = { dismissed.await(); Unit }
                                        if (visit == null) show() else visit.run((api as? eu.kanade.tachiyomi.source.online.HttpSource)?.getHomeUrl(), show)
                                    } finally { withContext(NonCancellable) {
                                        try { callbacks.call { supportFragmentManager.beginTransaction().remove(fragment).commitNowAllowingStateLoss() } }
                                        finally { mihonCallbacks = null; layout.removeView(container) }
                                    } }
                                }
                            }
                        }
                    } else {
                    val archive = withContext(Dispatchers.IO) {
                        CloudStreamArchive.inspect(files, launch.code.artifact, launch.code.entryClass, launch.code.nativeVersion).also {
                            require(it.requiresResources == launch.code.requiresResources)
                        }
                    }
                    loader.withPlugin(archive, launch.code.packageKey, this@NativeSettingsActivity,
                        requireCurrent = { context.requireCurrent() }, network = network.client, dedicatedSettings = true,
                        browser = NativeSourceBrowserFactory(context, settingsDirectory = true, cookies = cookies)) { loaded ->
                        withContext(Dispatchers.Main.immediate) {
                            val visit = nativeSettingsCookieVisit(context, context)
                            val show: suspend () -> Unit = {
                                loaded.openSettings(this@NativeSettingsActivity)
                                status.text = if (visit == null) "${launch.source.name} · Private browser login transfer is unavailable on this device." else launch.source.name
                                dismissed.await()
                            }
                            if (visit == null) show() else visit.run(loaded.settingsBrowserUrl(launch.source), show)
                        }
                    }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: NativeSettingsBrowserUnavailable) {
                status.text = "This device cannot open private source settings. Your saved settings are unchanged."
                dismissed.await()
            }
            catch (_: Exception) {
                status.text = "Source settings closed. Return to Sources to retry."
                dismissed.await()
            } finally {
                // withPlugin has drained beforeUnload/SDK registrations before this acknowledgement.
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    try { remote?.retire() } finally {
                        try { transport?.close() } finally {
                            if (bound) { bound = false; runCatching { unbindService(connection) } }
                            finishOwnedProcess()
                        }
                    }
                }
            }
        }
    }

    private fun requestClose() { dismissed.complete(Unit); runner?.cancel() }
    // Activity's public dispatch hook must surround view/Preference key callbacks with this visit.
    // AndroidX core annotates its implementation as library-only; calling the inherited Activity
    // contract here is intentional and does not access a private method or bypass the owner guard.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = mihonCallbacks?.call { super.dispatchKeyEvent(event) } ?: super.dispatchKeyEvent(event)
    override fun dispatchTouchEvent(event: MotionEvent): Boolean = mihonCallbacks?.call { super.dispatchTouchEvent(event) } ?: super.dispatchTouchEvent(event)
    override fun finish() { if (ownsProcess && !finished) requestClose() else super.finish() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); requestClose() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // A recreated screen always needs a fresh capability; do not persist plugin form values.
        outState.clear(); outState.putBoolean("nativeSettingsRetry", true)
    }
    override fun onDestroy() { if (ownsProcess) requestClose(); super.onDestroy() }
    private fun finishOwnedProcess() {
        if (finished) return
        finished = true; super.finish()
        // No future source/profile may reuse this process's native classes or raw callbacks.
        if (ownsProcess) Process.killProcess(Process.myPid())
    }
    companion object {
        internal const val EXTRA_CAPABILITY = "com.anilili.native.settings.capability"
        private val claimed = AtomicBoolean(false)
    }
}
