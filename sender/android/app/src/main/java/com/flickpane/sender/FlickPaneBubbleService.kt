package com.flickpane.sender

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.roundToInt
import okhttp3.OkHttpClient

/**
 * Foreground service that owns the draggable, edge-snapping floating bubble and the capture →
 * upload → signal cycle described in docs/01-architecture-contract.md.
 *
 * Cycle rules:
 *  - A tap is accepted only when idle, outside the 800 ms debounce window, and the bubble is visible.
 *  - The bubble is GONE for 180 ms, then one screenshot is requested through the ScreenCapture session.
 *  - The bubble returns as soon as the screenshot callback arrives (or the 3 s timeout fires).
 *  - The busy lock spans the entire cycle, so a second tap can never start a duplicate upload.
 *  - Encoding, Catbox upload, and ntfy signaling all run on one background thread.
 */
class FlickPaneBubbleService : Service() {

    private sealed interface CycleOutcome {
        data class Delivered(val url: String) : CycleOutcome
        data class UploadFailed(val message: String) : CycleOutcome
        data class SignalFailed(val url: String, val detail: String) : CycleOutcome
    }

    private class UploadTooLargeException : Exception()

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val uploadExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "flickpane-upload").apply { isDaemon = true }
    }

    private lateinit var uploadClient: OkHttpClient
    private lateinit var signalClient: OkHttpClient
    private lateinit var catbox: CatboxClient
    private lateinit var signaler: NtfySignaler
    private var screenCapture: ScreenCapture? = null

    private var bubbleView: BubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var dismissHintView: View? = null
    private var inDismissZone: Boolean = false
    private var bubbleSide: String = FlickPaneConfig.BUBBLE_SIDE_RIGHT
    private var bubbleY: Int = -1

    @Volatile
    private var activeRoom: String? = null
    private var busy: Boolean = false
    private var destroyed: Boolean = false
    private var capturePending: Boolean = false
    private var cycleToken: Int = 0
    private var lastAcceptedTapAt: Long = 0L
    private var pendingCaptureTimeout: Runnable? = null

    private val resetBubbleMode = Runnable {
        if (!busy && !destroyed && !inDismissZone) bubbleView?.mode = BubbleView.Mode.IDLE
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        uploadClient = OkHttpClient.Builder()
            .connectTimeout(FlickPaneConfig.UPLOAD_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(FlickPaneConfig.UPLOAD_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(FlickPaneConfig.UPLOAD_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(FlickPaneConfig.UPLOAD_TOTAL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()

        signalClient = OkHttpClient.Builder()
            .connectTimeout(FlickPaneConfig.SIGNAL_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(FlickPaneConfig.SIGNAL_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(FlickPaneConfig.SIGNAL_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(FlickPaneConfig.SIGNAL_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()

        catbox = CatboxClient(uploadClient)
        signaler = NtfySignaler(signalClient)
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == FlickPaneConfig.ACTION_STOP) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        val requestedRoom = intent?.getStringExtra(FlickPaneConfig.EXTRA_ROOM) ?: activeRoom
        if (!FlickPaneConfig.isValidRoom(requestedRoom)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val room = requestedRoom!!

        activeRoom = room
        try {
            startForegroundCompat(room)
        } catch (e: Exception) {
            toast("FlickPane could not start its foreground service.")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            toast(getString(R.string.toast_overlay_missing))
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        if (screenCapture == null) {
            val resultCode = intent?.getIntExtra(
                FlickPaneConfig.EXTRA_PROJECTION_RESULT_CODE,
                Activity.RESULT_CANCELED
            ) ?: Activity.RESULT_CANCELED
            val resultData = intent?.let {
                IntentCompat.getParcelableExtra(it, FlickPaneConfig.EXTRA_PROJECTION_DATA, Intent::class.java)
            }
            if (resultCode != Activity.RESULT_OK || resultData == null) {
                toast(getString(R.string.toast_projection_failed))
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            val capture = ScreenCapture(this, resultCode, resultData, mainHandler) { onProjectionStopped() }
            val error = capture.start()
            if (error != null) {
                toast(error)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            screenCapture = capture
        }

        if (bubbleView == null) {
            attachBubble()
        }
        if (bubbleView != null) {
            isRunning = true
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        repositionBubble()
        screenCapture?.refreshDisplaySize()
    }

    /** Called on the main thread when Android or the user ends the screen capture session. */
    private fun onProjectionStopped() {
        if (destroyed) return
        screenCapture = null
        cycleToken += 1
        busy = false
        capturePending = false
        pendingCaptureTimeout?.let { mainHandler.removeCallbacks(it) }
        pendingCaptureTimeout = null
        toast(getString(R.string.toast_projection_stopped))
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        destroyed = true
        isRunning = false
        inDismissZone = false
        cycleToken += 1
        busy = false
        capturePending = false
        mainHandler.removeCallbacksAndMessages(null)
        hideDismissHint()

        screenCapture?.stop()
        screenCapture = null

        bubbleView?.let { view ->
            try {
                view.animate().cancel()
                windowManager.removeView(view)
            } catch (e: Exception) {
                // The window may already be gone if the process is being torn down.
            }
        }
        bubbleView = null
        bubbleParams = null

        uploadExecutor.shutdownNow()
        shutdownClient(uploadClient)
        shutdownClient(signalClient)
        super.onDestroy()
    }

    private fun shutdownClient(client: OkHttpClient) {
        try {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        } catch (e: Exception) {
            // Best-effort cleanup only.
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Foreground notification
    // ---------------------------------------------------------------------------------------------

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            FlickPaneConfig.NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
            enableVibration(false)
            enableLights(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(room: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val openPending = PendingIntent.getActivity(
            this,
            1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, FlickPaneBubbleService::class.java).setAction(FlickPaneConfig.ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, FlickPaneConfig.NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_flick)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text, room))
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.notification_stop), stopPending)
            .build()
    }

    private fun startForegroundCompat(room: String) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, FlickPaneConfig.NOTIFICATION_ID, buildNotification(room), type)
    }

    private fun stopForegroundCompat() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            // Service may already be detached.
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Bubble window
    // ---------------------------------------------------------------------------------------------

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun screenSize(): Point {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Point(metrics.widthPixels, metrics.heightPixels)
        }
    }

    private fun attachBubble() {
        val prefs = getSharedPreferences(FlickPaneConfig.PREFS_NAME, Context.MODE_PRIVATE)
        bubbleSide = prefs.getString(FlickPaneConfig.KEY_BUBBLE_SIDE, FlickPaneConfig.BUBBLE_SIDE_RIGHT)
            ?: FlickPaneConfig.BUBBLE_SIDE_RIGHT
        val storedY = prefs.getInt(FlickPaneConfig.KEY_BUBBLE_Y, -1)
        val size = dp(FlickPaneConfig.BUBBLE_SIZE_DP)
        val screen = screenSize()
        bubbleY = if (storedY >= 0) storedY else (screen.y * 0.28f).roundToInt()

        val view = BubbleView(this).apply {
            contentDescription = getString(R.string.bubble_content_description)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            mode = BubbleView.Mode.IDLE
            setOnTouchListener(BubbleTouchListener())
        }

        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (bubbleSide == FlickPaneConfig.BUBBLE_SIDE_LEFT) 0 else (screen.x - size).coerceAtLeast(0)
            y = bubbleY.coerceIn(0, (screen.y - size).coerceAtLeast(0))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            windowManager.addView(view, params)
            bubbleView = view
            bubbleParams = params
        } catch (e: Exception) {
            bubbleView = null
            bubbleParams = null
            toast(getString(R.string.toast_overlay_missing))
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun repositionBubble() {
        val view = bubbleView ?: return
        val params = bubbleParams ?: return
        if (inDismissZone) setDismissVisual(false)
        val size = dp(FlickPaneConfig.BUBBLE_SIZE_DP)
        val screen = screenSize()
        params.x = if (bubbleSide == FlickPaneConfig.BUBBLE_SIDE_LEFT) 0 else (screen.x - size).coerceAtLeast(0)
        params.y = params.y.coerceIn(0, (screen.y - size).coerceAtLeast(0))
        safeUpdateLayout(view, params)
        saveBubblePreferences()
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        if (destroyed) return
        try {
            if (view.isAttachedToWindow) windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            // The window can disappear between a touch event and this call; nothing to recover.
        }
    }

    private fun saveBubblePreferences() {
        val params = bubbleParams ?: return
        getSharedPreferences(FlickPaneConfig.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(FlickPaneConfig.KEY_BUBBLE_SIDE, bubbleSide)
            .putInt(FlickPaneConfig.KEY_BUBBLE_Y, params.y)
            .apply()
    }

    private fun snapToNearestEdge() {
        val view = bubbleView ?: return
        val params = bubbleParams ?: return
        val size = dp(FlickPaneConfig.BUBBLE_SIZE_DP)
        val screen = screenSize()
        val targetX = if (params.x + size / 2f < screen.x / 2f) 0 else (screen.x - size).coerceAtLeast(0)
        bubbleSide = if (targetX == 0) FlickPaneConfig.BUBBLE_SIDE_LEFT else FlickPaneConfig.BUBBLE_SIDE_RIGHT

        val animator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                params.x = animation.animatedValue as Int
                safeUpdateLayout(view, params)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    saveBubblePreferences()
                }
            })
        }
        animator.start()
    }

    private fun isInDismissZone(params: WindowManager.LayoutParams, size: Int, screen: Point): Boolean {
        val centerY = params.y + size / 2f
        return centerY >= screen.y - dp(FlickPaneConfig.BUBBLE_DISMISS_ZONE_DP)
    }

    private fun setDismissVisual(active: Boolean) {
        if (inDismissZone == active) return
        inDismissZone = active
        if (!busy && !destroyed) {
            bubbleView?.mode = if (active) BubbleView.Mode.DISMISS else BubbleView.Mode.IDLE
        }
        if (active) {
            showDismissHint()
            vibrate(14L)
        } else {
            hideDismissHint()
        }
    }

    private fun showDismissHint() {
        if (dismissHintView != null || destroyed) return
        val hint = TextView(this).apply {
            text = getString(R.string.bubble_dismiss_hint)
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            val padH = dp(18)
            val padV = dp(10)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.rgb(0xB3, 0x26, 0x1E))
                setStroke(dp(2), Color.rgb(0x13, 0x22, 0x2B))
            }
            elevation = dp(4).toFloat()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(56)
        }
        try {
            windowManager.addView(hint, params)
            dismissHintView = hint
        } catch (e: Exception) {
            dismissHintView = null
        }
    }

    private fun hideDismissHint() {
        val hint = dismissHintView ?: return
        dismissHintView = null
        try {
            windowManager.removeView(hint)
        } catch (e: Exception) {
            // The hint may already be detached during teardown.
        }
    }

    /** Stops capture, foreground notice, and bubble when the bubble is dropped in the bottom zone. */
    private fun dismissBubbleFromDrop() {
        hideDismissHint()
        inDismissZone = false
        cycleToken += 1
        busy = false
        capturePending = false
        pendingCaptureTimeout?.let { mainHandler.removeCallbacks(it) }
        pendingCaptureTimeout = null
        mainHandler.removeCallbacks(resetBubbleMode)
        bubbleView?.let { view ->
            view.animate().cancel()
            view.visibility = View.GONE
        }
        toast(getString(R.string.toast_bubble_removed))
        vibrate(28L)
        stopForegroundCompat()
        stopSelf()
    }

    private inner class BubbleTouchListener : View.OnTouchListener {
        private val touchSlop = ViewConfiguration.get(this@FlickPaneBubbleService).scaledTouchSlop
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var tracking = false
        private var moved = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val params = bubbleParams ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    tracking = true
                    moved = false
                    view.animate().cancel()
                    view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80L).start()
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!tracking) return false
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        moved = true
                    }
                    if (moved) {
                        val size = dp(FlickPaneConfig.BUBBLE_SIZE_DP)
                        val screen = screenSize()
                        params.x = (startX + dx).roundToInt().coerceIn(0, (screen.x - size).coerceAtLeast(0))
                        params.y = (startY + dy).roundToInt().coerceIn(0, (screen.y - size).coerceAtLeast(0))
                        safeUpdateLayout(view, params)
                        setDismissVisual(isInDismissZone(params, size, screen))
                    }
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    if (!tracking) return false
                    tracking = false
                    view.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                    if (moved) {
                        val size = dp(FlickPaneConfig.BUBBLE_SIZE_DP)
                        val screen = screenSize()
                        if (isInDismissZone(params, size, screen)) {
                            dismissBubbleFromDrop()
                            return true
                        }
                        setDismissVisual(false)
                        snapToNearestEdge()
                    } else {
                        view.performClick()
                        onBubbleTapped()
                    }
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (!tracking) return false
                    tracking = false
                    view.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                    setDismissVisual(false)
                    if (moved) snapToNearestEdge()
                    return true
                }
            }
            return false
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Capture sequence
    // ---------------------------------------------------------------------------------------------

    private fun onBubbleTapped() {
        if (busy || destroyed) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastAcceptedTapAt < FlickPaneConfig.TAP_DEBOUNCE_MS) return
        if (bubbleView?.visibility != View.VISIBLE) return
        if (!FlickPaneConfig.isValidRoom(activeRoom)) {
            toast(getString(R.string.toast_no_room))
            return
        }

        lastAcceptedTapAt = now
        busy = true
        cycleToken += 1
        val token = cycleToken
        val view = bubbleView ?: run {
            busy = false
            return
        }

        mainHandler.removeCallbacks(resetBubbleMode)
        view.mode = BubbleView.Mode.BUSY
        vibrate(18L)

        // Hide completely: GONE removes the overlay from the composited frame.
        val hiddenAtNanos = System.nanoTime()
        val hiddenAtElapsed = SystemClock.elapsedRealtime()
        view.visibility = View.GONE

        mainHandler.postDelayed({
            if (token != cycleToken || destroyed || !busy) return@postDelayed

            val capture = screenCapture
            if (capture == null) {
                restoreBubble()
                failCycle(token, getString(R.string.toast_projection_missing))
                return@postDelayed
            }
            val started = capture.requestCapture(hiddenAtNanos, hiddenAtElapsed) { bitmap, error ->
                mainHandler.post { onScreenshotResult(token, bitmap, error) }
            }
            if (!started) {
                restoreBubble()
                failCycle(token, getString(R.string.toast_projection_missing))
                return@postDelayed
            }

            capturePending = true
            val timeout = Runnable { onCaptureTimeout(token) }
            pendingCaptureTimeout = timeout
            mainHandler.postDelayed(timeout, FlickPaneConfig.CAPTURE_TIMEOUT_MS)
        }, FlickPaneConfig.HIDE_SETTLE_MS)
    }

    private fun restoreBubble() {
        pendingCaptureTimeout?.let { mainHandler.removeCallbacks(it) }
        pendingCaptureTimeout = null
        capturePending = false
        if (!destroyed) bubbleView?.visibility = View.VISIBLE
    }

    private fun onScreenshotResult(token: Int, bitmap: Bitmap?, error: String?) {
        if (token != cycleToken || destroyed) {
            bitmap?.recycle()
            return
        }
        if (!capturePending) {
            // A late callback after the 3 s timeout: restoreBubble already ran.
            bitmap?.recycle()
            return
        }
        if (bitmap == null) {
            restoreBubble()
            failCycle(token, error ?: getString(R.string.toast_capture_generic))
            return
        }

        restoreBubble()
        startUpload(token, bitmap)
    }

    private fun onCaptureTimeout(token: Int) {
        if (token != cycleToken || !capturePending || destroyed) return
        capturePending = false
        screenCapture?.cancelCapture()
        restoreBubble()
        failCycle(token, getString(R.string.toast_capture_timeout))
    }

    // ---------------------------------------------------------------------------------------------
    // Encode, upload, signal
    // ---------------------------------------------------------------------------------------------

    private fun startUpload(token: Int, bitmap: Bitmap) {
        val room = activeRoom
        if (!FlickPaneConfig.isValidRoom(room)) {
            bitmap.recycle()
            failCycle(token, getString(R.string.toast_no_room))
            return
        }

        uploadExecutor.execute {
            val outcome: CycleOutcome = try {
                val jpeg = encodeJpeg(bitmap)
                val fileName = FlickPaneConfig.uploadFileName(System.currentTimeMillis())
                when (val upload = catbox.upload(jpeg, fileName)) {
                    is CatboxClient.UploadResult.Success -> {
                        // If the user rotated rooms during a slow upload, deliver to the newest room.
                        val targetRoom = activeRoom?.takeIf { FlickPaneConfig.isValidRoom(it) } ?: room!!
                        when (val signal = signaler.signal(targetRoom, upload.url)) {
                            is NtfySignaler.SignalResult.Success -> CycleOutcome.Delivered(upload.url)
                            is NtfySignaler.SignalResult.Failure ->
                                CycleOutcome.SignalFailed(upload.url, signal.message)
                        }
                    }
                    is CatboxClient.UploadResult.Failure -> CycleOutcome.UploadFailed(upload.message)
                }
            } catch (e: UploadTooLargeException) {
                CycleOutcome.UploadFailed(
                    "Screenshot is larger than 15 MiB after JPEG encoding. Lower the screen resolution and try again."
                )
            } catch (e: OutOfMemoryError) {
                CycleOutcome.UploadFailed("The screenshot was too large to encode. Lower the screen resolution and try again.")
            } catch (e: IOException) {
                CycleOutcome.UploadFailed("The screenshot could not be encoded. Tap the bubble to try again.")
            } catch (e: Exception) {
                CycleOutcome.UploadFailed("The screenshot could not be prepared for upload. Tap the bubble to try again.")
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }

            mainHandler.post {
                if (token == cycleToken && !destroyed) deliverOutcome(token, outcome)
            }
        }
    }

    private fun encodeJpeg(bitmap: Bitmap): ByteArray {
        val stream = ByteArrayOutputStream()
        val compressed = bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
        if (!compressed) throw IOException("Bitmap.compress returned false")
        val bytes = stream.toByteArray()
        if (bytes.isEmpty()) throw IOException("JPEG encoder produced no bytes")
        if (bytes.size > FlickPaneConfig.MAX_UPLOAD_BYTES) throw UploadTooLargeException()
        return bytes
    }

    private fun deliverOutcome(token: Int, outcome: CycleOutcome) {
        if (token != cycleToken || destroyed) return
        when (outcome) {
            is CycleOutcome.Delivered -> succeedCycle(token)
            is CycleOutcome.UploadFailed -> failCycle(token, outcome.message)
            is CycleOutcome.SignalFailed -> {
                // The upload succeeded, so the user must not lose the link.
                copyLinkToClipboard(outcome.url)
                failCycle(token, getString(R.string.toast_uploaded_clipboard))
            }
        }
    }

    private fun succeedCycle(token: Int) {
        if (token != cycleToken || destroyed) return
        busy = false
        toast(getString(R.string.toast_sent))
        vibrate(24L)
        showBubbleResult(BubbleView.Mode.SUCCESS)
    }

    private fun failCycle(token: Int, message: String) {
        if (token != cycleToken || destroyed) return
        busy = false
        toast(message)
        vibrate(40L)
        showBubbleResult(BubbleView.Mode.ERROR)
    }

    private fun showBubbleResult(mode: BubbleView.Mode) {
        val view = bubbleView ?: return
        view.visibility = View.VISIBLE
        view.mode = mode
        mainHandler.removeCallbacks(resetBubbleMode)
        mainHandler.postDelayed(resetBubbleMode, FlickPaneConfig.BUBBLE_MODE_RESET_MS)
    }

    private fun copyLinkToClipboard(url: String) {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("FlickPane link", url))
        } catch (e: Exception) {
            // Clipboard writes can be blocked by device policy. The upload failure toast still explains the state.
        }
    }

    private fun vibrate(durationMs: Long) {
        try {
            val vibrator = getSystemService(Vibrator::class.java) ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(android.os.VibrationEffect.createOneShot(durationMs, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
            // Haptics are optional; never let them interrupt a capture.
        }
    }

    private fun toast(message: String) {
        if (destroyed) return
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set

        private const val JPEG_QUALITY = 90
    }
}
