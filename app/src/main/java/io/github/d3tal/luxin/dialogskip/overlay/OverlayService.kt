package io.github.d3tal.luxin.dialogskip.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import io.github.d3tal.luxin.dialogskip.MainActivity
import io.github.d3tal.luxin.dialogskip.R
import io.github.d3tal.luxin.dialogskip.contract.LuxinModuleContract
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Independent floating overlay button.
 * Does not depend on Luxin main app being present.
 */
class OverlayService : Service() {

    companion object {
        private const val TAG = "DialogSkipOverlay"
        private const val CHANNEL_ID = "dialog_skip_overlay"
        private const val NOTIF_ID = 4201

        const val ACTION_SHOW = "io.github.d3tal.luxin.dialogskip.SHOW_OVERLAY"
        const val ACTION_HIDE = "io.github.d3tal.luxin.dialogskip.HIDE_OVERLAY"
        const val ACTION_TOGGLE_ENABLED = "io.github.d3tal.luxin.dialogskip.TOGGLE_ENABLED"

        fun start(context: Context) {
            val i = Intent(context, OverlayService::class.java).setAction(ACTION_SHOW)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefs: ModulePrefs
    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var enabled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = ModulePrefs(this)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()
        startAsForeground(enabled = false)

        scope.launch {
            prefs.settingsFlow.collectLatest { s ->
                enabled = s.enabled
                DialogSkipAccessibilityService.enabled.set(s.enabled)
                updateOverlayAppearance()
                updateNotification()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                removeOverlay()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_ENABLED -> {
                scope.launch {
                    val next = !prefs.get().enabled
                    prefs.setEnabled(next)
                    DialogSkipAccessibilityService.enabled.set(next)
                }
            }
            ACTION_SHOW, null -> {
                if (Settings.canDrawOverlays(this)) {
                    showOverlay()
                } else {
                    Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted")
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        removeOverlay()
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Overlay UI
    // ------------------------------------------------------------------

    private fun showOverlay() {
        if (overlayView != null) return

        val size = (56 * resources.displayMetrics.density).toInt()
        val tv = TextView(this).apply {
            text = if (enabled) "ON" else "OFF"
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setBackgroundColor(if (enabled) 0xFF4CAF50.toInt() else 0xFF616161.toInt())
            setPadding(8, 8, 8, 8)
        }

        val container = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(size, size)
            addView(tv, FrameLayout.LayoutParams(size, size))
            setOnTouchListener(DragTouchListener())
            setOnClickListener {
                // short click → toggle
                scope.launch {
                    val next = !prefs.get().enabled
                    prefs.setEnabled(next)
                    DialogSkipAccessibilityService.enabled.set(next)
                }
            }
            setOnLongClickListener {
                // long click → open settings
                startActivity(
                    Intent(this@OverlayService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            size, size,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels * 0.85f).toInt()
            y = (resources.displayMetrics.heightPixels * 0.25f).toInt()
        }

        overlayView = container
        windowManager.addView(container, params)
        Log.i(TAG, "overlay shown")
    }

    private fun removeOverlay() {
        overlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
            overlayView = null
        }
    }

    private fun updateOverlayAppearance() {
        val container = overlayView as? FrameLayout ?: return
        val tv = container.getChildAt(0) as? TextView ?: return
        tv.text = if (enabled) "ON" else "OFF"
        tv.setBackgroundColor(if (enabled) 0xFF4CAF50.toInt() else 0xFF616161.toInt())
    }

    // ------------------------------------------------------------------
    // Drag
    // ------------------------------------------------------------------

    private inner class DragTouchListener : View.OnTouchListener {
        private var initialX = 0
        private var initialY = 0
        private var initialTouchX = 0f
        private var initialTouchY = 0f
        private var moved = false

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            val p = params ?: return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = p.x
                    initialY = p.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                    p.x = initialX + dx
                    p.y = initialY + dy
                    windowManager.updateViewLayout(overlayView, p)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) v.performClick()
                    return true
                }
            }
            return false
        }
    }

    // ------------------------------------------------------------------
    // Notification
    // ------------------------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_notification_title),
                NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(ch)
        }
    }

    private fun startAsForeground(enabled: Boolean) {
        val notif = buildNotification(enabled)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(enabled))
    }

    private fun buildNotification(enabled: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggle = PendingIntent.getService(
            this, 1,
            Intent(this, OverlayService::class.java).setAction(ACTION_TOGGLE_ENABLED),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(
                if (enabled) getString(R.string.overlay_notification_text_on)
                else getString(R.string.overlay_notification_text_off)
            )
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .addAction(0, if (enabled) "Выкл" else "Вкл", toggle)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
