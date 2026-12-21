package com.anilili.data.extensions

import androidx.work.WorkInfo

/** WorkManager owns status and retries; this view never interprets idle work as installed sources. */
internal enum class SourceDefaultSetupStatus(val message: String) {
    RUNNING("Setting up official sources in the background. Installed sources remain available."),
    RETRY("Official source setup is waiting to retry interrupted work. Installed sources and your choices are kept."),
    PENDING("Official source setup is pending. It waits for Wi-Fi, sufficient battery and idle time."),
    SCHEDULED("Background checks for official sources are scheduled. Disabled and removed sources keep your choices."),
    STOPPED("Official source setup is stopped. You can queue it again; installed sources are preserved."),
    NOT_STARTED("No official source setup is queued. You can queue it for the next available background window."),
    UNAVAILABLE("Setup status could not be read. Installed sources and your choices are preserved.")
}

internal fun sourceDefaultSetupStatus(once: List<WorkInfo>, periodic: List<WorkInfo>): SourceDefaultSetupStatus {
    val pending = (once + periodic).filterNot { it.state.isFinished }
    return when {
        pending.any { it.state == WorkInfo.State.RUNNING } -> SourceDefaultSetupStatus.RUNNING
        pending.any { it.runAttemptCount > 0 } -> SourceDefaultSetupStatus.RETRY
        once.any { !it.state.isFinished } -> SourceDefaultSetupStatus.PENDING
        periodic.any { !it.state.isFinished } -> SourceDefaultSetupStatus.SCHEDULED
        (once + periodic).isNotEmpty() -> SourceDefaultSetupStatus.STOPPED
        else -> SourceDefaultSetupStatus.NOT_STARTED
    }
}
