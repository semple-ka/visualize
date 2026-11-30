package com.example.core.engine

import com.example.core.model.MappingCurve
import com.example.core.model.MappingItem
import com.example.core.model.MappingSource
import com.example.core.model.MappingTarget
import kotlin.math.pow

data class EvaluatedFrameParams(
    val scale: Float = 1f,
    val rotationSpeed: Float = 0.6f,
    val colorPulse: Float = 0f,
    val opacity: Float = 1f,
    val bloom: Float = 0.25f,
    val cameraPunchTriggered: Boolean = false,
    val cameraPunchIntensity: Float = 0f,
    val particleBurstTriggered: Boolean = false,
    val particleBurstCount: Int = 0,
    val positionOffset: Float = 0f,
    val hueShift: Float = 0f
)

/**
 * Evaluates Mapping v2 bindings without tauMs (smoothing is already baked into Timeline v2).
 * All frequency bands and instrument/vocal spectral focus sources (VOCAL, OTHER, GUITAR, PIANO)
 * are unlocked and evaluated deterministically offline.
 */
object MappingEngine {

    fun evaluate(
        sample: SampledTimelineState,
        mappings: List<MappingItem>,
        stemsAvailable: Boolean = true
    ): EvaluatedFrameParams {
        var scale = 1f
        var rotationSpeed = 0.5f
        var colorPulse = 0f
        var opacity = 1f
        var bloom = 0.25f
        var cameraPunchTrig = false
        var cameraPunchVal = 0f
        var burstTrig = false
        var burstCount = 0
        var positionOffset = 0f
        var hueShift = 0f

        for (mapping in mappings) {
            if (!mapping.enabled) continue
            if (mapping.source.requiresStem && !stemsAvailable) continue

            val raw = when (mapping.source) {
                MappingSource.BASS -> sample.bass
                MappingSource.KICK -> if (sample.kickTriggered) 1f else 0f
                MappingSource.SNARE -> if (sample.snareTriggered) 1f else 0f
                MappingSource.BEAT -> if (sample.beatTriggered) 1f else 0f
                MappingSource.ENERGY -> sample.energy
                MappingSource.TREBLE -> sample.treble
                MappingSource.VOCAL -> (sample.mid * 0.55f + sample.highMid * 0.45f).coerceIn(0f, 1f)
                MappingSource.OTHER -> (sample.lowMid * 0.50f + sample.mid * 0.30f + sample.treble * 0.20f).coerceIn(0f, 1f)
                MappingSource.GUITAR -> (sample.highMid * 0.55f + sample.mid * 0.25f + if (sample.snareTriggered) 0.20f else 0f).coerceIn(0f, 1f)
                MappingSource.PIANO -> (sample.lowMid * 0.35f + sample.mid * 0.40f + sample.highMid * 0.25f).coerceIn(0f, 1f)
            }

            if (raw < mapping.threshold) continue
            val normalized = if (mapping.threshold >= 0.99f) raw else {
                ((raw - mapping.threshold) / (1f - mapping.threshold)).coerceIn(0f, 1f)
            }
            val curved = applyCurve(normalized, mapping.curve)
            val mapped = mapping.min + (mapping.max - mapping.min) * curved

            when (mapping.target) {
                MappingTarget.SCALE -> scale = mapped.coerceIn(0.4f, 2.5f)
                MappingTarget.ROTATION -> rotationSpeed = mapped
                MappingTarget.COLOR -> colorPulse = mapped.coerceIn(0f, 1f)
                MappingTarget.OPACITY -> opacity = mapped.coerceIn(0.1f, 1f)
                MappingTarget.BLOOM -> bloom = mapped.coerceIn(0f, 1.5f)
                MappingTarget.CAMERA_PUNCH -> if (curved > 0.05f) {
                    cameraPunchTrig = true
                    cameraPunchVal = mapped.coerceIn(0f, 1.5f)
                }
                MappingTarget.PARTICLE_BURST -> if (curved > 0.05f) {
                    burstTrig = true
                    burstCount = (mapped * 48f).toInt().coerceIn(4, 96)
                }
                MappingTarget.POSITION -> positionOffset = mapped
                MappingTarget.HUE -> hueShift = mapped
            }
        }

        return EvaluatedFrameParams(
            scale = scale,
            rotationSpeed = rotationSpeed,
            colorPulse = colorPulse,
            opacity = opacity,
            bloom = bloom,
            cameraPunchTriggered = cameraPunchTrig,
            cameraPunchIntensity = cameraPunchVal,
            particleBurstTriggered = burstTrig,
            particleBurstCount = burstCount,
            positionOffset = positionOffset,
            hueShift = hueShift
        )
    }

    fun applyCurve(x: Float, curve: MappingCurve): Float {
        val v = x.coerceIn(0f, 1f)
        return when (curve) {
            MappingCurve.LINEAR -> v
            MappingCurve.EASE_IN -> v * v
            MappingCurve.EASE_OUT -> 1f - (1f - v) * (1f - v)
            MappingCurve.EXPONENTIAL -> v.pow(2.6f)
        }
    }
}
