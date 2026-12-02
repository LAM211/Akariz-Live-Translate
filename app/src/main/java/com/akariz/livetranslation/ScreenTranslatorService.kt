package com.akariz.livetranslation

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class ScreenTranslatorService : Service() {
    private lateinit var mediaProjection: MediaProjection
    private lateinit var virtualDisplay: VirtualDisplay
    private lateinit var imageReader: ImageReader
    private lateinit var windowManager: WindowManager
    
    private lateinit var bubbleView: TextView
    private lateinit var translationBoxView: TextView
    private lateinit var menuView: LinearLayout
    private lateinit var cropBoxView: View
    
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var boxParams: WindowManager.LayoutParams
    private lateinit var menuParams: WindowManager.LayoutParams
    private lateinit var cropParams: WindowManager.LayoutParams

    private var provider = ""
    private var apiKey = ""
    private var modelName = ""
    private var sourceLang = ""
    private var targetLang = ""
    private var bubbleSize = 60
    private var translationMode = ""
    
    private var isBoxVisible = false
    private var isMenuVisible = false
    private var isCropMode = false
    private var cropRect: Rect? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var audioRecord: AudioRecord? = null
    private var isRecordingAudio = false

    private val sourceLanguages = arrayOf("Auto Detect", "English", "Japanese", "Korean", "Chinese", "Thai")
    private val targetLanguages = arrayOf("Burmese", "English", "Thai", "Japanese", "Korean", "Chinese")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        loadSettings()
        try {
            startForegroundNotification()
            setupOverlay()
            
            when {
                translationMode.contains("Mic") -> setupSpeechRecognizer()
                translationMode.contains("Video Audio") -> {
                    val resultCode = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
                    val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent?.getParcelableExtra("data", Intent::class.java)
                    } else { @Suppress("DEPRECATION") intent?.getParcelableExtra("data") }
                    
                    if (data != null) {
                        setupMediaProjection(resultCode, data)
                        startAudioCapture()
                    }
                }
                else -> { // Screen OCR
                    val resultCode = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
                    val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent?.getParcelableExtra("data", Intent::class.java)
                    } else { @Suppress("DEPRECATION") intent?.getParcelableExtra("data") }
                    
                    if (data != null) {
                        setupMediaProjection(resultCode, data)
                        startScreenCapture()
                    }
                }
            }
        } catch (e: Exception) {
            if (::bubbleView.isInitialized) bubbleView.text = "Err"
        }
        return START_STICKY
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences("AkarizPrefs", Context.MODE_PRIVATE)
        provider = prefs.getString("provider", "Groq API") ?: "Groq API"
        apiKey = prefs.getString("apiKey", "") ?: ""
        modelName = prefs.getString("model", "") ?: ""
        sourceLang = prefs.getString("sourceLang", "Auto Detect") ?: "Auto Detect"
        targetLang = prefs.getString("targetLang", "Burmese") ?: "Burmese"
        bubbleSize = prefs.getInt("bubbleSize", 60)
        translationMode = prefs.getString("translationMode", "Screen Translation (OCR)") ?: "Screen Translation (OCR)"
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
            // Foreground Service Type ကို သတ်မှတ်ပေးရပါမယ်
            val type = if (translationMode.contains("Mic")) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            startForeground(1, notification, type)
        } else {
            startForeground(1, notification)
        }
    }

    private fun setupOverlay() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val sizeInPx = (bubbleSize * resources.displayMetrics.density).toInt()

        bubbleView = TextView(this).apply {
            text = if (translationMode.contains("Mic")) "🎤" else if (translationMode.contains("Video")) "🔊" else "A"
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            val drawable = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (translationMode.contains("Video")) Color.parseColor("#388E3C") else if (translationMode.contains("Mic")) Color.parseColor("#D32F2F") else Color.parseColor("#2962FF"))
                setStroke(4, Color.WHITE)
            }
            background = drawable
            width = sizeInPx
            height = sizeInPx
        }

        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 100; y = 200 }

        translationBoxView = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#CC000000")) 
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(30, 20, 30, 20)
            text = "Akariz: စောင့်ကြည့်နေသည်..."
            visibility = View.GONE
        }

        boxParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 100; y = 350 }

        cropBoxView = View(this).apply {
            val drawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.TRANSPARENT)
                setStroke(4, Color.RED)
            }
            background = drawable
            visibility = View.GONE
            width = 400
            height = 200
        }
        
        cropParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }

        menuView = createMenu()
        menuParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER; }

        windowManager.addView(bubbleView, bubbleParams)
        windowManager.addView(translationBoxView, boxParams)
        windowManager.addView(menuView, menuParams)
        windowManager.addView(cropBoxView, cropParams)
        
        menuView.visibility = View.GONE
        setupTouchListeners()
    }

    private fun createMenu(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE222222"))
            setPadding(40, 40, 40, 40)
            
            addView(TextView(this@ScreenTranslatorService).apply { text = "Settings"; setTextColor(Color.WHITE); textSize = 18f; setPadding(0, 0, 0, 20) })

            addView(TextView(this@ScreenTranslatorService).apply { text = "Source:"; setTextColor(Color.LTGRAY) })
            val spSource = Spinner(this@ScreenTranslatorService).apply {
                adapter = ArrayAdapter(this@ScreenTranslatorService, android.R.layout.simple_spinner_dropdown_item, sourceLanguages)
                setSelection(sourceLanguages.indexOf(sourceLang).coerceAtLeast(0))
            }
            addView(spSource)

            addView(TextView(this@ScreenTranslatorService).apply { text = "Target:"; setTextColor(Color.LTGRAY); setPadding(0, 20, 0, 0) })
            val spTarget = Spinner(this@ScreenTranslatorService).apply {
                adapter = ArrayAdapter(this@ScreenTranslatorService, android.R.layout.simple_spinner_dropdown_item, targetLanguages)
                setSelection(targetLanguages.indexOf(targetLang).coerceAtLeast(0))
            }
            addView(spTarget)

            addView(Button(this@ScreenTranslatorService).apply {
                text = "Apply Languages"
                setOnClickListener {
                    sourceLang = spSource.selectedItem.toString()
                    targetLang = spTarget.selectedItem.toString()
                    getSharedPreferences("AkarizPrefs", Context.MODE_PRIVATE).edit()
                        .putString("sourceLang", sourceLang).putString("targetLang", targetLang).apply()
                    translationBoxView.text = "Lang Changed: $targetLang"
                }
            })

            if (translationMode.contains("Screen")) {
                addView(Button(this@ScreenTranslatorService).apply {
                    text = "Select Area"
                    setOnClickListener {
                        isCropMode = !isCropMode
                        cropBoxView.visibility = if (isCropMode) View.VISIBLE else View.GONE
                        if (!isCropMode && cropBoxView.width > 0) {
                            val loc = IntArray(2)
                            cropBoxView.getLocationOnScreen(loc)
                            cropRect = Rect(loc[0], loc[1], loc[0] + cropBoxView.width, loc[1] + cropBoxView.height)
                            translationBoxView.text = "Area Selected!"
                        }
                        menuView.visibility = View.GONE
                        isMenuVisible = false
                    }
                })
            }

            addView(Button(this@ScreenTranslatorService).apply {
                text = "Close Menu"
                setOnClickListener { menuView.visibility = View.GONE; isMenuVisible = false }
            })
        }
    }

    private fun setupTouchListeners() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        bubbleView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bubbleParams.x; initialY = bubbleParams.y
                    initialTouchX = event.rawX; initialTouchY = event.rawY
                    isDragging = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                        isDragging = true
                        bubbleParams.x = initialX + dx.toInt(); bubbleParams.y = initialY + dy.toInt()
                        windowManager.updateViewLayout(bubbleView, bubbleParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        if (translationMode.contains("Mic")) startVoiceRecognition()
                        else toggleBox()
                    }
                    true
                }
                else -> false
            }
        }
        
        bubbleView.setOnLongClickListener {
            menuView.visibility = if (isMenuVisible) View.GONE else View.VISIBLE
            isMenuVisible = !isMenuVisible; true
        }

        var cropInitialX = 0; var cropInitialY = 0
        var cropInitialTouchX = 0f; var cropInitialTouchY = 0f
        cropBoxView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    cropInitialX = cropParams.x; cropInitialY = cropParams.y
                    cropInitialTouchX = event.rawX; cropInitialTouchY = event.rawY; true
                }
                MotionEvent.ACTION_MOVE -> {
                    cropParams.x = cropInitialX + (event.rawX - cropInitialTouchX).toInt()
                    cropParams.y = cropInitialY + (event.rawY - cropInitialTouchY).toInt()
                    windowManager.updateViewLayout(cropBoxView, cropParams); true
                }
                else -> false
            }
        }

        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val newSize = translationBoxView.textSize * detector.scaleFactor
                if (newSize in 12f..40f) translationBoxView.textSize = newSize
                return true
            }
        })

        translationBoxView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = boxParams.x; initialY = boxParams.y
                    initialTouchX = event.rawX; initialTouchY = event.rawY; true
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

    private fun toggleBox() {
        isBoxVisible = !isBoxVisible
        translationBoxView.visibility = if (isBoxVisible) View.VISIBLE else View.GONE
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = projectionManager.getMediaProjection(resultCode, data)!!
    }

    // --- SCREEN OCR ---
    private fun startScreenCapture() {
        val metrics = resources.displayMetrics
        imageReader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection.createVirtualDisplay("Akariz", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.surface, null, null)

        CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                delay(2500)
                val image = imageReader.acquireLatestImage() ?: continue
                val planes = image.planes
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * metrics.widthPixels
                val bitmap = Bitmap.createBitmap(metrics.widthPixels + rowPadding / pixelStride, metrics.heightPixels, Bitmap.Config.ARGB_8888)
                bitmap.copyPixelsFromBuffer(buffer)
                image.close()
                processScreenImage(bitmap)
            }
        }
    }

    private fun processScreenImage(fullBitmap: Bitmap) {
        val bitmapToProcess = if (cropRect != null) {
            try {
                val safeWidth = Math.min(cropRect!!.width(), fullBitmap.width - cropRect!!.left)
                val safeHeight = Math.min(cropRect!!.height(), fullBitmap.height - cropRect!!.top)
                Bitmap.createBitmap(fullBitmap, cropRect!!.left, cropRect!!.top, safeWidth, safeHeight)
            } catch (e: Exception) { fullBitmap }
        } else { fullBitmap }

        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(bitmapToProcess, 0))
            .addOnSuccessListener { visionText ->
                val text = visionText.text.trim()
                if (text.isNotBlank() && text.length > 3 && isBoxVisible) {
                    translateText(text)
                }
            }
    }

    // --- MIC VOICE ---
    private fun setupSpeechRecognizer() {
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { translationBoxView.text = "Listening..." }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { translationBoxView.text = "Processing..." }
                override fun onError(error: Int) { translationBoxView.text = "Voice Error: $error" }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!matches.isNullOrEmpty()) translateText(matches[0])
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun startVoiceRecognition() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (sourceLang == "Auto Detect") "en-US" else sourceLang)
        }
        speechRecognizer?.startListening(intent)
    }

    // --- VIDEO AUDIO CAPTURE (ANDROID 10+) ---
    private fun startAudioCapture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            translationBoxView.text = "Video Audio needs Android 10+"
            return
        }

        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            translationBoxView.text = "Mic permission needed for Video Audio"
            return
        }

        val config = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .build()

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(16000)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        audioRecord = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(16000 * 2 * 5) 
            .setAudioPlaybackCaptureConfig(config)
            .build()

        isRecordingAudio = true
        audioRecord?.startRecording()
        translationBoxView.text = "Capturing Video Audio..."
        translationBoxView.visibility = View.VISIBLE
        isBoxVisible = true

        CoroutineScope(Dispatchers.IO).launch {
            val buffer = ByteArray(16000 * 2 * 5) // 5 seconds
            while (isRecordingAudio) {
                val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                if (read > 0) {
                    val wavFile = createWavFile(buffer, read, 16000)
                    if (wavFile != null) {
                        sendAudioToWhisper(wavFile)
                    }
                }
            }
        }
    }

    private fun createWavFile(pcmData: ByteArray, length: Int, sampleRate: Int): File? {
        try {
            val file = File(cacheDir, "audio_capture.wav")
            val os = FileOutputStream(file)
            val header = ByteArray(44)
            val byteRate = sampleRate * 2
            val dataSize = length
            
            header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
            val fileSize = dataSize + 36
            header[4] = (fileSize and 0xff).toByte(); header[5] = ((fileSize shr 8) and 0xff).toByte(); header[6] = ((fileSize shr 16) and 0xff).toByte(); header[7] = ((fileSize shr 24) and 0xff).toByte()
            header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
            header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
            header[16] = 16; header[20] = 1; header[22] = 1
            header[24] = (sampleRate and 0xff).toByte(); header[25] = ((sampleRate shr 8) and 0xff).toByte(); header[26] = ((sampleRate shr 16) and 0xff).toByte(); header[27] = ((sampleRate shr 24) and 0xff).toByte()
            header[28] = (byteRate and 0xff).toByte(); header[29] = ((byteRate shr 8) and 0xff).toByte(); header[30] = ((byteRate shr 16) and 0xff).toByte(); header[31] = ((byteRate shr 24) and 0xff).toByte()
            header[32] = 2; header[34] = 16
            header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
            header[40] = (dataSize and 0xff).toByte(); header[41] = ((dataSize shr 8) and 0xff).toByte(); header[42] = ((dataSize shr 16) and 0xff).toByte(); header[43] = ((dataSize shr 24) and 0xff).toByte()
            
            os.write(header)
            os.write(pcmData, 0, length)
            os.close()
            return file
        } catch (e: Exception) { return null }
    }

    private fun sendAudioToWhisper(wavFile: File) {
        val client = OkHttpClient()
        val requestBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", wavFile.name, wavFile.asRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3")
            .addFormDataPart("language", if (sourceLang == "Auto Detect") "en" else sourceLang.take(2).lowercase())
            .build()

        val request = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .addHeader("Authorization", "Bearer $apiKey")
            .post(requestBody)
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { }
            override fun onResponse(call: Call, response: Response) {
                response.body?.string()?.let { resBody ->
                    try {
                        val json = JSONObject(resBody)
                        val text = json.getString("text").trim()
                        if (text.isNotEmpty() && text.length > 3) {
                            updateOverlay("Heard: $text\n\nTranslating...")
                            translateText(text)
                        }
                    } catch (e: Exception) { }
                }
            }
        })
    }

    // --- TRANSLATION API ---
    private fun translateText(text: String) {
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
            override fun onFailure(call: Call, e: IOException) { updateOverlay("Network Error") }
            override fun onResponse(call: Call, response: Response) {
                response.body?.string()?.let { resBody ->
                    try {
                        val json = JSONObject(resBody)
                        var translated = ""
                        if (provider == "Groq API") {
                            translated = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                        } else {
                            translated = json.getJSONArray("candidates").getJSONObject(0)
                                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("content")
                        }
                        updateOverlay(translated)
                    } catch (e: Exception) { updateOverlay("API Response Error") }
                }
            }
        })
    }

    private fun updateOverlay(text: String) {
        CoroutineScope(Dispatchers.Main).launch { 
            if (isBoxVisible || !translationMode.contains("Screen")) {
                translationBoxView.text = text 
                translationBoxView.visibility = View.VISIBLE
                isBoxVisible = true
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRecordingAudio = false
        if (::audioRecord.isInitialized) { audioRecord?.stop(); audioRecord?.release() }
        if (::virtualDisplay.isInitialized) virtualDisplay.release()
        if (::imageReader.isInitialized) imageReader.close()
        if (::mediaProjection.isInitialized) mediaProjection.stop()
        if (::bubbleView.isInitialized) windowManager.removeView(bubbleView)
        if (::translationBoxView.isInitialized) windowManager.removeView(translationBoxView)
        if (::menuView.isInitialized) windowManager.removeView(menuView)
        if (::cropBoxView.isInitialized) windowManager.removeView(cropBoxView)
        speechRecognizer?.destroy()
    }
}
