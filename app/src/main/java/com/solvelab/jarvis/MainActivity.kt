package com.solvelab.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Setup + control screen. Built in code so the project stays small. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var a11yBtn: Button
    private lateinit var modelBtn: Button
    private lateinit var startBtn: Button

    private val bg = Color.parseColor("#0B1220")
    private val card = Color.parseColor("#132033")
    private val accent = Color.parseColor("#29B6F6")
    private val textCol = Color.parseColor("#E1F5FE")
    private val dim = Color.parseColor("#90A4AE")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        window.statusBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(40))
            setBackgroundColor(bg)
        }

        root.addView(TextView(this).apply {
            text = "J.A.R.V.I.S."
            textSize = 32f
            setTextColor(accent)
            typeface = Typeface.create("sans-serif-light", Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0.15f
        })
        status = TextView(this).apply {
            text = if (JarvisService.running) "Online" else "Offline"
            setTextColor(dim); textSize = 14f; gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(18))
        }
        root.addView(status)

        // ---- Main controls
        startBtn = button("") { toggleService() }
        root.addView(startBtn)
        root.addView(button("🎙  Talk now") {
            if (!JarvisService.running) startJarvis()
            JarvisService.send(this, JarvisService.ACTION_LISTEN)
        })
        val typed = input("Or type a command (for testing)", false)
        root.addView(typed)
        root.addView(button("Send typed command") {
            val t = typed.text.toString().trim()
            if (t.isNotEmpty()) {
                if (!JarvisService.running) startJarvis()
                JarvisService.send(this, JarvisService.ACTION_TEXT, t)
                typed.setText("")
            }
        })

        // ---- Setup
        root.addView(header("Setup (do these once)"))
        root.addView(button("1. Allow microphone, contacts, calls & notifications") { askPermissions() })
        a11yBtn = button("") {
            Toast.makeText(this, "Find \"Jarvis phone control\" and switch it on", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        root.addView(a11yBtn)
        modelBtn = button("") { downloadModel() }
        root.addView(modelBtn)
        root.addView(button("4. (Optional) Let Jarvis run in background without being killed") {
            Toast.makeText(this, "Set Jarvis battery usage to \"Unrestricted\"", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:$packageName")))
        })

        // ---- Settings
        root.addView(header("Settings"))
        root.addView(label("Gemini API key (stays only on this phone)"))
        val key = input("Paste your key from aistudio.google.com", true).apply { setText(prefs.apiKey) }
        root.addView(key)
        root.addView(label("Your name (how Jarvis addresses you)"))
        val name = input("Sir", false).apply { setText(prefs.userName) }
        root.addView(name)
        root.addView(label("Command language: en-IN, en-US, en-GB or ur-PK"))
        val lang = input("en-IN", false).apply { setText(prefs.language) }
        root.addView(lang)
        root.addView(label("Gemini model"))
        val model = input("gemini-flash-latest", false).apply { setText(prefs.model) }
        root.addView(model)
        val wakeBox = check("Wake word: say \"Jarvis\" to activate", prefs.wakeWordEnabled)
        root.addView(wakeBox)
        val confirmBox = check("Ask me before sending messages or calling", prefs.confirmBeforeSending)
        root.addView(confirmBox)
        root.addView(button("Save settings") {
            prefs.apiKey = key.text.toString()
            prefs.userName = name.text.toString()
            prefs.language = lang.text.toString()
            prefs.model = model.text.toString()
            prefs.wakeWordEnabled = wakeBox.isChecked
            prefs.confirmBeforeSending = confirmBox.isChecked
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            if (JarvisService.running) {
                JarvisService.send(this, JarvisService.ACTION_STOP)
                startBtn.postDelayed({ startJarvis() }, 600)
            }
        })

        root.addView(TextView(this).apply {
            text = "Try: \"Jarvis… open YouTube and play Atif Aslam songs\", \"Jarvis… WhatsApp Ali that I'm on my way\", " +
                "\"Jarvis… torch on\", \"Jarvis… set an alarm for 6:30 am\", \"Jarvis… what's on my screen?\""
            setTextColor(dim); textSize = 13f
            setPadding(0, dp(20), 0, 0)
        })

        setContentView(ScrollView(this).apply { setBackgroundColor(bg); addView(root) })
    }

    override fun onResume() {
        super.onResume()
        JarvisService.statusListener = { s -> runOnUiThread { status.text = s } }
        refreshButtons()
    }

    override fun onPause() {
        JarvisService.statusListener = null
        super.onPause()
    }

    private fun refreshButtons() {
        startBtn.text = if (JarvisService.running) "⏻  Stop Jarvis" else "⏻  Start Jarvis"
        a11yBtn.text = if (JarvisAccessibility.isOn()) "2. Phone control: ON ✓" else "2. Turn on phone control (Accessibility)"
        modelBtn.text = if (WakeWord.isModelReady(this)) "3. Wake word ready ✓" else "3. Download \"Jarvis\" wake word (40 MB, once)"
    }

    private fun toggleService() {
        if (JarvisService.running) JarvisService.send(this, JarvisService.ACTION_STOP)
        else startJarvis()
        startBtn.postDelayed({ refreshButtons() }, 500)
    }

    private fun startJarvis() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions(); return
        }
        if (prefs.apiKey.isBlank()) Toast.makeText(this, "Add your Gemini API key in Settings below", Toast.LENGTH_LONG).show()
        JarvisService.send(this, JarvisService.ACTION_START)
        startBtn.postDelayed({ refreshButtons() }, 500)
    }

    private fun askPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), 7)
    }

    private fun downloadModel() {
        if (WakeWord.isModelReady(this)) return
        modelBtn.isEnabled = false
        Thread {
            try {
                WakeWord.downloadModel(this) { pct -> runOnUiThread { modelBtn.text = "Downloading… $pct%" } }
                runOnUiThread {
                    Toast.makeText(this, "Wake word ready! Restart Jarvis.", Toast.LENGTH_LONG).show()
                    if (JarvisService.running) {
                        JarvisService.send(this, JarvisService.ACTION_STOP)
                        startBtn.postDelayed({ startJarvis() }, 600)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Download failed: ${e.message}", Toast.LENGTH_LONG).show() }
            }
            runOnUiThread { modelBtn.isEnabled = true; refreshButtons() }
        }.start()
    }

    // ---- small UI helpers
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(14).toFloat() }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 15f
        setTextColor(textCol)
        background = rounded(card)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        setOnClickListener { onClick() }
    }

    private fun header(t: String) = TextView(this).apply {
        text = t; textSize = 18f; setTextColor(accent)
        setPadding(0, dp(26), 0, dp(4))
    }

    private fun label(t: String) = TextView(this).apply {
        text = t; textSize = 13f; setTextColor(dim)
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun input(hint: String, secret: Boolean) = EditText(this).apply {
        this.hint = hint
        setHintTextColor(dim); setTextColor(textCol)
        background = rounded(card)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
    }

    private fun check(t: String, on: Boolean) = CheckBox(this).apply {
        text = t; isChecked = on; setTextColor(textCol)
        buttonTintList = android.content.res.ColorStateList.valueOf(accent)
        setPadding(dp(6), dp(10), 0, dp(4))
        visibility = View.VISIBLE
    }
}
