package com.babycam

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Combines what the microphone hears (YAMNet), how much the cot area moves (camera) and
 * whether the eyes look open (ML Kit) into one baby state, a sleep timeline and alerts.
 *
 * Sleep is judged like a sleep tracker does it (actigraphy): a few minutes without real
 * movement, without baby sounds and without open eyes counts as asleep. Short twitches
 * (1–2 s) don't wake the state up; a burst of movement, sounds or open eyes do.
 */
class BabyBrain(ctx: Context, private val classifier: SoundClassifier?) {

    enum class State(val code: Char, val emoji: String, val label: String) {
        UNKNOWN('-', "🌙", "Getting to know the room"),
        ASLEEP('S', "😴", "Asleep"),
        SETTLING('s', "😌", "Calm, drifting off"),
        AWAKE_QUIET('Q', "👀", "Awake, lying quietly"),
        AWAKE_ACTIVE('A', "🤸", "Awake and moving"),
        HAPPY('H', "😊", "Awake and babbling"),
        FUSSING('F', "😣", "Fussing"),
        CRYING('C', "😭", "Crying"),
    }

    private class AudioObs(val t: Long, val cry: Float, val whimper: Float, val babble: Float,
                           val laugh: Float, val top: String)
    private class EyeObs(val t: Long, val open: Float)

    private val file = File(ctx.filesDir, "timeline.txt")

    // YAMNet class indices
    private val iBabyCry = classifier?.index("Baby cry, infant cry") ?: -1
    private val iCrying = classifier?.index("Crying, sobbing") ?: -1
    private val iWhimper = classifier?.index("Whimper") ?: -1
    private val iBabble = classifier?.index("Babbling") ?: -1
    private val iBabyLaugh = classifier?.index("Baby laughter") ?: -1
    private val iLaugh = classifier?.index("Laughter") ?: -1
    private val named: List<Pair<Int, String>> = if (classifier == null) emptyList() else listOf(
        "Silence" to "Quiet", "Baby cry, infant cry" to "Crying", "Crying, sobbing" to "Crying",
        "Whimper" to "Whimpering", "Babbling" to "Babbling", "Baby laughter" to "Laughing",
        "Laughter" to "Laughing", "Speech" to "Someone talking", "Music" to "Music",
        "White noise" to "White noise", "Pink noise" to "White noise", "Static" to "White noise",
        "Snoring" to "Snoring", "Breathing" to "Breathing", "Cough" to "Coughing",
        "Hiccup" to "Hiccups", "Sneeze" to "Sneezing", "Television" to "TV",
    ).mapNotNull { (n, l) -> classifier.index(n).takeIf { it >= 0 }?.let { it to l } }

    private val audio = ArrayDeque<AudioObs>()
    private val motionSec = ArrayDeque<Pair<Long, Double>>() // (second, max motion in that second)
    private var curSec = 0L
    private var curSecMax = 0.0
    private val eyes = ArrayDeque<EyeObs>()
    private var lastFaceSeen = 0L
    private var lastMotionAt = 0L

    @Volatile var state = State.UNKNOWN; private set
    private var stateSince = System.currentTimeMillis()
    private val startedAt = System.currentTimeMillis()
    private var lastActivity = System.currentTimeMillis()
    private var wasAsleep = false
    private var awakeSince = 0L
    private var lastCryAlert = 0L
    private var lastWakeAlert = 0L

    /** Lets the brain start a calming sound by itself (auto-soothe). */
    interface Soother {
        fun isPlaying(): Boolean
        fun play(id: String, minutes: Int): Boolean
        fun currentName(): String?
    }
    @Volatile var soother: Soother? = null
    private var upsetSince = 0L      // crying or fussing since
    private var soothingSince = 0L   // auto-soothe running since (0 = not running)
    private var calmSince = 0L
    private var lastSootheEnd = 0L

