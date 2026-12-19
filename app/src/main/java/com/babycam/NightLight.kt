package com.babycam

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import org.json.JSONObject

/** Turns the camera phone's screen into a soft, coloured night light that can be controlled remotely. */
object NightLight {
    val COLORS = linkedMapOf(
        "amber" to 0xFFFF9A3C.toInt(), "red" to 0xFFFF3B30.toInt(), "pink" to 0xFFFF7EB6.toInt(),
        "purple" to 0xFFA77BFF.toInt(), "blue" to 0xFF5B8CFF.toInt(), "green" to 0xFF4CD98A.toInt(),
        "warm" to 0xFFFFE2B8.toInt(),
    )

    @Volatile var on = false; private set
    @Volatile var color = "amber"; private set
    @Volatile var level = 25; private set        // screen brightness, 1..100
    @Volatile var breathe = true; private set
    @Volatile var error: String? = null; private set
    private var offAt = 0L
    private var startedAt = 0L
    @Volatile var activity: NightLightActivity? = null

    fun canStartFromBackground(ctx: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(ctx)

    fun turnOn(ctx: Context, color: String?, level: Int?, breathe: Boolean?, minutes: Int?) {
        color?.let { if (it in COLORS) this.color = it }
        level?.let { this.level = it.coerceIn(1, 100) }
        breathe?.let { this.breathe = it }
        minutes?.let { offAt = if (it > 0) SystemClock.elapsedRealtime() + it * 60_000L else 0L }
        error = null
        val wasOn = on
        on = true
        if (!wasOn) startedAt = SystemClock.elapsedRealtime()
        val a = activity
        if (a != null) {
            a.runOnUiThread { a.applySettings() }
        } else {
            ctx.startActivity(Intent(ctx, NightLightActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }

    fun turnOff() {
        on = false
        offAt = 0L
        activity?.let { a -> a.runOnUiThread { a.finish() } }
    }

    /** Every second: timer, and noticing when Android refused to show the light. */
    fun tick(ctx: Context) {
        val now = SystemClock.elapsedRealtime()
        if (on && offAt > 0 && now >= offAt) turnOff()
        if (on && activity == null && now - startedAt > 4000) {
            on = false
            error = if (!canStartFromBackground(ctx))
                "Android blocked the night light. On the camera phone, open BabyCam and tap “Allow night light to switch on by itself”."
            else "The night light couldn't start. Open BabyCam on the camera phone and try again."
        }
    }

    fun remainingSec(): Int = if (!on || offAt == 0L) 0 else
        ((offAt - SystemClock.elapsedRealtime()) / 1000).toInt().coerceAtLeast(0)

    fun toJson(ctx: Context): JSONObject = JSONObject()
        .put("on", on).put("color", color).put("level", level).put("breathe", breathe)
        .put("remaining", remainingSec()).put("error", error ?: JSONObject.NULL)
        .put("allowed", canStartFromBackground(ctx))
        .put("colors", org.json.JSONArray(COLORS.map { (k, v) -> JSONObject().put("id", k).put("hex", String.format("#%06X", v and 0xFFFFFF)) }))
}

class NightLightActivity : Activity() {
    private lateinit var glow: View
    private var anim: ValueAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        glow = View(this)
        root.addView(glow, FrameLayout.LayoutParams(-1, -1))
        // long-press anywhere to switch the light off on the camera phone itself
        root.setOnLongClickListener { NightLight.turnOff(); true }
        setContentView(root)
        hideBars()
        NightLight.activity = this
        applySettings()
    }

    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    fun applySettings() {
        if (!NightLight.on) { finish(); return }
        glow.setBackgroundColor(NightLight.COLORS[NightLight.color] ?: 0xFFFF9A3C.toInt())
        val lp = window.attributes
        lp.screenBrightness = (NightLight.level / 100f).coerceIn(0.01f, 1f)
        window.attributes = lp
        anim?.cancel()
        if (NightLight.breathe) {
            // slow "breathing" glow: about 6 breaths a minute
            anim = ValueAnimator.ofFloat(0.45f, 1f).apply {
                duration = 5000
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { glow.alpha = it.animatedValue as Float }
                start()
            }
        } else {
            anim = null
            glow.alpha = 1f
        }
    }

    override fun onStop() {
        super.onStop()
        // the user left the light (power button, home): treat it as switched off
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        anim?.cancel()
        if (NightLight.activity === this) {
            NightLight.activity = null
            if (!isChangingConfigurations) NightLight.turnOff()
        }
        super.onDestroy()
    }
}
