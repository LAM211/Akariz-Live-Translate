package com.akariz.livetranslation

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

class ScreenTranslatorService : Service() {
    private lateinit var mediaProjection: MediaProjection
    private lateinit var virtualDisplay: VirtualDisplay
    private lateinit var imageReader: ImageReader
    private lateinit var windowManager: WindowManager
    private lateinit var overlayTextView: TextView

    private var provider = ""
    private var apiKey = ""
    private var modelName = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("AkarizPrefs", Context.MODE_PRIVATE)
        provider = prefs.getString("provider", "Groq API") ?: "Groq API"
        apiKey = prefs.getString("apiKey", "") ?: ""
        modelName = prefs.getString("model", "") ?: ""

        try {
            startForegroundNotification()
            setupOverlay()
            
            val resultCode = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
            val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent?.getParcelableExtra("data", Intent::class.java)
            } else { @Suppress("DEPRECATION") intent?.getParcelableExtra("data") }

            if (data != null) { 
                startScreenCapture(resultCode, data) 
            }
        } catch (e: Exception) {
            updateOverlay("Crash Error: ${e.message}")
        }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "translator_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Akariz Translator", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Akariz Live Translate Active")
            .setSmallIcon(android.R.drawable.ic_menu_camera).build()
            
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }
    }

    private fun setupOverlay() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        overlayTextView = TextView(this).apply {
            setBackgroundColor(0xDD000000.toInt())
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(40, 30, 40, 30)
            text = "Akariz: စာသားစောင့်ကြည့်နေသည်..."
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = 200 }
        
        windowManager.addView(overlayTextView, params)
    }

    private fun startScreenCapture(resultCode: Int, data: Intent) {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = projectionManager.getMediaProjection(resultCode, data) ?: return
        
        mediaProjection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                super.onStop()
                if (::virtualDisplay.isInitialized) virtualDisplay.release()
                if (::imageReader.isInitialized) imageReader.close()
            }
        }, null)

        val metrics = resources.displayMetrics
        imageReader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection.createVirtualDisplay("Akariz", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, null)

        CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                delay(2500)
                val image = imageReader.acquireLatestImage()
                if (image != null) {
                    val planes = image.planes
                    val buffer = planes[0].buffer
                    val pixelStride = planes[0].pixelStride
                    val rowStride = planes[0].rowStride
                    val rowPadding = rowStride - pixelStride * metrics.widthPixels
                    val bitmap = Bitmap.createBitmap(metrics.widthPixels + rowPadding / pixelStride, metrics.heightPixels, Bitmap.Config.ARGB_8888)
                    bitmap.copyPixelsFromBuffer(buffer)
                    image.close()
                    processImage(bitmap)
                }
            }
        }
    }

    private fun processImage(bitmap: Bitmap) {
        val image = InputImage.fromBitmap(bitmap, 0)
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image)
            .addOnSuccessListener { visionText ->
                val text = visionText.text.trim()
                if (text.isNotBlank() && text.length > 3) {
                    callAIAPI(text)
                }
            }
    }

    private fun callAIAPI(text: String) {
        val client = OkHttpClient()
        val safeText = text.replace("\"", "\\\"").replace("\n", " ")
        
        var url = ""
        var jsonPayload = ""
        val requestBuilder: Request.Builder

        if (provider == "Groq API") {
            url = "https://api.groq.com/openai/v1/chat/completions"
            jsonPayload = """
                {
                  "model": "$modelName",
                  "messages": [
                    {"role": "system", "content": "Translate this to Burmese. ONLY return the translated text."},
                    {"role": "user", "content": "$safeText"}
                  ]
                }
            """.trimIndent()
            requestBuilder = Request.Builder().url(url).addHeader("Authorization", "Bearer $apiKey")
        } else {
            url = "https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent?key=$apiKey"
            jsonPayload = """
                {
                  "contents": [{
                    "parts":[{"text": "Translate this to Burmese. ONLY return the translated text: $safeText"}]
                  }]
                }
            """.trimIndent()
            requestBuilder = Request.Builder().url(url)
        }

        val request = requestBuilder
            .addHeader("Content-Type", "application/json")
            .post(jsonPayload.toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { 
                updateOverlay("Network Error") 
            }
            override fun onResponse(call: Call, response: Response) {
                response.body?.string()?.let { resBody ->
                    try {
                        val json = JSONObject(resBody)
                        var translated = ""
                        
                        if (provider == "Groq API") {
                            translated = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                        } else {
                            translated = json.getJSONArray("candidates").getJSONObject(0)
                                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
                        }
                        updateOverlay(translated)
                    } catch (e: Exception) { 
                        updateOverlay("API Response Error") 
                    }
                }
            }
        })
    }

    private fun updateOverlay(text: String) {
        CoroutineScope(Dispatchers.Main).launch { overlayTextView.text = text }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::virtualDisplay.isInitialized) virtualDisplay.release()
        if (::imageReader.isInitialized) imageReader.close()
        if (::mediaProjection.isInitialized) mediaProjection.stop()
        if (::overlayTextView.isInitialized) windowManager.removeView(overlayTextView)
    }
}