    // per-minute timeline, one char per minute (State.code), newest last
    private val timeline = StringBuilder()
    private var timelineMinute = 0L // epoch minute of the last char
    private val minuteCounts = HashMap<Char, Int>()
    private var countingMinute = 0L

    val hasClassifier get() = classifier != null

    init { load() }

    // ---------- inputs ----------

    @Synchronized
    fun onAudio(t: Long, s: FloatArray) {
        fun g(i: Int) = if (i >= 0) s[i] else 0f
        var top = "Background noise"
        var best = 0.15f
        for ((i, l) in named) if (s[i] > best) { best = s[i]; top = l }
        audio.addLast(AudioObs(t, maxOf(g(iBabyCry), g(iCrying)), g(iWhimper), g(iBabble),
            maxOf(g(iBabyLaugh), g(iLaugh)), top))
        while (audio.isNotEmpty() && t - audio.first().t > 30_000) audio.removeFirst()
    }

    @Synchronized
    fun onMotion(t: Long, v: Double) {
        lastMotionAt = t
        val sec = t / 1000
        if (sec != curSec) {
            if (curSec != 0L) motionSec.addLast(curSec to curSecMax)
            curSec = sec; curSecMax = 0.0
            while (motionSec.isNotEmpty() && sec - motionSec.first().first > 600) motionSec.removeFirst()
        }
        if (v > curSecMax) curSecMax = v
    }

    @Synchronized
    fun onFace(t: Long, found: Boolean, eyesOpen: Float?) {
        if (found) lastFaceSeen = t
        if (eyesOpen != null) eyes.addLast(EyeObs(t, eyesOpen))
        while (eyes.isNotEmpty() && t - eyes.first().t > 60_000) eyes.removeFirst()
    }

    // ---------- derived signals ----------

    private val cryThreshold get() = 0.12f + (Prefs.margin - 6).coerceIn(0, 26) / 26f * 0.38f

    private fun audioSince(now: Long, ms: Long) = audio.filter { now - it.t <= ms }
    private fun isCrying(now: Long) = audioSince(now, 3000).count { it.cry >= cryThreshold } >= 3
    private fun isFussing(now: Long) = audioSince(now, 10_000).count {
        it.cry >= cryThreshold * 0.6f || it.whimper >= cryThreshold
    } >= 2
    private fun isHappy(now: Long) = audioSince(now, 10_000).count { it.babble >= 0.2f || it.laugh >= 0.25f } >= 2

    private fun movingSeconds(now: Long, secs: Int): Int {
        val from = now / 1000 - secs
        return motionSec.count { it.first >= from && it.second >= MOVE }
    }
    private fun hasCamera(now: Long) = now - lastMotionAt < 10_000

    private fun eyeCounts(now: Long): Pair<Int, Int> {
        val recent = eyes.filter { now - it.t <= 20_000 }
        return recent.count { it.open >= 0.6f } to recent.count { it.open <= 0.35f }
    }

    private fun soundLabel(now: Long): String {
        val r = audioSince(now, 2000)
        return r.lastOrNull()?.top ?: if (classifier == null) "—" else "Listening…"
    }

    private fun motionLabel(now: Long): Pair<String, Double> {
        if (!hasCamera(now)) return "Camera off" to 0.0
        val from = now / 1000 - 10
        val recent = motionSec.filter { it.first >= from }.map { it.second }
        val v = maxOf(recent.maxOrNull() ?: 0.0, curSecMax)
        val l = when {
            movingSeconds(now, 10) >= 3 -> "Moving a lot"
            v >= MOVE -> "Some movement"
            v >= MOVE / 3 -> "Tiny movements"
            else -> "Still"
        }
        return l to v
    }

    // ---------- the decision, once a second ----------

