package com.example.phoneai2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

class AriesOverlayService : Service() {

    companion object {
        var isRunning = false
            private set
        const val CHANNEL_ID = "aries_idle_channel"
        const val NOTIF_ID = 101
    }

    private lateinit var wm: WindowManager
    private lateinit var orbView: TextView
    private lateinit var centerHud: TextView
    private lateinit var orbParams: WindowManager.LayoutParams
    private lateinit var hudParams: WindowManager.LayoutParams

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    @Volatile private var agentRunning = false
    @Volatile private var listeningActive = false
    @Volatile private var awaitingCommand = false
    private val model = "gemini-3.5-flash-lite"

    private val commonApps = mapOf(
        "settings" to "com.android.settings",
        "chrome" to "com.android.chrome",
        "youtube" to "com.google.android.youtube",
        "gmail" to "com.google.android.gm",
        "maps" to "com.google.android.apps.maps",
        "whatsapp" to "com.whatsapp",
        "discord" to "com.discord",
        "spotify" to "com.spotify.music",
        "play store" to "com.android.vending",
        "camera" to "com.sec.android.app.camera",
        "clock" to "com.sec.android.app.clockpackage",
        "calculator" to "com.sec.android.app.popupcalculator",
        "messages" to "com.google.android.apps.messaging",
        "phone" to "com.samsung.android.dialer"
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        startForegroundNotification()
        initTts()
        createOverlays()
        startIdleLoopIfEnabled()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        applyTheme()
        when (intent?.action) {
            "RUN_GOAL" -> {
                val goal = intent.getStringExtra("goal").orEmpty().trim()
                if (goal.isNotEmpty()) runAgent(goal)
            }
            "STOP" -> {
                agentRunning = false
                showHud("Stopped.", autoHideMs = 1500)
                speak("Stopped.")
            }
            "REFRESH" -> {
                applyTheme()
                startIdleLoopIfEnabled()
            }
        }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Aries Idle Listener",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
        val notif = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Aries is active")
            .setContentText("Tap the floating orb or say \"Aries\"")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .setOngoing(true)
            .build()
        startForeground(NOTIF_ID, notif)
    }

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.getDefault()
                ttsReady = true
            }
        }
    }

    private fun getPrefs() = getSharedPreferences("phone_ai", Context.MODE_PRIVATE)

    private fun getAccentColor(): Int {
        return try {
            Color.parseColor(getPrefs().getString("accent_color", "#7C3AED"))
        } catch (_: Exception) {
            Color.parseColor("#7C3AED")
        }
    }

    private fun createOverlays() {
        val density = resources.displayMetrics.density
        val orbSize = (54 * density).toInt()

        orbView = TextView(this).apply {
            text = "A"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6111318"))
                setStroke((2.5f * density).toInt(), getAccentColor())
            }
        }

        orbParams = WindowManager.LayoutParams(
            orbSize, orbSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 420
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        orbView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = orbParams.x
                    startY = orbParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    orbParams.x = startX + dx
                    orbParams.y = startY + dy
                    wm.updateViewLayout(orbView, orbParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onOrbTapped()
                    true
                }
                else -> false
            }
        }

        centerHud = TextView(this).apply {
            text = ""
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            alpha = 0f
            visibility = View.GONE
            setPadding((22 * density).toInt(), (14 * density).toInt(), (22 * density).toInt(), (14 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 28 * density
                setColor(Color.parseColor("#DD0F1117"))
                setStroke((1.5f * density).toInt(), getAccentColor())
            }
        }

        hudParams = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.82).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        wm.addView(orbView, orbParams)
        wm.addView(centerHud, hudParams)
    }

    private fun applyTheme() {
        mainHandler.post {
            val density = resources.displayMetrics.density
            val accent = getAccentColor()
            (orbView.background as? GradientDrawable)?.setStroke((2.5f * density).toInt(), accent)
            (centerHud.background as? GradientDrawable)?.setStroke((1.5f * density).toInt(), accent)
        }
    }

    private fun onOrbTapped() {
        if (agentRunning) {
            agentRunning = false
            showHud("Stopped.", autoHideMs = 1500)
            speak("Stopped.")
            return
        }
        awaitingCommand = true
        showHud("Listening…")
        speak("Yeah?")
        startListeningOnce()
    }

    private val hideHudRunnable = Runnable {
        centerHud.animate().alpha(0f).setDuration(250).withEndAction {
            centerHud.visibility = View.GONE
        }.start()
    }

    private fun showHud(text: String, autoHideMs: Long = 0L) {
        mainHandler.post {
            mainHandler.removeCallbacks(hideHudRunnable)
            centerHud.text = text
            centerHud.visibility = View.VISIBLE
            centerHud.animate().alpha(1f).setDuration(180).start()
            if (autoHideMs > 0L) {
                mainHandler.postDelayed(hideHudRunnable, autoHideMs)
            }
        }
    }

    private fun setHudVisibleForShot(visible: Boolean) {
        mainHandler.post {
            centerHud.visibility = if (visible && centerHud.text.isNotEmpty()) View.VISIBLE else View.GONE
            orbView.visibility = if (visible) View.VISIBLE else View.GONE
        }
    }

    private fun speak(message: String) {
        val prefs = getPrefs()
        if (!prefs.getBoolean("voice_enabled", true) || !ttsReady) return
        mainHandler.post {
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "aries_${System.currentTimeMillis()}")
        }
    }

    private fun startIdleLoopIfEnabled() {
        if (!getPrefs().getBoolean("idle_wake", false)) return
        if (agentRunning || listeningActive) return
        mainHandler.postDelayed({ startListeningOnce() }, 500)
    }

    private fun startListeningOnce() {
        mainHandler.post {
            if (agentRunning) return@post
            try {
                speechRecognizer?.destroy()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            listeningActive = true
                        }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onError(error: Int) {
                            listeningActive = false
                            if (awaitingCommand) {
                                awaitingCommand = false
                                showHud("Didn't catch that.", autoHideMs = 1500)
                            }
                            startIdleLoopIfEnabled()
                        }
                        override fun onResults(results: Bundle?) {
                            listeningActive = false
                            val heard = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                ?.trim()
                                .orEmpty()
                            handleSpoken(heard)
                        }
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                }
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                listeningActive = false
            }
        }
    }

    private fun handleSpoken(raw: String) {
        if (raw.isEmpty()) {
            startIdleLoopIfEnabled()
            return
        }
        val lower = raw.lowercase(Locale.getDefault())
        val wakeRegex = Regex("\\b(aries|eris|airys|area)\\b[,:\\s-]*")

        if (awaitingCommand) {
            awaitingCommand = false
            val cleaned = lower.replaceFirst(wakeRegex, "").trim().ifEmpty { raw }
            runAgent(cleaned)
            return
        }

        val match = wakeRegex.find(lower)
        if (match != null) {
            val command = lower.substring(match.range.last + 1).trim()
            if (command.isEmpty()) {
                awaitingCommand = true
                showHud("Yeah?")
                speak("Yeah?")
                mainHandler.postDelayed({ startListeningOnce() }, 700)
            } else {
                runAgent(command)
            }
        } else {
            startIdleLoopIfEnabled()
        }
    }

    private fun runAgent(goal: String) {
        if (agentRunning) return
        val prefs = getPrefs()
        val apiKey = prefs.getString("api_key", "").orEmpty().trim()
        val service = PhoneAgentService.instance
        if (apiKey.isEmpty()) {
            showHud("Add your Gemini API key in Aries.", autoHideMs = 2500)
            return
        }
        if (service == null) {
            showHud("Enable Accessibility Service first.", autoHideMs = 2500)
            return
        }

        agentRunning = true
        showHud("Aries: $goal")
        speak("On it.")

        thread {
            val history = mutableListOf<String>()
            val personality = prefs.getString(
                "personality_prompt",
                "Be cool, helpful, sharp, and concise."
            ).orEmpty()
            val useVision = prefs.getBoolean("vision_enabled", true)

            for (step in 1..15) {
                if (!agentRunning) break

                val (screenText, targets) = service.readScreen()
                val screenshot = if (useVision) {
                    setHudVisibleForShot(false)
                    Thread.sleep(150)
                    val shot = service.captureScreenshotBase64()
                    setHudVisibleForShot(true)
                    shot
                } else null

                val action = try {
                    askGemini(apiKey, personality, goal, screenText, history, screenshot)
                } catch (e: Exception) {
                    showHud("Error: ${e.message}", autoHideMs = 3000)
                    speak("Ran into an error.")
                    break
                }

                val act = action.optString("action")
                val reason = action.optString("reason")
                if (reason.isNotEmpty() && act != "done") {
                    showHud(reason)
                    speak(reason)
                }

                when (act) {
                    "done" -> {
                        val msg = action.optString("message", "Done.")
                        showHud(msg, autoHideMs = 3500)
                        speak(msg)
                        break
                    }
                    "open_app" -> {
                        val name = action.optString("app").lowercase().trim()
                        val pkg = commonApps[name] ?: if (name.contains(".")) name else null
                        val intent = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
                        if (intent != null) {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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

            agentRunning = false
            startIdleLoopIfEnabled()
        }
    }

    private fun askGemini(
        apiKey: String,
        personality: String,
        goal: String,
        screenText: String,
        history: List<String>,
        screenshotBase64: String?
    ): JSONObject {
        val systemPrompt = """
            You are Aries, an AI that controls an Android phone step by step.
            Personality for your "reason" and "message" text: $personality

            Reply with ONLY one JSON object matching one of these actions:
            - {"action": "open_app", "app": "<app name>", "reason": "<short in-character status>"}
            - {"action": "tap", "id": <int>, "reason": "<short in-character status>"}
            - {"action": "type", "id": <int>, "text": "<string>", "reason": "<short in-character status>"}
            - {"action": "scroll", "direction": "up"|"down", "reason": "<short in-character status>"}
            - {"action": "back", "reason": "<short in-character status>"}
            - {"action": "home", "reason": "<short in-character status>"}
            - {"action": "wait", "reason": "<short in-character status>"}
            - {"action": "done", "message": "<short in-character reply>"}
        """.trimIndent()

        val userPrompt = "Goal: $goal\nPrevious steps:\n" +
            (if (history.isEmpty()) "None" else history.takeLast(8).joinToString("\n")) +
            "\n\n$screenText"

        val parts = JSONArray().put(JSONObject().put("text", userPrompt))
        if (!screenshotBase64.isNullOrEmpty()) {
            parts.put(JSONObject().put("inline_data", JSONObject().apply {
                put("mime_type", "image/jpeg")
                put("data", screenshotBase64)
            }))
        }

        val body = JSONObject().apply {
            put("system_instruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", parts)
            }))
            put("generationConfig", JSONObject().apply {
                put("responseMimeType", "application/json")
                put("temperature", 0.1)
            })
        }

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
            connectTimeout = 15000
            readTimeout = 25000
        }

        OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
        val code = conn.responseCode
        val responseText = (if (code in 200..299) conn.inputStream else conn.errorStream)
            .bufferedReader().use { it.readText() }

        if (code !in 200..299) throw RuntimeException("HTTP $code")

        val json = JSONObject(responseText)
        val text = json.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")

        return JSONObject(text)
    }

    override fun onDestroy() {
        isRunning = false
        agentRunning = false
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        try { wm.removeView(orbView) } catch (_: Exception) {}
        try { wm.removeView(centerHud) } catch (_: Exception) {}
        super.onDestroy()
    }
}
