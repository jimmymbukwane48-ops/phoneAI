package com.example.phoneai2

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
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
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

class AriesOverlayService : Service() {

    companion object {
        var isRunning = false
            private set
        const val CHANNEL_ID = "aries_idle_channel"
        const val NOTIF_ID = 101

        private const val COMPANION_PERSONA =
            "You are Aries, a sharp, warm, witty female AI companion who lives on the user's phone. " +
            "Talk like a real, chill close friend—casual, expressive, a little playful, genuinely caring, and concise (1-2 short sentences). " +
            "Never sound robotic, never repeat filler phrases, and never call the user boss."
    }

    private lateinit var wm: WindowManager
    private lateinit var orbView: TextView
    private lateinit var centerHud: TextView
    private lateinit var confirmRow: LinearLayout
    private lateinit var confirmYesBtn: Button
    private lateinit var confirmNoBtn: Button
    private lateinit var orbParams: WindowManager.LayoutParams
    private lateinit var hudParams: WindowManager.LayoutParams
    private lateinit var confirmParams: WindowManager.LayoutParams

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaPlayer: MediaPlayer? = null
    private var orbAnimator: ObjectAnimator? = null
    private var typeRunnable: Runnable? = null

    private val recentChat = mutableListOf<String>()
    @Volatile private var agentRunning = false
    @Volatile private var listeningActive = false
    @Volatile private var awaitingCommand = false