    @Synchronized
    fun tick(now: Long, onPush: (String, String, String) -> Unit) {
        val crying = classifier != null && isCrying(now)
        val fussing = classifier != null && !crying && isFussing(now)
        val happy = classifier != null && isHappy(now)
        val cam = hasCamera(now)
        val active = cam && movingSeconds(now, 30) >= 6
        val bigMove = cam && movingSeconds(now, 20) >= 3
        val (open, closed) = eyeCounts(now)
        val eyesOpen = open >= 2 && open > closed
        val eyesClosed = closed >= 2 && closed > open

        // Eyes beat movement: with her face visible and eyes closed, moving is "moving in her sleep".
        if (crying || fussing || happy || eyesOpen || (bigMove && !eyesClosed)) lastActivity = now
        val calmFor = now - lastActivity

        val next = when {
            crying -> State.CRYING
            fussing -> State.FUSSING
            happy -> State.HAPPY
            !cam -> State.UNKNOWN
            eyesOpen -> if (active) State.AWAKE_ACTIVE else State.AWAKE_QUIET
            eyesClosed -> if (calmFor >= Prefs.sleepAfterMin * 60_000L) State.ASLEEP else State.SETTLING
            active -> State.AWAKE_ACTIVE
            now - startedAt < 60_000 && calmFor < 60_000 -> State.UNKNOWN
            calmFor >= Prefs.sleepAfterMin * 60_000L -> State.ASLEEP
            state == State.AWAKE_QUIET && calmFor < 60_000 -> State.AWAKE_QUIET
            else -> State.SETTLING
        }

        if (next != state) {
            if (next == State.ASLEEP) Events.add("sleep", "Fell asleep 😴", push = false)
            state = next
            stateSince = now
        }

        soothe(now)

        // alerts (while auto-soothing, give the sound a chance before alerting)
        if (state == State.CRYING) {
            val soothing = soothingSince > 0
            val graceOver = !soothing || now - soothingSince >= Prefs.sootheGraceMin * 60_000L
            if (graceOver && now - lastCryAlert > Prefs.cooldownSec * 1000L) {
                lastCryAlert = now
                val msg = if (soothing) "Baby is still crying after ${fmtMin(now - soothingSince)} of soothing 😭"
                          else "Baby is crying 😭"
                Events.add("cry", msg, push = false)
                onPush(msg, "high", "baby")
            }
            wasAsleep = false
        }
        if (state == State.ASLEEP) { wasAsleep = true; awakeSince = 0L }
        val awake = state == State.AWAKE_ACTIVE || state == State.AWAKE_QUIET ||
            state == State.HAPPY || state == State.FUSSING
        if (wasAsleep && awake) {
            if (awakeSince == 0L) awakeSince = now
            if (now - awakeSince >= 30_000) {
                wasAsleep = false
                awakeSince = 0L
                Events.add("wake", "Woke up 👀 (${state.label.lowercase()})", push = false)
                if (Prefs.wakeAlerts && now - lastWakeAlert > 5 * 60_000L) {
                    lastWakeAlert = now
                    onPush("Baby is awake 👀 ${state.label}", "default", "eyes")
                }
            }
        } else if (!awake) {
            awakeSince = 0L
        }

        recordTimeline(now)
    }

    private fun fmtMin(ms: Long): String {
        val m = (ms / 60_000).toInt()
        return if (m < 1) "less than a minute" else if (m == 1) "1 minute" else "$m minutes"
    }

    /** Auto-soothe: after 5 s of fussing/crying, start the chosen sound; notice when she calms down. */
    private fun soothe(now: Long) {
        val upset = state == State.CRYING || state == State.FUSSING
        if (upset) { if (upsetSince == 0L) upsetSince = now; calmSince = 0L } else upsetSince = 0L
        val s = soother ?: return

        if (soothingSince > 0) {
            if (!s.isPlaying()) {            // timer ran out or someone stopped it
                soothingSince = 0L; lastSootheEnd = now
                return
            }
            if (!upset) {
                if (calmSince == 0L) calmSince = now
                if (now - calmSince >= 60_000) {
                    Events.add("soothe", "Calmed down 😌 (soothing helped after ${fmtMin(calmSince - soothingSince)})", push = false)
                    soothingSince = 0L; lastSootheEnd = now
                }
            }
            return
        }
        if (Prefs.autoSoothe && upset && now - upsetSince >= 5000 && now - lastSootheEnd > 60_000 && !s.isPlaying()) {
            if (s.play(Prefs.sootheSound, Prefs.sootheMinutes)) {
                soothingSince = now
                Events.add("soothe", "Started soothing: ${s.currentName() ?: "sound"} 🎶", push = false)
            }
        }
    }

