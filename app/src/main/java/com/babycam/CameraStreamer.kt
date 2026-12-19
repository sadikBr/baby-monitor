package com.babycam

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.pow

/** Grabs camera frames with CameraX and turns them into JPEGs for the MJPEG stream. */
class CameraStreamer(private val ctx: Context, private val owner: LifecycleOwner) {
    data class Quality(val w: Int, val h: Int, val jpeg: Int, val fps: Int)

    private fun quality(name: String) = when (name) {
        "low" -> Quality(320, 240, 50, 5)
        "high" -> Quality(1280, 960, 70, 12)
        else -> Quality(640, 480, 60, 10)
    }

    private val exec = Executors.newSingleThreadExecutor()
    private val main = ContextCompat.getMainExecutor(ctx)
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    @Volatile private var q = quality(Prefs.quality)
    private var lastEncode = 0L

    private val lock = Object()
    private var latest: ByteArray? = null
    private var frameId = 0L

    val viewers = AtomicInteger(0)
    private val snapshotWaiters = AtomicInteger(0)

    @Volatile var rotation = 0; private set
    @Volatile var torch = false; private set
    @Volatile var hasTorch = false; private set
    @Volatile var error: String? = null; private set
    @Volatile var received = 0L; private set   // frames delivered by the camera
    @Volatile var encoded = 0L; private set    // frames turned into JPEGs
    @Volatile var lastFrameAt = 0L; private set
    @Volatile var size = ""; private set
    @Volatile var stateText = "starting"; private set

    private val nightLut = ByteArray(256) { i ->
        (255.0 * (i / 255.0).pow(0.5) * 1.05).toInt().coerceIn(0, 255).toByte()
    }

    fun start() {
        val f = ProcessCameraProvider.getInstance(ctx)
        f.addListener({
            try {
                provider = f.get()
                bind()
            } catch (e: Exception) {
                error = "Camera error: ${e.message}"
            }
        }, main)
    }

    fun stop() {
        main.execute { try { provider?.unbindAll() } catch (_: Exception) {} }
        exec.shutdown()
    }

    fun rebind() = main.execute { bind() }

    private fun bind() {
        val p = provider ?: return
        try {
            p.unbindAll()
            q = quality(Prefs.quality)
            val rs = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(q.w, q.h),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build()
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(rs)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
            analysis.setAnalyzer(exec) { img -> process(img) }
            val selector = if (Prefs.frontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            if (!p.hasCamera(selector)) { error = "This phone has no ${if (Prefs.frontCamera) "front" else "back"} camera"; return }
            val cam = p.bindToLifecycle(owner, selector, analysis)
            camera = cam
            cam.cameraInfo.cameraState.removeObservers(owner)
            cam.cameraInfo.cameraState.observe(owner) { st ->
                stateText = st.type.name.lowercase()
                val e = st.error
                error = if (e == null) null else when (e.code) {
                    CameraState.ERROR_CAMERA_DISABLED -> "Camera is disabled on the camera phone. Turn on Settings → Privacy → Camera access."
                    CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> "Another app is using the camera. Close it on the camera phone."
                    CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> "Do Not Disturb is blocking the camera."
                    CameraState.ERROR_CAMERA_FATAL_ERROR, CameraState.ERROR_OTHER_RECOVERABLE_ERROR -> "Camera stopped unexpectedly (code ${e.code}). Restart BabyCam on the camera phone."
                    else -> "Camera problem (code ${e.code})"
                }
            }
            hasTorch = cam.cameraInfo.hasFlashUnit()
            if (!hasTorch) torch = false
            cam.cameraControl.enableTorch(torch)
            applyExposure()
        } catch (e: Exception) {
            Log.e("BabyCam", "bind failed", e)
            error = "Camera error: ${e.message}"
        }
    }

    fun setNight(on: Boolean) {
        Prefs.night = on
        main.execute { applyExposure() }
    }

    fun setTorch(on: Boolean) = main.execute {
        val cam = camera ?: return@execute
        if (!cam.cameraInfo.hasFlashUnit()) return@execute
        torch = on
        cam.cameraControl.enableTorch(on)
    }

    private fun applyExposure() {
        val cam = camera ?: return
        val st = cam.cameraInfo.exposureState
        if (!st.isExposureCompensationSupported) return
        val idx = if (Prefs.night) st.exposureCompensationRange.upper else 0
        cam.cameraControl.setExposureCompensationIndex(idx)
    }

    private fun process(img: ImageProxy) {
        try {
            received++
            val now = SystemClock.elapsedRealtime()
            val wanted = viewers.get() > 0 || snapshotWaiters.get() > 0
            if (!wanted || now - lastEncode < 1000L / q.fps) return
            lastEncode = now
            rotation = img.imageInfo.rotationDegrees
            val night = Prefs.night
            val nv21 = toNv21(img, if (night) nightLut else null, night)
            val yuv = YuvImage(nv21, ImageFormat.NV21, img.width, img.height, null)
            val bos = ByteArrayOutputStream(64 * 1024)
            yuv.compressToJpeg(Rect(0, 0, img.width, img.height), q.jpeg, bos)
            encoded++
            lastFrameAt = System.currentTimeMillis()
            size = "${img.width}x${img.height}"
            synchronized(lock) {
                latest = bos.toByteArray()
                frameId++
                lock.notifyAll()
            }
        } catch (e: Exception) {
            Log.w("BabyCam", "frame failed", e)
        } finally {
            img.close()
        }
    }

    /** Waits for a frame newer than [lastId]. Returns (id, jpeg) or null on timeout. */
    fun awaitFrame(lastId: Long, timeoutMs: Long): Pair<Long, ByteArray>? = synchronized(lock) {
        if (frameId == lastId) lock.wait(timeoutMs)
        val j = latest
        if (frameId != lastId && j != null) frameId to j else null
    }

    fun snapshot(): ByteArray? {
        snapshotWaiters.incrementAndGet()
        try {
            val start = synchronized(lock) { frameId }
            repeat(3) { awaitFrame(start, 1500)?.let { return it.second } }
            return synchronized(lock) { latest }
        } finally {
            snapshotWaiters.decrementAndGet()
        }
    }

    private fun toNv21(img: ImageProxy, lut: ByteArray?, gray: Boolean): ByteArray {
        val w = img.width
        val h = img.height
        val out = ByteArray(w * h * 3 / 2)
        val yP = img.planes[0]
        val yBuf = yP.buffer
        val yRow = yP.rowStride
        val yPix = yP.pixelStride
        var pos = 0
        if (yPix == 1) {
            for (row in 0 until h) {
                yBuf.position(row * yRow)
                yBuf.get(out, pos, w)
                pos += w
            }
        } else {
            for (row in 0 until h) for (col in 0 until w) out[pos++] = yBuf.get(row * yRow + col * yPix)
        }
        if (lut != null) {
            for (i in 0 until w * h) out[i] = lut[out[i].toInt() and 0xff]
        }
        if (gray) {
            java.util.Arrays.fill(out, w * h, out.size, 128.toByte())
        } else {
            val uP = img.planes[1]
            val vP = img.planes[2]
            val uBuf = uP.buffer
            val vBuf = vP.buffer
            val uRow = uP.rowStride
            val uPix = uP.pixelStride
            val vRow = vP.rowStride
            val vPix = vP.pixelStride
            for (row in 0 until h / 2) for (col in 0 until w / 2) {
                out[pos++] = vBuf.get(row * vRow + col * vPix)
                out[pos++] = uBuf.get(row * uRow + col * uPix)
            }
        }
        return out
    }
}
