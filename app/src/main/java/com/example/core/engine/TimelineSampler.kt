package com.example.core.engine

import com.example.core.model.FeatureTimelineV2
import com.example.core.model.TimelineFrame
import kotlin.math.floor

data class SampledTimelineState(
    val t: Float,
    val bass: Float,
    val lowMid: Float,
    val mid: Float,
    val highMid: Float,
    val treble: Float,
    val energy: Float,
    val flux: Float,
    val rms: Float,
    val bpm: Float,
    val beatTriggered: Boolean,
    val kickTriggered: Boolean,
    val snareTriggered: Boolean,
    val beatGridTriggered: Boolean
)

/**
 * Samples FeatureTimelineV2 at arbitrary playback/export time t:
 * - Continuous bands (bass, lowMid, mid, highMid, treble, energy, flux, rms) are linearly interpolated.
 * - Discrete events (beat, kick, snare, beatGrid) are NEVER linearly interpolated; they trigger
 *   when at least one event occurs inside the current fixed-timestep window (prevT, t].
 */
object TimelineSampler {

    fun sample(
        timeline: FeatureTimelineV2,
        t: Float,
        stepDt: Float = 1f / 60f
    ): SampledTimelineState {
        val frames = timeline.frames
        if (frames.isEmpty()) {
            return SampledTimelineState(t, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 120f, false, false, false, false)
        }

        val rawHop = timeline.hopSeconds
        val hop = if (rawHop > 0f && rawHop.isFinite()) {
            rawHop
        } else if (frames.size > 1 && frames.last().t > frames.first().t) {
            (frames.last().t - frames.first().t) / (frames.size - 1).toFloat()
        } else {
            1024f / 48000f
        }
        val safeDt = if (stepDt > 0f && stepDt.isFinite()) stepDt else 1f / 60f
        val clampedT = t.coerceIn(frames.first().t, frames.last().t)
        val exactIndex = clampedT / hop
        val idxA = floor(exactIndex).toInt().coerceIn(0, frames.lastIndex)
        val idxB = (idxA + 1).coerceIn(0, frames.lastIndex)

        val frameA = frames[idxA]
        val frameB = frames[idxB]
        val alpha = if (idxA == idxB || frameB.t == frameA.t) {
            0f
        } else {
            ((clampedT - frameA.t) / (frameB.t - frameA.t)).coerceIn(0f, 1f)
        }

        // Event window check without linear interpolation
        val windowStart = (clampedT - safeDt).coerceAtLeast(0f)
        val winStartIdx = floor(windowStart / hop).toInt().coerceIn(0, frames.lastIndex)
        val winEndIdx = floor(clampedT / hop).toInt().coerceIn(0, frames.lastIndex)

        var beatTrig = false
        var kickTrig = false
        var snareTrig = false
        var gridTrig = false
        for (i in winStartIdx..winEndIdx) {
            val f = frames[i]
            if (f.t > windowStart - 1e-5f && f.t <= clampedT + 1e-5f) {
                if (f.beat) beatTrig = true
                if (f.kick) kickTrig = true
                if (f.snare) snareTrig = true
                if (f.inBeatGrid) gridTrig = true
            }
        }

        return SampledTimelineState(
            t = clampedT,
            bass = lerp(frameA.bass, frameB.bass, alpha),
            lowMid = lerp(frameA.lowMid, frameB.lowMid, alpha),
            mid = lerp(frameA.mid, frameB.mid, alpha),
            highMid = lerp(frameA.highMid, frameB.highMid, alpha),
            treble = lerp(frameA.treble, frameB.treble, alpha),
            energy = lerp(frameA.energy, frameB.energy, alpha),
            flux = lerp(frameA.flux, frameB.flux, alpha),
            rms = lerp(frameA.rms, frameB.rms, alpha),
            bpm = frameA.bpm,
            beatTriggered = beatTrig,
            kickTriggered = kickTrig,
            snareTriggered = snareTrig,
            beatGridTriggered = gridTrig
        )
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
