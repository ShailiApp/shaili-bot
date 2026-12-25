
 package com.shaili.bot

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private val client = OkHttpClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Check if Myntra/Ajio shared a URL straight to us
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
            if (sharedText.isNotEmpty()) {
                forwardToTelegram(sharedText)
                Toast.makeText(this, "Sent to Shaili Telegram!", Toast.LENGTH_SHORT).show()
                finish()
                return
            }
        }

        val prefs = getSharedPreferences("shaili_bot", MODE_PRIVATE)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        val title = TextView(this).apply {
            text = "Shaili Bot v0.1"
            textSize = 22f
            setPadding(0, 0, 0, 32)
        }

        val aiKeyInput = EditText(this).apply {
            hint = "Google AI Studio API Key"
            setText(prefs.getString("ai_key", ""))
        }

        val tgTokenInput = EditText(this).apply {
            hint = "Telegram Bot Token"
            setText(prefs.getString("tg_token", ""))
        }

        val tgChatInput = EditText(this).apply {
            hint = "Telegram Chat ID"
            setText(prefs.getString("tg_chat", ""))
        }

        val statusText = TextView(this).apply {
            val active = prefs.getBoolean("is_running", false)
            text = "Status: ${if (active) "RUNNING" else "STOPPED"}"
            textSize = 16f
            setPadding(0, 24, 0, 24)
        }

        val saveBtn = Button(this).apply {
            text = "Save Keys"
            setOnClickListener {
                prefs.edit()
                    .putString("ai_key", aiKeyInput.text.toString().trim())
                    .putString("tg_token", tgTokenInput.text.toString().trim())
                    .putString("tg_chat", tgChatInput.text.toString().trim())
                    .apply()
                Toast.makeText(this@MainActivity, "Keys Saved", Toast.LENGTH_SHORT).show()
            }
        }

        val accBtn = Button(this).apply {
            text = "1. Open Accessibility Settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val toggleBtn = Button(this).apply {
            text = if (prefs.getBoolean("is_running", false)) "2. STOP BOT" else "2. START BOT"
            setOnClickListener {
                val running = !prefs.getBoolean("is_running", false)
                prefs.edit().putBoolean("is_running", running).apply()
                text = if (running) "2. STOP BOT" else "2. START BOT"
                statusText.text = "Status: ${if (running) "RUNNING" else "STOPPED"}"
            }
        }

        layout.addView(title)
        layout.addView(aiKeyInput)
        layout.addView(tgTokenInput)
        layout.addView(tgChatInput)
        layout.addView(saveBtn)
        layout.addView(statusText)
        layout.addView(accBtn)
        layout.addView(toggleBtn)

        setContentView(ScrollView(this).apply { addView(layout) })
    }

    private fun forwardToTelegram(text: String) {
        val prefs = getSharedPreferences("shaili_bot", MODE_PRIVATE)
        val token = prefs.getString("tg_token", "") ?: ""
        val chatId = prefs.getString("tg_chat", "") ?: ""
        if (token.isEmpty() || chatId.isEmpty()) return

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val url = "https://api.telegram.org/bot$token/sendMessage"
                val json = JSONObject()
                    .put("chat_id", chatId)
                    .put("text", text)
                val body = json.toString().toRequestBody("application/json".toMediaType())
                client.newCall(Request.Builder().url(url).post(body).build()).execute().close()
            } catch (_: Exception) {}
        }
    }
}