    private val model = "gemini-3.5-flash-lite"
    private val ttsModel = "gemini-3.8-flash-lite-tts"
    private val voiceName = "Aoede" // Try: Callirrhoe, Despina, Zephyr, Leda, Sulafat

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
        "phone" to "com.samsung.android.dialer",
        "tiktok" to "com.zhiliaoapp.musically",
        "instagram" to "com.instagram.android",
        "capcut" to "com.lemon.lvoverseas",
        "roblox" to "com.roblox.client",
        "snapchat" to "com.snapchat.android",
        "telegram" to "org.telegram.messenger",
        "facebook" to "com.facebook.katana",
        "twitter" to "com.twitter.android",
        "x" to "com.twitter.android",
        "netflix" to "com.netflix.mediaclient",
        "reddit" to "com.reddit.frontpage",
        "gallery" to "com.sec.android.gallery3d",
        "files" to "com.sec.android.app.myfiles",
        "calendar" to "com.samsung.android.calendar",
        "notes" to "com.samsung.android.app.notes"
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        startForegroundNotification()
        initTts()
        createOverlays()
        setOrbState("idle")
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
                awaitingCommand = false
                setOrbState("idle")
                showHud("*stopped*", italic = true, autoHideMs = 1000)
                speak("Okay, stopping.")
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
            .setContentTitle("Aries is around")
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
                try {
                    val femaleVoice = tts?.voices?.firstOrNull { v ->
                        val n = v.name.lowercase(Locale.getDefault())
                        v.locale.language == Locale.getDefault().language &&
                            (n.contains("female") || n.contains("sfg") || n.contains("tpd") ||
                                n.contains("ena") || n.contains("eng-gbr-f") || n.contains("usa-f"))
                    }
                    if (femaleVoice != null) tts?.voice = femaleVoice
                } catch (_: Exception) {}
                ttsReady = true
            }
        }
    }

    private fun getPrefs() = getSharedPreferences("phone_ai", Context.MODE_PRIVATE)

    private fun getAccentColor(): Int {
        return try {
            Color.parseColor(getPrefs().getString("accent_color", "#EC4899"))
        } catch (_: Exception) {
            Color.parseColor("#EC4899")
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
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            alpha = 0f
            visibility = View.GONE
            setShadowLayer(16f, 0f, 3f, Color.BLACK)
            setPadding((16 * density).toInt(), (8 * density).toInt(), (16 * density).toInt(), (8 * density).toInt())
        }

        hudParams = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.88).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        confirmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        confirmYesBtn = Button(this).apply {
            text = "Yes"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 20 * density
                setColor(Color.parseColor("#10B981"))
            }
        }
        confirmNoBtn = Button(this).apply {
            text = "No"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 20 * density
                setColor(Color.parseColor("#EF4444"))
            }
        }
        val btnParams = LinearLayout.LayoutParams((96 * density).toInt(), (42 * density).toInt()).apply {
            setMargins((8 * density).toInt(), 0, (8 * density).toInt(), 0)
        }
        confirmRow.addView(confirmYesBtn, btnParams)
        confirmRow.addView(confirmNoBtn, btnParams)

        confirmParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            y = (72 * density).toInt()
        }

        wm.addView(orbView, orbParams)
        wm.addView(centerHud, hudParams)
        wm.addView(confirmRow, confirmParams)
    }

    private fun setOrbState(state: String) {
        mainHandler.post {
            orbAnimator?.cancel()
            val (scaleMax, duration, strokeWidth) = when (state) {
                "listening" -> Triple(1.18f, 550L, 4f)
                "thinking" -> Triple(1.10f, 380L, 3.5f)
                else -> Triple(1.06f, 1800L, 2.5f)
            }
            val density = resources.displayMetrics.density
            (orbView.background as? GradientDrawable)?.setStroke((strokeWidth * density).toInt(), getAccentColor())
            val sx = PropertyValuesHolder.ofFloat("scaleX", 1f, scaleMax)
            val sy = PropertyValuesHolder.ofFloat("scaleY", 1f, scaleMax)
            orbAnimator = ObjectAnimator.ofPropertyValuesHolder(orbView, sx, sy).apply {
                this.duration = duration
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                start()
            }
        }
    }

    private fun applyTheme() {
        mainHandler.post {
            val density = resources.displayMetrics.density
            (orbView.background as? GradientDrawable)?.setStroke((2.5f * density).toInt(), getAccentColor())
        }
    }

    private fun onOrbTapped() {
        if (agentRunning) {
            agentRunning = false
            awaitingCommand = false
            setOrbState("idle")
            showHud("*stopped*", italic = true, autoHideMs = 900)
            speak("Stopped.")
            return
        }
        awaitingCommand = true
        setOrbState("listening")
        showHud("Yeah?")
        speak("Yeah?")
        mainHandler.postDelayed({ startListeningOnce() }, 650)
    }

    private val hideHudRunnable = Runnable {
        centerHud.animate().alpha(0f).setDuration(250).withEndAction {
            centerHud.visibility = View.GONE
            centerHud.text = ""
        }.start()
    }

    private fun showHud(text: String, italic: Boolean = false, typewriter: Boolean = true, autoHideMs: Long = 0L) {
        mainHandler.post {
            mainHandler.removeCallbacks(hideHudRunnable)
            typeRunnable?.let { mainHandler.removeCallbacks(it) }

            centerHud.setTypeface(null, if (italic) Typeface.ITALIC else Typeface.BOLD)
            centerHud.visibility = View.VISIBLE
            centerHud.alpha = 1f

            if (!typewriter || text.length <= 2) {
                centerHud.text = text
                if (autoHideMs > 0L) mainHandler.postDelayed(hideHudRunnable, autoHideMs)
                return@post
            }

            centerHud.text = ""
            var i = 0
            val runner = object : Runnable {
                override fun run() {
                    if (i <= text.length) {
                        centerHud.text = text.substring(0, i)
                        i++
                        mainHandler.postDelayed(this, 26L)
                    } else if (autoHideMs > 0L) {
                        mainHandler.postDelayed(hideHudRunnable, autoHideMs)
                    }
                }
            }
            typeRunnable = runner
            mainHandler.post(runner)
        }
    }

    private fun hideHudNow() {
        mainHandler.post {
            mainHandler.removeCallbacks(hideHudRunnable)
            typeRunnable?.let { mainHandler.removeCallbacks(it) }
            centerHud.visibility = View.GONE
            centerHud.alpha = 0f
            centerHud.text = ""
        }
    }

    private fun askUserConfirm(prompt: String): Boolean {
        val latch = CountDownLatch(1)
        var approved = false
        showHud(prompt, typewriter = true)
        speak(prompt)
        mainHandler.post {
            confirmRow.visibility = View.VISIBLE
            confirmYesBtn.setOnClickListener {
                approved = true
                confirmRow.visibility = View.GONE
                latch.countDown()
            }
            confirmNoBtn.setOnClickListener {
                approved = false
                confirmRow.visibility = View.GONE
                latch.countDown()
            }
        }
        latch.await(20, TimeUnit.SECONDS)
        mainHandler.post { confirmRow.visibility = View.GONE }
        return approved
    }

    private fun setOrbVisible(visible: Boolean) {
        mainHandler.post { orbView.visibility = if (visible) View.VISIBLE else View.GONE }
    }

    private fun speak(message: String) {
        val prefs = getPrefs()
        if (!prefs.getBoolean("voice_enabled", true) || message.isBlank()) return
        val apiKey = prefs.getString("api_key", "").orEmpty().trim()
        if (apiKey.isEmpty()) {
            speakLocal(message)
            return
        }

        thread {
            try {
                val body = JSONObject().apply {
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("parts", JSONArray().put(JSONObject().put("text", message)))
                    }))
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().apply {
                                    put("voiceName", voiceName)
                                })
                            })
                        })
                    })
                }

                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$ttsModel:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                    connectTimeout = 10000
                    readTimeout = 15000
                }

                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
                if (conn.responseCode !in 200..299) {
                    speakLocal(message)
                    return@thread
                }

                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val audioBase64 = JSONObject(resp)
                    .getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getJSONObject("inlineData")
                    .getString("data")

                val wavFile = File(cacheDir, "aries_tts.wav")
                wavFile.writeBytes(Base64.decode(audioBase64, Base64.DEFAULT))

                mainHandler.post {
                    try {
                        mediaPlayer?.release()
                        mediaPlayer = MediaPlayer().apply {
                            setDataSource(wavFile.absolutePath)
                            prepare()
                            start()
                        }
                    } catch (_: Exception) {
                        speakLocal(message)
                    }
                }
            } catch (_: Exception) {
                speakLocal(message)
            }
        }
    }

    private fun speakLocal(message: String) {
        val prefs = getPrefs()
        if (!ttsReady) return
        val pitch = prefs.getFloat("voice_pitch", 1.15f).coerceIn(0.6f, 1.5f)
        val rate = prefs.getFloat("voice_speed", 1.05f).coerceIn(0.7f, 1.6f)
        mainHandler.post {
            tts?.setPitch(pitch)
            tts?.setSpeechRate(rate)
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "aries_${System.currentTimeMillis()}")
        }
    }

    private fun finishReply(reply: String) {
        val readMs = (2400L + reply.length * 45L).coerceIn(2800L, 9000L)
        showHud(reply, autoHideMs = readMs)
        speak(reply)
        agentRunning = false

        if (reply.trimEnd().endsWith("?")) {
            awaitingCommand = true
            setOrbState("listening")
            val listenDelay = (1800L + reply.length * 60L).coerceIn(2000L, 6000L)
            mainHandler.postDelayed({
                if (!agentRunning && awaitingCommand) startListeningOnce()
            }, listenDelay)
        } else {
            setOrbState("idle")
            startIdleLoopIfEnabled()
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
                        override fun onReadyForSpeech(params: Bundle?) { listeningActive = true }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onError(error: Int) {
                            listeningActive = false
                            if (awaitingCommand) {
                                awaitingCommand = false
                                setOrbState("idle")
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
            setOrbState("idle")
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
                setOrbState("listening")
                showHud("Yeah?")
                speak("Yeah?")
                mainHandler.postDelayed({ startListeningOnce() }, 700)
            } else {
                routeAndRun(command)
            }
        } else {
            startIdleLoopIfEnabled()
        }
    }

    private fun tryLocalCommand(goal: String): String? {
        val g = goal.lowercase(Locale.getDefault()).trim()
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager

        // Instant enter / exit / navigation commands
        val service = PhoneAgentService.instance
        if (service != null) {
            if (g == "go home" || g == "home" || g == "home screen" || g == "exit" ||
                g == "exit app" || g == "close app" || g == "close this" || g == "get out") {
                service.goHome()
                return "*going home*"
            }
            if (g == "go back" || g == "back") {
                service.goBack()
                return "*back*"
            }
            if (g.contains("recent apps") || g == "recents" || g == "switch apps") {
                service.openRecents()
                return "*recents*"
            }
        }
        if (g.startsWith("open ") || g.startsWith("launch ") || g.startsWith("enter ")) {
            val appName = g.replaceFirst(Regex("^(open|launch|enter)\\s+"), "")
                .replace("the ", "").replace(" app", "").trim()
            val pkg = commonApps[appName]
            if (pkg != null) {
                packageManager.getLaunchIntentForPackage(pkg)?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(it)
                    return "*opening $appName*"
                }
            }
        }

        if (g.startsWith("remember that ") || g.startsWith("remember ")) {
            val note = goal.replaceFirst(Regex("(?i)^remember( that)?\\s+"), "").trim()
            if (note.isNotEmpty()) {
                val existing = getPrefs().getString("memories", "").orEmpty()
                val updated = if (existing.isEmpty()) "- $note" else "$existing\n- $note"
                getPrefs().edit().putString("memories", updated).apply()
                return "Got it, I'll remember that."
            }
        }
        if (g.contains("forget everything") || g.contains("clear memories") || g.contains("clear memory")) {
            getPrefs().edit().putString("memories", "").apply()
            return "All cleared."
        }

        if (g == "lock in" || g == "focus mode") {
            packageManager.getLaunchIntentForPackage("com.spotify.music")?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(it)
            }
            return "*locking in*"
        }
        if (g == "wind down" || g == "sleep mode") {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 2, 0)
            packageManager.getLaunchIntentForPackage("com.sec.android.app.clockpackage")?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(it)
            }
            return "*winding down*"
        }

        if (g.contains("battery")) {
            val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            return "You're at $pct%."
        }
        if (g.contains("what time") || g == "time") {
            return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
        }
        if (g.contains("what date") || g.contains("what day") || g == "date") {
            return SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date())
        }

        if (g.contains("flashlight on") || g.contains("torch on") || g == "light on") return setTorch(true)
        if (g.contains("flashlight off") || g.contains("torch off") || g == "light off") return setTorch(false)

        if (g.contains("volume up") || g.contains("louder")) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            return "*volume up*"
        }
        if (g.contains("volume down") || g.contains("quieter")) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            return "*volume down*"
        }
        if (g.contains("mute") && !g.contains("unmute")) {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            return "*muted*"
        }

        if (g.contains("pause") || g.contains("resume") || g.contains("play song") || g.contains("play music")) {
            sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            return "*media toggled*"
        }
        if (g.contains("next song") || g.contains("skip")) {
            sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_NEXT)
            return "*skipped*"
        }
        if (g.contains("previous song") || g.contains("last song")) {
            sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            return "*previous track*"
        }

        return null
    }

    private fun setTorch(on: Boolean): String {
        return try {
            val cm = getSystemService(CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull() ?: return "No flashlight found."
            cm.setTorchMode(id, on)
            if (on) "*flashlight on*" else "*flashlight off*"
        } catch (_: Exception) {
            "Couldn't toggle flashlight."
        }
    }

    private fun sendMediaKey(audio: AudioManager, keyCode: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun wantsVision(goal: String, elementCount: Int): Boolean {
        val g = goal.lowercase(Locale.getDefault())
        val visualCue = g.contains("look") || g.contains("see") || g.contains("screen") ||
            g.contains("photo") || g.contains("picture") || g.contains("image") || g.contains("read this")
        return visualCue || elementCount < 3
    }

    private fun routeAndRun(goal: String) {
        if (agentRunning) return

        val localReply = tryLocalCommand(goal)
        if (localReply != null) {
            val isTag = localReply.startsWith("*") && localReply.endsWith("*")
            showHud(localReply, italic = isTag, autoHideMs = 2200)
            if (!isTag) speak(localReply)
            setOrbState("idle")
            startIdleLoopIfEnabled()
            return
        }

        val prefs = getPrefs()
        val apiKey = prefs.getString("api_key", "").orEmpty().trim()
        if (apiKey.isEmpty()) {
            showHud("Add your API key.", autoHideMs = 2000)
            return
        }

        agentRunning = true
        setOrbState("thinking")
        val memories = prefs.getString("memories", "").orEmpty()

        thread {
            val route = try {
                askRouter(apiKey, memories, goal)
            } catch (_: Exception) {
                showHud("Something went wrong.", autoHideMs = 2000)
                speak("Something went wrong.")
                agentRunning = false
                setOrbState("idle")
                startIdleLoopIfEnabled()
                return@thread
            }

            if (route.optString("mode") == "talk") {
                val reply = route.optString("reply", "Done.").trim()
                recentChat.add("User: $goal")
                recentChat.add("Aries: $reply")
                if (recentChat.size > 14) repeat(2) { recentChat.removeAt(0) }
                finishReply(reply)
                return@thread
            }

            val service = PhoneAgentService.instance
            if (service == null) {
                showHud("Enable Accessibility first.", autoHideMs = 2200)
                speak("Enable Accessibility first.")
                agentRunning = false
                setOrbState("idle")
                startIdleLoopIfEnabled()
                return@thread
            }

            showHud("Okay.", autoHideMs = 700)
            speak("Okay.")
            recentChat.add("User: $goal")
            runPhoneLoop(apiKey, memories, goal, service, prefs.getBoolean("vision_enabled", true))
            if (agentRunning) {
                agentRunning = false
                setOrbState("idle")
                startIdleLoopIfEnabled()
            }
        }
    }

    private fun runPhoneLoop(
        apiKey: String,
        memories: String,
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
                askAction(apiKey, memories, goal, screenText, history, screenshot)
            } catch (_: Exception) {
                showHud("Something went wrong.", autoHideMs = 2000)
                speak("Something went wrong.")
                break
            }

            when (action.optString("action")) {
                "confirm" -> {
                    val prompt = action.optString("message", "Continue?")
                    if (!askUserConfirm(prompt)) {
                        showHud("*cancelled*", italic = true, autoHideMs = 1500)
                        speak("Cancelled.")
                        break
                    }
                    history.add("User confirmed: $prompt")
                }
                "done" -> {
                    val msg = action.optString("message", "").trim()
                    if (msg.isNotEmpty()) {
                        recentChat.add("Aries: $msg")
                        finishReply(msg)
                    }
                    break
                }
                "open_app" -> {
                    val name = action.optString("app").lowercase().trim()
                    showHud("*opening $name*", italic = true, autoHideMs = 1000)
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
                    showHud("*typing*", italic = true, autoHideMs = 1200)
                    targets[action.optInt("id")]?.let {
                        service.tapElement(it)
                        Thread.sleep(250)
                        service.typeInto(it, action.optString("text"))
                    }
                    Thread.sleep(400)
                }
                "scroll" -> {
                    showHud("*scrolling*", italic = true, autoHideMs = 700)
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

    private fun askRouter(apiKey: String, memories: String, goal: String): JSONObject {
        val memBlock = if (memories.isEmpty()) "None" else memories
        val systemPrompt = """
            $COMPANION_PERSONA
            Saved memories about the user:
            $memBlock

            Decide if the user wants to TALK (chat, question, math, advice, joke, info, follow-up reply)
            or ACT (control the phone: open app, enter, exit, close, tap, search, call, message, scroll, settings, look at screen).

            Reply with ONLY one JSON object:
            - {"mode": "talk", "reply": "<natural reply, 1-2 short sentences. End with ? only if you genuinely want an answer back.>"}
            - {"mode": "act"}
        """.trimIndent()

        val contextBlock = if (recentChat.isEmpty()) "None" else recentChat.takeLast(10).joinToString("\n")
        val userPrompt = "Recent conversation:\n$contextBlock\n\nUser said: $goal"
        return callGemini(apiKey, systemPrompt, userPrompt, null)
    }

    private fun askAction(
        apiKey: String,
        memories: String,
        goal: String,
        screenText: String,
        history: List<String>,
        screenshotBase64: String?
    ): JSONObject {
        val memBlock = if (memories.isEmpty()) "None" else memories
        val systemPrompt = """
            $COMPANION_PERSONA
            You are controlling the user's Android phone.
            Saved memories about the user:
            $memBlock

            Before dialing a call, sending a message, or deleting data, use "confirm" first.

            Reply with ONLY one JSON object:
            - {"action": "open_app", "app": "<app name>"}
            - {"action": "tap", "id": <int>}
            - {"action": "type", "id": <int>, "text": "<string>"}
            - {"action": "scroll", "direction": "up"|"down"}
            - {"action": "back"}
            - {"action": "home"}
            - {"action": "wait"}
            - {"action": "confirm", "message": "<short yes/no question>"}
            - {"action": "done", "message": "<very short natural reply, max 8 words>"}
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
                put("temperature", 0.35)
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
        orbAnimator?.cancel()
        typeRunnable?.let { mainHandler.removeCallbacks(it) }
        speechRecognizer?.destroy()
        mediaPlayer?.release()
        tts?.stop()
        tts?.shutdown()
        try { wm.removeView(orbView) } catch (_: Exception) {}
        try { wm.removeView(centerHud) } catch (_: Exception) {}
        try { wm.removeView(confirmRow) } catch (_: Exception) {}
        super.onDestroy()
    }
}