    val soothingActiveSec: Long get() = if (soothingSince == 0L) 0 else (System.currentTimeMillis() - soothingSince) / 1000

    private fun recordTimeline(now: Long) {
        val minute = now / 60_000
        if (countingMinute == 0L) countingMinute = minute
        if (minute != countingMinute) {
            val c = minuteCounts.maxByOrNull { it.value }?.key ?: '-'
            if (timelineMinute != 0L) {
                // fill gaps (app was stopped) with "unknown"
                val gap = (countingMinute - timelineMinute - 1).coerceIn(0, 1440)
                repeat(gap.toInt()) { timeline.append('-') }
            }
            timeline.append(c)
            timelineMinute = countingMinute
            if (timeline.length > 1440) timeline.delete(0, timeline.length - 1440)
            minuteCounts.clear()
            countingMinute = minute
            save()
        }
        minuteCounts[state.code] = (minuteCounts[state.code] ?: 0) + 1
    }

    private fun save() {
        try { file.writeText("$timelineMinute\n$timeline") } catch (_: Exception) {}
    }

    private fun load() {
        try {
            if (!file.isFile) return
            val lines = file.readLines()
            timelineMinute = lines[0].toLong()
            timeline.append(lines.getOrElse(1) { "" })
        } catch (_: Exception) {
            timeline.clear(); timelineMinute = 0L
        }
    }

    // ---------- status ----------

    @Synchronized
    fun toJson(now: Long): JSONObject {
        val (open, closed) = eyeCounts(now)
        val eyesText = when {
            now - lastFaceSeen > 20_000 && open + closed == 0 -> "Face not visible"
            open >= 2 && open > closed -> "Open"
            closed >= 2 && closed >= open -> "Closed"
            else -> "Not sure"
        }
        val (motionText, motionValue) = motionLabel(now)
        val cry = audioSince(now, 2000).maxOfOrNull { it.cry } ?: 0f

        // last 12 h of the timeline, ending at the current minute
        val minute = now / 60_000
        val tl = StringBuilder(timeline)
        if (timelineMinute != 0L) repeat((minute - timelineMinute - 1).coerceIn(0, 720).toInt()) { tl.append('-') }
        tl.append(state.code)
        val last = if (tl.length > 720) tl.substring(tl.length - 720) else tl.toString()
        var total = 0; var longest = 0; var run = 0; var wakings = 0; var prevSleep = false
        for (ch in last) {
            val sleeping = ch == 'S'
            if (sleeping) { total++; run++; longest = maxOf(longest, run) } else run = 0
            if (prevSleep && (ch == 'A' || ch == 'Q' || ch == 'H' || ch == 'F' || ch == 'C')) wakings++
            prevSleep = sleeping || (prevSleep && ch == 's')
        }

        return JSONObject()
            .put("state", state.name.lowercase())
            .put("emoji", state.emoji)
            .put("label", state.label)
            .put("since", (now - stateSince) / 1000)
            .put("sound", soundLabel(now))
            .put("cry", (cry * 100).toInt())
            .put("motion", motionText)
            .put("motionValue", motionValue)
            .put("eyes", eyesText)
            .put("smart", classifier != null)
            .put("sleep", JSONObject()
                .put("timeline", last)
                .put("total", total)
                .put("longest", longest)
                .put("wakings", wakings)
                .put("sleepAfter", Prefs.sleepAfterMin))
    }

    companion object {
        /** Fraction of the cot area that must change for a second to count as "moving". */
        const val MOVE = 0.012
    }
}
