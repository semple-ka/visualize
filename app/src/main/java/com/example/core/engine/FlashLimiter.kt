package com.example.core.engine

import com.example.core.model.FeatureTimelineV2
import kotlin.math.abs

/**
 * Photosensitive Flash Limiter (MVP Mandatory Safety Module):
 * - Enforces strictly <= 2 flashes inside any 1.0-second sliding window (stricter than WCAG 2.3.1 max 3/s).
 * - Stage 1: Computes allowed flash timestamps from Timeline before rendering.
 * - Stage 2: Verifies rendered luminance sequence including bloom and particle burst contributions.
 */
object FlashLimiter {

    const val MAX_FLASHES_PER_SECOND = 2
    const val SLIDING_WINDOW_SECONDS = 1.0f

    fun computeAllowedFlashSchedule(
        timeline: FeatureTimelineV2,
        maxFlashesPerSecond: Int = MAX_FLASHES_PER_SECOND
    ): Set<Int> {
        val allowedFrameIndices = HashSet<Int>()
        val recentFlashTimes = ArrayDeque<Float>()
        for (i in timeline.frames.indices) {
            val frame = timeline.frames[i]
            val isFlashCandidate = frame.beat || (frame.kick && frame.energy > 0.7f)
            if (!isFlashCandidate) continue

            while (recentFlashTimes.isNotEmpty() && frame.t - recentFlashTimes.first() >= SLIDING_WINDOW_SECONDS) {
                recentFlashTimes.removeFirst()
            }
            if (recentFlashTimes.size < maxFlashesPerSecond) {
                recentFlashTimes.addLast(frame.t)
                allowedFrameIndices.add(i)
            }
        }
        return allowedFrameIndices
    }

    /**
     * Stateful sliding-window flash gate used during fixed-timestep simulation.
     */
    class SlidingWindowGate(private val maxFlashesPerSecond: Int = MAX_FLASHES_PER_SECOND) {
        private val flashTimestamps = ArrayDeque<Float>()

        fun tryTriggerFlash(t: Float): Boolean {
            while (flashTimestamps.isNotEmpty() && t - flashTimestamps.first() >= SLIDING_WINDOW_SECONDS) {
                flashTimestamps.removeFirst()
            }
            return if (flashTimestamps.size < maxFlashesPerSecond) {
                flashTimestamps.addLast(t)
                true
            } else {
                false
            }
        }

        fun snapshot(): List<Float> = flashTimestamps.toList()

        fun restore(timestamps: List<Float>) {
            flashTimestamps.clear()
            flashTimestamps.addAll(timestamps)
        }
    }

    /**
     * Stage 2 QA Luminance Verification: counts flashes in rendered frame luminance samples
     * (including bloom + particle burst luminance) and returns the maximum flashes found in any 1s window.
     */
    fun measureMaxFlashesPerSecond(
        luminanceByFrame: List<Float>,
        fps: Float = 60f,
        lumaDeltaThreshold: Float = 0.20f
    ): Int {
        if (luminanceByFrame.size < 2) return 0
        val flashTimes = ArrayList<Float>()
        var prevWasRising = false
        for (i in 1 until luminanceByFrame.size) {
            val delta = luminanceByFrame[i] - luminanceByFrame[i - 1]
            if (delta >= lumaDeltaThreshold && !prevWasRising) {
                flashTimes.add(i / fps)
                prevWasRising = true
            } else if (delta < 0f) {
                prevWasRising = false
            }
        }

        var maxInWindow = 0
        var left = 0
        for (right in flashTimes.indices) {
            while (flashTimes[right] - flashTimes[left] >= SLIDING_WINDOW_SECONDS) {
                left++
            }
            val count = right - left + 1
            if (count > maxInWindow) maxInWindow = count
        }
        return maxInWindow
    }
}
