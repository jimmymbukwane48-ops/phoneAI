package com.example.phoneai2

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var apiKeyInput: EditText
    private lateinit var goalInput: EditText
    private lateinit var logView: TextView
    @Volatile private var running = false

    private val model = "gemini-3.5-flash-lite"

    private val commonApps = mapOf(
        "settings" to "com.android.settings",
        "chrome" to "com.android.chrome",
        "youtube" to "com.google.android.youtube",
        "gmail" to "com.google.android.gm",
        "maps" to "com.google.android.apps.maps",
        "whatsapp" to "com.whatsapp",
        "spotify" to "com.spotify.music",
        "play store" to "com.android.vending",
        "camera" to "com.sec.android.app.camera",
        "clock" to "com.sec.android.app.clockpackage",
        "calculator" to "com.sec.android.app.popupcalculator",
        "messages" to "com.google.android.apps.messaging",
        "phone" to "com.samsung.android.dialer"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("phone_ai", Context.MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
            setBackgroundColor(Color.parseColor("#111318"))
        }

        val title = TextView(this).apply {
            text = "PhoneAI"
            textSize = 26f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 24)
        }

        apiKeyInput = EditText(this).apply {
            hint = "Paste Gemini API Key"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setText(prefs.getString("api_key", ""))
        }

        val accessBtn = Button(this).apply {
            text = "1. Enable Accessibility Service"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        goalInput = EditText(this).apply {
            hint = "What should I do on your phone?"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(0, 40, 0, 20)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val runBtn = Button(this).apply {
            text = "2. Run Task"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val key = apiKeyInput.text.toString().trim()
                val goal = goalInput.text.toString().trim()
                if (key.isEmpty()) {
                    toast("Paste your Gemini API key first")
                    return@setOnClickListener
                }
                if (goal.isEmpty()) {
                    toast("Type a task first")
                    return@setOnClickListener
                }
                if (PhoneAgentService.instance == null) {
                    toast("Enable Accessibility Service first!")
                    return@setOnClickListener
                }
                prefs.edit().putString("api_key", key).apply()
                startAgent(key, goal)
            }
        }

        val stopBtn = Button(this).apply {
            text = "Stop"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                running = false
                log("Stopped by user.")
            }
        }

        btnRow.addView(runBtn)
        btnRow.addView(stopBtn)

        logView = TextView(this).apply {
            text = "Ready."
            setTextColor(Color.parseColor("#C7D2FE"))
            textSize = 13f
            setPadding(0, 32, 0, 0)
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(logView)
        }

        root.addView(title)
        root.addView(apiKeyInput)
        root.addView(accessBtn)
        root.addView(goalInput)
        root.addView(btnRow)
        root.addView(scroll)
        setContentView(root)
    }

    private fun startAgent(apiKey: String, goal: String) {
        if (running) return
        running = true
        log("Starting: $goal")

        thread {
            val history = mutableListOf<String>()
            val service = PhoneAgentService.instance

            for (step in 1..15) {
                if (!running || service == null) break

                val (screenText, targets) = service.readScreen()
                val action = try {
                    askGemini(apiKey, goal, screenText, history)
                } catch (e: Exception) {
                    log("Error: ${e.message}")
                    break
                }

                val act = action.optString("action")
                log("Step $step: $action")

                when (act) {
                    "done" -> {
                        log("DONE: ${action.optString("message")}")
                        break
                    }
                    "open_app" -> {
                        val name = action.optString("app").lowercase().trim()
                        val pkg = commonApps[name] ?: if (name.contains(".")) name else null
                        val intent = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
                        if (intent != null) {
                            startActivity(intent)
                            Thread.sleep(1500)
                        } else {
                            history.add("Could not find app: $name")
                        }
                    }
                    "tap" -> targets[action.optInt("id")]?.let { service.tapElement(it) }
                    "type" -> targets[action.optInt("id")]?.let {
                        service.tapElement(it)
                        Thread.sleep(350)
                        service.typeInto(it, action.optString("text"))
                    }
                    "scroll" -> service.scroll(action.optString("direction", "down"))
                    "back" -> service.goBack()
                    "home" -> service.goHome()
                    "wait" -> Thread.sleep(1500)
                }

                history.add("$step. $action")
                Thread.sleep(1000)
            }
            running = false
        }
    }

    private fun askGemini(
        apiKey: String,
        goal: String,
        screenText: String,
        history: List<String>
    ): JSONObject {
        val systemPrompt = """
            You control an Android phone step by step.
            Reply with ONLY one JSON object matching one of these actions:
            - {"action": "open_app", "app": "<app name>", "reason": "<short>"}
            - {"action": "tap", "id": <int>, "reason": "<short>"}
            - {"action": "type", "id": <int>, "text": "<string>", "reason": "<short>"}
            - {"action": "scroll", "direction": "up"|"down", "reason": "<short>"}
            - {"action": "back", "reason": "<short>"}
            - {"action": "home", "reason": "<short>"}
            - {"action": "wait", "reason": "<short>"}
            - {"action": "done", "message": "<summary>"}
        """.trimIndent()

        val userPrompt = "Goal: $goal\nPrevious steps:\n" +
            (if (history.isEmpty()) "None" else history.takeLast(8).joinToString("\n")) +
            "\n\n$screenText"

        val body = JSONObject().apply {
            put("system_instruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
            }))
            put("generationConfig", JSONObject().apply {
                put("responseMimeType", "application/json")
                put("temperature", 0.0)
            })
        }

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
            connectTimeout = 15000
            readTimeout = 20000
        }

        OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
        val code = conn.responseCode
        val responseText = (if (code in 200..299) conn.inputStream else conn.errorStream)
            .bufferedReader().use { it.readText() }

        if (code !in 200..299) throw RuntimeException("HTTP $code: $responseText")

        val json = JSONObject(responseText)
        val text = json.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")

        return JSONObject(text)
    }

    private fun log(msg: String) {
        runOnUiThread {
            logView.append("\n$msg")
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
