package com.schwabquant.app.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.schwabquant.app.MainActivity
import com.schwabquant.app.R
import com.schwabquant.app.SentinelDeepLinkActivity
import com.schwabquant.app.core.notifications.NotificationChannels
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.DisconnectWatchdogEvaluator
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.presentation.navigation.NavRoutes
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Thin Android host adapter (`specialUse` foreground service) delegating all 24/5 session
 * orchestration, Streamer/watchdog/self-heal loops, drain, and Chandelier coordination
 * to pure-JVM `SentinelSessionController` via `SentinelPlatformAdapter`.
 */
@AndroidEntryPoint
class SentinelForegroundService : Service(), SentinelPlatformAdapter {

    @Inject
    lateinit var streamerClient: SchwabStreamerClient

    @Inject
    lateinit var sentinelRepository: SentinelRepository

    @Inject
    lateinit var runtimeCoordinator: SentinelRuntimeCoordinator

    @Inject
    lateinit var chandelierCoordinator: SentinelChandelierCoordinator

    @Inject
    lateinit var shortDteCoordinator: ShortDteSentinelCoordinator

    @Inject
    lateinit var marketSessionResolver: MarketSessionResolver

    @Inject
    lateinit var disconnectWatchdog: DisconnectWatchdogEvaluator

    @Inject
    lateinit var credentialVault: CredentialVault

    @Inject
    lateinit var preferences: AppPreferencesDataStore

    private lateinit var sessionController: SentinelSessionController

