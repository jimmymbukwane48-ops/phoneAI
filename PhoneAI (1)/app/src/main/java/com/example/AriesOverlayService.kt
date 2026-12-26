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

    private val recentChat = mutableListOf<String>()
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
                if (goal.isNotEmpty()) routeAndRun(goal)
            }
            "STOP" -> {
                agentRunning = false
                showHud("Stopped.", autoHideMs = 1000)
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
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notif = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Aries is active")
            .setContentText("Tap the orb or say \"Aries\"")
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
                cornerRadius = 26 * density
                setColor(Color.parseColor("#E60F1117"))
                setStroke((1.5f * density).toInt(), getAccentColor())
            }
        }

        hudParams = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.84).toInt(),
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
            showHud("Stopped.", autoHideMs = 900)
            speak("Stopped.")
            return
        }
        awaitingCommand = true
        showHud("Yeah?")
        speak("Yeah?")
        mainHandler.postDelayed({ startListeningOnce() }, 450)
    }

    private val hideHudRunnable = Runnable {
        centerHud.animate().alpha(0f).setDuration(220).withEndAction {
            centerHud.visibility = View.GONE
        }.start()
    }

    private fun showHud(text: String, autoHideMs: Long = 0L) {
        mainHandler.post {
            mainHandler.removeCallbacks(hideHudRunnable)
            centerHud.text = text
            centerHud.visibility = View.VISIBLE
            centerHud.animate().alpha(1f).setDuration(150).start()
            if (autoHideMs > 0L) {
                mainHandler.postDelayed(hideHudRunnable, autoHideMs)
            }
        }
    }

    private fun hideHudNow() {
        mainHandler.post {
            mainHandler.removeCallbacks(hideHudRunnable)
            centerHud.visibility = View.GONE
            centerHud.alpha = 0f
        }
    }

    private fun setOrbVisible(visible: Boolean) {
        mainHandler.post {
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
        mainHandler.postDelayed({ startListeningOnce() }, 400)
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
                                hideHudNow()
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
            routeAndRun(cleaned)
            return
        }

        val match = wakeRegex.find(lower)
        if (match != null) {
            val command = lower.substring(match.range.last + 1).trim()
            if (command.isEmpty()) {
                awaitingCommand = true
                showHud("Yeah?")
                speak("Yeah?")
                mainHandler.postDelayed({ startListeningOnce() }, 500)
            } else {
                routeAndRun(command)
            }
        } else {
            startIdleLoopIfEnabled()
        }
    }

    private fun wantsVision(goal: String, elementCount: Int): Boolean {
        val g = goal.lowercase(Locale.getDefault())
        val visualCue = g.contains("look") || g.contains("see") || g.contains("screen") ||
            g.contains("photo") || g.contains("picture") || g.contains("image") || g.contains("read this")
        return visualCue || elementCount < 3
    }

    private fun routeAndRun(goal: String) {
        if (agentRunning) return
        val prefs = getPrefs()
        val apiKey = prefs.getString("api_key", "").orEmpty().trim()
        if (apiKey.isEmpty()) {
            showHud("Add your API key.", autoHideMs = 2000)
            return
        }

        agentRunning = true
        val personality = prefs.getString(
            "personality_prompt",
            "Be cool, sharp, concise, and natural. Never call the user boss."
        ).orEmpty()

        thread {
            val route = try {
                askRouter(apiKey, personality, goal)
            } catch (_: Exception) {
                showHud("Something went wrong.", autoHideMs = 2000)
                speak("Something went wrong.")
                agentRunning = false
                startIdleLoopIfEnabled()
                return@thread
            }

            if (route.optString("mode") == "talk") {
                val reply = route.optString("reply", "Done.").trim()
                recentChat.add("User: $goal")
                recentChat.add("Aries: $reply")
                if (recentChat.size > 12) {
                    repeat(2) { recentChat.removeAt(0) }
                }
                val readMs = (2500L + reply.length * 45L).coerceIn(2800L, 9000L)
                showHud(reply, autoHideMs = readMs)
                speak(reply)
                agentRunning = false
                startIdleLoopIfEnabled()
                return@thread
            }

            // Action mode: crisp confirmation, then execute silently & fast
            val service = PhoneAgentService.instance
            if (service == null) {
                showHud("Enable Accessibility first.", autoHideMs = 2200)
                speak("Enable Accessibility first.")
                agentRunning = false
                startIdleLoopIfEnabled()
                return@thread
            }

            showHud("Okay.", autoHideMs = 700)
            speak("Okay.")
            recentChat.add("User: $goal")
            runPhoneLoop(apiKey, personality, goal, service, prefs.getBoolean("vision_enabled", true))
            agentRunning = false
            startIdleLoopIfEnabled()
        }
    }

    private fun runPhoneLoop(
        apiKey: String,
        personality: String,
        goal: String,
        service: PhoneAgentService,
        visionAllowed: Boolean
    ) {
        val history = mutableListOf<String>()

        for (step in 1..15) {
            if (!agentRunning) break

            val (screenText, targets) = service.readScreen()
            val screenshot = if (visionAllowed && wantsVision(goal, targets.size)) {
                hideHudNow()
                setOrbVisible(false)
                Thread.sleep(100)
                val shot = service.captureScreenshotBase64()
                setOrbVisible(true)
                shot
            } else null

            val action = try {
                askAction(apiKey, personality, goal, screenText, history, screenshot)
            } catch (_: Exception) {
                showHud("Something went wrong.", autoHideMs = 2000)
                speak("Something went wrong.")
                break
            }

            when (action.optString("action")) {
                "done" -> {
                    val msg = action.optString("message", "").trim()
                    if (msg.isNotEmpty()) {
                        recentChat.add("Aries: $msg")
                        showHud(msg, autoHideMs = 2400)
                        speak(msg)
                    }
                    break
                }
                "open_app" -> {
                    val name = action.optString("app").lowercase().trim()
                    val pkg = commonApps[name] ?: if (name.contains(".")) name else null
                    val intent = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
                    if (intent != null) {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(intent)
                        Thread.sleep(900)
                    } else {
                        history.add("Could not find app: $name")
                    }
                }
                "tap" -> {
                    targets[action.optInt("id")]?.let { service.tapElement(it) }
                    Thread.sleep(450)
                }
                "type" -> {
                    targets[action.optInt("id")]?.let {
                        service.tapElement(it)
                        Thread.sleep(250)
                        service.typeInto(it, action.optString("text"))
                    }
                    Thread.sleep(450)
                }
                "scroll" -> {
                    service.scroll(action.optString("direction", "down"))
                    Thread.sleep(450)
                }
                "back" -> {
                    service.goBack()
                    Thread.sleep(400)
                }
                "home" -> {
                    service.goHome()
                    Thread.sleep(400)
                }
                "wait" -> Thread.sleep(800)
            }

            history.add("$step. $action")
        }
    }

    private fun askRouter(apiKey: String, personality: String, goal: String): JSONObject {
        val systemPrompt = """
            You are Aries, a smart AI assistant living on an Android phone.
            Personality: $personality
            Do NOT call the user boss unless the personality explicitly asks for it.

            Decide if the user wants to TALK (question, chat, math, advice, joke, info)
            or ACT (control the phone: open app, tap, search, call, message, scroll, settings, look at screen).

            Reply with ONLY one JSON object:
            - {"mode": "talk", "reply": "<concise natural answer, 1-2 sentences max>"}
            - {"mode": "act"}
        """.trimIndent()

        val contextBlock = if (recentChat.isEmpty()) "None" else recentChat.takeLast(8).joinToString("\n")
        val userPrompt = "Recent conversation:\n$contextBlock\n\nUser said: $goal"
        return callGemini(apiKey, systemPrompt, userPrompt, null)
    }

    private fun askAction(
        apiKey: String,
        personality: String,
        goal: String,
        screenText: String,
        history: List<String>,
        screenshotBase64: String?
    ): JSONObject {
        val systemPrompt = """
            You are Aries, an Android automation AI.
            Style for final "message" only: $personality
            Do NOT call the user boss unless the style explicitly asks for it.

            Reply with ONLY one JSON object:
            - {"action": "open_app", "app": "<app name>"}
            - {"action": "tap", "id": <int>}
            - {"action": "type", "id": <int>, "text": "<string>"}
            - {"action": "scroll", "direction": "up"|"down"}
            - {"action": "back"}
            - {"action": "home"}
            - {"action": "wait"}
            - {"action": "done", "message": "<very short reply, max 8 words>"}
        """.trimIndent()

        val userPrompt = "Goal: $goal\nPrevious steps:\n" +
            (if (history.isEmpty()) "None" else history.takeLast(8).joinToString("\n")) +
            "\n\n$screenText"
        return callGemini(apiKey, systemPrompt, userPrompt, screenshotBase64)
    }

    private fun callGemini(
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64: String?
    ): JSONObject {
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
                put("temperature", 0.2)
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
