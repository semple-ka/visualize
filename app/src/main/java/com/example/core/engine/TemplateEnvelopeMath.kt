package com.example.core.engine

import com.example.core.model.FeatureTimelineV2
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure stateless math for the 2D template system (envelopes, blob contour, waveform window,
 * 12-band spectrum pooling, safe-area offset clamping, and red-area safety metrics).
 * Zero allocations in render paths and zero non-deterministic time/random APIs.
 */
object TemplateEnvelopeMath {

    const val WAVEFORM_SAMPLES = 256
    const val SPECTRUM_BANDS = 12
    const val MAX_BLOB_DEVIATION = 0.35f

    /**
     * Stateless integer-hashed pseudo-random value in [0f, 1f].
     */
    fun randHash(seed: Int, i: Int, j: Int = 0): Float {
        var h = seed.toLong() * 0x9E3779B97F4A7C15UL.toLong()
        h = h xor (i.toLong() * 0xBF58476D1CE4E5B9UL.toLong())
        h = h xor (j.toLong() * 0x94D049BB133111EBUL.toLong())
        h = (h xor (h ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
        h = (h xor (h ushr 27)) * 0x94D049BB133111EBUL.toLong()
        h = h xor (h ushr 31)
        return ((h ushr 40).toInt() and 0xFFFFFF) / 16777215f
    }

    /**
     * Attack/decay envelope:
     * ramp(a) = a < attack ? a / attack : exp(-(a - attack) / decay)
     */
    fun envelopeRamp(ageSec: Float, attackSec: Float, decaySec: Float): Float {
        if (ageSec < 0f) return 0f
        if (ageSec < attackSec) {
            return if (attackSec > 0f) (ageSec / attackSec).coerceIn(0f, 1f) else 1f
        }
        return exp(-(ageSec - attackSec) / max(0.001f, decaySec)).coerceIn(0f, 1f)
    }

    /**
     * Evaluates max envelope over the last 3 trigger timestamps stored in a fixed-size float ring.
     */
    fun maxOverRecentEvents(
        t: Float,
        recentTimes: FloatArray,
        attackSec: Float,
        decaySec: Float
    ): Float {
        var best = 0f
        for (idx in recentTimes.indices) {
            val eventT = recentTimes[idx]
            if (eventT >= 0f && t >= eventT) {
                val age = t - eventT
                if (age <= attackSec + decaySec * 6f) {
                    val v = envelopeRamp(age, attackSec, decaySec)
                    if (v > best) best = v
                }
            }
        }
        return best.coerceIn(0f, 1f)
    }

    fun kickPunch(t: Float, recentKickTimes: FloatArray): Float =
        maxOverRecentEvents(t, recentKickTimes, attackSec = 0.04f, decaySec = 0.20f)

    fun snareAccent(t: Float, recentSnareTimes: FloatArray): Float =
        maxOverRecentEvents(t, recentSnareTimes, attackSec = 0.02f, decaySec = 0.12f)

    /**
     * Evaluates kickPunch at time t directly from timeline frames (attack 0.04s, decay 0.20s over last 3 kicks)
     * plus total kicks encountered up to t so alternating signs stay stateless under seeking.
     */
    fun kickPunchFromTimeline(timeline: FeatureTimelineV2?, t: Float): Pair<Float, Int> {
        if (timeline == null || timeline.frames.isEmpty()) return 0f to 0
        val recent = floatArrayOf(-10f, -10f, -10f)
        var cursor = 0
        var kickCount = 0
        val frames = timeline.frames
        var prevKick = false
        for (i in frames.indices) {
            val f = frames[i]
            if (f.t > t) break
            if (f.kick && !prevKick) {
                recent[cursor % 3] = f.t
                cursor++
                kickCount++
            }
            prevKick = f.kick
        }
        return kickPunch(t, recent) to kickCount
    }

    fun snareAccentFromTimeline(timeline: FeatureTimelineV2?, t: Float): Float {
        if (timeline == null || timeline.frames.isEmpty()) return 0f
        val recent = floatArrayOf(-10f, -10f, -10f)
        var cursor = 0
        val frames = timeline.frames
        var prevSnare = false
        for (i in frames.indices) {
            val f = frames[i]
            if (f.t > t) break
            if (f.snare && !prevSnare) {
                recent[cursor % 3] = f.t
                cursor++
            }
            prevSnare = f.snare
        }
        return snareAccent(t, recent)
    }

    /**
     * Shortest signed angular distance on circle in [-PI, PI].
     */
    fun wrappedAngleDiff(a: Float, b: Float): Float {
        var d = (a - b) % (2f * PI.toFloat())
        if (d > PI.toFloat()) d -= 2f * PI.toFloat()
        if (d < -PI.toFloat()) d += 2f * PI.toFloat()
        return d
    }

    /**
     * Evaluates T1 Blob radial deformation multiplier r(theta)/R - 1f:
     * - Ears at +-38 deg, sigma 16 deg, A = 0.28 * max(punch, 0.3 * bass)
     * - Side bumps at +-90 deg, sigma 22 deg, A = 0.08 * lowMid
     * - Bottom bump at 180 deg, sigma 25 deg, A = 0.06 * mid
     * - Breathing 0.015 * sum_{k=3..5} cos(k*theta + phi_k + 0.2*t)
     * Clamped to [-MAX_BLOB_DEVIATION, MAX_BLOB_DEVIATION].
     */
    fun computeBlobDeviation(
        thetaRad: Float,
        bass: Float,
        lowMid: Float,
        mid: Float,
        kickPunch: Float,
        t: Float,
        seed: Int
    ): Float {
        fun gauss(centerDeg: Float, sigmaDeg: Float): Float {
            val c = centerDeg * (PI.toFloat() / 180f)
            val s = sigmaDeg * (PI.toFloat() / 180f)
            val d = wrappedAngleDiff(thetaRad, c) / s
            return exp(-0.5f * d * d)
        }

        val earAmp = 0.28f * max(kickPunch.coerceIn(0f, 1f), 0.3f * bass.coerceIn(0f, 1f))
        val sideAmp = 0.08f * lowMid.coerceIn(0f, 1f)
        val botAmp = 0.06f * mid.coerceIn(0f, 1f)

        var dev = earAmp * (gauss(38f, 16f) + gauss(-38f, 16f))
        dev += sideAmp * (gauss(90f, 22f) + gauss(-90f, 22f))
        dev += botAmp * gauss(180f, 25f)

        var breath = 0f
        for (k in 3..5) {
            val phi = 2f * PI.toFloat() * randHash(seed, k, 7)
            breath += cos(k * thetaRad + phi + 0.2f * t)
        }
        dev += 0.015f * breath

        return dev.coerceIn(-MAX_BLOB_DEVIATION, MAX_BLOB_DEVIATION)
    }

    /**
     * Stateless 256-point waveform window around t scaled smoothly by rms and spectral detail.
     * Writes values in [-1f, 1f] directly into caller's reused [out] array (length >= 256).
     */
    fun fillWaveform256(
        t: Float,
        rms: Float,
        bass: Float,
        lowMid: Float,
        mid: Float,
        highMid: Float,
        treble: Float,
        seed: Int,
        out: FloatArray
    ) {
        val count = min(WAVEFORM_SAMPLES, out.size)
        val amp = (0.04f + 0.96f * rms.coerceIn(0f, 1f)).coerceIn(0f, 1f)
        val b = bass.coerceIn(0f, 1f)
        val lm = lowMid.coerceIn(0f, 1f)
        val m = mid.coerceIn(0f, 1f)
        val hm = highMid.coerceIn(0f, 1f)
        val tr = treble.coerceIn(0f, 1f)
        val phaseShift = t * 5.2f + randHash(seed, 19, 3) * 6.283185f

        for (i in 0 until count) {
            val x = i.toFloat() / max(1, count - 1).toFloat()
            val w = 2f * PI.toFloat() * x
            val raw =
                b * 0.42f * sin(w * 2f + phaseShift * 0.7f) +
                lm * 0.28f * sin(w * 5f - phaseShift * 1.1f) +
                m * 0.22f * sin(w * 11f + phaseShift * 1.7f) +
                hm * 0.16f * cos(w * 21f + phaseShift * 2.3f) +
                tr * 0.14f * sin(w * 37f - phaseShift * 3.1f) +
                0.06f * sin(w * 3f + t * 0.8f)
            // Soft fade 10% at both ends
            val edgeFade = min(x / 0.10f, (1f - x) / 0.10f).coerceIn(0f, 1f)
            out[i] = (raw * amp * edgeFade).coerceIn(-1f, 1f)
        }
    }

    /**
     * Pools continuous bands smoothly into 12 symmetric normalized bars in [0f, 1f] for T5 Triangle.
     */
    fun fillSpectrum12(
        bass: Float,
        lowMid: Float,
        mid: Float,
        highMid: Float,
        treble: Float,
        energy: Float,
        t: Float,
        out: FloatArray
    ) {
        val count = min(SPECTRUM_BANDS, out.size)
        val anchors = floatArrayOf(
            bass.coerceIn(0f, 1f),
            lowMid.coerceIn(0f, 1f),
            mid.coerceIn(0f, 1f),
            highMid.coerceIn(0f, 1f),
            treble.coerceIn(0f, 1f)
        )
        for (i in 0 until count) {
            val u = (i.toFloat() / max(1, count - 1).toFloat()) * (anchors.size - 1)
            val idx0 = u.toInt().coerceIn(0, anchors.size - 1)
            val idx1 = (idx0 + 1).coerceIn(0, anchors.size - 1)
            val frac = u - idx0
            val interp = anchors[idx0] + (anchors[idx1] - anchors[idx0]) * frac
            val ripple = 0.04f * sin(t * 2.1f + i * 0.65f)
            out[i] = (interp * (0.85f + 0.15f * energy.coerceIn(0f, 1f)) + ripple).coerceIn(0f, 1f)
        }
    }

    /**
     * Clamps template normalized offsets (relative to half short side u) so the plate never leaves the safe frame.
     */
    fun clampSafeOffset(
        offsetX: Float,
        offsetY: Float,
        aspectRatio: Float,
        sizeScale: Float
    ): Pair<Float, Float> {
        val aspect = aspectRatio.coerceAtLeast(0.25f)
        val halfW = if (aspect >= 1f) aspect else 1f
        val halfH = if (aspect >= 1f) 1f else 1f / aspect
        val plateHalf = (0.36f * sizeScale.coerceIn(0.5f, 2.0f))
        val limitX = max(0.05f, halfW - plateHalf - 0.08f)
        val limitY = max(0.05f, halfH - plateHalf - 0.12f)
        return offsetX.coerceIn(-limitX, limitX) to offsetY.coerceIn(-limitY, limitY)
    }
}
