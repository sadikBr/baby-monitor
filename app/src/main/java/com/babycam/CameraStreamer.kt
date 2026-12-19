package com.babycam

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions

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

    /** Movement in the cot area: fraction of it that changed (0..1), about 5 times a second. */
    var onMotion: ((Long, Double) -> Unit)? = null
    /** Face check about every 1.5 s: (time, face found, eyes-open probability or null). */
    var onFace: ((Long, Boolean, Float?) -> Unit)? = null
    private var prevGrid: FloatArray? = null
    private var lastFace = 0L
    @Volatile private var roiChanged = false
    private val faceBusy = AtomicBoolean(false)
    private val faceDetector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.1f)
            .build())
    }

    fun roiUpdated() { roiChanged = true }

    private val nightVision = NightVision()

    /** Average brightness the camera sees in the cot area (0..255), for automatic night mode. */
    @Volatile var sceneLuma = 128f; private set
    private var darkSince = 0L
    private var brightSince = 0L
    private var manualNightUntil = 0L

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
            val selector = if (Prefs.frontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            if (!p.hasCamera(selector)) { error = "This phone has no ${if (Prefs.frontCamera) "front" else "back"} camera"; return }
            val builder = ImageAnalysis.Builder()
                .setResolutionSelector(rs)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            if (Prefs.night) nightCaptureOptions(builder, p, selector)
            val analysis = builder.build()
            analysis.setAnalyzer(exec) { img -> process(img) }
            nightVision.reset()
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

    /** Switches night view; a manual switch pauses the automatic one for 30 minutes. */
    fun setNight(on: Boolean, manual: Boolean = true) {
        if (manual) manualNightUntil = SystemClock.elapsedRealtime() + 30 * 60_000L
        if (Prefs.night == on) return
        Prefs.night = on
        rebind() // the camera's frame rate / noise reduction can only change on a fresh session
    }

    /**
     * Night mode on the camera itself: allow the frame rate to drop (down to ~7 fps where the phone
     * supports it) so each frame can be exposed longer, and ask for the best noise reduction.
     */
    @androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
    private fun nightCaptureOptions(b: ImageAnalysis.Builder, p: ProcessCameraProvider, selector: CameraSelector) {
        try {
            val info = selector.filter(p.availableCameraInfos).firstOrNull() ?: return
            val ranges = Camera2CameraInfo.from(info)
                .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            val ext = Camera2Interop.Extender(b)
            ranges?.filter { it.upper >= 10 }?.minWithOrNull(compareBy<android.util.Range<Int>>({ it.lower }, { it.upper }))?.let {
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
            }
            ext.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        } catch (e: Exception) {
            Log.w("BabyCam", "night capture options", e)
        }
    }

    /** Turns night view on after ~20 s of darkness and off when the room is clearly bright again. */
    private fun autoNight(now: Long) {
        if (!Prefs.autoNight || now < manualNightUntil) { darkSince = 0; brightSince = 0; return }
        if (!Prefs.night) {
            brightSince = 0
            if (sceneLuma < 45f) {
                if (darkSince == 0L) darkSince = now
                if (now - darkSince > 20_000) {
                    darkSince = 0
                    Events.add("info", "Night view switched on automatically 🌙", push = false)
                    setNight(true, manual = false)
                }
            } else darkSince = 0
        } else {
            darkSince = 0
            // with night exposure on, a normally lit room reads much brighter, so the bar is high
            if (sceneLuma > 175f) {
                if (brightSince == 0L) brightSince = now
                if (now - brightSince > 30_000) {
                    brightSince = 0
                    Events.add("info", "Night view switched off: the room is bright ☀️", push = false)
                    setNight(false, manual = false)
                }
            } else brightSince = 0
        }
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
        // Brighter exposure at night, but not the maximum: the night filter brightens further
        // without blowing out lamps and doorways.
        val idx = if (Prefs.night) (st.exposureCompensationRange.upper * 0.6).toInt() else 0
        cam.cameraControl.setExposureCompensationIndex(idx)
    }

    private fun process(img: ImageProxy) {
        try {
            received++
            val now = SystemClock.elapsedRealtime()
            val wall = System.currentTimeMillis()
            rotation = img.imageInfo.rotationDegrees
            try { motion(img, now)?.let { onMotion?.invoke(wall, it) } } catch (e: Exception) { Log.w("BabyCam", "motion", e) }
            val wantFace = onFace != null && now - lastFace >= 1500 && !faceBusy.get()
            val wanted = (viewers.get() > 0 || snapshotWaiters.get() > 0) && now - lastEncode >= 1000L / q.fps
            if (!wanted && !wantFace) return
            autoNight(now)
            val night = Prefs.night
            val nv21 = toNv21(img, null, night)
            if (night) nightVision.process(nv21, img.width, img.height)
            if (wantFace) { lastFace = now; detectFace(nv21, img.width, img.height, rotation, wall) }
            if (!wanted) return
            lastEncode = now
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

    // Every frame is added to a 1-second average; we compare each second's average with the one
    // before. Averaging ~30 frames cancels light flicker, sensor noise and autofocus jitter.
    private var sumGrid: FloatArray? = null
    private var sumCount = 0
    private var windowStart = 0L

    /** Returns the moved fraction of the cot area once per second, otherwise null. */
    private fun motion(img: ImageProxy, now: Long): Double? {
        val g = sampleGrid(img)
        var mean = 0f
        for (v in g) mean += v
        sceneLuma += (mean / g.size - sceneLuma) * 0.05f
        val sum = sumGrid?.takeIf { it.size == g.size } ?: FloatArray(g.size).also { sumGrid = it; sumCount = 0; windowStart = now }
        for (i in g.indices) sum[i] += g[i]
        sumCount++
        if (now - windowStart < 1000) return null
        val avg = FloatArray(sum.size) { sum[it] / sumCount }
        java.util.Arrays.fill(sum, 0f); sumCount = 0; windowStart = now
        return compare(avg)
    }

    /** Compares this second's 64x48 average grid with the previous one, ignoring overall brightness changes. */
    private fun compare(grid: FloatArray): Double {
        val prev = prevGrid
        prevGrid = grid
        if (prev == null || roiChanged) { roiChanged = false; return 0.0 }
        val n = grid.size
        var mean = 0f
        for (i in 0 until n) mean += grid[i] - prev[i]
        mean /= n
        val dev = FloatArray(n) { kotlin.math.abs(grid[it] - prev[it] - mean) }
        val sorted = dev.copyOf().apply { sort() }
        val thr = maxOf(8f, sorted[n / 2] * 3f + 3f)
        return dev.count { it > thr }.toDouble() / n
    }

    private fun sampleGrid(img: ImageProxy): FloatArray {
        val gw = 64; val gh = 48
        val r = Prefs.roi
        val w = img.width; val h = img.height
        val x0 = (r[0] * w).toInt().coerceIn(0, w - 2)
        val y0 = (r[1] * h).toInt().coerceIn(0, h - 2)
        val x1 = (r[2] * w).toInt().coerceIn(x0 + 2, w)
        val y1 = (r[3] * h).toInt().coerceIn(y0 + 2, h)
        val p = img.planes[0]
        val buf = p.buffer; val rs = p.rowStride; val ps = p.pixelStride
        val grid = FloatArray(gw * gh)
        for (gy in 0 until gh) {
            val py = (y0 + (gy + 0.5f) * (y1 - y0) / gh).toInt().coerceIn(0, h - 2)
            for (gx in 0 until gw) {
                val px = (x0 + (gx + 0.5f) * (x1 - x0) / gw).toInt().coerceIn(0, w - 2)
                val a = buf.get(py * rs + px * ps).toInt() and 0xff
                val b = buf.get(py * rs + (px + 1) * ps).toInt() and 0xff
                val c = buf.get((py + 1) * rs + px * ps).toInt() and 0xff
                val d = buf.get((py + 1) * rs + (px + 1) * ps).toInt() and 0xff
                grid[gy * gw + gx] = (a + b + c + d) / 4f
            }
        }
        return grid
    }

    private fun detectFace(nv21: ByteArray, w: Int, h: Int, rot: Int, t: Long) {
        val r = Prefs.roi
        var cx0 = (r[0] * w).toInt() and 1.inv()
        var cy0 = (r[1] * h).toInt() and 1.inv()
        var cx1 = (r[2] * w).toInt() and 1.inv()
        var cy1 = (r[3] * h).toInt() and 1.inv()
        if (cx1 - cx0 < 96 || cy1 - cy0 < 96) { cx0 = 0; cy0 = 0; cx1 = w and 1.inv(); cy1 = h and 1.inv() }
        val cw = cx1 - cx0; val ch = cy1 - cy0
        val data = if (cw == w && ch == h) nv21 else cropNv21(nv21, w, h, cx0, cy0, cw, ch)
        faceBusy.set(true)
        try {
            val image = InputImage.fromByteArray(data, cw, ch, rot, InputImage.IMAGE_FORMAT_NV21)
            faceDetector.process(image)
                .addOnSuccessListener { faces ->
                    val f = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                    val probs = listOfNotNull(f?.leftEyeOpenProbability, f?.rightEyeOpenProbability)
                    onFace?.invoke(t, f != null, if (probs.isEmpty()) null else probs.average().toFloat())
                }
                .addOnCompleteListener { faceBusy.set(false) }
        } catch (e: Exception) {
            faceBusy.set(false)
            Log.w("BabyCam", "face", e)
        }
    }

    private fun cropNv21(src: ByteArray, w: Int, h: Int, x0: Int, y0: Int, cw: Int, ch: Int): ByteArray {
        val out = ByteArray(cw * ch * 3 / 2)
        for (row in 0 until ch) System.arraycopy(src, (y0 + row) * w + x0, out, row * cw, cw)
        val uvSrc = w * h; val uvDst = cw * ch
        for (row in 0 until ch / 2) System.arraycopy(src, uvSrc + (y0 / 2 + row) * w + x0, out, uvDst + row * cw, cw)
        return out
    }

    fun closeDetector() { try { faceDetector.close() } catch (_: Exception) {} }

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
