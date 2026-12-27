package com.example.phoneai2

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var statusText: TextView
    private lateinit var memoryText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("phone_ai", Context.MODE_PRIVATE)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#11111B"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(36))
        }

        root.addView(TextView(this).apply {
            text = "Aries"
            textSize = 30f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#89B4FA"))
        })
        root.addView(TextView(this).apply {
            text = "Your phone companion • v3"
            textSize = 14f
            setTextColor(Color.parseColor("#A6ADC8"))
            setPadding(0, dp(2), 0, dp(14))
        })

        statusText = TextView(this).apply {
            text = "Status: checking..."
            textSize = 13f
            setTextColor(Color.parseColor("#CDD6F4"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = cardBg("#1E1E2E", "#313244")
        }
        root.addView(statusText, matchMarginBottom(16))

        val keyCard = makeCard()
        keyCard.addView(sectionLabel("Gemini API Key"))
        val apiInput = EditText(this).apply {
            hint = "Paste your Gemini API key"
            setHintTextColor(Color.parseColor("#6C7086"))
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("api_key", ""))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = cardBg("#11111B", "#45475A")
        }
        keyCard.addView(apiInput, matchMarginBottom(10))
        keyCard.addView(makeButton("Save API Key", "#89B4FA", "#11111B") {
            val k = apiInput.text.toString().trim()
            prefs.edit().putString("api_key", k).apply()
            toast(if (k.isEmpty()) "API key cleared" else "API key saved")
            refreshStatus()
        })         val ollamaCard = makeCard()
        ollamaCard.addView(sectionLabel("Local PC Brain (Ollama)"))
        ollamaCard.addView(makeSwitchRow("Use Ollama first (fallback to Gemini)", "use_ollama", true))
        val ollamaInput = EditText(this).apply {
            hint = "PC IPv4 (e.g. 192.168.1.15)"
            setHintTextColor(Color.parseColor("#6C7086"))
            setTextColor(Color.WHITE)
            setText(prefs.getString("ollama_ip", ""))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = cardBg("#11111B", "#45475A")
        }
        ollamaCard.addView(ollamaInput, matchMarginBottom(10))
        ollamaCard.addView(makeButton("Save Ollama IP", "#A6E3A1", "#11111B") {
            val ip = ollamaInput.text.toString().trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .substringBefore("/")
                .substringBefore(":")
            prefs.edit().putString("ollama_ip", ip).apply()
            ollamaInput.setText(ip)
            toast(if (ip.isEmpty()) "Ollama IP cleared" else "Ollama IP saved")
        })
        root.addView(ollamaCard, matchMarginBottom(14))

        root.addView(keyCard, matchMarginBottom(14))
        val ollamaCard = makeCard()
        ollamaCard.addView(sectionLabel("Local PC Brain (Ollama)"))
        ollamaCard.addView(makeSwitchRow("Use Ollama first (fallback to Gemini)", "use_ollama", true))
        val ollamaInput = EditText(this).apply {
            hint = "PC IPv4 (e.g. 192.168.1.15)"
            setHintTextColor(Color.parseColor("#6C7086"))
            setTextColor(Color.WHITE)
            setText(prefs.getString("ollama_ip", ""))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = cardBg("#11111B", "#45475A")
        }
        ollamaCard.addView(ollamaInput, matchMarginBottom(10))
        ollamaCard.addView(makeButton("Save Ollama IP", "#A6E3A1", "#11111B") {
            val ip = ollamaInput.text.toString().trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .substringBefore("/")
                .substringBefore(":")
            prefs.edit().putString("ollama_ip", ip).apply()
            ollamaInput.setText(ip)
            toast(if (ip.isEmpty()) "Ollama IP cleared" else "Ollama IP saved")
        })
        root.addView(ollamaCard, matchMarginBottom(14))

        val setupCard = makeCard()
        setupCard.addView(sectionLabel("Permissions & Setup"))
        setupCard.addView(makeButton("1. Enable Accessibility", "#313244", "#CDD6F4") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, matchMarginBottom(8))
        setupCard.addView(makeButton("2. Allow Draw Over Apps", "#313244", "#CDD6F4") {
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivity(i)
        }, matchMarginBottom(8))
        setupCard.addView(makeButton("3. Allow Microphone & Calling", "#313244", "#CDD6F4") {
        setupCard.addView(makeButton("4. Allow Notification Access", "#313244", "#CDD6F4") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
            val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CALL_PHONE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 42)
        })
        root.addView(setupCard, matchMarginBottom(14))

        val toggleCard = makeCard()
        toggleCard.addView(sectionLabel("Aries Settings"))
        toggleCard.addView(makeSwitchRow("Voice Replies (Aoede + fallback)", "voice_enabled", true))
        toggleCard.addView(makeSwitchRow("Smart Vision (Auto Screenshot)", "vision_enabled", true))
        toggleCard.addView(makeSwitchRow("Idle Wake Word (\"Aries\")", "idle_listen", true))
        root.addView(toggleCard, matchMarginBottom(14))
        toggleCard.addView(makeSwitchRow("Read Notifications Aloud", "read_notifs", true))

        val voiceCard = makeCard()
        voiceCard.addView(sectionLabel("Fallback Local Voice"))
        voiceCard.addView(TextView(this).apply {
            text = "Only used when Gemini neural voice is offline."
            textSize = 12f
            setTextColor(Color.parseColor("#6C7086"))
            setPadding(0, 0, 0, dp(8))
        })
        voiceCard.addView(makeSliderRow("Pitch", "voice_pitch", 1.15f, 0.7f, 1.6f))
        voiceCard.addView(makeSliderRow("Speed", "voice_speed", 1.05f, 0.7f, 1.5f))
        root.addView(voiceCard, matchMarginBottom(14))

        val startStopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val startBtn = makeButton("Start Aries", "#A6E3A1", "#11111B") { startAries() }
        val stopBtn = makeButton("Stop Aries", "#F38BA8", "#11111B") {
            stopService(Intent(this, AriesOverlayService::class.java))
            toast("Aries stopped")
            refreshStatus()
        }
        startStopRow.addView(startBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        startStopRow.addView(stopBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(6)
        })
        root.addView(startStopRow, matchMarginBottom(14))

        val cmdCard = makeCard()
        cmdCard.addView(sectionLabel("Quick Command"))
        val cmdInput = EditText(this).apply {
            hint = "e.g. open YouTube and search lo-fi"
            setHintTextColor(Color.parseColor("#6C7086"))
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = cardBg("#11111B", "#45475A")
        }
        cmdCard.addView(cmdInput, matchMarginBottom(10))
        cmdCard.addView(makeButton("Run Command", "#CBA6F7", "#11111B") {
            val cmd = cmdInput.text.toString().trim()
            if (cmd.isEmpty()) {
                toast("Type a command first")
                return@makeButton
            }
            val i = Intent(this, AriesOverlayService::class.java).apply {
                action = AriesOverlayService.ACTION_RUN_COMMAND
                putExtra(AriesOverlayService.EXTRA_COMMAND, cmd)
            }
            ContextCompat.startForegroundService(this, i)
            cmdInput.setText("")
            toast("Sent to Aries")
        })
        root.addView(cmdCard, matchMarginBottom(14))

        val memCard = makeCard()
        memCard.addView(sectionLabel("Long-Term Memory"))
        memoryText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#BAC2DE"))
            setPadding(0, dp(2), 0, dp(10))
        }
        memCard.addView(memoryText)
        memCard.addView(makeButton("Clear Memories", "#313244", "#F38BA8") {
            prefs.edit().remove("memories").apply()
            refreshMemories()
            toast("Memories cleared")
        })
        root.addView(memCard, matchMarginBottom(14))

        scroll.addView(root)
        setContentView(scroll)
        refreshStatus()
        refreshMemories()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshMemories()
    }

    private fun startAries() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Allow Draw Over Apps first")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Allow Microphone permission first")
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 42)
            return
        }
        ContextCompat.startForegroundService(this, Intent(this, AriesOverlayService::class.java))
        toast("Aries started")
        refreshStatus()
    }

    private fun refreshStatus() {
        val overlay = Settings.canDrawOverlays(this)
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val acc = PhoneAgentService.instance != null
        val key = !prefs.getString("api_key", "").isNullOrBlank()
        val running = AriesOverlayService.isRunning

        statusText.text =
            "Running: ${yn(running)}  •  Key: ${yn(key)}\n" +
            "Accessibility: ${yn(acc)}  •  Overlay: ${yn(overlay)}  •  Mic: ${yn(mic)}"
    }

    private fun refreshMemories() {
        val m = prefs.getString("memories", "").orEmpty().trim()
        memoryText.text = if (m.isEmpty()) "No memories saved yet. Say \"remember ...\" to Aries." else m
    }

    private fun yn(v: Boolean): String = if (v) "ON" else "OFF"

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = cardBg("#1E1E2E", "#313244")
    }

    private fun cardBg(fillHex: String, strokeHex: String): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor(fillHex))
        cornerRadius = dp(14).toFloat()
        setStroke(dp(1), Color.parseColor(strokeHex))
    }

    private fun sectionLabel(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(Color.parseColor("#CDD6F4"))
        setPadding(0, 0, 0, dp(8))
    }

    private fun makeButton(label: String, bgHex: String, textHex: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.parseColor(textHex))
            background = cardBg(bgHex, bgHex)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { onClick() }
        }

    private fun makeSwitchRow(label: String, prefKey: String, defaultValue: Boolean): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val tv = TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(Color.parseColor("#CDD6F4"))
        }
        val sw = Switch(this).apply {
            isChecked = prefs.getBoolean(prefKey, defaultValue)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(prefKey, checked).apply()
            }
        }
        row.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw)
        return row
    }

    private fun makeSliderRow(label: String, prefKey: String, defaultValue: Float, minVal: Float, maxVal: Float): LinearLayout {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }
        val current = prefs.getFloat(prefKey, defaultValue)
        val tv = TextView(this).apply {
            text = "$label: ${"%.2f".format(current)}x"
            textSize = 13f
            setTextColor(Color.parseColor("#BAC2DE"))
        }
        val sb = SeekBar(this).apply {
            max = 100
            progress = (((current - minVal) / (maxVal - minVal)) * 100f).toInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = minVal + (maxVal - minVal) * (progress / 100f)
                    tv.text = "$label: ${"%.2f".format(v)}x"
                    if (fromUser) prefs.edit().putFloat(prefKey, v).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        wrap.addView(tv)
        wrap.addView(sb)
        return wrap
    }

    private fun matchMarginBottom(dpBottom: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(dpBottom)
        }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