    private val androidLockSync = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var wakeLockAcquiredAtEpochMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.createAll(this)
        sessionController = SentinelSessionController(
            streamerClient = streamerClient,
            sentinelRepository = sentinelRepository,
            runtimeCoordinator = runtimeCoordinator,
            chandelierCoordinator = chandelierCoordinator,
            marketSessionResolver = marketSessionResolver,
            disconnectWatchdog = disconnectWatchdog,
            credentialVault = credentialVault,
            preferences = preferences,
            platformAdapter = this,
            shortDteCoordinator = shortDteCoordinator
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (sessionController.onStartCommand(resolveCommand(intent?.action), startId)) {
            SentinelStartResult.START_STICKY -> START_STICKY
            SentinelStartResult.START_NOT_STICKY -> START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        if (::sessionController.isInitialized) {
            sessionController.onDestroy()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun enterForeground(state: SentinelOngoingNotificationState): Boolean =
        startInForegroundCompat(buildOngoingNotification(state))

    override fun updateOngoingNotification(state: SentinelOngoingNotificationState) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.notify(NOTIFICATION_ID_ONGOING, buildOngoingNotification(state))
    }

    override fun postDisconnectAlarm(reason: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notification = NotificationCompat.Builder(this, NotificationChannels.DISCONNECT_ALARM)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Schwab Sentinel Alert")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openSentinelPendingIntent(NOTIFICATION_ID_DISCONNECT))
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID_DISCONNECT, notification)
    }

    override fun postExecutionFillNotification(ruleId: Long, symbol: String, body: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notificationId = NOTIFICATION_ID_FILL_BASE + (ruleId % 100).toInt()
        val notification = NotificationCompat.Builder(this, NotificationChannels.EXECUTION_FILL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Sentinel Exit Filled: $symbol")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openSentinelPendingIntent(notificationId))
            .setAutoCancel(true)
            .build()
        manager.notify(notificationId, notification)
    }

    override fun postActionableOrderNotification(
        category: SentinelActionableNotificationCategory,
        ruleId: Long,
        title: String,
        body: String,
        actionLabel: String,
        draft: OrderDraft,
        executionMode: ExecutionMode
    ) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val (channelId, baseId) = when (category) {
            SentinelActionableNotificationCategory.UNFILLED_ESCALATED ->
                NotificationChannels.DISCONNECT_ALARM to NOTIFICATION_ID_ESCALATED_BASE
            SentinelActionableNotificationCategory.OVERNIGHT_ALERT ->
                NotificationChannels.OVERNIGHT_ALERT to NOTIFICATION_ID_OVERNIGHT_BASE
            SentinelActionableNotificationCategory.DIP_BUY_ALERT ->
                NotificationChannels.OVERNIGHT_ALERT to NOTIFICATION_ID_DIP_BASE
        }
        val notificationId = baseId + (ruleId % 100).toInt()
        val firstLeg = draft.legs.firstOrNull()
        val stageIntent = Intent(this, SentinelDeepLinkActivity::class.java).apply {
            action = MainActivity.ACTION_STAGE_SENTINEL_ORDER
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_NAV_DESTINATION, NavRoutes.SENTINEL)
            putExtra(MainActivity.EXTRA_STAGE_EXECUTION_MODE, executionMode.name)
            putExtra(MainActivity.EXTRA_STAGE_SYMBOL, draft.underlyingSymbol)
            putExtra(MainActivity.EXTRA_STAGE_SIDE, (firstLeg?.side?.name ?: "SELL"))
            putExtra(MainActivity.EXTRA_STAGE_QTY, firstLeg?.quantity ?: 1)
            putExtra(MainActivity.EXTRA_STAGE_LIMIT_PRICE, draft.limitPrice?.toPlainString().orEmpty())
            putExtra(MainActivity.EXTRA_STAGE_SOURCE_LABEL, draft.sourceLabel)
            putExtra(MainActivity.EXTRA_STAGE_REPLACE_ORDER_ID, draft.replacePriorOrderId.orEmpty())
            putExtra(MainActivity.EXTRA_STAGE_IS_ESCALATED_REPRICE, draft.isEscalatedReprice)
            draft.sentinelRuleId?.let { putExtra(MainActivity.EXTRA_STAGE_SENTINEL_RULE_ID, it) }
        }
        val stagePi = PendingIntent.getActivity(
            this,
            notificationId,
            stageIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(stagePi)
            .addAction(0, actionLabel, stagePi)
            .setAutoCancel(true)
            .build()
        manager.notify(notificationId, notification)
    }

    override fun postShortDteAlertNotification(
        title: String,
        body: String,
        isCritical: Boolean
    ) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channelId = if (isCritical) {
            NotificationChannels.DISCONNECT_ALARM
        } else {
            NotificationChannels.EXECUTION_FILL
        }
        val notificationId = NOTIFICATION_ID_SHORT_DTE_BASE + ((title.hashCode() and 0x7FFFFFFF) % 100)
        val openDeskIntent = Intent(this, SentinelDeepLinkActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_NAV_DESTINATION, NavRoutes.SHORT_DTE_DESK)
        }
        val openDeskPi = PendingIntent.getActivity(
            this,
            notificationId,
            openDeskIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(if (isCritical) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openDeskPi)
            .setAutoCancel(true)
            .build()
        manager.notify(notificationId, notification)
    }

