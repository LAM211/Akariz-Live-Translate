package com.akariz.livetranslation

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

class MainActivity : AppCompatActivity() {

    private lateinit var mediaProjectionManager: MediaProjectionManager
    private lateinit var sharedPrefs: SharedPreferences

    private lateinit var spinnerProvider: Spinner
    private lateinit var etApiKey: EditText
    private lateinit var spinnerModel: Spinner
    private lateinit var spinnerSourceLang: Spinner
    private lateinit var spinnerTargetLang: Spinner
    private lateinit var spinnerTranslationMode: Spinner
    private lateinit var seekBarBubbleSize: SeekBar
    private lateinit var tvBubbleSizeLabel: TextView
    
    private lateinit var btnTestApi: Button
    private lateinit var tvStatus: TextView
    private lateinit var btnStartTranslation: Button

    private var isApiWorking = false

    private val groqModels = arrayOf("openai/gpt-oss-120b", "openai/gpt-oss-20b", "qwen/qwen3.6-27b", "gemma2-9b-it")
    private val geminiModels = arrayOf("gemini-1.5-flash", "gemini-1.5-pro")
    
    private val sourceLanguages = arrayOf("Auto Detect", "English", "Japanese", "Korean", "Chinese", "Thai")
    private val targetLanguages = arrayOf("Burmese", "English", "Thai", "Japanese", "Korean", "Chinese")
    
    private val translationModes = arrayOf(
        "Screen Translation (OCR)", 
        "Voice Translation (Mic)", 
        "Video Audio Translation"
    )

    private val requestNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val requestAudioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (!isGranted) Toast.makeText(this, "Microphone permission is needed", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedPrefs = getSharedPreferences("AkarizPrefs", Context.MODE_PRIVATE)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestAudioPermission.launch(Manifest.permission.RECORD_AUDIO)
        }

