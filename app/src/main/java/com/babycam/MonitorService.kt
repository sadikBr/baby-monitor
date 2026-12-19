package com.babycam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Runs the camera, microphone, sounds and web server in the background. */
class MonitorService : LifecycleService() {
    companion object {
        @Volatile var instance: MonitorService? = null
            private set

        fun start(ctx: Context) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, MonitorService::class.java))

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, MonitorService::class.java))
    }

    lateinit var audio: AudioHub
    lateinit var camera: CameraStreamer
    lateinit var sounds: SoundPlayer
    lateinit var talk: TalkPlayer
    lateinit var battery: BatteryMonitor
    lateinit var brain: BabyBrain
    private var classifier: SoundClassifier? = null
    private var server: HttpServer? = null
    var serverError: String? = null
        private set
    val startedAt = System.currentTimeMillis()
    @Volatile var isRunning = false
        private set

    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        try {
            goForeground()
        } catch (e: Exception) {
            Log.e("BabyCam", "startForeground failed", e)
            stopSelf()
            return
        }
        isRunning = true

        classifier = try { SoundClassifier(this) } catch (e: Throwable) { Log.e("BabyCam", "classifier", e); null }
        brain = BabyBrain(this, classifier)
        audio = AudioHub { db ->
            // With the sound recogniser, crying alerts come from BabyBrain; plain loudness is optional.
            val push = classifier == null || Prefs.noiseAlerts
            Events.add("noise", "Loud noise in the baby room (${db.roundToInt()} dB)", push = push, priority = "high", tags = "loud_sound")
        }
        audio.classifier = classifier
        audio.onScores = { t, s -> brain.onAudio(t, s) }
        talk = TalkPlayer { audio.suppressUntil = System.currentTimeMillis() + 2500 }
        sounds = SoundPlayer(this) { audio.fastAdapt(6000) }
        camera = CameraStreamer(this, this)
        brain.soother = object : BabyBrain.Soother {
            override fun isPlaying() = sounds.currentId != null
            override fun play(id: String, minutes: Int) = sounds.play(id, minutes, loop = true)
            override fun currentName() = sounds.currentName
        }
        camera.onMotion = { t, v -> brain.onMotion(t, v) }
        camera.onFace = { t, found, open -> brain.onFace(t, found, open) }
        battery = BatteryMonitor(this)

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "babycam:monitor").apply { acquire() }
        @Suppress("DEPRECATION")
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "babycam:wifi").apply { acquire() }

        audio.start()
        camera.start()
        battery.start()
        try {
            server = HttpServer(Prefs.PORT, Api(this)::handle).also { it.start() }
        } catch (e: Exception) {
            serverError = "Web server failed: ${e.message}"
        }
        scheduler.scheduleWithFixedDelay({
            try { talk.idleCheck(); sounds.tick(talk.active) } catch (e: Exception) { Log.w("BabyCam", "tick", e) }
        }, 250, 250, TimeUnit.MILLISECONDS)
        scheduler.scheduleWithFixedDelay({
            try {
                brain.tick(System.currentTimeMillis()) { msg, prio, tags -> Notifier.push("BabyCam", msg, prio, tags) }
                NightLight.tick(this)
            } catch (e: Exception) { Log.w("BabyCam", "brain", e) }
        }, 1, 1, TimeUnit.SECONDS)
        instance = this
        Events.add("info", "Camera started", push = false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        if (isRunning) {
            isRunning = false
            scheduler.shutdownNow()
            server?.stop()
            NightLight.turnOff()
            camera.stop()
            camera.closeDetector()
            classifier?.close()
            audio.stop()
            sounds.release()
            talk.release()
            battery.stop()
            wakeLock?.let { if (it.isHeld) it.release() }
            wifiLock?.let { if (it.isHeld) it.release() }
        }
        super.onDestroy()
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("monitor", "Baby monitor running", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "monitor")
            .setContentTitle("BabyCam is watching")
            .setContentText("Camera and microphone are on")
            .setSmallIcon(R.drawable.ic_stat)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        else 0
        ServiceCompat.startForeground(this, 1, n, type)
    }
}
