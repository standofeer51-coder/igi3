package com.igi.assistant

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/** Экран настроек. Здесь нет кнопки «позвать Иджи»: он вызывается голосом или жестом. */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var heard: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float, color: Int): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setTextColor(color)
        t.setPadding(0, dp(6), 0, dp(6))
        return t
    }

    private fun button(s: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = s
        b.isAllCaps = false
        b.setOnClickListener { onClick() }
        return b
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(44), dp(20), dp(40))
        val scroll = ScrollView(this)
        scroll.setBackgroundColor(0xFF0B0D12.toInt())
        scroll.addView(root, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setContentView(scroll)

        val white = Color.WHITE
        val grey = 0xFFB7BECC.toInt()

        root.addView(text("Иджи", 30f, white))
        root.addView(text("Скажи «Иджи» или смахни двумя пальцами вправо по полосе у левого края.", 14f, grey))

        status = text("", 14f, white)
        root.addView(status)
        heard = text("", 13f, grey)
        root.addView(heard)

        root.addView(text("Настройка, по порядку", 18f, white))
        root.addView(button("1. Разрешить микрофон, уведомления, геолокацию") {
            val p = ArrayList<String>()
            p.add(Manifest.permission.RECORD_AUDIO)
            p.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            p.add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(p.toTypedArray(), 1)
        })
        root.addView(button("2. Разрешить показ поверх других окон") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(button("3. Выбрать Иджи ассистентом по умолчанию") {
            try {
                startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }
        })
        root.addView(button("4. Геолокация: разрешить всегда (для погоды)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })
        root.addView(button("5. Батарея: снять ограничения") {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })

        root.addView(text("Ключ Groq", 18f, white))
        val key = EditText(this)
        key.hint = "gsk_..."
        key.setTextColor(white)
        key.setHintTextColor(grey)
        key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        key.setText(Prefs.groqKey(this))
        key.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                Prefs.setGroqKey(this@MainActivity, s?.toString() ?: "")
            }
        })
        root.addView(key)

        root.addView(text("Громкость голоса Иджи", 18f, white))
        val vol = SeekBar(this)
        vol.max = 100
        vol.progress = Prefs.volume(this)
        vol.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) Prefs.setVolume(this@MainActivity, p)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        root.addView(vol)

        root.addView(text("Жест двумя пальцами", 18f, white))
        val stripOn = CheckBox(this)
        stripOn.text = "Полоса у левого края включена"
        stripOn.setTextColor(white)
        stripOn.isChecked = Prefs.stripEnabled(this)
        stripOn.setOnCheckedChangeListener { _, v ->
            Prefs.setStripEnabled(this, v)
            WakeService.refresh(this)
        }
        root.addView(stripOn)
        val stripVis = CheckBox(this)
        stripVis.text = "Показать полосу цветом (чтобы найти)"
        stripVis.setTextColor(white)
        stripVis.isChecked = Prefs.stripVisible(this)
        stripVis.setOnCheckedChangeListener { _, v ->
            Prefs.setStripVisible(this, v)
            WakeService.refresh(this)
        }
        root.addView(stripVis)

        root.addView(button("Включить или выключить прослушивание") {
            val now = Prefs.enabled(this)
            Prefs.setEnabled(this, !now)
            if (now) WakeService.stop(this) else WakeService.start(this)
        })
    }

    override fun onResume() {
        super.onResume()
        Brain.refreshLocation(this)
        if (Prefs.enabled(this) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            WakeService.start(this)
        }
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Brain.refreshLocation(this)
        if (Prefs.enabled(this) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            WakeService.start(this)
        }
        refresh()
    }

    private fun yn(b: Boolean): String = if (b) "да" else "НЕТ"

    private fun isAssistant(): Boolean = try {
        (Settings.Secure.getString(contentResolver, "assistant") ?: "").contains(packageName)
    } catch (e: Exception) {
        false
    }

    private fun refresh() {
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val loc = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val over = Settings.canDrawOverlays(this)
        val asst = isAssistant()
        status.text = "Микрофон: ${yn(mic)}\n" +
            "Поверх окон: ${yn(over)}\n" +
            "Геолокация: ${yn(loc)}\n" +
            "Ассистент по умолчанию: " + (if (asst) "да" else "не подтверждено, проверь шаг 3") + "\n" +
            "Ключ Groq: " + (if (Prefs.groqKey(this).isBlank()) "НЕТ" else "есть") + "\n" +
            "Состояние: " + Shared.status
        heard.text = "Последнее услышанное: " + Shared.lastHeard
    }
}