        val scrollView = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 100, 50, 50)
        }
        scrollView.addView(layout)

        val title = TextView(this).apply {
            text = "Akariz Live Translate Setup"
            textSize = 22f
            setPadding(0, 0, 0, 30)
        }

        spinnerTranslationMode = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, translationModes)
        }

        spinnerProvider = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, arrayOf("Groq API", "Gemini API"))
        }

        etApiKey = EditText(this).apply {
            hint = "Enter API Key"
            setPadding(0, 30, 0, 30)
        }

        spinnerModel = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, groqModels)
        }

        spinnerSourceLang = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, sourceLanguages)
        }
        spinnerTargetLang = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, targetLanguages)
        }

        tvBubbleSizeLabel = TextView(this).apply {
            text = "Bubble Size: 60dp"
            setPadding(0, 20, 0, 10)
        }
        seekBarBubbleSize = SeekBar(this).apply {
            max = 100
            min = 40
            progress = 60
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    tvBubbleSizeLabel.text = "Bubble Size: ${progress}dp"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }

        spinnerProvider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == 0) {
                    spinnerModel.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, groqModels)
                } else {
                    spinnerModel.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, geminiModels)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnTestApi = Button(this).apply {
            text = "Save & Test API"
            setOnClickListener { testApiConnection() }
        }

        tvStatus = TextView(this).apply {
            text = "Status: Not Tested"
            textSize = 16f
            setTextColor(Color.GRAY)
            setPadding(0, 30, 0, 30)
        }

        btnStartTranslation = Button(this).apply {
            text = "Start Live Translation"
            isEnabled = false 
            setOnClickListener { startTranslationFlow() }
        }

        layout.addView(title)
        layout.addView(TextView(this).apply { text = "Select Mode:"; setPadding(0,0,0,10) })
        layout.addView(spinnerTranslationMode)
        layout.addView(TextView(this).apply { text = "Select Provider:"; setPadding(0,10,0,10) })
        layout.addView(spinnerProvider)
        layout.addView(etApiKey)
        layout.addView(TextView(this).apply { text = "Select Model:"; setPadding(0,10,0,10) })
        layout.addView(spinnerModel)
        layout.addView(TextView(this).apply { text = "Source Language (From):"; setPadding(0,10,0,10) })
        layout.addView(spinnerSourceLang)
        layout.addView(TextView(this).apply { text = "Target Language (To):"; setPadding(0,10,0,10) })
        layout.addView(spinnerTargetLang)
        layout.addView(tvBubbleSizeLabel)
        layout.addView(seekBarBubbleSize)
        layout.addView(btnTestApi)
        layout.addView(tvStatus)
        layout.addView(btnStartTranslation)
        
        setContentView(scrollView)

        mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        loadSavedData()
    }

    private fun loadSavedData() {
        val mode = sharedPrefs.getString("translationMode", translationModes[0])
        val provider = sharedPrefs.getString("provider", "Groq API")
        val apiKey = sharedPrefs.getString("apiKey", "")
        val model = sharedPrefs.getString("model", "")
        val sourceLang = sharedPrefs.getString("sourceLang", "Auto Detect")
        val targetLang = sharedPrefs.getString("targetLang", "Burmese")
        val bubbleSize = sharedPrefs.getInt("bubbleSize", 60)

        spinnerTranslationMode.setSelection(translationModes.indexOf(mode).coerceAtLeast(0))
        spinnerProvider.setSelection(if (provider == "Groq API") 0 else 1)
        etApiKey.setText(apiKey)
        
        if (model!!.isNotEmpty()) {
            val adapter = spinnerModel.adapter
            for (i in 0 until adapter.count) {
                if (adapter.getItem(i).toString() == model) {
                    spinnerModel.setSelection(i)
                    break
                }
            }
        }
        
        spinnerSourceLang.setSelection(sourceLanguages.indexOf(sourceLang).coerceAtLeast(0))
        spinnerTargetLang.setSelection(targetLanguages.indexOf(targetLang).coerceAtLeast(0))
        seekBarBubbleSize.progress = bubbleSize
        tvBubbleSizeLabel.text = "Bubble Size: ${bubbleSize}dp"
    }

    private fun testApiConnection() {
        val apiKey = etApiKey.text.toString().trim()
        val model = spinnerModel.selectedItem.toString()
        val provider = spinnerProvider.selectedItem.toString()

        if (apiKey.isEmpty()) {
            tvStatus.text = "Status: Please fill API Key"
            tvStatus.setTextColor(Color.RED)
            return
        }

        tvStatus.text = "Status: Testing..."
        tvStatus.setTextColor(Color.YELLOW)
        btnTestApi.isEnabled = false

        val client = OkHttpClient()
        val url: String
        val jsonPayload: String
        val requestBuilder: Request.Builder

        if (provider == "Groq API") {
            url = "https://api.groq.com/openai/v1/chat/completions"
            jsonPayload = """{"model": "$model", "messages": [{"role": "user", "content": "Hello"}], "max_tokens": 5}"""
            requestBuilder = Request.Builder().url(url).addHeader("Authorization", "Bearer $apiKey")
        } else {
            url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            jsonPayload = """{"contents": [{"parts":[{"text": "Hello"}]}]}"""
            requestBuilder = Request.Builder().url(url)
        }

        val request = requestBuilder
            .addHeader("Content-Type", "application/json")
            .post(jsonPayload.toRequestBody("application/json".toMediaType()))
            .build()

        CoroutineScope(Dispatchers.IO).launch {
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    runOnUiThread { updateStatusUI(false, "Network Error: ${e.message}") }
                }

                override fun onResponse(call: Call, response: Response) {
                    val body = response.body?.string()
                    runOnUiThread {
                        if (response.isSuccessful && body != null) {
                            try {
                                JSONObject(body)
                                updateStatusUI(true, "API Working Successfully!")
                                sharedPrefs.edit()
                                    .putString("translationMode", spinnerTranslationMode.selectedItem.toString())
                                    .putString("provider", provider)
                                    .putString("apiKey", apiKey)
                                    .putString("model", model)
                                    .putString("sourceLang", spinnerSourceLang.selectedItem.toString())
                                    .putString("targetLang", spinnerTargetLang.selectedItem.toString())
                                    .putInt("bubbleSize", seekBarBubbleSize.progress)
                                    .apply()
                            } catch (e: Exception) {
                                updateStatusUI(false, "Invalid JSON Response")
                            }
                        } else {
                            var errorMsg = "HTTP ${response.code}"
                            try {
                                if (body != null) {
                                    val errorObj = JSONObject(body).getJSONObject("error")
                                    errorMsg = errorObj.getString("message")
                                }
                            } catch (e: Exception) {
                                if (body != null) errorMsg = body.take(50)
                            }
                            updateStatusUI(false, "Error: $errorMsg")
                        }
                    }
                }
            })
        }
    }

    private fun updateStatusUI(success: Boolean, message: String) {
        btnTestApi.isEnabled = true
        isApiWorking = success
        if (success) {
            tvStatus.text = "Status: $message"
            tvStatus.setTextColor(Color.GREEN)
            btnStartTranslation.isEnabled = true
        } else {
            tvStatus.text = "Status: $message"
            tvStatus.setTextColor(Color.RED)
            btnStartTranslation.isEnabled = false
        }
    }

    private fun startTranslationFlow() {
        if (!isApiWorking) return
        
        val mode = spinnerTranslationMode.selectedItem.toString()
        if (mode.contains("Mic")) {
            // Mic Mode ဆိုရင် Screen ဖမ်းစရာမလိုဘူး
            val intent = Intent(this, ScreenTranslatorService::class.java)
            startForegroundService(intent)
            finish()
        } else {
            // Screen ဒါမှမဟုတ် Video Audio ဆိုရင် Screen Capture ခွင့်ပြုချက်လိုတယ်
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Please allow 'Display over other apps'", Toast.LENGTH_LONG).show()
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                startActivity(intent)
            } else {
                screenCaptureLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
            }
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val intent = Intent(this, ScreenTranslatorService::class.java).apply {
                putExtra("resultCode", result.resultCode)
                putExtra("data", result.data)
            }
            startForegroundService(intent)
            finish()
        } else {
            Toast.makeText(this, "Screen Capture Denied", Toast.LENGTH_SHORT).show()
        }
    }
}
