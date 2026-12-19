package com.babycam

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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

/** Setup screen on the camera phone (the A72). */
class MainActivity : Activity() {
    private lateinit var statusText: TextView
    private lateinit var startBtn: Button
    private lateinit var addrText: TextView
    private lateinit var pinText: TextView
    private lateinit var topicEdit: EditText
    private lateinit var alertsBox: CheckBox
    private lateinit var batteryBtn: Button
    private lateinit var overlayBtn: Button
    private val handler = Handler(Looper.getMainLooper())
    private val refresher = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 2000) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(28), dp(18), dp(36))
        }
        var root = page
        fun rounded(colors: IntArray, radius: Int, stroke: Int = 0) = GradientDrawable(
            GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(radius).toFloat()
            if (stroke != 0) setStroke(dp(1), stroke)
        }
        fun text(s: String, size: Float = 15f, bold: Boolean = false, color: Int = 0xFFE6E1FF.toInt()) =
            TextView(this).apply {
                text = s; textSize = size; setTextColor(color)
                if (bold) setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
                setPadding(0, dp(4), 0, dp(4))
                setLineSpacing(0f, 1.15f)
                root.addView(this)
            }
        fun button(s: String, primary: Boolean = false, onClick: () -> Unit) = Button(this).apply {
            text = s; isAllCaps = false; textSize = 15f
            setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
            stateListAnimator = null
            if (primary) {
                background = rounded(intArrayOf(0xFFFFE08A.toInt(), 0xFFFFB4A2.toInt()), 18)
                setTextColor(0xFF2A1F00.toInt())
            } else {
                background = rounded(intArrayOf(0x22FFFFFF, 0x14FFFFFF), 18, 0x33FFFFFF)
                setTextColor(Color.WHITE)
            }
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { onClick() }
            root.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        fun card(title: String, build: () -> Unit) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(intArrayOf(0x1FFFFFFF, 0x0DFFFFFF), 24, 0x26FFFFFF)
                setPadding(dp(18), dp(16), dp(18), dp(18))
            }
            page.addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            root = c
            text(title, 18f, true, 0xFFFFE08A.toInt())
            build()
            root = page
        }

        text("🌙", 54f).apply { gravity = Gravity.CENTER }
        text("BabyCam", 32f, true, Color.WHITE).apply { gravity = Gravity.CENTER }
        text("This phone watches over your little one ✨", 15f, color = 0xFFB4AEDB.toInt()).apply { gravity = Gravity.CENTER }
        statusText = text("", 17f, true).apply {
            gravity = Gravity.CENTER
            background = rounded(intArrayOf(0x1AFFFFFF, 0x0DFFFFFF), 30)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(18)
        }
        startBtn = button("▶  Start camera", primary = true) { toggle() }

        card("📱 Watch from your phone") {
            addrText = text("", 15f).apply { setTextIsSelectable(true); typeface = Typeface.MONOSPACE }
            pinText = text("", 26f, true, Color.WHITE).apply { setTextIsSelectable(true); typeface = Typeface.MONOSPACE }
            button("🔗  Copy viewer link") { copyLink() }
            button("🔄  Make a new PIN") {
                Prefs.regeneratePin(); refresh()
                Toast.makeText(this, "New PIN set. Enter it again on your phone.", Toast.LENGTH_LONG).show()
            }
        }

        card("🔔 Cry alerts on your phone") {
            text("Install the free “ntfy” app on your phone, tap +, and subscribe to this topic:", 14f, color = 0xFFB4AEDB.toInt())
            topicEdit = EditText(this).apply {
                setText(Prefs.ntfyTopic); setTextColor(0xFFFFE08A.toInt()); typeface = Typeface.MONOSPACE
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                background = rounded(intArrayOf(0x55000000, 0x55000000), 14, 0x33FFFFFF)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                root.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            }
            button("💾  Save topic") {
                val t = topicEdit.text.toString().trim()
                if (t.length >= 6) { Prefs.ntfyTopic = t; Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show() }
                else Toast.makeText(this, "Topic is too short", Toast.LENGTH_SHORT).show()
            }
            alertsBox = CheckBox(this).apply {
                text = "Send alerts (noise, unplugged, low battery, too hot)"
                setTextColor(0xFFE6E1FF.toInt()); isChecked = Prefs.alertsEnabled
                setOnCheckedChangeListener { _, c -> Prefs.alertsEnabled = c }
                root.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            }
            button("🔔  Send a test alert") {
                Notifier.push("BabyCam", "Test alert: notifications are working 👍", "default", "white_check_mark", force = true)
                Toast.makeText(this, "Sent. It should arrive in a few seconds.", Toast.LENGTH_SHORT).show()
            }
        }

        card("🔋 Keep it running all night") {
            batteryBtn = button("Allow BabyCam to run in the background", primary = true) { askBatteryExemption() }
            text("• Settings → Battery → Protect battery: ON (charges to 85% only)\n" +
                "• Install Tailscale here and on your phone (same account) and keep it connected\n" +
                "• You can switch the screen off: the camera keeps working", 14f, color = 0xFFB4AEDB.toInt())
        }

        card("💡 Night light") {
            text("Your phone can turn this phone's screen into a soft coloured night light. Android needs one permission so it can switch on by itself:", 14f, color = 0xFFB4AEDB.toInt())
            overlayBtn = button("Allow night light to switch on by itself", primary = true) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            button("Try the night light here") { NightLight.turnOn(this, null, null, null, 1) }
        }

        card("👀 Parent mode") {
            text("Want to use this phone to watch another BabyCam?", 14f, color = 0xFFB4AEDB.toInt())
            button("Open BabyCam Viewer") { startActivity(Intent(this, ParentActivity::class.java)) }
        }

        val scroll = ScrollView(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF0B0A2A.toInt(), 0xFF1D1653.toInt(), 0xFF3A2470.toInt()))
            addView(page)
        }
        window.statusBarColor = 0xFF0B0A2A.toInt()
        window.navigationBarColor = 0xFF3A2470.toInt()
        setContentView(scroll)
    }

    override fun onResume() { super.onResume(); handler.post(refresher) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(refresher) }

    private fun refresh() {
        val svc = MonitorService.instance
        if (svc != null) {
            val parts = mutableListOf("🟢 Watching the nursery")
            if (svc.camera.viewers.get() > 0) parts.add("👀 ${svc.camera.viewers.get()} watching")
            svc.serverError?.let { parts.add("⚠️ $it") }
            svc.camera.error?.let { parts.add("⚠️ $it") }
            svc.audio.error?.let { parts.add("⚠️ $it") }
            statusText.text = parts.joinToString("   ")
            statusText.setTextColor(0xFF8EF0C9.toInt())
            startBtn.text = "⏹  Stop camera"
        } else {
            statusText.text = "💤 Camera is off"
            statusText.setTextColor(0xFFB4AEDB.toInt())
            startBtn.text = "▶  Start camera"
        }
        val addrs = Net.addresses()
        val sb = StringBuilder()
        val ts = addrs.filter { it.tailscale }
        if (ts.isEmpty()) sb.append("Anywhere: Tailscale not connected yet\n")
        for (a in ts) sb.append("Anywhere (Tailscale):\n  http://${a.ip}:${Prefs.PORT}\n")
        for (a in addrs.filter { !it.tailscale }) sb.append("At home (Wi-Fi):\n  http://${a.ip}:${Prefs.PORT}\n")
        addrText.text = sb.toString().trimEnd()
        pinText.text = "PIN: ${Prefs.pin}"
        val pm = getSystemService(PowerManager::class.java)
        batteryBtn.visibility = if (pm.isIgnoringBatteryOptimizations(packageName)) View.GONE else View.VISIBLE
        overlayBtn.text = if (NightLight.canStartFromBackground(this)) "✅  Night light can switch on by itself" else "Allow night light to switch on by itself"
        overlayBtn.isEnabled = !NightLight.canStartFromBackground(this)
    }

    private fun copyLink() {
        val ip = Net.addresses().firstOrNull()?.ip ?: return
        val link = "http://$ip:${Prefs.PORT}/?k=${Prefs.pin}"
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("BabyCam", link))
        Toast.makeText(this, "Copied: $link", Toast.LENGTH_LONG).show()
    }

    private fun askBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun neededPermissions(): List<String> {
        val p = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS)
        return p.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    private fun toggle() {
        if (MonitorService.instance != null) {
            MonitorService.stop(this)
            handler.postDelayed({ refresh() }, 500)
            return
        }
        val missing = neededPermissions()
        if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), 1); return }
        startMonitor()
    }

    private fun startMonitor() {
        MonitorService.start(this)
        handler.postDelayed({ refresh() }, 800)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val core = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (core.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) startMonitor()
        else Toast.makeText(this, "BabyCam needs the camera and microphone to work.", Toast.LENGTH_LONG).show()
    }
}
