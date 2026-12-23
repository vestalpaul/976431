package com.schwabquant.app.service

import com.schwabquant.app.data.remote.streamer.StreamerConnectionState
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDraft

enum class SentinelCommand {
    START_EXPLICIT,
    START_STICKY_RESTART,
    STOP,
    DISARM_ALL
}

enum class SentinelStartResult {
    START_STICKY,
    START_NOT_STICKY
}

enum class SentinelActionableNotificationCategory {
    UNFILLED_ESCALATED,
    OVERNIGHT_ALERT,
    DIP_BUY_ALERT
}

data class SentinelOngoingNotificationState(
    val connectionState: StreamerConnectionState,
    val armedCount: Int,
    val sessionLabel: String,
    val executionMode: ExecutionMode
)

/**
 * Pure-JVM host seam for `SentinelSessionController`.
 * Implemented in production by `SentinelForegroundService` and in JVM tests by an in-memory adapter.
 */
interface SentinelPlatformAdapter {
    fun enterForeground(state: SentinelOngoingNotificationState): Boolean
    fun updateOngoingNotification(state: SentinelOngoingNotificationState)
    fun postDisconnectAlarm(reason: String)
    fun postExecutionFillNotification(ruleId: Long, symbol: String, body: String)
    fun postActionableOrderNotification(
        category: SentinelActionableNotificationCategory,
        ruleId: Long,
        title: String,
        body: String,
        actionLabel: String,
        draft: OrderDraft,
        executionMode: ExecutionMode
    )
    fun acquireOrRenewLocks(
        nowEpochMs: Long,
        wakeLockTimeoutMs: Long,
        wakeLockRenewalIntervalMs: Long
    )
    fun releaseLocks()
    fun stopForegroundAndRemoveNotification()
    fun stopSelfWithStartId(startId: Int)
    fun postShortDteAlertNotification(
        title: String,
        body: String,
        isCritical: Boolean = true
    ) = postDisconnectAlarm("$title: $body")
}
