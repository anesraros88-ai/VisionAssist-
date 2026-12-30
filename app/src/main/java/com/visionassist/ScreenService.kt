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
import android.view.WindowManager
import org.opencv.android.OpenCVLoader
import org.tensorflow.lite.Interpreter
import java.io.File
import java.net.URL

class ScreenService : Service() {

    private var projection: MediaProjection? = null
    private var vDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var overlay: OverlayView? = null
    private var interpreter: Interpreter? = null
    private val modelUrl =
        "https://drive.google.com/uc?export=download&id=1nbVZNIrwCLoBqbMBISZmbWVXUELl0vJh"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, buildNotification())
        OpenCVLoader.initDebug()

        Thread {
            val modelFile = ensureModelDownloaded()
            if (modelFile != null) {
                interpreter = Interpreter(modelFile)
            }
        }.start()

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
                detectEnemy(bitmap)
            } finally {
                img.close()
            }
        }, null)

        return START_STICKY
    }

    private fun ensureModelDownloaded(): File? {
        val outFile = File(filesDir, "weights_int8.tflite")
        if (outFile.exists() && outFile.length() > 0) return outFile

        return try {
            URL(modelUrl).openStream().use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            outFile
        } catch (e: Exception) {
            null
        }
    }

    private fun detectEnemy(bmp: Bitmap) {
        val interp = interpreter ?: return

        val resized = Bitmap.createScaledBitmap(bmp, 640, 640, true)

        val input = Array(1) { Array(640) { Array(640) { FloatArray(3) } } }

        for (y in 0 until 640) {
            for (x in 0 until 640) {
                val pixel = resized.getPixel(x, y)
                input[0][y][x][0] = Color.red(pixel) / 255f
                input[0][y][x][1] = Color.green(pixel) / 255f
                input[0][y][x][2] = Color.blue(pixel) / 255f
            }
        }

        val output = Array(1) { Array(84) { FloatArray(8400) } }
        interp.run(input, output)

        var bestScore = 0f
        var bestBox: FloatArray? = null

        for (i in 0 until 8400) {
            val conf = output[0][4][i]
            if (conf > bestScore) {
                bestScore = conf
                bestBox = floatArrayOf(
                    output[0][0][i],
                    output[0][1][i],
                    output[0][2][i],
                    output[0][3][i]
                )
            }
        }

        if (bestBox != null && bestScore > 0.3f) {
            val x = (bestBox[0] * 640).toInt()
            val y = (bestBox[1] * 640).toInt()
            val w = ((bestBox[2] - bestBox[0]) * 640).toInt()
            val h = ((bestBox[3] - bestBox[1]) * 640).toInt()
            overlay?.setTarget(x, y, w, h)
        } else {
            overlay?.clearTarget()
        }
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
        interpreter?.close()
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
        hasTarget = false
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
