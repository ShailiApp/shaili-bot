package com.shaili.bot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

class ShailiBotService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var isLoopRunning = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.d("ShailiBot", "Accessibility Service Connected")
        scope.launch { sendTelegramAlert("🟢 Shaili Bot Accessibility Connected!") }
        startPatrolLoop()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Loop runs autonomously when the user toggles START in MainActivity
    }

    override fun onInterrupt() {
        isLoopRunning = false
    }

    private fun startPatrolLoop() {
        if (isLoopRunning) return
        isLoopRunning = true

        scope.launch {
            while (isLoopRunning) {
                val prefs = getSharedPreferences("shaili_bot", MODE_PRIVATE)
                val active = prefs.getBoolean("is_running", false)
                val aiKey = prefs.getString("ai_key", "") ?: ""

                if (!active || aiKey.isEmpty()) {
                    delay(3000)
                    continue
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    takeScreenshotAndDecide(aiKey)
                } else {
                    sendTelegramAlert("❌ Phone Android version too old (API ${Build.VERSION.SDK_INT}). Need Android 11+ (API 30).")
                }

                delay(6000)
            }
        }
    }

    private fun takeScreenshotAndDecide(aiKey: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val hwBuffer = screenshot.hardwareBuffer
                        val bitmap = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                        val softBitmap = bitmap?.copy(Bitmap.Config.ARGB_8888, false)
                        hwBuffer.close()

                        if (softBitmap != null) {
                            val w = softBitmap.width
                            val h = softBitmap.height
                            val scaled = Bitmap.createScaledBitmap(softBitmap, 540, (540 * h / w), true)
                            val baos = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                            val base64Img = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

                            scope.launch {
                                askAiForNextAction(aiKey, base64Img, w, h)
                            }
                        } else {
                            scope.launch { sendTelegramAlert("❌ Screenshot bitmap was null") }
                        }
                    } catch (e: Exception) {
                        Log.e("ShailiBot", "Screenshot error: ${e.message}")
                        scope.launch { sendTelegramAlert("❌ Screenshot error: ${e.message}") }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    Log.e("ShailiBot", "takeScreenshot failed with code: $errorCode")
                    scope.launch { sendTelegramAlert("❌ takeScreenshot failed code: $errorCode") }
                }
            }
        )
    }

    private fun askAiForNextAction(aiKey: String, base64Image: String, screenW: Int, screenH: Int) {
        try {
            val prompt = """
                You are an autonomous deal-hunting bot for Shaili inside Myntra or Ajio.
                Analyze this mobile screenshot and return ONLY a single JSON object (no markdown, no explanation):
                {"action": "tap" | "scroll" | "back" | "share", "x": 0.5, "y": 0.5, "reason": "short"}
                Where x and y are normalized coordinates (0.0 to 1.0).
                Rules:
                - If on Home screen, tap the 4-grid Categories icon.
                - If on a product grid, tap a product visibly showing 40%+ or 50%+ or 70%+ off, otherwise "scroll".
                - If on a product page and it looks like 40%+ off with 3.5+ rating, use "share".
                - If on a product page that does NOT meet criteria, use "back".
                - If a popup appears, tap its close X button.
            """.trimIndent()

            val payload = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                        put(JSONObject().put("inline_data", JSONObject().apply {
                            put("mime_type", "image/jpeg")
                            put("data", base64Image)
                        }))
                    })
                ))
            }

            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent?key=$aiKey"
            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string() ?: run {
                    sendTelegramAlert("❌ Empty HTTP response (${resp.code})")
                    return
                }
                if (!resp.isSuccessful) {
                    sendTelegramAlert("❌ API Error ${resp.code}:${raw.take(250)}")
                    return
                }

                val root = JSONObject(raw)
                val text = root
                    .optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text", "")
                    ?.trim() ?: run {
                        sendTelegramAlert("❌ No text in Gemini response: ${raw.take(250)}")
                        return
                    }

                val cleanJson = text
                    .removePrefix("```json")
                    .removePrefix("```")
                    .removeSuffix("```")
                    .trim()

                val decision = JSONObject(cleanJson)
                val action = decision.optString("action", "scroll")
                val x = (decision.optDouble("x", 0.5) * screenW).toFloat()
                val y = (decision.optDouble("y", 0.5) * screenH).toFloat()
                val reason = decision.optString("reason")

                Log.d("ShailiBot", "AI Action: $action ($x, $y) - $reason")
                sendTelegramAlert("🤖 $action ($reason)")

                when (action) {
                    "tap", "share" -> performTap(x, y)
                    "scroll" -> performScrollDown(screenW, screenH)
                    "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                    else -> {}
                }
            }
        } catch (e: Exception) {
            Log.e("ShailiBot", "AI decision error: ${e.message}")
            sendTelegramAlert("❌ Crash in AI step: ${e.message}")
        }
    }

    private fun performTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun performScrollDown(screenW: Int, screenH: Int) {
        val startX = screenW * 0.5f
        val startY = screenH * 0.75f
        val endY = screenH * 0.25f
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(startX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 400))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun sendTelegramAlert(message: String) {
        try {
            val prefs = getSharedPreferences("shaili_bot", MODE_PRIVATE)
            val botToken = prefs.getString("bot_token", "") ?: ""
            val chatId = prefs.getString("chat_id", "") ?: ""
            if (botToken.isEmpty() || chatId.isEmpty()) return

            val url = "[https://api.telegram.org/bot$botToken/sendMessage](https://api.telegram.org/bot$botToken/sendMessage)"
            val body = JSONObject().apply {
                put("chat_id", chatId)
                put("text", message)
            }.toString().toRequestBody("application/json".toMediaType())

            client.newCall(Request.Builder().url(url).post(body).build()).execute().close()
        } catch (_: Exception) {}
    }
}

