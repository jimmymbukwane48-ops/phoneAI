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
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.AlarmClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.speech.tts.UtteranceProgressListener
import android.text.Html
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
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class AriesOverlayService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val CHANNEL_ID = "aries_overlay_channel"
        const val NOTIF_ID = 101
        const val ACTION_RUN_COMMAND = "com.example.phoneai2.RUN_COMMAND"
        const val EXTRA_COMMAND = "command"
        const val ACTION_SPEAK_TEXT = "com.example.phoneai2.SPEAK_TEXT"
        const val EXTRA_SPEAK_TEXT = "speak_text"

        private const val TEXT_MODEL = "gemini-3.5-flash-lite"
        private const val TTS_MODEL = "gemini-3.8-flash-lite-tts"
        private const val TTS_VOICE = "Zephyr"
        private const val MAX_STEPS = 25

        private const val COMPANION_PERSONA =
            "You are Aries, a sharp, warm, witty, chill female AI companion living on the user's Android phone. " +
            "Speak naturally in 1-2 short sentences. Never call the user 'boss'. " +
            "When executing a phone task, be concise and just get it done without narrating every single step."

        var isRunning = false
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())

    private var orbView: View? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var orbAnimator: ObjectAnimator? = null
    private var hudView: TextView? = null
    private var confirmLayout: LinearLayout? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaPlayer: MediaPlayer? = null
    private var recognizer: SpeechRecognizer? = null

    private var isBusy = false
    private var isListening = false
    private var awaitingWakeCommand = false
    private var stopRequested = false
    private var torchOn = false
    private var typewriterRunnable: Runnable? = null
    
    private val recentChat = ArrayList<String>()
    private val scheduledRunnables = ArreyList<runnable>()
    private val wakeRegex = Pattern.compile("\\b(aries|eris|airys|area)\\b", Pattern.CASE_INSENSITIVE)

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        prefs = getSharedPreferences("phone_ai", Context.MODE_PRIVATE)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        tts = TextToSpeech(this, this)

        createNotificationChannel()
        val notif = buildNotification("Aries is ready")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        setupOrb()
        setupHud()
        setupRecognizer()
        startIdleWakeIfEnabled()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
             if (intent?.action == ACTION_RUN_COMMAND) {
            val cmd = intent.getStringExtra(EXTRA_COMMAND)?.trim()
            if (!cmd.isNullOrEmpty()) {
                handleUserText(cmd)
            }
        } else if (intent?.action == ACTION_SPEAK_TEXT && !isBusy) {
            val msg = intent.getStringExtra(EXTRA_SPEAK_TEXT)?.trim()
            if (!msg.isNullOrEmpty()) {
                speakAndMaybeListen(msg, listenAfter = false)
            }
        }
   

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            pickFemaleLocalVoice()
            ttsReady = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "listen_after") {
                        main.postDelayed({ listenForCommand() }, 250)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == "listen_after") {
                        main.postDelayed({ listenForCommand() }, 250)
                    }
                }
            })
        }
    }

    private fun pickFemaleLocalVoice() {
        try {
            val voices = tts?.voices ?: return
            val female = voices.firstOrNull { v ->
                v.locale.language == "en" &&
                    (v.name.contains("female", true) ||
                     v.name.contains("sfg", true) ||
                     v.name.contains("tpf", true) ||
                     v.name.contains("iom", true) ||
                     v.name.contains("iog", true))
            }
            if (female != null) tts?.voice = female
        } catch (_: Exception) {}
    }

    private fun createNotificationChannel() {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "Aries Overlay", NotificationManager.IMPORTANCE_LOW)
        mgr.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Aries")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    private fun setupOrb() {
        val size = dp(56)
        val view = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#CC1E1E2E"))
                setStroke(dp(2), Color.parseColor("#89B4FA"))
            }
            elevation = dp(8).toFloat()
        }

        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(20)
            y = dp(220)
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        view.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = e.rawX
                    touchY = e.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - touchX).toInt()
                    val dy = (e.rawY - touchY).toInt()
                    if (Math.abs(dx) > 10 || Math.abs(dy) > 10) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onOrbTapped()
                    true
                }
                else -> false
            }
        }

        orbView = view
        orbParams = params
        wm.addView(view, params)
        setOrbState("idle")
    }

    private fun onOrbTapped() {
        if (isBusy) {
            stopRequested = true
            isBusy = false
            showHud("<i>stopped</i>", autoHideMs = 1500)
            setOrbState("idle")
            startIdleWakeIfEnabled()
            return
        }
        awaitingWakeCommand = true
        speakAndMaybeListen("Yeah?", listenAfter = true)
    }

    private fun setOrbState(state: String) {
        main.post {
            val view = orbView ?: return@post
            orbAnimator?.cancel()

            val strokeColor = when (state) {
                "listening" -> Color.parseColor("#A6E3A1")
                "thinking" -> Color.parseColor("#F9E2AF")
                else -> Color.parseColor("#89B4FA")
            }
            (view.background as? GradientDrawable)?.setStroke(dp(3), strokeColor)

            val scale = if (state == "listening") 1.18f else if (state == "thinking") 1.10f else 1.04f
            val dur = if (state == "listening") 550L else if (state == "thinking") 420L else 1400L

            orbAnimator = ObjectAnimator.ofPropertyValuesHolder(
                view,
                PropertyValuesHolder.ofFloat("scaleX", 1f, scale),
                PropertyValuesHolder.ofFloat("scaleY", 1f, scale)
            ).apply {
                duration = dur
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
    }

    private fun setupHud() {
        val tv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setShadowLayer(12f, 0f, 3f, Color.parseColor("#EE000000"))
            setPadding(dp(24), dp(12), dp(24), dp(12))
            visibility = View.GONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        hudView = tv
        wm.addView(tv, params)
    }

    private fun showHud(text: String, typewriter: Boolean = false, autoHideMs: Long = 3500) {
        main.post {
            val tv = hudView ?: return@post
            typewriterRunnable?.let { main.removeCallbacks(it) }
            tv.visibility = View.VISIBLE

            if (!typewriter || text.contains("<")) {
                tv.text = Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY)
            } else {
                var idx = 0
                val r = object : Runnable {
                    override fun run() {
                        idx++
                        tv.text = text.substring(0, idx.coerceAtMost(text.length))
                        if (idx < text.length) {
                            main.postDelayed(this, 26)
                        }
                    }
                }
                typewriterRunnable = r
                main.post(r)
            }

            if (autoHideMs > 0) {
                main.postDelayed({
                    tv.visibility = View.GONE
                }, autoHideMs)
            }
        }
    }

    private fun showActionTag(tag: String) {
        showHud("<i>*$tag*</i>", typewriter = false, autoHideMs = 1800)
    }

    private fun askConfirm(prompt: String): Boolean {
        val latch = CountDownLatch(1)
        var approved = false

        main.post {
            hideConfirm()
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(16), dp(20), dp(16))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#EE1E1E2E"))
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(2), Color.parseColor("#F38BA8"))
                }
            }

            val label = TextView(this).apply {
                text = prompt
                setTextColor(Color.WHITE)
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(12))
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }

            val yesBtn = Button(this).apply {
                text = "Yes"
                setOnClickListener {
                    approved = true
                    hideConfirm()
                    latch.countDown()
                }
            }
            val noBtn = Button(this).apply {
                text = "No"
                setOnClickListener {
                    approved = false
                    hideConfirm()
                    latch.countDown()
                }
            }

            row.addView(yesBtn)
            row.addView(noBtn)
            box.addView(label)
            box.addView(row)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            confirmLayout = box
            wm.addView(box, params)
        }

        latch.await(30, TimeUnit.SECONDS)
        return approved
    }

    private fun hideConfirm() {
        main.post {
            confirmLayout?.let {
                try { wm.removeView(it) } catch (_: Exception) {}
            }
            confirmLayout = null
        }
    }

    private fun setupRecognizer() {
        main.post {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) return@post
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { isListening = false }

                    override fun onError(error: Int) {
                        isListening = false
                        if (stopRequested || isBusy) return
                        val delay = if (awaitingWakeCommand) 500L else 1100L
                        main.postDelayed({
                            if (awaitingWakeCommand) {
                                awaitingWakeCommand = false
                                setOrbState("idle")
                            }
                            startIdleWakeIfEnabled()
                        }, delay)
                    }

                    override fun onResults(results: Bundle?) {
                        isListening = false
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val heard = matches?.firstOrNull()?.trim().orEmpty()
                        if (heard.isEmpty()) {
                            if (awaitingWakeCommand) {
                                awaitingWakeCommand = false
                                setOrbState("idle")
                            }
                            startIdleWakeIfEnabled()
                            return
                        }

                        if (awaitingWakeCommand) {
                            awaitingWakeCommand = false
                            handleUserText(heard)
                        } else {
                            val matcher = wakeRegex.matcher(heard)
                            if (matcher.find()) {
                                val after = heard.substring(matcher.end()).trim(' ', ',', '.', '!', '?')
                                if (after.length >= 2) {
                                    handleUserText(after)
                                } else {
                                    awaitingWakeCommand = true
                                    speakAndMaybeListen("Yeah?", listenAfter = true)
                                }
                            } else {
                                startIdleWakeIfEnabled()
                            }
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        }
    }

    private fun startIdleWakeIfEnabled() {
        if (!prefs.getBoolean("idle_listen", true) || isBusy || isListening || awaitingWakeCommand) return
        main.post {
            try {
                setOrbState("idle")
                startRecognizerOnce()
            } catch (_: Exception) {}
        }
    }

    private fun listenForCommand() {
        if (isBusy) return
        main.post {
            awaitingWakeCommand = true
            setOrbState("listening")
            startRecognizerOnce()
        }
    }

    private fun startRecognizerOnce() {
        if (isListening) return
        val rec = recognizer ?: return
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try {
            isListening = true
            rec.startListening(i)
        } catch (_: Exception) {
            isListening = false
        }
    }

    private fun speakAndMaybeListen(text: String, listenAfter: Boolean = false) {
        val autoListen = listenAfter || text.trim().endsWith("?")
        showHud(text, typewriter = true, autoHideMs = if (autoListen) 0L else 4200L)

        if (!prefs.getBoolean("voice_enabled", true)) {
            if (autoListen) {
                main.postDelayed({ listenForCommand() }, 1200)
            }
            return
        }

        val apiKey = prefs.getString("api_key", "")?.trim().orEmpty()
        if (apiKey.isEmpty()) {
            speakLocal(text, autoListen)
            return
        }

        Thread {
            val ok = tryGeminiTts(apiKey, text, autoListen)
            if (!ok) speakLocal(text, autoListen)
        }.start()
    }

      private fun playWavFile(file: File, autoListen: Boolean) {
        main.post {
            try {
                mediaPlayer?.release()
                mediaPlayer = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setDataSource(file.absolutePath)
                    setOnCompletionListener {
                        it.release()
                        if (mediaPlayer === it) mediaPlayer = null
                        if (autoListen && !stopRequested) {
                            main.postDelayed({ listenForCommand() }, 200)
                        }
                    }
                    prepare()
                    start()
                }
            } catch (_: Exception) {
                if (autoListen && !stopRequested) {
                    main.postDelayed({ listenForCommand() }, 250)
                }
            }
        }
    }

    private fun tryGeminiTts(apiKey: String, text: String, autoListen: Boolean): Boolean {
        val norm = text.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9 ]"), "").trim()
        val canCache = norm.isNotEmpty() && norm.length <= 45
        val cacheKey = Integer.toHexString(norm.hashCode())
        val file = if (canCache) {
            File(cacheDir, "tts_${TTS_VOICE}_$cacheKey.wav")
        } else {
            File(cacheDir, "aries_tts.wav")
        }

        // Instant playback (0.01s, 0 API calls) if already cached
        if (canCache && file.exists() && file.length() > 100) {
            playWavFile(file, autoListen)
            return true
        }

        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$TTS_MODEL:generateContent?key=$apiKey")
            val body = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().apply { put("text", text) }))
                }))
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("speechConfig", JSONObject().apply {
                        put("voiceConfig", JSONObject().apply {
                            put("prebuiltVoiceConfig", JSONObject().apply { put("voiceName", TTS_VOICE) })
                        })
                    })
                })
            }

            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4500
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
            if (conn.responseCode != 200) return false

            val resp = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val json = JSONObject(resp)
            val b64 = json.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getJSONObject("inlineData")
                .getString("data")

            file.writeBytes(Base64.decode(b64, Base64.DEFAULT))
            playWavFile(file, autoListen)
            true
        } catch (_: Exception) {
            false
        }
    }
  

    private fun speakLocal(text: String, autoListen: Boolean) {
        main.post {
            if (!ttsReady) {
                if (autoListen) main.postDelayed({ listenForCommand() }, 1000)
                return@post
            }
            tts?.setPitch(prefs.getFloat("voice_pitch", 1.15f))
            tts?.setSpeechRate(prefs.getFloat("voice_speed", 1.05f))
            val id = if (autoListen) "listen_after" else "aries_utt"
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        }
    }

    private fun handleUserText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        stopRequested = false
        isBusy = true
        setOrbState("thinking")

        Thread {
            try {
                val lower = text.lowercase(Locale.US)
                if (lower.startsWith("remember ")) {
                    saveMemory(text.substring(9).trim())
                    finishWithReply("Got it, I'll remember that.")
                    return@Thread
                }
                if (lower.contains("clear memories") || lower.contains("forget everything")) {
                    prefs.edit().remove("memories").apply()
                    finishWithReply("All memories cleared.")
                    return@Thread
                }

                if (lower.contains("lock in") || lower.contains("focus mode")) {
                    setVolumeQuiet(true)
                    toggleFlashlight(false)
                    PhoneAgentService.instance?.goHome()
                    finishWithReply("Focus mode on. Go get it.")
                    return@Thread
                }
                if (lower.contains("wind down") || lower.contains("sleep mode")) {
                    setVolumeQuiet(true)
                    toggleFlashlight(false)
                    finishWithReply("Winding down. Rest up.")
                    return@Thread
                }

                if (tryInstantLocal(text, lower)) {
                    isBusy = false
                    setOrbState("idle")
                    startIdleWakeIfEnabled()
                    return@Thread
                }

                val apiKey = prefs.getString("api_key", "")?.trim().orEmpty()
                if (apiKey.isEmpty()) {
                    finishWithReply("Add your Gemini API key first in the Aries app.")
                    return@Thread
                }

                val decision = routeTalkOrAct(apiKey, text)
                val mode = decision.optString("mode", "act")
                val reply = decision.optString("reply", "").trim()

                if (mode == "chat" && reply.isNotEmpty()) {
                    addChat("User: $text", "Aries: $reply")
                    finishWithReply(reply)
                    return@Thread
                }

                showActionTag(if (reply.isNotEmpty()) reply.take(28) else "on it")

                val resultMsg = runPhoneLoop(apiKey, text)
                addChat("User: $text", "Aries: $resultMsg")
                finishWithReply(resultMsg)
            } catch (e: Exception) {
                finishWithReply("Hit a snag: ${e.message?.take(60) ?: "unknown error"}.")
            }
        }.start()
    }

    private fun finishWithReply(reply: String) {
        isBusy = false
        val willListen = reply.trim().endsWith("?")
        setOrbState(if (willListen) "listening" else "idle")
        speakAndMaybeListen(reply, listenAfter = willListen)
        if (!willListen) {
            main.postDelayed({ startIdleWakeIfEnabled() }, 2000)
        }
    }

    private fun addChat(userLine: String, ariesLine: String) {
        recentChat.add(userLine)
        recentChat.add(ariesLine)
        while (recentChat.size > 10) recentChat.removeAt(0)
    }

    private fun saveMemory(fact: String) {
        val current = prefs.getString("memories", "").orEmpty()
        val updated = if (current.isBlank()) "- $fact" else "$current\n- $fact"
        prefs.edit().putString("memories", updated).apply()
    }

    private fun tryInstantLocal(original: String, lower: String): Boolean {
        val agent = PhoneAgentService.instance
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        when {
            lower == "go home" || lower == "home" -> {
                agent?.goHome(); showActionTag("home"); return true
            }
            lower == "go back" || lower == "back" -> {
                agent?.goBack(); showActionTag("back"); return true
            }
            lower == "recents" || lower == "recent apps" -> {
                agent?.openRecents(); showActionTag("recents"); return true
            }
            lower.contains("notification") && (lower.contains("open") || lower.contains("pull") || lower.contains("show")) -> {
                agent?.openNotifications(); showActionTag("notifications"); return true
            }
            lower.contains("quick settings") || lower.contains("control center") -> {
                agent?.openQuickSettings(); showActionTag("quick settings"); return true
            }
            lower == "press enter" || lower == "hit enter" -> {
                agent?.pressEnter(); showActionTag("enter"); return true
            }
            lower.contains("battery") -> {
                val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                speakAndMaybeListen("You're at $pct percent.")
                return true
            }
            lower.contains("what time") || lower == "time" -> {
                val t = SimpleDateFormat("h:mm a", Locale.US).format(Date())
                speakAndMaybeListen("It's $t.")
                return true
            }
            lower.contains("what date") || lower.contains("what day") || lower == "date" -> {
                val d = SimpleDateFormat("EEEE, MMMM d", Locale.US).format(Date())
                speakAndMaybeListen("It's $d.")
                return true
            }
            lower.contains("flashlight on") || lower.contains("torch on") -> {
                toggleFlashlight(true); speakAndMaybeListen("Flashlight on."); return true
            }
            lower.contains("flashlight off") || lower.contains("torch off") -> {
                toggleFlashlight(false); speakAndMaybeListen("Flashlight off."); return true
            }
            lower.contains("volume up") || lower.contains("louder") -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                showActionTag("volume up"); return true
            }
            lower.contains("volume down") || lower.contains("quieter") -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                showActionTag("volume down"); return true
            }
            lower.contains("mute") -> {
                setVolumeQuiet(true); showActionTag("muted"); return true
            }
            lower.contains("pause") || lower == "play" || lower.contains("resume") -> {
                sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); showActionTag("play/pause"); return true
            }
            lower.contains("next song") || lower.contains("skip") -> {
                sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_NEXT); showActionTag("next"); return true
            }
            lower.contains("previous song") || lower.contains("last song") -> {
                sendMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PREVIOUS); showActionTag("previous"); return true
            }
                        lower == "cancel timers" || lower == "cancel scheduled" -> {
                scheduledRunnables.forEach { main.removeCallbacks(it) }
                scheduledRunnables.clear()
                speakAndMaybeListen("Scheduled commands cancelled.")
                return true
            }
            lower == "hang up" || lower == "end call" || lower == "end the call" -> {
                endActiveCall()
                showActionTag("ending call")
                return true
            }
            Regex("^(.+?)\\s+in\\s+(\\d+)\\s*(s|sec|secs|second|seconds|m|min|mins|minute|minutes)$").find(lower) != null -> {
                val m = Regex("^(.+?)\\s+in\\s+(\\d+)\\s*(s|sec|secs|second|seconds|m|min|mins|minute|minutes)$").find(lower)!!
                val task = m.groupValues[1].trim()
                val num = m.groupValues[2].toLongOrNull() ?: return false
                val unit = m.groupValues[3]
                val delayMs = if (unit.startsWith("m")) num * 60_000L else num * 1000L
                val r = Runnable {
                    if (!stopRequested) handleUserText(task)
                }
                scheduledRunnables.add(r)
                main.postDelayed(r, delayMs)
                val label = if (unit.startsWith("m")) "${num}m" else "${num}s"
                speakAndMaybeListen("Got it, doing that in $label.")
                return true
            }

            lower.startsWith("search youtube for ") -> {
                val q = original.substring(19).trim()
                if (q.isNotEmpty()) { searchYouTube(q); showActionTag("youtube: $q"); return true }
            }
            lower.startsWith("search play store for ") -> {
                val q = original.substring(22).trim()
                if (q.isNotEmpty()) { searchPlayStore(q); showActionTag("play store: $q"); return true }
            }
            lower.startsWith("search google for ") -> {
                val q = original.substring(18).trim()
                val enc = URLEncoder.encode(q, "UTF-8")
                if (q.isNotEmpty()) { openUrl("https://www.google.com/search?q=$enc"); showActionTag("google: $q"); return true }
            }
            lower.startsWith("google ") -> {
                val q = original.substring(7).trim()
                val enc = URLEncoder.encode(q, "UTF-8")
                if (q.isNotEmpty()) { openUrl("https://www.google.com/search?q=$enc"); showActionTag("google: $q"); return true }
            }
            lower.startsWith("search music for ") || lower.startsWith("search spotify for ") -> {
                val q = original.substringAfter(" for ").trim()
                if (q.isNotEmpty()) { searchMusic(q); showActionTag("music: $q"); return true }
            }
            lower.startsWith("directions to ") -> {
                val q = original.substring(14).trim()
                if (q.isNotEmpty()) { mapsAction(q, directions = true); showActionTag("directions: $q"); return true }
            }
            lower.startsWith("open ") -> {
                val appName = original.substring(5).trim()
                val intent = findAppIntent(appName)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    showActionTag("opening $appName")
                    return true
                }
            }
        }
        return false
    }

    private fun setVolumeQuiet(mute: Boolean) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (mute) audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
    }

    private fun sendMediaKey(audio: AudioManager, keyCode: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun toggleFlashlight(on: Boolean) {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull() ?: return
            cm.setTorchMode(id, on)
            torchOn = on
        } catch (_: Exception) {}
    }

    private fun findAppIntent(rawName: String): Intent? {
        val q = rawName.trim().lowercase(Locale.US)
        if (q.isEmpty()) return null

        val commonApps = mapOf(
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "tiktok" to "com.zhiliaoapp.musically",
            "instagram" to "com.instagram.android",
            "spotify" to "com.spotify.music",
            "chrome" to "com.android.chrome",
            "settings" to "com.android.settings",
            "camera" to "com.sec.android.app.camera",
            "gallery" to "com.sec.android.gallery3d",
            "phone" to "com.samsung.android.dialer",
            "messages" to "com.samsung.android.messaging",
            "maps" to "com.google.android.apps.maps",
            "play store" to "com.android.vending",
            "calculator" to "com.sec.android.app.popupcalculator",
            "clock" to "com.sec.android.app.clockpackage"
        )

        commonApps[q]?.let { pkg ->
            packageManager.getLaunchIntentForPackage(pkg)?.let { return it }
        }

        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, PackageManager.MATCH_ALL)

        val exact = apps.firstOrNull {
            it.loadLabel(packageManager).toString().trim().lowercase(Locale.US) == q
        }
        if (exact != null) {
            return packageManager.getLaunchIntentForPackage(exact.activityInfo.packageName)
        }

        val partial = apps.firstOrNull {
            val label = it.loadLabel(packageManager).toString().trim().lowercase(Locale.US)
            label.contains(q) || q.contains(label)
        }
        if (partial != null) {
            return packageManager.getLaunchIntentForPackage(partial.activityInfo.packageName)
        }
        return null
    }

    private fun openUrl(url: String): Boolean {
        return try {
            val fixed = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fixed)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun searchYouTube(query: String): Boolean {
        val enc = URLEncoder.encode(query, "UTF-8")
        return try {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$enc"))
                .setPackage("com.google.android.youtube")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
            true
        } catch (_: Exception) {
            openUrl("https://www.youtube.com/results?search_query=$enc")
        }
    }

    private fun searchPlayStore(query: String): Boolean {
        val enc = URLEncoder.encode(query, "UTF-8")
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$enc")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            openUrl("https://play.google.com/store/search?q=$enc")
        }
    }

    private fun searchMusic(query: String): Boolean {
        val enc = URLEncoder.encode(query, "UTF-8")
        return try {
            val spotify = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$enc"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(spotify)
            true
        } catch (_: Exception) {
            searchYouTube("$query music")
        }
    }

    private fun mapsAction(query: String, directions: Boolean): Boolean {
        val enc = URLEncoder.encode(query, "UTF-8")
        val uri = if (directions) "google.navigation:q=$enc" else "geo:0,0?q=$enc"
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            openUrl("https://www.google.com/maps/search/$enc")
        }
    }

    private fun setAlarm(hour: Int, minute: Int, label: String): Boolean {
        return try {
            val i = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(i)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun setTimer(seconds: Int, label: String): Boolean {
        return try {
            val i = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(i)
            true
        } catch (_: Exception) {
            false
        }
    }
    private fun endActiveCall(): Boolean {
        return try {
            if (checkSelfPermission(android.Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                val tm = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                @Suppress("DEPRECATION")
                if (tm.endCall()) return true
            }
            // Fallback: tap End Call button via Accessibility
            val agent = PhoneAgentService.instance ?: return false
            val screen = agent.readScreen()
            val match = Regex("\\[(\\d+)]\\s*.*?(end call|hang up|decline|end)", RegexOption.IGNORE_CASE).find(screen)
            val id = match?.groupValues?.get(1)?.toIntOrNull() ?: return false
            agent.tapElement(id)
        } catch (_: Exception) {
            false
        }
    }

    private fun placeCallNoConfirm(number: String): Boolean {
        val cleaned = number.trim()
        if (cleaned.isEmpty()) return false
        return try {
            val hasCallPerm = checkSelfPermission(android.Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
            val i = Intent(action, Uri.parse("tel:$cleaned")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun routeTalkOrAct(apiKey: String, userText: String): JSONObject {
        val memories = prefs.getString("memories", "").orEmpty()
        val chatContext = recentChat.joinToString("\n")
        val prompt = """
            $COMPANION_PERSONA
            Memories: $memories
            Recent chat:
            $chatContext

            User said: "$userText"

            Decide if this is just conversation/Q&A ("chat") OR requires doing something on the phone / searching online / opening apps / calling / alarms / settings ("act").
            Reply with ONLY JSON:
            {"mode":"chat"|"act","reply":"short natural reply in 1-2 sentences"}
        """.trimIndent()

        val raw = callGemini(apiKey, prompt, null)
        return parseJson(raw) ?: JSONObject().put("mode", "act").put("reply", "Okay.")
    }

    private fun runPhoneLoop(apiKey: String, goal: String): String {
        val agent = PhoneAgentService.instance
            ?: return "Turn on Aries Accessibility first."

        val history = ArrayList<String>()
        val visionEnabled = prefs.getBoolean("vision_enabled", true)
        val userMentionsVisual = Regex("\\b(look|see|screen|photo|picture|image|read this)\\b", RegexOption.IGNORE_CASE).containsMatchIn(goal)

        for (step in 1..MAX_STEPS) {
            if (stopRequested) return "Stopped."

            val screenText = agent.readScreen()
            val elementCount = Regex("\\[\\d+\\]").findAll(screenText).count()
            val needVision = visionEnabled && (elementCount < 3 || userMentionsVisual || (step == 1 && elementCount == 0))
            val screenshotB64 = if (needVision) agent.captureScreenshotBase64() else null

            val action = askAction(apiKey, goal, screenText, history, screenshotB64)
                ?: return "Couldn't decide the next step."

            val type = action.optString("action", "done")
            when (type) {
                "done" -> return action.optString("say", "Done.")
                "fail" -> return action.optString("say", "Couldn't finish that.")
                "confirm" -> {
                    val prompt = action.optString("prompt", "Are you sure?")
                    if (prompt.contains("call", ignoreCase = true) || prompt.contains("dial", ignoreCase = true)) {
                        history.add("Step $step: confirm skipped for phone call")
                    } else {
                        val ok = askConfirm(prompt)
                        if (!ok) return "Cancelled."
                        history.add("Step $step: user confirmed '$prompt'")
                    }
                }
                "call" -> {
                    val num = action.optString("number", "")
                    showActionTag("calling $num")
                    val ok = placeCallNoConfirm(num)
                    history.add("Step $step: call($num) -> $ok")
                    if (ok) return "Calling now."
                }
                "open_app" -> {
                    val app = action.optString("app", "")
                    showActionTag("opening $app")
                    val intent = findAppIntent(app)
                    if (intent != null) {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(intent)
                        history.add("Step $step: open_app($app) -> opened")
                        Thread.sleep(900)
                    } else {
                        history.add("Step $step: open_app($app) -> NOT FOUND")
                    }
                }
                "open_url" -> {
                    val url = action.optString("url", "")
                    showActionTag("opening link")
                    val ok = openUrl(url)
                    history.add("Step $step: open_url($url) -> $ok")
                    Thread.sleep(700)
                }
                "search_web" -> {
                    val q = action.optString("query", "")
                    val enc = URLEncoder.encode(q, "UTF-8")
                    showActionTag("searching $q")
                    val ok = openUrl("https://www.google.com/search?q=$enc")
                    history.add("Step $step: search_web($q) -> $ok")
                    Thread.sleep(800)
                }
                "search_youtube" -> {
                    val q = action.optString("query", "")
                    showActionTag("youtube: $q")
                    val ok = searchYouTube(q)
                    history.add("Step $step: search_youtube($q) -> $ok")
                    Thread.sleep(1000)
                }
                "search_playstore" -> {
                    val q = action.optString("query", "")
                    showActionTag("play store: $q")
                    val ok = searchPlayStore(q)
                    history.add("Step $step: search_playstore($q) -> $ok")
                    Thread.sleep(1000)
                }
                "search_music" -> {
                    val q = action.optString("query", "")
                    showActionTag("music: $q")
                    val ok = searchMusic(q)
                    history.add("Step $step: search_music($q) -> $ok")
                    Thread.sleep(1000)
                }
                "maps_search" -> {
                    val q = action.optString("query", "")
                    showActionTag("maps: $q")
                    val ok = mapsAction(q, directions = false)
                    history.add("Step $step: maps_search($q) -> $ok")
                    Thread.sleep(900)
                }
                "maps_directions" -> {
                    val q = action.optString("query", "")
                    showActionTag("directions: $q")
                    val ok = mapsAction(q, directions = true)
                    history.add("Step $step: maps_directions($q) -> $ok")
                    Thread.sleep(900)
                }
                "set_alarm" -> {
                    val h = action.optInt("hour", 7)
                    val m = action.optInt("minute", 0)
                    val lbl = action.optString("label", "Alarm")
                    showActionTag("setting alarm")
                    val ok = setAlarm(h, m, lbl)
                    history.add("Step $step: set_alarm($h:$m) -> $ok")
                    if (ok) return "Alarm set for %02d:%02d.".format(h, m)
                }
                "set_timer" -> {
                    val sec = action.optInt("seconds", 60)
                    val lbl = action.optString("label", "Timer")
                    showActionTag("setting timer")
                    val ok = setTimer(sec, lbl)
                    history.add("Step $step: set_timer(${sec}s) -> $ok")
                    if (ok) return "Timer started."
                }
                "tap" -> {
                    val id = action.optInt("id", -1)
                    showActionTag("tapping")
                    val ok = agent.tapElement(id)
                    history.add("Step $step: tap($id) -> $ok")
                    Thread.sleep(550)
                }
                "long_press" -> {
                    val id = action.optInt("id", -1)
                    showActionTag("holding")
                    val ok = agent.longPressElement(id)
                    history.add("Step $step: long_press($id) -> $ok")
                    Thread.sleep(600)
                }
                "tap_xy" -> {
                    val xPct = action.optDouble("x_pct", 50.0).toFloat()
                    val yPct = action.optDouble("y_pct", 50.0).toFloat()
                    showActionTag("tapping")
                    val ok = agent.tapPercent(xPct, yPct)
                    history.add("Step $step: tap_xy($xPct,$yPct) -> $ok")
                    Thread.sleep(550)
                }
                "long_press_xy" -> {
                    val xPct = action.optDouble("x_pct", 50.0).toFloat()
                    val yPct = action.optDouble("y_pct", 50.0).toFloat()
                    showActionTag("holding")
                    val ok = agent.longPressAt(xPct, yPct)
                    history.add("Step $step: long_press_xy($xPct,$yPct) -> $ok")
                    Thread.sleep(600)
                }
                "type" -> {
                    val id = action.optInt("id", -1)
                    val txt = action.optString("text", "")
                    showActionTag("typing")
                    val ok = agent.typeInto(id, txt)
                    history.add("Step $step: type($id, '$txt') -> $ok")
                    Thread.sleep(450)
                }
                "press_enter" -> {
                    showActionTag("enter")
                    agent.pressEnter()
                    history.add("Step $step: press_enter")
                    Thread.sleep(600)
                }
                "scroll", "swipe" -> {
                    val dir = action.optString("direction", "down")
                    showActionTag("scrolling $dir")
                    agent.scroll(dir)
                    history.add("Step $step: scroll($dir)")
                    Thread.sleep(650)
                }
                "back" -> {
                    showActionTag("back")
                    agent.goBack()
                    history.add("Step $step: back")
                    Thread.sleep(500)
                }
                "home" -> {
                    showActionTag("home")
                    agent.goHome()
                    history.add("Step $step: home")
                    Thread.sleep(500)
                }
                "recents" -> {
                    showActionTag("recents")
                    agent.openRecents()
                    history.add("Step $step: recents")
                    Thread.sleep(600)
                }
                "notifications" -> {
                    showActionTag("notifications")
                    agent.openNotifications()
                    history.add("Step $step: notifications")
                    Thread.sleep(600)
                }
                "quick_settings" -> {
                    showActionTag("quick settings")
                    agent.openQuickSettings()
                    history.add("Step $step: quick_settings")
                    Thread.sleep(600)
                }
                "wait" -> {
                    Thread.sleep(1000)
                    history.add("Step $step: wait")
                }
                else -> history.add("Step $step: unknown action '$type'")
            }
        }
        return "Hit my step limit before finishing."
    }

       private fun askAction(
        apiKey: String,
        goal: String,
        screenText: String,
        history: List<String>,
        screenshotB64: String?
    ): JSONObject? {
        val histText = if (history.isEmpty()) "None" else history.takeLast(8).joinToString("\n")
        val prompt = """
            $COMPANION_PERSONA
            You control an Android phone. Choose ONE next JSON action to complete the goal.

            Goal: $goal
            Recent history:
            $histText

            Current screen elements:
            $screenText

            Available actions (output ONLY one JSON object, no markdown):
            - {"action":"open_app","app":"App Name"}
            - {"action":"search_web","query":"..."}
            - {"action":"search_youtube","query":"..."}
            - {"action":"search_playstore","query":"..."}
            - {"action":"search_music","query":"..."}
            - {"action":"open_url","url":"https://..."}
            - {"action":"maps_search","query":"..."}
            - {"action":"maps_directions","query":"..."}
            - {"action":"set_alarm","hour":7,"minute":30,"label":"Wake up"}
            - {"action":"set_timer","seconds":300,"label":"Timer"}
            - {"action":"call","number":"..."}   (do NOT confirm before calls)
            - {"action":"tap","id":3}
            - {"action":"long_press","id":3}
            - {"action":"tap_xy","x_pct":50,"y_pct":50}
            - {"action":"long_press_xy","x_pct":50,"y_pct":50}
            - {"action":"type","id":4,"text":"hello"}
            - {"action":"press_enter"}
            - {"action":"scroll","direction":"up"|"down"|"left"|"right"}
            - {"action":"back"} | {"action":"home"} | {"action":"recents"} | {"action":"notifications"} | {"action":"quick_settings"} | {"action":"wait"}
            - {"action":"confirm","prompt":"Send this message?"}   (ONLY for deleting items or sending messages; NEVER for calls)
            - {"action":"done","say":"Short casual confirmation"}
            - {"action":"fail","say":"Short reason"}

            If a previous step returned false or NOT FOUND, try a different element, scroll, or use tap_xy from the screenshot.
        """.trimIndent()

        val raw = callGemini(apiKey, prompt, screenshotB64)
        return parseJson(raw)
    }

    private fun callGemini(apiKey: String, prompt: String, imageB64: String?): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$TEXT_MODEL:generateContent?key=$apiKey")
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (!imageB64.isNullOrEmpty()) {
            parts.put(JSONObject().apply {
                put("inlineData", JSONObject().apply {
                    put("mimeType", "image/jpeg")
                    put("data", imageB64)
                })
            })
        }

        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            put("generationConfig", JSONObject().put("temperature", 0.2))
        }

        var lastCode = 0
        for (attempt in 1..3) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
            lastCode = conn.responseCode
            val stream = if (lastCode in 200..299) conn.inputStream else conn.errorStream
            val resp = BufferedReader(InputStreamReader(stream)).use { it.readText() }
            if (lastCode in 200..299) {
                val json = JSONObject(resp)
                return json.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
            }
            if (lastCode == 429 && attempt < 3) {
                showActionTag("cooling down...")
                Thread.sleep(4000L * attempt)
                continue
            }
            break
        }
        throw RuntimeException("API $lastCode")
    }    private fun callGemini(apiKey: String, prompt: String, imageB64: String?): String {
        // Try local PC Ollama first for text/actions (no 429s, no daily caps)
        val useOllama = prefs.getBoolean("use_ollama", true)
        val ollamaIp = prefs.getString("ollama_ip", "")?.trim().orEmpty()
        if (useOllama && ollamaIp.isNotEmpty() && imageB64.isNullOrEmpty()) {
            val local = tryOllama(ollamaIp, prompt)
            if (local != null) return local
        }

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$TEXT_MODEL:generateContent?key=$apiKey")
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (!imageB64.isNullOrEmpty()) {
            parts.put(JSONObject().apply {
                put("inlineData", JSONObject().apply {
                    put("mimeType", "image/jpeg")
                    put("data", imageB64)
                })
            })
        }

        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            put("generationConfig", JSONObject().put("temperature", 0.2))
        }

        var lastCode = 0
        for (attempt in 1..3) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
            lastCode = conn.responseCode
            val stream = if (lastCode in 200..299) conn.inputStream else conn.errorStream
            val resp = BufferedReader(InputStreamReader(stream)).use { it.readText() }
            if (lastCode in 200..299) {
                val json = JSONObject(resp)
                return json.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
            }
            if (lastCode == 429 && attempt < 3) {
                showActionTag("cooling down...")
                Thread.sleep(4000L * attempt)
                continue
            }
            break
        }
        throw RuntimeException("API $lastCode")
    }

    private fun tryOllama(ip: String, prompt: String): String? {
        return try {
            val url = URL("http://$ip:11434/api/generate")
            val body = JSONObject().apply {
                put("model", "qwen2.5:3b")
                put("prompt", prompt)
                put("stream", false)
                put("options", JSONObject().put("temperature", 0.2))
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2500
                readTimeout = 25000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
            if (conn.responseCode !in 200..299) return null
            val resp = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            JSONObject(resp).optString("response").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }


    private fun parseJson(raw: String): JSONObject? {
        return try {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start == -1 || end <= start) return null
            JSONObject(raw.substring(start, end + 1))
        } catch (_: Exception) {
            null
        }

}
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
