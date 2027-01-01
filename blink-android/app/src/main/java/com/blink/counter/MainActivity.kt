package com.blink.counter

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("blink", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var url: EditText
    private lateinit var token: EditText
    private lateinit var limit: EditText
    private lateinit var status: TextView

    private val refresh = object : Runnable {
        override fun run() {
            status.text = prefs.getString("status", "Band hai")
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        fun field(label: String, value: String, type: Int) = EditText(this).apply {
            hint = label
            inputType = type
            setText(value)
            box.addView(this)
        }
        url = field("API URL", prefs.getString("url", "https://test.weberfly.in/blink-app/server/public/api.php")!!,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        token = field("API token", prefs.getString("token", "")!!,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        limit = field("Kam se kam blinks per minute", prefs.getInt("limit", 10).toString(), InputType.TYPE_CLASS_NUMBER)

        box.addView(Button(this).apply { text = "Start"; setOnClickListener { start() } })
        box.addView(Button(this).apply {
            text = "Stop"
            setOnClickListener { stopService(Intent(this@MainActivity, BlinkService::class.java)) }
        })
        status = TextView(this).apply { textSize = 20f }
        box.addView(status)
        setContentView(box)
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun start() {
        val wanted = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = wanted.filterNot { granted(it) }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1)
            return
        }
        prefs.edit()
            .putString("url", url.text.toString().trim())
            .putString("token", token.text.toString().trim())
            .putInt("limit", limit.text.toString().toIntOrNull() ?: 10)
            .apply()
        ContextCompat.startForegroundService(this, Intent(this, BlinkService::class.java))
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (granted(Manifest.permission.CAMERA)) {
            if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) start()
        } else {
            status.text = "Camera permission zaroori hai"
        }
    }

    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }
}
