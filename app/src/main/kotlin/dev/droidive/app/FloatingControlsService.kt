package dev.droidive.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.droidive.feature.conversation.ConversationUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Debuggable/owner-controlled floating controls shown while DroiDive is not in the foreground.
 * The overlay only exposes explicit user actions: start/stop session, FLAG, hide, and a bounded
 * view of the latest transcript turn and session status.
 */
class FloatingControlsService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var container: AppContainer? = null
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var statusText: TextView? = null
    private var lastTurnText: TextView? = null
    private var startStopButton: Button? = null
    private var attached = false
    private val jobs = mutableListOf<Job>()

    override fun onCreate() {
        super.onCreate()
        container = (application as DroidiveApplication).container
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureControlView()
        if (!AppForegroundState.foreground.value) attachOverlay()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        detachOverlay()
        overlayView = null
        scope.cancel()
        super.onDestroy()
    }

    private fun startAsForeground() {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
    }

    private fun ensureControlView() {
        if (overlayView != null) return
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.argb(238, 26, 26, 26))
                cornerRadius = dp(14).toFloat()
            }
            elevation = dp(10).toFloat()
        }
        statusText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        lastTurnText = TextView(this).apply {
            setTextColor(Color.rgb(215, 215, 215))
            textSize = 13f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, dp(8))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        startStopButton = actionButton("Start") { toggleSession() }
        val flagButton = actionButton("FLAG") {
            container?.let { c -> scope.launch { c.sessionManager.flagAndStop() } }
        }
        val hideButton = actionButton("Hide") { stopSelf() }
        row.addView(startStopButton)
        row.addView(flagButton)
        row.addView(hideButton)
        root.addView(statusText)
        root.addView(lastTurnText)
        root.addView(row)
        overlayView = root
        render(container?.sessionManager?.state?.value)

        jobs += scope.launch {
            container?.sessionManager?.state?.collect { render(it) }
        }
        jobs += scope.launch {
            AppForegroundState.foreground.collect { foreground ->
                if (foreground) detachOverlay() else attachOverlay()
            }
        }
    }

    private fun actionButton(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 12f
        minHeight = 0
        minWidth = 0
        setPadding(dp(8), dp(4), dp(8), dp(4))
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
    }

    private fun toggleSession() {
        val manager = container?.sessionManager ?: return
        if (manager.state.value.sessionActive) {
            manager.requestStop()
            return
        }
        runCatching {
            val intent = Intent(this, VoiceSessionService::class.java).setAction(VoiceSessionService.ACTION_START)
            ContextCompat.startForegroundService(this, intent)
        }.onFailure { error ->
            lastTurnText?.text = "Could not start: ${error::class.simpleName}"
        }
    }

    private fun render(state: ConversationUiState?) {
        if (state == null) return
        startStopButton?.text = if (state.sessionActive) "Stop" else "Start"
        val message = state.errorMessage ?: state.statusMessage
        statusText?.text = buildString {
            append(if (state.sessionActive) "Session: ${state.phase} · ${state.voiceState}" else "Session: idle")
            append(" · Task: ${state.taskState}")
            if (!message.isNullOrBlank()) {
                append(" · ")
                append(message.replace('\n', ' ').take(120))
            }
        }
        val last = state.transcript.lastOrNull()
        lastTurnText?.text = when {
            last != null -> {
                val speaker = if (last.speaker == "USER") "You" else "Assistant"
                "$speaker: ${last.text.trim().replace('\n', ' ').take(220)}"
            }
            state.sessionActive -> "Listening…"
            else -> "No conversation yet."
        }
    }

    private fun attachOverlay() {
        if (attached) return
        val view = overlayView ?: return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(72)
        }
        try {
            windowManager?.addView(view, params)
            attached = true
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun detachOverlay() {
        val view = overlayView
        if (!attached || view == null) return
        runCatching { windowManager?.removeView(view) }
        attached = false
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hidePending = PendingIntent.getService(
            this,
            11,
            Intent(this, FloatingControlsService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("DroiDive floating controls")
            .setContentText("Start, stop, or flag the conversation from anywhere.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Hide", hidePending)
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Floating controls",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shown when floating conversation controls are enabled."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt().coerceAtLeast(0)

    companion object {
        const val ACTION_SHOW = "dev.droidive.app.action.SHOW_FLOATING_CONTROLS"
        const val ACTION_HIDE = "dev.droidive.app.action.HIDE_FLOATING_CONTROLS"
        private const val CHANNEL_ID = "droidive_floating_controls"
        private const val NOTIFICATION_ID = 42
    }
}
