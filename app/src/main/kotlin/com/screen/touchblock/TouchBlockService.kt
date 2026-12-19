package com.screen.touchblock

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.service.quicksettings.TileService
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Persistent foreground service that displays a draggable floating button
 * toggling between "🔓 Unlock" and "🔒 Locked". When locked, an invisible
 * full-screen overlay consumes all touch events so apps underneath stay untouched.
 */
class TouchBlockService : Service() {

    companion object {
        const val ACTION_START = "com.screen.touchblock.ACTION_START"
        const val ACTION_STOP = "com.screen.touchblock.ACTION_STOP"
        const val ACTION_TOGGLE_LOCK = "com.screen.touchblock.ACTION_TOGGLE_LOCK"
        const val ACTION_REFRESH_SETTINGS = "com.screen.touchblock.ACTION_REFRESH_SETTINGS"
        const val ACTION_STATE_CHANGED = "com.screen.touchblock.ACTION_STATE_CHANGED"
        const val EXTRA_IS_RUNNING = "is_running"
        const val EXTRA_IS_LOCKED = "is_locked"

        private const val CHANNEL_ID = "touch_block_service_channel"
        private const val NOTIFICATION_ID = 1001
        private const val PREFS_NAME = "TouchBlockPrefs"
        private const val KEY_KEEP_AWAKE = "keep_awake"

        @Volatile
        var isRunning = false
            private set

        @Volatile
        var isLocked = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, TouchBlockService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TouchBlockService::class.java))
        }

        fun refreshSettings(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, TouchBlockService::class.java).setAction(ACTION_REFRESH_SETTINGS)
            context.startService(intent)
        }
    }

    private var windowManager: WindowManager? = null
    private var notificationManager: NotificationManager? = null
    private var buttonView: FrameLayout? = null
    private var blockerView: FrameLayout? = null
    private var lockButton: Button? = null

    private var buttonParams: WindowManager.LayoutParams? = null
    private var blockerParams: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        createNotificationChannel()

        // Always enter foreground immediately so Android 8+ never throws
        // ForegroundServiceDidNotStartInTimeException even if we stop right after.
        startForegroundCompat(buildNotification(locked = false))

        if (!Settings.canDrawOverlays(this)) {
            stopSelfCleanly()
            return
        }

        try {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
            setupBlockerOverlay()
            setupFloatingButton()

            isRunning = true
            isLocked = false
            updateNotification(locked = false)
            notifyStateChanged()
        } catch (e: Exception) {
            stopSelfCleanly()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP -> {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_LOCK -> setLockedState(!isLocked)
            ACTION_REFRESH_SETTINGS -> if (isLocked) applyBlockerState(locked = true)
        }

        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        buttonView?.post { clampButtonPosition() }
    }

    private fun setupBlockerOverlay() {
        val blocker = FrameLayout(this)
        val blockerP = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            baseBlockerFlags(),
            PixelFormat.TRANSLUCENT
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            blockerP.layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
        }
        blocker.setOnTouchListener { _, _ -> true }
        windowManager?.addView(blocker, blockerP)
        blocker.visibility = View.GONE
        blockerView = blocker
        blockerParams = blockerP
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingButton() {
        val container = FrameLayout(this)
        val glassDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 80f
            setColor(Color.parseColor("#99000000"))
            setStroke(3, Color.parseColor("#80FFFFFF"))
        }

        val btn = Button(this).apply {
            text = "🔓 Unlock"
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.WHITE)
            background = glassDrawable
            setPadding(40, 20, 40, 20)
            setOnClickListener { setLockedState(!isLocked) }
        }

        container.addView(btn)
        val btnParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 300
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        btn.setOnTouchListener(object : View.OnTouchListener {
            var initialX = 0
            var initialY = 0
            var initialTouchX = 0f
            var initialTouchY = 0f
            var isMoving = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = btnParams.x
                        initialY = btnParams.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isMoving = false
                        val targetScale = if (isLocked) 0.7f else 0.9f
                        v.animate().scaleX(targetScale).scaleY(targetScale).setDuration(50).start()
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - initialTouchX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            isMoving = true
                            btnParams.x = initialX + dx
                            btnParams.y = initialY + dy
                            clampButtonPosition()
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        val revertScale = if (isLocked) 0.8f else 1.0f
                        if (!isMoving) {
                            v.performClick()
                        } else {
                            v.animate().scaleX(revertScale).scaleY(revertScale).setDuration(50).start()
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        val revertScale = if (isLocked) 0.8f else 1.0f
                        v.animate().scaleX(revertScale).scaleY(revertScale).setDuration(50).start()
                        return true
                    }
                }
                return false
            }
        })

        windowManager?.addView(container, btnParams)
        buttonView = container
        buttonParams = btnParams
        lockButton = btn
        container.post { clampButtonPosition() }
    }

    private fun setLockedState(locked: Boolean) {
        if (!isRunning) return
        isLocked = locked

        lockButton?.apply {
            animate().cancel()
            if (locked) {
                text = "🔒 Locked"
                setTextColor(Color.parseColor("#FF5252"))
                alpha = 0.4f
                scaleX = 0.8f
                scaleY = 0.8f
            } else {
                text = "🔓 Unlock"
                setTextColor(Color.WHITE)
                alpha = 1.0f
                scaleX = 1.0f
                scaleY = 1.0f
            }
        }

        applyBlockerState(locked)
        updateNotification(locked)
        notifyStateChanged()
    }

    private fun applyBlockerState(locked: Boolean) {
        val bp = blockerParams ?: return
        val bv = blockerView ?: return

        val sharedPrefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val keepScreenAwake = sharedPrefs.getBoolean(KEY_KEEP_AWAKE, true)

        var flags = baseBlockerFlags()
        if (locked && keepScreenAwake) {
            flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        }
        bp.flags = flags

        runCatching {
            windowManager?.updateViewLayout(bv, bp)
            bv.visibility = if (locked) View.VISIBLE else View.GONE
        }
    }

    private fun baseBlockerFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_FULLSCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun clampButtonPosition() {
        val wm = windowManager ?: return
        val container = buttonView ?: return
        val params = buttonParams ?: return

        val (screenW, screenH) = getScreenDimensions(wm)
        val viewW = container.width.takeIf { it > 0 } ?: 160
        val viewH = container.height.takeIf { it > 0 } ?: 80

        val maxX = (screenW - viewW).coerceAtLeast(0)
        val maxY = (screenH - viewH).coerceAtLeast(0)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)

        runCatching { wm.updateViewLayout(container, params) }
    }

    private fun getScreenDimensions(wm: WindowManager): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Touch Blocker Controls",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the floating touch blocker active and provides quick Lock/Unlock/Stop controls"
            setShowBadge(false)
        }
        notificationManager?.createNotificationChannel(channel)
    }

    private fun buildNotification(locked: Boolean): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, TouchBlockService::class.java).setAction(ACTION_TOGGLE_LOCK)
        val togglePi = PendingIntent.getService(
            this,
            1,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, TouchBlockService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleLabel = if (locked) "Unlock" else "Lock"
        val toggleAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_lock_lock),
            toggleLabel,
            togglePi
        ).build()

        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "Stop",
            stopPi
        ).build()

        val title = if (locked) "Screen Touch Locked" else "Touch Block Active"
        val body = if (locked) {
            "Touchscreen blocked — tap Unlock to restore"
        } else {
            "Touchscreen unlocked — tap Lock to block touches"
        }

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPi)
            .addAction(toggleAction)
            .addAction(stopAction)
            .build()
    }

    private fun updateNotification(locked: Boolean) {
        notificationManager?.notify(NOTIFICATION_ID, buildNotification(locked))
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notifyStateChanged() {
        val stateIntent = Intent(ACTION_STATE_CHANGED)
            .setPackage(packageName)
            .putExtra(EXTRA_IS_RUNNING, isRunning)
            .putExtra(EXTRA_IS_LOCKED, isLocked)
        sendBroadcast(stateIntent)

        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, TouchBlockTileService::class.java)
            )
        }
    }

    private fun stopSelfCleanly() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        isLocked = false

        lockButton?.animate()?.cancel()
        val wm = windowManager
        buttonView?.let { view -> if (wm != null) runCatching { wm.removeViewImmediate(view) } }
        blockerView?.let { view -> if (wm != null) runCatching { wm.removeViewImmediate(view) } }
        buttonView = null
        blockerView = null
        lockButton = null
        buttonParams = null
        blockerParams = null

        notifyStateChanged()
    }
}
