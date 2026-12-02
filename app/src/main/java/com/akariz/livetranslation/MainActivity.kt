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
    private lateinit var actvModelName: AutoCompleteTextView
    private lateinit var btnTestApi: Button
    private lateinit var tvStatus: TextView
    private lateinit var btnStartTranslation: Button

    private var isApiWorking = false

    private val groqModels = arrayOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant", "mixtral-8x7b-32768", "gemma2-9b-it")
    private val geminiModels = arrayOf("gemini-1.5-flash", "gemini-1.5-pro", "gemini-1.0-pro")

    private val requestNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedPrefs = getSharedPreferences("AkarizPrefs", Context.MODE_PRIVATE)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 100, 50, 50)
        }

        val title = TextView(this).apply {
            text = "Akariz Live Translate Setup"
            textSize = 22f
            setPadding(0, 0, 0, 50)
        }

        spinnerProvider = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, arrayOf("Groq API", "Gemini API"))
        }

        etApiKey = EditText(this).apply {
            hint = "Enter API Key"
            setPadding(0, 30, 0, 30)
        }

        actvModelName = AutoCompleteTextView(this).apply {
            hint = "Select or Type Model Name"
            setPadding(0, 30, 0, 30)
            threshold = 0
        }

        spinnerProvider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val currentText = actvModelName.text.toString()
                if (position == 0) {
                    val adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, groqModels)
                    actvModelName.setAdapter(adapter)
                    if (currentText.isBlank() || !groqModels.contains(currentText)) actvModelName.setText(groqModels[0], false)
                } else {
                    val adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, geminiModels)
                    actvModelName.setAdapter(adapter)
                    if (currentText.isBlank() || !geminiModels.contains(currentText)) actvModelName.setText(geminiModels[0], false)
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
        layout.addView(TextView(this).apply { text = "Select Provider:"; setPadding(0,0,0,10) })
        layout.addView(spinnerProvider)
        layout.addView(etApiKey)
        layout.addView(TextView(this).apply { text = "Select Model:"; setPadding(0,20,0,10) })
        layout.addView(actvModelName)
        layout.addView(btnTestApi)
        layout.addView(tvStatus)
        layout.addView(btnStartTranslation)
        
        setContentView(layout)

        mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        loadSavedData()
    }

    private fun loadSavedData() {
        val provider = sharedPrefs.getString("provider", "Groq API")
        val apiKey = sharedPrefs.getString("apiKey", "")
        val model = sharedPrefs.getString("model", "")

        spinnerProvider.setSelection(if (provider == "Groq API") 0 else 1)
        etApiKey.setText(apiKey)
        if (model!!.isNotEmpty()) {
            actvModelName.setText(model, false)
        }
    }

    private fun testApiConnection() {
        val apiKey = etApiKey.text.toString().trim()
        val model = actvModelName.text.toString().trim()
        val provider = spinnerProvider.selectedItem.toString()

        if (apiKey.isEmpty() || model.isEmpty()) {
            tvStatus.text = "Status: Please fill all fields"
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
                                    .putString("provider", provider)
                                    .putString("apiKey", apiKey)
                                    .putString("model", model)
                                    .apply()
                            } catch (e: Exception) {
                                updateStatusUI(false, "Invalid JSON Response")
                            }
                        } else {
                            // ✅ Error အစစ်အမှန်ကို ဆွဲထုတ်ပြမယ်
                            var errorMsg = "HTTP ${response.code}"
                            try {
                                if (body != null) {
                                    val errorObj = JSONObject(body).getJSONObject("error")
                                    errorMsg = errorObj.getString("message")
                                }
                            } catch (e: Exception) {
                                if (body != null) errorMsg = body.take(50) // စာသားရှည်ရင် ဖြတ်မယ်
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
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Please allow 'Display over other apps'", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(intent)
        } else {
            screenCaptureLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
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