    override fun acquireOrRenewLocks(
        nowEpochMs: Long,
        wakeLockTimeoutMs: Long,
        wakeLockRenewalIntervalMs: Long
    ) = synchronized(androidLockSync) {
        val needsWakeLockRenewal = wakeLock?.isHeld != true ||
            (nowEpochMs - wakeLockAcquiredAtEpochMs) >= wakeLockRenewalIntervalMs
        if (needsWakeLockRenewal) {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            }
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
            runCatching {
                wakeLock = powerManager?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "SchwabQuant::SentinelWakeLock"
                )?.apply {
                    setReferenceCounted(false)
                    acquire(wakeLockTimeoutMs)
                }
                wakeLockAcquiredAtEpochMs = nowEpochMs
            }
        }

        if (wifiLock?.isHeld != true) {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            runCatching {
                wifiLock = wifiManager?.createWifiLock(lockMode, "SchwabQuant::SentinelWifiLock")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
    }

    override fun releaseLocks() = synchronized(androidLockSync) {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wakeLock = null
        wifiLock = null
        wakeLockAcquiredAtEpochMs = 0L
    }

    override fun stopForegroundAndRemoveNotification() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    override fun stopSelfWithStartId(startId: Int) {
        if (startId >= 0) {
            stopSelf(startId)
        } else {
            stopSelf()
        }
    }

    private fun startInForegroundCompat(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID_ONGOING,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID_ONGOING, notification)
            }
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            // Includes ForegroundServiceStartNotAllowedException on API 31+ without NewApi reference on API 28-30.
            false
        }
    }

    private fun openSentinelPendingIntent(requestCode: Int): PendingIntent {
        val openIntent = Intent(this, SentinelDeepLinkActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_NAV_DESTINATION, NavRoutes.SENTINEL)
        }
        return PendingIntent.getActivity(
            this,
            requestCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildOngoingNotification(state: SentinelOngoingNotificationState): Notification {
        val disarmIntent = Intent(this, SentinelForegroundService::class.java).apply {
            action = ACTION_DISARM_ALL
        }
        val disarmPi = PendingIntent.getForegroundService(
            this,
            NOTIFICATION_ID_DISARM_ACTION,
            disarmIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val contentText = "${state.connectionState.name} • ${state.armedCount} armed • ${state.sessionLabel} • ${state.executionMode.name}"
        return NotificationCompat.Builder(this, NotificationChannels.SENTINEL_SERVICE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Schwab Quant 24/5 Sentinel")
            .setContentText(contentText)
            .setContentIntent(openSentinelPendingIntent(NOTIFICATION_ID_ONGOING))
            .addAction(0, "Disarm All", disarmPi)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.schwabquant.app.service.ACTION_START_SENTINEL"
        const val ACTION_STOP = "com.schwabquant.app.service.ACTION_STOP_SENTINEL"
        const val ACTION_DISARM_ALL = "com.schwabquant.app.service.ACTION_DISARM_ALL_SENTINEL"

        private const val NOTIFICATION_ID_ONGOING = 4001
        private const val NOTIFICATION_ID_DISCONNECT = 4002
        private const val NOTIFICATION_ID_DISARM_ACTION = 4003
        private const val NOTIFICATION_ID_FILL_BASE = 4100
        private const val NOTIFICATION_ID_OVERNIGHT_BASE = 4200
        private const val NOTIFICATION_ID_DIP_BASE = 4300
        private const val NOTIFICATION_ID_ESCALATED_BASE = 4400
        private const val NOTIFICATION_ID_SHORT_DTE_BASE = 4500

        const val IN_FLIGHT_DRAIN_TIMEOUT_MS = SentinelSessionController.IN_FLIGHT_DRAIN_TIMEOUT_MS

        internal fun resolveCommand(action: String?): SentinelCommand = when (action) {
            ACTION_STOP -> SentinelCommand.STOP
            ACTION_DISARM_ALL -> SentinelCommand.DISARM_ALL
            ACTION_START -> SentinelCommand.START_EXPLICIT
            else -> SentinelCommand.START_STICKY_RESTART
        }

        /**
         * Android 14+ foreground service start guard catching
         * `ForegroundServiceStartNotAllowedException` & `SecurityException` cleanly.
         */
        fun startSafely(context: Context): Result<Unit> {
            val intent = Intent(context, SentinelForegroundService::class.java).apply {
                action = ACTION_START
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                Result.success(Unit)
            } catch (e: SecurityException) {
                Result.failure(
                    IllegalStateException(
                        "Cannot start 24/5 Sentinel: notification or foreground service permission denied.",
                        e
                    )
                )
            } catch (e: IllegalStateException) {
                val msg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is ForegroundServiceStartNotAllowedException
                ) {
                    "Android blocked background Sentinel launch. Open the app in foreground to arm 24/5 Sentinel."
                } else {
                    e.message ?: "Unable to start Sentinel Foreground Service."
                }
                Result.failure(IllegalStateException(msg, e))
            }
        }

        fun requestStopSafely(context: Context) {
            val intent = Intent(context, SentinelForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure {
                stopSafely(context)
            }
        }

        /**
         * H-5 Safeguard: `stopService` is background-safe across Android 12–16 (unlike `startService`).
         */
        fun stopSafely(context: Context) {
            runCatching {
                context.stopService(Intent(context, SentinelForegroundService::class.java))
            }
        }
    }
}
