package com.blink.counter

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt

class BlinkService : LifecycleService() {
    private val prefs by lazy { getSharedPreferences("blink", MODE_PRIVATE) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    // camera thread par hi blink ka saara hisaab hota hai; network alag thread par.
    private val camera = Executors.newSingleThreadScheduledExecutor()
    private val network = Executors.newSingleThreadExecutor()

    private var provider: ProcessCameraProvider? = null
    private var landmarker: FaceLandmarker? = null
    private var started = false
    private var destroyed = false

    private var blinks = 0
    private var faceMs = 0L
    private var lastFrame = 0L
    private var closedSince = 0L
    private var lastAlert = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (started) return START_NOT_STICKY
        started = true

        notifications.createNotificationChannel(
            NotificationChannel("status", "Chal raha hai", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(
            NotificationChannel("alert", "Blink alert", NotificationManager.IMPORTANCE_HIGH))
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
        ServiceCompat.startForeground(this, 1, notification("status", "Blink count chal raha hai"), type)
        show("Shuru ho raha hai...")

        camera.execute {
            try {
                landmarker = FaceLandmarker.createFromOptions(this,
                    FaceLandmarker.FaceLandmarkerOptions.builder()
                        .setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").build())
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumFaces(1)
                        .setOutputFaceBlendshapes(true)
                        .build())
                ContextCompat.getMainExecutor(this).execute { openCamera() }
            } catch (e: Exception) {
                Log.e("Blink", "model", e)
                show("Model load nahi hua: ${e.message}")
            }
        }
        camera.scheduleAtFixedRate({ endMinute() }, 60, 60, TimeUnit.SECONDS)
        return START_NOT_STICKY
    }

    private fun openCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (destroyed) return@addListener
            try {
                val analysis = ImageAnalysis.Builder()
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(camera) { analyze(it) }
                provider = future.get().also {
                    it.unbindAll()
                    it.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                }
                show("Chal raha hai")
            } catch (e: Exception) {
                Log.e("Blink", "camera", e)
                show("Camera error: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(proxy: ImageProxy) {
        try {
            val model = landmarker ?: return
            val raw = proxy.toBitmap()
            val rotate = Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }
            val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, rotate, true)

            val now = SystemClock.uptimeMillis()
            if (now <= lastFrame) return
            val gap = if (lastFrame == 0L) 0L else min(now - lastFrame, 500L)
            lastFrame = now

            val result = model.detectForVideo(BitmapImageBuilder(upright).build(), now)
            val shapes = result.faceBlendshapes().orElse(null)?.firstOrNull()
            if (shapes == null) {
                closedSince = 0
                return
            }
            faceMs += gap
            fun score(name: String) = shapes.firstOrNull { it.categoryName() == name }?.score() ?: 0f
            val closed = (score("eyeBlinkLeft") + score("eyeBlinkRight")) / 2

            // Aankh band hui aur 1 second ke andar khuli to ek blink.
            if (closedSince == 0L) {
                if (closed >= 0.5f) closedSince = now
            } else if (closed <= 0.3f) {
                if (now - closedSince <= 1000) show("Is minute ke blinks: ${++blinks}")
                closedSince = 0
            }
        } catch (e: Exception) {
            Log.e("Blink", "frame", e)
        } finally {
            proxy.close()
        }
    }

    private fun endMinute() {
        val count = blinks
        val seconds = min(60, (faceMs / 1000.0).roundToInt())
        blinks = 0
        faceMs = 0

        var row: JSONObject? = null
        if (seconds > 0) {
            val at = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            row = JSONObject().put("device", "android").put("recorded_at", at)
                .put("blink_count", count).put("face_seconds", seconds)

            val perMinute = (count * 60.0 / seconds).roundToInt()
            val now = SystemClock.elapsedRealtime()
            if (seconds >= 45 && perMinute < prefs.getInt("limit", 10) && (lastAlert == 0L || now - lastAlert >= 300_000)) {
                lastAlert = now
                notifications.notify(2, notification("alert", "Palkein jhapkayein: $perMinute blinks per minute"))
            }
        }
        network.execute { upload(row) }
    }

    // Internet na ho to data phone mein rehta hai aur baad mein jata hai.
    private fun upload(row: JSONObject?) {
        val queue = JSONArray(prefs.getString("queue", "[]"))
        if (row != null) queue.put(row)
        while (queue.length() > 5000) queue.remove(0)
        prefs.edit().putString("queue", queue.toString()).apply()

        try {
            while (queue.length() > 0) {
                val http = URL(prefs.getString("url", "")).openConnection() as HttpURLConnection
                try {
                    http.requestMethod = "POST"
                    http.connectTimeout = 10_000
                    http.readTimeout = 10_000
                    http.doOutput = true
                    http.setRequestProperty("Content-Type", "application/json")
                    http.setRequestProperty("X-Api-Token", prefs.getString("token", ""))
                    http.outputStream.use { it.write(queue.getJSONObject(0).toString().toByteArray()) }
                    val code = http.responseCode
                    if (code != 200 && code != 422) {
                        show("Save nahi hua: API error $code")
                        return
                    }
                } finally {
                    http.disconnect()
                }
                queue.remove(0)
                prefs.edit().putString("queue", queue.toString()).apply()
            }
        } catch (e: Exception) {
            Log.e("Blink", "upload", e)
            show("Server tak nahi pahunche, baad mein bhejenge")
        }
    }

    private fun show(text: String) = prefs.edit().putString("status", text).apply()

    private fun notification(channel: String, text: String): Notification =
        Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Blink Counter")
            .setContentText(text)
            .setContentIntent(PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()

    override fun onDestroy() {
        destroyed = true
        provider?.unbindAll()
        camera.execute { landmarker?.close(); landmarker = null }
        camera.shutdown()
        network.shutdown()
        show("Band hai")
        super.onDestroy()
    }
}
