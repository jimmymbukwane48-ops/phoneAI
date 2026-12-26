package com.example.phoneai2

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var memoryView: TextView

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        toast(if (granted) "Mic permission granted!" else "Mic permission denied")
    }

    private data class Preset(val name: String, val colorHex: String, val prompt: String)

    private val presets = listOf(
        Preset("Chill", "#7C3AED", "Be chill, friendly, and casual. Keep replies super short and natural. Never call the user boss."),
        Preset("JARVIS", "#06B6D4", "Be a sharp, calm, futuristic AI assistant. Keep replies concise and natural. Never call the user boss."),
        Preset("Dry", "#F59E0B", "Be playfully dry, witty, and mildly sarcastic, but always helpful and brief. Never call the user boss."),
        Preset("Minimal", "#10B981", "Ultra-short, zero fluff. Max 5 words per reply.")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("phone_ai", Context.MODE_PRIVATE)
        val density = resources.displayMetrics.density

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D0F14"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (36 * density).toInt(), (20 * density).toInt(), (36 * density).toInt())
        }
        scroll.addView(root)

        fun sectionTitle(label: String): TextView = TextView(this).apply {
            text = label
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, (20 * density).toInt(), 0, (6 * density).toInt())
        }

        val header = TextView(this).apply {
            text = "ARIES"
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            letterSpacing = 0.14f
        }
        val subtitle = TextView(this).apply {
            text = "Your on-device AI assistant"
            textSize = 13f
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, 0, 0, (16 * density).toInt())
        }
        root.addView(header)
        root.addView(subtitle)

        // API Key
        root.addView(sectionTitle("GEMINI API KEY"))
        val apiKeyInput = EditText(this).apply {
            hint = "Paste Gemini API Key"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            setText(prefs.getString("api_key", ""))
        }
        root.addView(apiKeyInput)

        // Permissions
        root.addView(sectionTitle("SETUP (ONE TIME)"))
        root.addView(Button(this).apply {
            text = "1. Enable Accessibility Service"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })
        root.addView(Button(this).apply {
            text = "2. Allow Overlay (Orb & Center Text)"
            setOnClickListener {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        })
        root.addView(Button(this).apply {
            text = "3. Allow Microphone"
            setOnClickListener {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        })

        // Modes
        root.addView(sectionTitle("MODES"))
        val voiceBtn = Button(this).apply {
            fun syncLabel() {
                val on = prefs.getBoolean("voice_enabled", true)
                text = if (on) "Voice: ON (Speaks + Floating Text)" else "Voice: OFF (Silent Floating Text)"
            }
            syncLabel()
            setOnClickListener {
                val next = !prefs.getBoolean("voice_enabled", true)
                prefs.edit().putBoolean("voice_enabled", next).apply()
                syncLabel()
                refreshOverlay()
            }
        }
        val visionBtn = Button(this).apply {
            fun syncLabel() {
                val on = prefs.getBoolean("vision_enabled", true)
                text = if (on) "Smart Vision (Auto): ON" else "Smart Vision (Auto): OFF"
            }
            syncLabel()
            setOnClickListener {
                val next = !prefs.getBoolean("vision_enabled", true)
                prefs.edit().putBoolean("vision_enabled", next).apply()
                syncLabel()
            }
        }
        val idleBtn = Button(this).apply {
            fun syncLabel() {
                val on = prefs.getBoolean("idle_wake", false)
                text = if (on) "Idle \"Aries\" Listener: ON" else "Idle \"Aries\" Listener: OFF"
            }
            syncLabel()
            setOnClickListener {
                val next = !prefs.getBoolean("idle_wake", false)
                prefs.edit().putBoolean("idle_wake", next).apply()
                syncLabel()
                refreshOverlay()
            }
        }
        root.addView(voiceBtn)
        root.addView(visionBtn)
        root.addView(idleBtn)

        // Voice tuning
        root.addView(sectionTitle("VOICE TUNING"))
        val currentPitch = prefs.getFloat("voice_pitch", 1.0f)
        val pitchLabel = TextView(this).apply {
            text = String.format(Locale.US, "Voice Pitch: %.2fx", currentPitch)
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        val pitchBar = SeekBar(this).apply {
            max = 90 // 0.60x to 1.50x
            progress = ((currentPitch - 0.6f) * 100f).toInt().coerceIn(0, 90)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = 0.6f + progress / 100f
                    pitchLabel.text = String.format(Locale.US, "Voice Pitch: %.2fx", v)
                    prefs.edit().putFloat("voice_pitch", v).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }

        val currentSpeed = prefs.getFloat("voice_speed", 1.05f)
        val speedLabel = TextView(this).apply {
            text = String.format(Locale.US, "Voice Speed: %.2fx", currentSpeed)
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(0, (8 * density).toInt(), 0, 0)
        }
        val speedBar = SeekBar(this).apply {
            max = 90 // 0.70x to 1.60x
            progress = ((currentSpeed - 0.7f) * 100f).toInt().coerceIn(0, 90)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = 0.7f + progress / 100f
                    speedLabel.text = String.format(Locale.US, "Voice Speed: %.2fx", v)
                    prefs.edit().putFloat("voice_speed", v).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        root.addView(pitchLabel)
        root.addView(pitchBar)
        root.addView(speedLabel)
        root.addView(speedBar)

        // Personality
        root.addView(sectionTitle("PERSONALITY & MOOD COLOR"))
        val personalityInput = EditText(this).apply {
            hint = "Describe how Aries should talk..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
            minLines = 2
            setText(prefs.getString("personality_prompt", presets[0].prompt))
        }

        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in presets) {
            presetRow.addView(Button(this).apply {
                text = p.name
                textSize = 11f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(4, 4, 4, 8)
                }
                background = GradientDrawable().apply {
                    cornerRadius = 18 * density
                    setColor(Color.parseColor(p.colorHex))
                }
                setOnClickListener {
                    personalityInput.setText(p.prompt)
                    prefs.edit()
                        .putString("personality_prompt", p.prompt)
                        .putString("accent_color", p.colorHex)
                        .apply()
                    refreshOverlay()
                    toast("${p.name} mode active!")
                }
            })
        }
        root.addView(presetRow)
        root.addView(personalityInput)
        root.addView(Button(this).apply {
            text = "Save Custom Personality"
            setOnClickListener {
                val custom = personalityInput.text.toString().trim()
                if (custom.isNotEmpty()) {
                    prefs.edit().putString("personality_prompt", custom).apply()
                    refreshOverlay()
                    toast("Personality saved!")
                }
            }
        })

        // Memory viewer
        root.addView(sectionTitle("ARIES MEMORY"))
        memoryView = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#D1D5DB"))
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        root.addView(memoryView)
        root.addView(Button(this).apply {
            text = "Clear Saved Memories"
            setOnClickListener {
                prefs.edit().putString("memories", "").apply()
                updateMemoryView()
                toast("Memories cleared.")
            }
        })

        // Launch / Stop Aries
        root.addView(sectionTitle("CONTROL"))
        val controlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controlRow.addView(Button(this).apply {
            text = "Start Aries"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val key = apiKeyInput.text.toString().trim()
                if (key.isEmpty()) {
                    toast("Paste your Gemini API key first")
                    return@setOnClickListener
                }
                prefs.edit()
                    .putString("api_key", key)
                    .putString("personality_prompt", personalityInput.text.toString().trim())
                    .apply()
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    toast("Allow Overlay permission first (Step 2)")
                    return@setOnClickListener
                }
                val intent = Intent(this@MainActivity, AriesOverlayService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
                toast("Aries is live!")
            }
        })
        controlRow.addView(Button(this).apply {
            text = "Stop Aries"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                stopService(Intent(this@MainActivity, AriesOverlayService::class.java))
                toast("Aries stopped.")
            }
        })
        root.addView(controlRow)

        // Quick test command
        root.addView(sectionTitle("QUICK COMMAND"))
        val testInput = EditText(this).apply {
            hint = "e.g. What's my battery? or Remember..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7280"))
        }
        root.addView(testInput)
        root.addView(Button(this).apply {
            text = "Send Command to Aries"
            setOnClickListener {
                val goal = testInput.text.toString().trim()
                if (goal.isEmpty()) return@setOnClickListener
                val key = apiKeyInput.text.toString().trim()
                if (key.isNotEmpty()) prefs.edit().putString("api_key", key).apply()
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    toast("Allow Overlay permission first")
                    return@setOnClickListener
                }
                val intent = Intent(this@MainActivity, AriesOverlayService::class.java).apply {
                    action = "RUN_GOAL"
                    putExtra("goal", goal)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            }
        })

        setContentView(scroll)
        updateMemoryView()
    }

    override fun onResume() {
        super.onResume()
        updateMemoryView()
    }

    private fun updateMemoryView() {
        val prefs = getSharedPreferences("phone_ai", Context.MODE_PRIVATE)
        val mem = prefs.getString("memories", "").orEmpty().trim()
        memoryView.text = if (mem.isEmpty()) "Nothing saved yet. Say \"Aries, remember...\"" else mem
    }

    private fun refreshOverlay() {
        if (AriesOverlayService.isRunning) {
            startService(Intent(this, AriesOverlayService::class.java).apply {
                action = "REFRESH"
            })
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
