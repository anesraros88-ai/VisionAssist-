package com.visionassist

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

class ScreenService : Service() {

    private var projection: MediaProjection? = null
    private var vDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var overlay: OverlayView? = null
    private var lastVibrate = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, buildNotification())
        OpenCVLoader.initDebug()

        val code = intent?.getIntExtra("resultCode", 0) ?: 0
        val data: Intent? = intent?.getParcelableExtra("data")

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(code, data!!)

        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels

        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)

        vDisplay = projection?.createVirtualDisplay(
            "Screen",
            w,
            h,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader?.surface,
            null,
            null
        )

        overlay = OverlayView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(overlay, lp)

        reader?.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = img.planes[0]
                val buffer = plane.buffer
                val bitmap = Bitmap.createBitmap(
                    img.width,
                    img.height,
                    Bitmap.Config.ARGB_8888
                )
                bitmap.copyPixelsFromBuffer(buffer)
                detectRed(bitmap)
            } finally {
                img.close()
            }
        }, null)

        return START_STICKY
    }

    private fun detectRed(bmp: Bitmap) {
        val mat = Mat()
        Utils.bitmapToMat(bmp, mat)

        val hsv = Mat()
        Imgproc.cvtColor(mat, hsv, Imgproc.COLOR_RGB2HSV)

        val m1 = Mat()
        val m2 = Mat()
        val mask = Mat()

        Core.inRange(hsv, Scalar(0.0, 100.0, 70.0), Scalar(10.0, 255.0, 255.0), m1)
        Core.inRange(hsv, Scalar(170.0, 100.0, 70.0), Scalar(180.0, 255.0, 255.0), m2)
        Core.addWeighted(m1, 1.0, m2, 1.0, 0.0, mask)

        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(
            mask,
            contours,
            Mat(),
            Imgproc.RETR_EXTERNAL,
            Imgproc.CHAIN_APPROX_SIMPLE
        )

        val cx = bmp.width / 2
        val cy = bmp.height / 2
        val maxDist = 150.0

        val validContours = contours.filter {
            val area = Imgproc.contourArea(it)
            if (area < 5.0 || area > 800.0) return@filter false
            val r = Imgproc.boundingRect(it)
            val dx = (r.x + r.width / 2) - cx
            val dy = (r.y + r.height / 2) - cy
            Math.sqrt((dx * dx + dy * dy).toDouble()) < maxDist
        }

        val big = validContours.maxByOrNull { Imgproc.contourArea(it) }
        if (big != null) {
            val r = Imgproc.boundingRect(big)
            val pad = 60
            overlay?.setTarget(
                r.x - pad,
                r.y - pad,
                r.width + pad * 2,
                r.height + pad * 2
            )

            val now = System.currentTimeMillis()
            if (now - lastVibrate > 1500) {
                lastVibrate = now
                val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(
                        VibrationEffect.createOneShot(
                            60,
                            VibrationEffect.DEFAULT_AMPLITUDE
                        )
                    )
                }
            }
        } else {
            overlay?.clearTarget()
        }

        mat.release()
        hsv.release()
        m1.release()
        m2.release()
        mask.release()
    }

    private fun buildNotification(): Notification {
        val ch = "VisionAssist"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(
                    ch,
                    "Vision",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        return Notification.Builder(this, ch)
            .setContentTitle("VisionAssist")
            .setContentText("Capturing")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
    }

    override fun onDestroy() {
        vDisplay?.release()
        projection?.stop()
        (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(overlay)
        super.onDestroy()
    }
}

class OverlayView(ctx: Context) : android.view.View(ctx) {

    private var x = 0
    private var y = 0
    private var w = 0
    private var h = 0
    private var hasTarget = false

    private val paint = Paint().apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    fun setTarget(x: Int, y: Int, w: Int, h: Int) {
        this.x = x
        this.y = y
        this.w = w
        this.h = h
        this.hasTarget = true
        postInvalidate()
    }

    fun clearTarget() {
        this.hasTarget = false
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (hasTarget) {
            canvas.drawRect(
                x.toFloat(),
                y.toFloat(),
                (x + w).toFloat(),
                (y + h).toFloat(),
                paint
            )
        }
    }
}
