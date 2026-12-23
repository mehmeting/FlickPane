package com.flickpane.sender

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.nio.ByteBuffer

/**
 * Owns one MediaProjection screen-capture session for the lifetime of the bubble service.
 *
 * A single VirtualDisplay mirrors the default display into an ImageReader. The newest frame is
 * kept open so a tap can read it even when the screen is static. Each capture request carries the
 * moment the bubble was hidden; only a frame produced at or after that moment is accepted, which
 * keeps the bubble out of the screenshot.
 *
 * All ImageReader work runs on one dedicated HandlerThread. Results are delivered on that thread;
 * callers must hop to the main thread before touching UI or service state.
 */
class ScreenCapture(
    context: Context,
    private val resultCode: Int,
    private val resultData: Intent,
    private val mainHandler: Handler,
    private val onProjectionStopped: () -> Unit
) {
    private class PendingCapture(
        val notBeforeNanos: Long,
        val hiddenAtElapsed: Long,
        val callback: (Bitmap?, String?) -> Unit
    )

    private val appContext = context.applicationContext
    private val thread = HandlerThread("flickpane-capture").apply { start() }
    private val handler = Handler(thread.looper)

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var latestImage: Image? = null
    private var latestImageArrivedAt: Long = 0L
    private var frameWidth = 0
    private var frameHeight = 0
    private var pending: PendingCapture? = null
    private var released = false
    private var started = false

    /**
     * Creates the MediaProjection, registers its callback, and starts the single VirtualDisplay.
     * Must be called on the main thread after startForeground() with the mediaProjection type.
     * Returns null on success or a user-facing error message.
     */
    fun start(): String? {
        if (started) return null
        if (released) return appContext.getString(R.string.toast_projection_failed)

        val manager = appContext.getSystemService(MediaProjectionManager::class.java)
            ?: return abandonStart()
        val mp = try {
            manager.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            return abandonStart()
        }

        val size = displaySize()
        val density = appContext.resources.configuration.densityDpi
        val initialReader = try {
            ImageReader.newInstance(size.x, size.y, PixelFormat.RGBA_8888, MAX_IMAGES)
        } catch (e: Exception) {
            try {
                mp.stop()
            } catch (ignored: Exception) {
                // The projection is unusable either way.
            }
            return abandonStart()
        }

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                if (released) return
                released = true
                cleanupAsync()
                onProjectionStopped()
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    handler.post { resizeInternal(width, height) }
                }
            }
        }

        try {
            mp.registerCallback(callback, mainHandler)
        } catch (e: Exception) {
            initialReader.close()
            try {
                mp.stop()
            } catch (ignored: Exception) {
                // The projection is unusable either way.
            }
            return abandonStart()
        }

        val display: VirtualDisplay? = try {
            mp.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                size.x,
                size.y,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                initialReader.surface,
                null,
                handler
            )
        } catch (e: Exception) {
            null
        }
        if (display == null) {
            initialReader.close()
            try {
                mp.unregisterCallback(callback)
            } catch (ignored: Exception) {
                // Best-effort cleanup only.
            }
            try {
                mp.stop()
            } catch (ignored: Exception) {
                // Best-effort cleanup only.
            }
            return abandonStart()
        }

        projection = mp
        projectionCallback = callback
        virtualDisplay = display
        imageReader = initialReader
        frameWidth = size.x
        frameHeight = size.y
        started = true
        initialReader.setOnImageAvailableListener({ reader -> onImageAvailable(reader) }, handler)
        return null
    }

    /** Requests the newest frame produced at or after the bubble was hidden. */
    fun requestCapture(
        notBeforeNanos: Long,
        hiddenAtElapsed: Long,
        callback: (Bitmap?, String?) -> Unit
    ): Boolean {
        if (released || !started) return false
        handler.post {
            if (released || imageReader == null) {
                callback(null, appContext.getString(R.string.toast_projection_missing))
                return@post
            }
            pending?.callback?.invoke(null, appContext.getString(R.string.toast_capture_generic))
            pending = null

            val current = latestImage
            if (current != null && isFresh(current, notBeforeNanos, hiddenAtElapsed)) {
                val bitmap = try {
                    imageToBitmap(current)
                } catch (e: Exception) {
                    null
                }
                if (bitmap != null) {
                    callback(bitmap, null)
                    return@post
                }
            }
            pending = PendingCapture(notBeforeNanos, hiddenAtElapsed, callback)
        }
        return true
    }

    /** Drops a waiting capture request, for example after the service's capture timeout. */
    fun cancelCapture() {
        if (released) return
        handler.post { pending = null }
    }

    /** Recomputes the display size after a configuration or rotation change. */
    fun refreshDisplaySize() {
        if (released || !started) return
        val size = displaySize()
        handler.post { resizeInternal(size.x, size.y) }
    }

    /** Releases every projection resource. Safe to call more than once. */
    fun stop() {
        if (released) return
        released = true
        cleanupAsync()
    }

    private fun abandonStart(): String {
        released = true
        thread.quitSafely()
        return appContext.getString(R.string.toast_projection_failed)
    }

    private fun cleanupAsync() {
        handler.post {
            pending = null
            closeLatestImage()
            val reader = imageReader
            imageReader = null
            try {
                reader?.setOnImageAvailableListener(null, null)
            } catch (ignored: Exception) {
                // Reader may already be closed.
            }
            try {
                reader?.close()
            } catch (ignored: Exception) {
                // Reader may already be closed.
            }
            val display = virtualDisplay
            virtualDisplay = null
            try {
                display?.release()
            } catch (ignored: Exception) {
                // Display may already be released.
            }
            val mp = projection
            val cb = projectionCallback
            projection = null
            projectionCallback = null
            if (mp != null) {
                if (cb != null) {
                    try {
                        mp.unregisterCallback(cb)
                    } catch (ignored: Exception) {
                        // Callback may already be gone.
                    }
                }
                try {
                    mp.stop()
                } catch (ignored: Exception) {
                    // Projection may already be stopped.
                }
            }
            thread.quitSafely()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Frame pump (runs on the capture HandlerThread)
    // ---------------------------------------------------------------------------------------------

    private fun onImageAvailable(reader: ImageReader) {
        if (released || reader !== imageReader) return
        closeLatestImage()
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return

        latestImage = image
        latestImageArrivedAt = SystemClock.elapsedRealtime()

        val waiting = pending ?: return
        if (isFresh(image, waiting.notBeforeNanos, waiting.hiddenAtElapsed)) {
            pending = null
            deliver(waiting, image)
        }
    }

    private fun deliver(waiting: PendingCapture, image: Image) {
        val bitmap = try {
            imageToBitmap(image)
        } catch (e: Exception) {
            null
        }
        if (bitmap == null) {
            waiting.callback(null, appContext.getString(R.string.toast_capture_generic))
        } else {
            waiting.callback(bitmap, null)
        }
    }

    private fun isFresh(image: Image, notBeforeNanos: Long, hiddenAtElapsed: Long): Boolean {
        val timestamp = image.timestamp
        if (timestamp > 0L && notBeforeNanos > 0L) return timestamp >= notBeforeNanos
        return latestImageArrivedAt >= hiddenAtElapsed
    }

    private fun closeLatestImage() {
        val image = latestImage ?: return
        latestImage = null
        latestImageArrivedAt = 0L
        try {
            image.close()
        } catch (ignored: Exception) {
            // Image may already be closed.
        }
    }

    private fun resizeInternal(width: Int, height: Int) {
        if (released) return
        val display = virtualDisplay ?: return
        if (width <= 0 || height <= 0 || (width == frameWidth && height == frameHeight)) return

        val oldReader = imageReader
        val newReader = try {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES)
        } catch (e: Exception) {
            return
        }
        val density = appContext.resources.configuration.densityDpi
        try {
            display.resize(width, height, density)
            display.setSurface(newReader.surface)
        } catch (e: Exception) {
            try {
                newReader.close()
            } catch (ignored: Exception) {
                // Best-effort cleanup only.
            }
            return
        }

        closeLatestImage()
        imageReader = newReader
        frameWidth = width
        frameHeight = height
        newReader.setOnImageAvailableListener({ reader -> onImageAvailable(reader) }, handler)
        try {
            oldReader?.setOnImageAvailableListener(null, null)
        } catch (ignored: Exception) {
            // Old reader may already be closed.
        }
        try {
            oldReader?.close()
        } catch (ignored: Exception) {
            // Old reader may already be closed.
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    private fun displaySize(): Point {
        val windowManager = appContext.getSystemService(WindowManager::class.java)
            ?: return Point(
                appContext.resources.displayMetrics.widthPixels,
                appContext.resources.displayMetrics.heightPixels
            )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Point(metrics.widthPixels, metrics.heightPixels)
        }
    }

    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        val rowBytes = width * pixelStride
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

        if (pixelStride == 4 && rowStride == rowBytes) {
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)
            return bitmap
        }

        val packed = ByteBuffer.allocateDirect(rowBytes * height)
        val row = ByteArray(rowBytes)
        for (y in 0 until height) {
            val offset = y * rowStride
            if (offset >= buffer.limit()) break
            buffer.position(offset)
            val available = minOf(rowBytes, buffer.limit() - offset)
            buffer.get(row, 0, available)
            if (available < rowBytes) {
                java.util.Arrays.fill(row, available, rowBytes, 0.toByte())
            }
            packed.put(row)
        }
        packed.rewind()
        bitmap.copyPixelsFromBuffer(packed)
        return bitmap
    }

    private companion object {
        const val VIRTUAL_DISPLAY_NAME = "FlickPaneCapture"
        const val MAX_IMAGES = 2
    }
}
