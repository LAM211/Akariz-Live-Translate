package com.akariz.livetranslation

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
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
    
    // Bubble နဲ့ စာသားအကွက် အတွက် View နှစ်ခု
    private lateinit var bubbleView: TextView
    private lateinit var translationBoxView: TextView
    
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var boxParams: WindowManager.LayoutParams

    private var provider = ""
    private var apiKey = ""
    private var modelName = ""
    private var sourceLang = ""
    private var targetLang = ""
    
    // စာသားအကွက် ပေါ်နေသလား ဆိုတာ မှတ်ထားဖို့
    private var isBoxVisible = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("AkarizPrefs", Context.MODE_PRIVATE)
        provider = prefs.getString("provider", "Groq API") ?: "Groq API"
        apiKey = prefs.getString("apiKey", "") ?: ""
        modelName = prefs.getString("model", "") ?: ""
        sourceLang = prefs.getString("sourceLang", "Auto Detect") ?: "Auto Detect"
        targetLang = prefs.getString("targetLang", "Burmese") ?: "Burmese"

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
            // Error ဖြစ်ရင် Bubble မှာ ပြမယ်
            if (::bubbleView.isInitialized) bubbleView.text = "Err"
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

        // 1. Bubble View ဖန်တီးခြင်း (အဝိုင်းလေးနဲ့ 'A' စာလုံး)
        bubbleView = TextView(this).apply {
            text = "A"
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            val drawable = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2962FF")) // အပြာရောင်
                setStroke(4, Color.WHITE)
            }
            background = drawable
            
            // အရွယ်အစား သတ်မှတ်ခြင်း
            val size = (60 * resources.displayMetrics.density).toInt()
            width = size
            height = size
        }

        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, 
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, 
            PixelFormat.TRANSLUCENT
        ).apply { 
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 200
        }

        // 2. Translation Box View ဖန်တီးခြင်း
        translationBoxView = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#CC000000")) 
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(30, 20, 30, 20)
            text = "Akariz: စာသားစောင့်ကြည့်နေသည်..."
            visibility = View.GONE // အစပိုင်းမှာ ဖျောက်ထားမယ်
        }

        boxParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, 
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, 
            PixelFormat.TRANSLUCENT
        ).apply { 
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 350 // Bubble ရဲ့ အောက်နားမှာ စမယ်
        }

        windowManager.addView(bubbleView, bubbleParams)
        windowManager.addView(translationBoxView, boxParams)

        setupBubbleTouch()
        setupTranslationBoxTouch()
    }

    // Bubble ကို ရွှေ့ခြင်းနဲ့ နှိပ်ခြင်း
    private fun setupBubbleTouch() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        bubbleView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bubbleParams.x
                    initialY = bubbleParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    
                    // နည်းနည်းလေး ရွှေ့တာထက် ပိုမှ ရွှေ့တယ်လို့ သတ်မှတ်မယ်
                    if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                        isDragging = true
                        bubbleParams.x = initialX + dx.toInt()
                        bubbleParams.y = initialY + dy.toInt()
                        windowManager.updateViewLayout(bubbleView, bubbleParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    // မရွှေ့ဘဲ နှိပ်ရုံပဲဆိုရင် Box ကို ဖွင့်/ပိတ် လုပ်မယ်
                    if (!isDragging) {
                        toggleTranslationBox()
                    }
                    true
                }
                else -> false
            }
        }
    }

    // Box ကို ရွှေ့ခြင်းနဲ့ အရွယ်အစား ပြောင်းခြင်း
    private fun setupTranslationBoxTouch() {
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val currentSize = translationBoxView.textSize
                val newSize = currentSize * detector.scaleFactor
                if (newSize in 12f..40f) {
                    translationBoxView.textSize = newSize
                }
                return true
            }
        })

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        translationBoxView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = boxParams.x
                    initialY = boxParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!scaleDetector.isInProgress) {
                        boxParams.x = initialX + (event.rawX - initialTouchX).toInt()
                        boxParams.y = initialY + (event.rawY - initialTouchY).toInt()
                        windowManager.updateViewLayout(translationBoxView, boxParams)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun toggleTranslationBox() {
        isBoxVisible = !isBoxVisible
        translationBoxView.visibility = if (isBoxVisible) View.VISIBLE else View.GONE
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
                    // Box ပိတ်ထားရင် API မခေါ်ဘူး (Data သက်သာအောင်)
                    if (isBoxVisible) {
                        callAIAPI(text)
                    }
                }
            }
    }

    private fun callAIAPI(text: String) {
        val client = OkHttpClient()
        val safeText = text.replace("\"", "\\\"").replace("\n", " ")
        
        val prompt = if (sourceLang == "Auto Detect") {
            "Translate this text to $targetLang. ONLY return the translated text."
        } else {
            "Translate this text from $sourceLang to $targetLang. ONLY return the translated text."
        }

        var url = ""
        var jsonPayload = ""
        val requestBuilder: Request.Builder

        if (provider == "Groq API") {
            url = "https://api.groq.com/openai/v1/chat/completions"
            jsonPayload = """
                {
                  "model": "$modelName",
                  "messages": [
                    {"role": "system", "content": "$prompt"},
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
                    "parts":[{"text": "$prompt \n\n $safeText"}]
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
        CoroutineScope(Dispatchers.Main).launch { 
            if (isBoxVisible) {
                translationBoxView.text = text 
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::virtualDisplay.isInitialized) virtualDisplay.release()
        if (::imageReader.isInitialized) imageReader.close()
        if (::mediaProjection.isInitialized) mediaProjection.stop()
        if (::bubbleView.isInitialized) windowManager.removeView(bubbleView)
        if (::translationBoxView.isInitialized) windowManager.removeView(translationBoxView)
    }
}
