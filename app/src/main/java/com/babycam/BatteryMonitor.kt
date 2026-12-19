package com.babycam

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/** Watches the camera phone's battery and warns when it is unplugged, low or hot. */
class BatteryMonitor(private val ctx: Context) {
    @Volatile var pct = -1; private set
    @Volatile var plugged = false; private set
    @Volatile var tempC = 0.0; private set
    private var first = true
    private var lastHot = 0L
    private var lowSent = false

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = update(i)
    }

    fun start() {
        ctx.registerReceiver(rx, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { update(it) }
    }

    fun stop() {
        try { ctx.unregisterReceiver(rx) } catch (_: Exception) {}
    }

    private fun update(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        pct = if (level >= 0) level * 100 / scale else -1
        val nowPlugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        tempC = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0

        if (!first && plugged && !nowPlugged)
            Events.add("power", "Camera phone was unplugged!", push = true, priority = "high", tags = "electric_plug")
        if (!first && !plugged && nowPlugged)
            Events.add("power", "Camera phone is charging again", push = false)
        plugged = nowPlugged
        first = false

        val now = System.currentTimeMillis()
        if (tempC >= 45.0 && now - lastHot > 30 * 60_000L) {
            lastHot = now
            Events.add("power", "Camera phone is hot (${tempC}°C). Move it out of the sun / away from blankets.",
                push = true, priority = "high", tags = "warning")
        }
        if (pct in 0..15 && !nowPlugged && !lowSent) {
            lowSent = true
            Events.add("power", "Camera phone battery low ($pct%)", push = true, priority = "high", tags = "battery")
        }
        if (pct > 25 || nowPlugged) lowSent = false
    }
}
