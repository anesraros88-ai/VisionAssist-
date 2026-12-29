package com.visionassist

import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView

    // ✨ استخدام Activity Result API الجديدة بدل onActivityResult المهجور
    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val i = Intent(this, ScreenService::class.java).apply {
                putExtra("resultCode", result.resultCode)
                putExtra("data", data)
            }
            try {
                startForegroundService(i)
                tvStatus.text = "Capturing..."
            } catch (e: Exception) {
                tvStatus.text = "Error: ${e.message}"
            }
        } else {
            // ✨ معالجة رفض الإذن
            tvStatus.text = "Permission denied"
            Toast.makeText(this, "Screen capture permission required", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)

        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }

        findViewById<Button>(R.id.btnStart).setOnClickListener {
            // ✨ التحقق من إذن Overlay قبل البدء
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Please grant overlay permission first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            captureLauncher.launch(mpm.createScreenCaptureIntent())
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            // ✨ إيقاف نظيف عبر Action بدل stopService
            val stopIntent = Intent(this, ScreenService::class.java).apply {
                action = ScreenService.ACTION_STOP
            }
            startService(stopIntent)
            tvStatus.text = "Stopped"
        }
    }
}
