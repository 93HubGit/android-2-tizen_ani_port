package com.anilili.data.extensions

import android.content.Context
import androidx.work.*
import com.anilili.BuildConfig
import com.anilili.data.AppGraph
import com.anilili.data.profiles.Profiles
import com.anilili.data.settings.SettingsStore
import com.anilili.playback.PlaybackStatus
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.Flow

/** Official feed and exact reviewed release defaults share the original bounded background window. */
class SourceDefaultSetupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!AppGraph.readyForBackgroundWork(applicationContext)) return Result.retry()
        SettingsStore.awaitLoaded()
        if (!SettingsStore.extensionDefaultSetup.value) return Result.success()
        val profile = Profiles.activeId.value
        val requireCurrent = {
            check(SettingsStore.extensionDefaultSetup.value && SettingsStore.extensionSourceChoices.value != null
                && Profiles.activeId.value == profile) { "Default source setup choices changed" }
        }
        val foreground = combine(AppGraph.sourceSessions.foregroundBusy, SourceForegroundStatus.windows) { calls, windows -> calls || windows > 0 }
        val busy = combine(PlaybackStatus.isPlaying, foreground, AppGraph.sourceInstaller.foregroundBusy,
            SettingsStore.extensionDefaultSetup, Profiles.activeId) { playing, reading, installing, enabled, active ->
            playing || reading || installing || !enabled || active != profile
        }
        return try {
            var result: SourceDefaultSetupResult? = null
            val completed = sourceBackgroundWindow(busy) {
                result = withTimeout(120_000) {
                    val official = try {
                        SourceDefaultSetup(AppGraph.sourceRegistry, AppGraph.sourceInstaller, BuildConfig.VERSION_CODE.toLong(),
                            android.os.Build.VERSION.SDK_INT, android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty(), requireCurrent).run()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { requireCurrent(); SourceDefaultSetupResult(0, 0, 0, 1) }
                    val native = NativeDefaultSetup(NativeDefaultCatalog.load(applicationContext),
                        AppGraph.sourceRegistry, AppGraph.nativePackages, AppGraph.nativePackageInstaller,
                        android.os.Build.VERSION.SDK_INT, profile ?: "default", requireCurrent).run()
                    official + native
                }
            }
            val summary = result
            if (!completed || summary == null) Result.retry() else {
                val output = workDataOf("installed" to summary.installed, "retained" to summary.retained,
                    "incompatible" to summary.incompatible, "pending" to summary.pending)
                setProgress(output)
                if (summary.pending > 0) Result.retry() else Result.success(output)
            }
        } catch (_: TimeoutCancellationException) { Result.retry() }
        catch (_: SourceWorkCancelled) { currentCoroutineContext().ensureActive(); Result.retry() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (SettingsStore.extensionDefaultSetup.value) Result.retry() else Result.success() }
    }
}

internal object SourceDefaultSetupScheduler {
    private const val ONCE = "source-default-setup"
    private const val PERIODIC = "source-default-setup-refresh"
    fun status(context: Context): Flow<SourceDefaultSetupStatus> {
        val manager = WorkManager.getInstance(context.applicationContext)
        return combine(manager.getWorkInfosForUniqueWorkFlow(ONCE), manager.getWorkInfosForUniqueWorkFlow(PERIODIC), ::sourceDefaultSetupStatus)
    }
    fun schedule(context: Context) {
        val manager = WorkManager.getInstance(context.applicationContext)
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()
        manager.enqueueUniqueWork(ONCE, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<SourceDefaultSetupWorker>()
            .setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build())
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SourceDefaultSetupWorker>(12, TimeUnit.HOURS).setInitialDelay(12, TimeUnit.HOURS)
                .setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build())
    }
}
