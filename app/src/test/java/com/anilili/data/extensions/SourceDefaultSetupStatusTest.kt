package com.anilili.data.extensions

import androidx.work.WorkInfo
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class SourceDefaultSetupStatusTest {
    private fun work(state: WorkInfo.State, attempts: Int = 0) = WorkInfo(UUID.randomUUID(), state, emptySet(), runAttemptCount = attempts)

    @Test fun completedHistoryDoesNotHideAQueuedFirstPassOrAnInterruptedPeriodicRetry() {
        val old = work(WorkInfo.State.SUCCEEDED)
        assertEquals(SourceDefaultSetupStatus.PENDING, sourceDefaultSetupStatus(listOf(old, work(WorkInfo.State.ENQUEUED)), emptyList()))
        assertEquals(SourceDefaultSetupStatus.RETRY, sourceDefaultSetupStatus(listOf(old), listOf(work(WorkInfo.State.ENQUEUED, 2))))
        assertEquals(SourceDefaultSetupStatus.RUNNING, sourceDefaultSetupStatus(listOf(old), listOf(work(WorkInfo.State.RUNNING, 2))))
    }

    @Test fun idlePeriodicChecksOrHistoricalSuccessNeverClaimThatAllSourcesAreInstalled() {
        assertEquals(SourceDefaultSetupStatus.SCHEDULED,
            sourceDefaultSetupStatus(listOf(work(WorkInfo.State.SUCCEEDED)), listOf(work(WorkInfo.State.ENQUEUED))))
        assertEquals(SourceDefaultSetupStatus.STOPPED, sourceDefaultSetupStatus(listOf(work(WorkInfo.State.SUCCEEDED)), emptyList()))
        assertEquals(SourceDefaultSetupStatus.STOPPED, sourceDefaultSetupStatus(listOf(work(WorkInfo.State.FAILED)), emptyList()))
        assertEquals(SourceDefaultSetupStatus.NOT_STARTED, sourceDefaultSetupStatus(emptyList(), emptyList()))
    }
}
