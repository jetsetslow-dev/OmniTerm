package com.jetsetslow.omniterm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jetsetslow.omniterm.ui.TerminalSessionManager
import com.jetsetslow.omniterm.ui.decodeSessionNotificationPayload
import com.jetsetslow.omniterm.ui.encodeSessionNotificationPayload
import java.util.concurrent.atomic.AtomicInteger

class SessionService : Service() {
    companion object {
        const val CHANNEL_ID = "session_channel"
        const val MAIN_NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.jetsetslow.omniterm.action.STOP_SESSION_SERVICE"
        const val ACTION_UPDATE_SESSIONS = "com.jetsetslow.omniterm.action.UPDATE_SESSIONS"
        const val ACTION_RESUME = "com.jetsetslow.omniterm.action.RESUME_SESSION"
        const val ACTION_DISCONNECT_SESSION = "com.jetsetslow.omniterm.action.DISCONNECT_SESSION"
        const val ACTION_DISCONNECT_ALL = "com.jetsetslow.omniterm.action.DISCONNECT_ALL"
        const val EXTRA_SESSIONS = "sessions" // List of "id\nname" strings
        const val EXTRA_SESSION_ID = "SESSION_ID"
        private const val NOTIFICATION_GROUP = "omniterm_sessions"
        private const val MAIN_NOTIFICATION_TITLE = "OmniTerm Service"
        private const val SESSION_NOTIFICATION_TEXT = "Background SSH session — tap to resume."
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1000L
        private const val WAKE_LOCK_CHECK_MS = 60 * 1000L

        /** Screen off and no session output for this long releases the wake lock (taken again on output). */
        internal const val WAKE_LOCK_IDLE_RELEASE_MS = 15 * 60 * 1000L

        /** Keep the CPU awake for sessions, by default off (owner decision, Dec 21). */
        const val KEEP_AWAKE_DEFAULT = false

        /** The setting, applied at once to a running service. */
        var keepAwakeEnabled: Boolean = KEEP_AWAKE_DEFAULT
            set(value) {
                if (field == value) return
                field = value
                liveService?.wakeLockHandler?.post { liveService?.refreshWakeLock() }
            }

        /** The running service, so a setting change reaches its wake lock at once. */
        @Volatile private var liveService: SessionService? = null

        /** When session output last arrived ([SystemClock.elapsedRealtime]); 0 before any. */
        private val lastOutputAtMs = java.util.concurrent.atomic.AtomicLong(0)

        /** Session output arrived: the wake lock is taken again if it was released for idleness. */
        fun noteSessionOutput() {
            lastOutputAtMs.set(SystemClock.elapsedRealtime())
            // Called for every terminal frame: with the setting off there is no lock to take back.
            if (!keepAwakeEnabled) return
            val service = liveService ?: return
            if (service.wakeLock?.isHeld != true) service.wakeLockHandler.post { service.refreshWakeLock() }
        }

        /** Foreground starts sent to the service that its onStartCommand has not taken yet. */
        private val startsOnTheirWay = AtomicInteger(0)

        /**
         * Starts the service in the foreground, or updates it, with the notification rows for
         * [sessions] (encodeSessionNotificationPayload). Throws when Android refuses the start.
         */
        fun update(context: Context, sessions: ArrayList<String>) = startInForeground(
            context,
            Intent(context, SessionService::class.java)
                .setAction(ACTION_UPDATE_SESSIONS)
                .putStringArrayListExtra(EXTRA_SESSIONS, sessions),
        )

        /**
         * Stops the service. While a foreground start is still on its way to it, stopService would
         * bring it down before it called startForeground, and Android then ends the app; the stop
         * goes after that start instead, through the service itself.
         */
        fun stop(context: Context) {
            if (startsOnTheirWay.get() > 0) {
                val queued = runCatching {
                    startInForeground(context, Intent(context, SessionService::class.java).setAction(ACTION_STOP))
                }.isSuccess
                if (queued) return
            }
            context.stopService(Intent(context, SessionService::class.java))
        }

        private fun startInForeground(context: Context, intent: Intent) {
            startsOnTheirWay.incrementAndGet()
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (refused: Exception) {
                startsOnTheirWay.decrementAndGet()
                throw refused
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private val activeNotificationIds = mutableSetOf<Int>()

    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null
    private val wakeLockHandler = Handler(Looper.getMainLooper())
    private val wakeLockRenewal = object : Runnable {
        override fun run() = refreshWakeLock()
    }

    override fun onCreate() {
        super.onCreate()
        liveService = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Guard against sticky-restart with null intent — process was killed, sessions are gone.
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()

        // The app starts this service with startForegroundService for every action but the
        // notification's own buttons, and Android then ends the whole app (an uncatchable "did not
        // then call Service.startForeground()") if the service stops before calling startForeground.
        // So such a start goes into the foreground first, even one that only stops the service
        // again: an update that lists no sessions, a stop, or a start whose session ended meanwhile.
        if (intent.action != ACTION_DISCONNECT_SESSION && intent.action != ACTION_DISCONNECT_ALL) {
            startsOnTheirWay.updateAndGet { (it - 1).coerceAtLeast(0) }
            if (!enterForeground()) {
                releaseWakeLock()
                stopSelf()
                return START_NOT_STICKY
            }
        }

        when (intent.action) {
            ACTION_STOP -> {
                cleanupAndStop()
                return START_NOT_STICKY
            }
            ACTION_DISCONNECT_SESSION -> {
                intent.getStringExtra(EXTRA_SESSION_ID)?.let { TerminalSessionManager.disconnectFromNotification(it) }
                // The same rule as every other payload: an ended session gets no row back.
                updateNotifications(encodeSessionNotificationPayload(TerminalSessionManager.activeSessions.toList()))
                if (TerminalSessionManager.activeSessions.none { it.keepAliveEligible }) cleanupAndStop()
                return START_NOT_STICKY
            }
            ACTION_DISCONNECT_ALL -> {
                TerminalSessionManager.disconnectAllFromNotification()
                cleanupAndStop()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_SESSIONS -> {
                val sessions = intent.getStringArrayListExtra(EXTRA_SESSIONS) ?: arrayListOf()
                if (sessions.isEmpty()) {
                    cleanupAndStop()
                    return START_NOT_STICKY
                }
                updateNotifications(sessions)
            }
            else -> {} // First start or unrecognised action — fall through to startMainForeground
        }

        refreshWakeLock()
        return START_NOT_STICKY
    }

    /** Shows the service's notification and makes it a foreground service; false when Android refused. */
    private fun enterForeground(): Boolean = try {
        startMainForeground()
        TerminalSessionManager.clearKeepAliveServiceFailure()
        true
    } catch (t: Throwable) {
        // The sessions stay open, but nothing protects them in the background: say so.
        TerminalSessionManager.noteKeepAliveServiceFailure()
        android.util.Log.w("SessionService", "Unable to start foreground session service", t)
        false
    }

    private fun cleanupAndStop() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        activeNotificationIds.forEach { nm.cancel(it) }
        cancelSessionChannelNotifications(nm)
        activeNotificationIds.clear()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Notification ids live longer than this Service instance when Android or an instrumentation
     * run kills/recreates the process. Reconcile the channel itself as well as the in-memory id set
     * so a prior incarnation can never leave orphaned terminal rows behind.
     */
    private fun cancelSessionChannelNotifications(
        manager: NotificationManager,
        keep: Set<Int> = emptySet(),
    ) {
        manager.activeNotifications
            .filter { it.id !in keep && isSessionNotification(it.notification) }
            .forEach { manager.cancel(it.id) }
    }

    private fun isSessionNotification(notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return notification.channelId == CHANNEL_ID
        }
        // Notification channels do not exist on API 24-25. The compat group identifies all new
        // rows, while the fixed title/text signatures also clean rows posted by an older app
        // process before the group marker was introduced. Do not treat every ongoing notification
        // as ours: monitoring and battery-saver notifications must survive session cleanup.
        return NotificationCompat.getGroup(notification) == NOTIFICATION_GROUP ||
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == MAIN_NOTIFICATION_TITLE ||
            notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == SESSION_NOTIFICATION_TEXT
    }

    private fun refreshWakeLock() {
        wakeLockHandler.removeCallbacks(wakeLockRenewal)
        if (!keepAwakeEnabled) {
            releaseWakeLock()
            return
        }
        wakeLockHandler.postDelayed(wakeLockRenewal, WAKE_LOCK_CHECK_MS)
        if (!shouldHoldWakeLock(
                keepAwake = true,
                screenOn = screenOn(),
                idleMs = idleMs(),
                idleReleaseMs = WAKE_LOCK_IDLE_RELEASE_MS,
            )
        ) {
            wakeLock?.let { if (it.isHeld) it.release() }
            return
        }
        val lock = wakeLock ?: run {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OmniTerm:SessionWakeLock").apply {
                setReferenceCounted(false)
                wakeLock = this
            }
        }
        if (lastOutputAtMs.get() == 0L) lastOutputAtMs.set(SystemClock.elapsedRealtime())
        lock.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    private fun screenOn(): Boolean = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive

    private fun idleMs(): Long {
        val last = lastOutputAtMs.get()
        return if (last == 0L) 0L else SystemClock.elapsedRealtime() - last
    }

    private fun releaseWakeLock() {
        wakeLockHandler.removeCallbacks(wakeLockRenewal)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun startMainForeground() {
        // Tapping the main notification brings app to foreground without attaching a specific session.
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            setPackage(packageName)
            data = Uri.parse("omniterm://notification/main")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this, 0, openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val disconnectAllIntent = Intent(this, SessionService::class.java).apply {
            action = ACTION_DISCONNECT_ALL
            setPackage(packageName)
            data = Uri.parse("omniterm://notification/disconnect-all")
        }
        val disconnectAllPendingIntent = PendingIntent.getService(
            this, 2, disconnectAllIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(MAIN_NOTIFICATION_TITLE)
            .setContentText("SSH sessions are active in the background.")
            .setSmallIcon(R.drawable.ic_stat_omniterm)
            .setContentIntent(contentPendingIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setGroup(NOTIFICATION_GROUP)
            .setOngoing(true)
            .addAction(0, "Disconnect All", disconnectAllPendingIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            androidx.core.app.ServiceCompat.startForeground(
                this,
                MAIN_NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(MAIN_NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotifications(sessions: List<String>) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val currentIds = mutableSetOf<Int>()

        for (s in sessions) {
            val payload = decodeSessionNotificationPayload(s) ?: continue
            val id = payload.id
            val name = payload.name
            val notifyId = id.hashCode()
            currentIds.add(notifyId)

            // Tap notification content → resume the session in the app.
            val resumeIntent = Intent(this, MainActivity::class.java)
            resumeIntent.setClass(this, MainActivity::class.java)
            resumeIntent.action = ACTION_RESUME
            resumeIntent.data = Uri.parse("omniterm://notification/session/$id/resume")
            resumeIntent.putExtra(EXTRA_SESSION_ID, id)
            resumeIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            val resumePendingIntent = PendingIntent.getActivity(
                this, notifyId, resumeIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val disconnectIntent = Intent(this, SessionService::class.java)
            disconnectIntent.setClass(this, SessionService::class.java)
            disconnectIntent.action = ACTION_DISCONNECT_SESSION
            disconnectIntent.data = Uri.parse("omniterm://notification/session/$id/disconnect")
            disconnectIntent.putExtra(EXTRA_SESSION_ID, id)
            // Use a distinct request code offset to avoid colliding with the resume PendingIntent.
            val disconnectPendingIntent = PendingIntent.getService(
                this, notifyId + 10_000, disconnectIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val n = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Terminal: $name")
                .setContentText(SESSION_NOTIFICATION_TEXT)
                .setSmallIcon(R.drawable.ic_stat_omniterm)
                .setContentIntent(resumePendingIntent)
                .setGroup(NOTIFICATION_GROUP)
                .setOngoing(true)
                .addAction(0, "Disconnect", disconnectPendingIntent)
                .build()

            nm.notify(notifyId, n)
        }

        // Cancel notifications for sessions that no longer exist.
        val stale = activeNotificationIds - currentIds
        stale.forEach { nm.cancel(it) }
        cancelSessionChannelNotifications(nm, currentIds + MAIN_NOTIFICATION_ID)
        activeNotificationIds.clear()
        activeNotificationIds.addAll(currentIds)
    }

    override fun onDestroy() {
        super.onDestroy()
        liveService = null
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        activeNotificationIds.forEach { nm.cancel(it) }
        cancelSessionChannelNotifications(nm)
        activeNotificationIds.clear()
        releaseWakeLock()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // The user swiped OmniTerm out of Recents: the next open asks for App Lock, even inside its
        // window. MainActivity's finishing destroy normally says so first; this also covers a
        // screen Android had already dropped while the process lived on.
        com.jetsetslow.omniterm.ui.AppLockGrace.noteUserExit(this)
        // Swiping the app away from Recents must NOT drop active SSH sessions. The live connections
        // run on a process-scoped singleton (TerminalSessionManager.scope), so they survive Activity/
        // ViewModel death — but only while the process lives. Re-assert the foreground service + renew
        // the WakeLock here so Android keeps this process around after the task is removed.
        //
        // Honest limitation: a foreground service + WakeLock is the strongest mechanism Android
        // sanctions, but aggressive OEM battery managers (Samsung, Xiaomi, etc.) can still kill the
        // process. The user is nudged to exempt the app from battery optimization for best results.
        runCatching {
            startMainForeground()
            refreshWakeLock()
        }.onFailure {
            releaseWakeLock()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "Background SSH sessions",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(serviceChannel)
        }
    }
}

/**
 * Whether the session wake lock is held now: only with the setting on, and only while the screen
 * is on or output arrived within [idleReleaseMs].
 */
internal fun shouldHoldWakeLock(keepAwake: Boolean, screenOn: Boolean, idleMs: Long, idleReleaseMs: Long): Boolean =
    keepAwake && (screenOn || idleMs < idleReleaseMs)

/** The keep-awake setting: its stored value, or [SessionService.KEEP_AWAKE_DEFAULT] when never set. */
internal fun keepAwakeSetting(stored: String?): Boolean =
    stored?.toBooleanStrictOrNull() ?: SessionService.KEEP_AWAKE_DEFAULT
