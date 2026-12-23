package com.maya.optical

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * Streams lightweight 360px JPEG screen frames (Reels, YouTube, apps) to Maya's Gemini Live vision.
 * Automatically pauses whenever a banking, UPI, or password app is in the foreground.
 */
class MayaScreenVision(
    private val ctx: Context,
    private val onFrameBase64: (String) -> Unit
) {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val handler = Handler(Looper.getMainLooper())
    private var running = false

    fun start(resultCode: Int, data: Intent) {
        stop()
        val mgr = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mgr.getMediaProjection(resultCode, data) ?: return
        val dm = ctx.resources.displayMetrics
        val w = 360
        val h = ((dm.heightPixels.toFloat() / dm.widthPixels.coerceAtLeast(1)) * w).toInt().coerceIn(480, 800)
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection?.createVirtualDisplay(
            "MayaVision",
            w,
            h,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader?.surface,
            null,
            handler
        )
        running = true
        scheduleNext()
    }

    private fun scheduleNext() {
        if (!running) return
        handler.postDelayed({
            captureOnce()
            scheduleNext()
        }, 1400L)
    }

    private fun captureOnce() {
        if (!running || MayaAccessibilityService.blockedActive) return
        val img = reader?.acquireLatestImage() ?: return
        try {
            val plane = img.planes[0]
            val buf = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * img.width
            val bmp = Bitmap.createBitmap(
                img.width + rowPadding / pixelStride,
                img.height,
                Bitmap.Config.ARGB_8888
            )
            bmp.copyPixelsFromBuffer(buf)
            val cropped = Bitmap.createBitmap(bmp, 0, 0, img.width, img.height)
            bmp.recycle()
            val out = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 58, out)
            cropped.recycle()
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            onFrameBase64(b64)
        } catch (_: Throwable) {
        } finally {
            img.close()
        }
    }

    fun stop() {
        running = false
        handler.removeCallbacksAndMessages(null)
        try { virtualDisplay?.release() } catch (_: Throwable) {}
        try { reader?.close() } catch (_: Throwable) {}
        try { projection?.stop() } catch (_: Throwable) {}
        virtualDisplay = null
        reader = null
        projection = null
    }
}
