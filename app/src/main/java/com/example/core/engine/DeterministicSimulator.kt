package com.example.core.engine

import com.example.core.model.CanvasLoopMode
import com.example.core.model.FeatureTimelineV2
import com.example.core.model.KeyframeItem
import com.example.core.model.MappingItem
import com.example.core.model.ProjectState
import com.example.core.model.SceneCatalog
import com.example.core.model.SceneRenderSnapshot
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

data class ParticleState(
    var x: Float = 0f,
    var y: Float = 0f,
    var z: Float = 0f,
    var vx: Float = 0f,
    var vy: Float = 0f,
    var vz: Float = 0f,
    var life: Float = 0f,
    var maxLife: Float = 1f,
    var size: Float = 1f
)

data class RenderFrameInput(
    val t: Float,
    val sceneId: String,
    val intensity: Float,
    val scale: Float,
    val rotationAngle: Float,
    val colorPulse: Float,
    val opacity: Float,
    val bloom: Float,
    val cameraPunch: Float,
    val positionOffset: Float,
    val hueShift: Float,
    val flashPulse: Float,
    val bass: Float,
    val mid: Float,
    val treble: Float,
    val energy: Float,
    val estimatedLuma: Float,
    val particles: List<ParticleState>,
    val sceneSnapshot: SceneRenderSnapshot = SceneRenderSnapshot(sceneId = sceneId),
    val lowMid: Float = 0f,
    val highMid: Float = 0f,
    val kickTriggered: Boolean = false,
    val snareTriggered: Boolean = false,
    val lastKickAgeSec: Float = 10f,
    val kickPunch: Float = 0f,
    val snareAccent: Float = 0f,
    val kickIndex: Int = 0,
    val rms: Float = 0f,
    val songTitle: String = "",
    val seed: Int = 133742,
    val pickerActive: Boolean = false,
    val pickerFrozen: Boolean = false,
    val pickerSelectedCellIndex: Int = 0,
    val pickerScrollRows: Float = 0f
)

data class SimulationCheckpoint(
    val stepIndex: Long,
    val simTime: Float,
    val rngState: Int,
    val rotationAngle: Float,
    val cameraPunch: Float,
    val flashPulse: Float,
    val flashTimestamps: List<Float>,
    val particles: List<ParticleState>,
    val nextParticleCursor: Int = 0,
    val lastKickTimeSec: Float = -10f,
    val recentKickTimes: List<Float> = listOf(-10f, -10f, -10f),
    val recentSnareTimes: List<Float> = listOf(-10f, -10f, -10f),
    val kickCount: Int = 0
)

/**
 * Deterministic fixed-timestep (1/60s) simulation engine shared between Preview and MP4 Export.
 * Supports:
 * - Zero non-deterministic APIs (uses Mulberry32Rng exclusively)
 * - Zero-allocation off-render warm-up from t = 0 when starting mid-song or switching presets
 * - 60-frame checkpoint serialization & restore
 * - Continuous Loop 200ms end-to-start crossfade blending
 */
class DeterministicSimulator(
    seed: Int,
    private val maxParticles: Int = 600
) {
    companion object {
        const val FIXED_DT = 1f / 60f
        const val CROSSFADE_SECONDS = 0.200f

        /**
         * Maps a Canvas export frame index in [0, totalFrames - 1] onto the forward half-range
         * [0, midIdx] and mirrors back to 0 so Rebound loops seamlessly end-to-start.
         */
        fun resolveReboundSourceIndex(frameIdx: Int, totalFrames: Int): Int {
            if (totalFrames <= 1) return 0
            val clamped = frameIdx.coerceIn(0, totalFrames - 1)
            val midIdx = (totalFrames - 1) / 2
            return if (clamped <= midIdx) {
                clamped
            } else {
                (totalFrames - 1 - clamped).coerceIn(0, midIdx)
            }
        }
    }

    private val rng = Mulberry32Rng(seed)
    private val flashGate = FlashLimiter.SlidingWindowGate(FlashLimiter.MAX_FLASHES_PER_SECOND)
    private val particles = MutableList(maxParticles.coerceAtLeast(1)) { ParticleState() }
    private var nextParticleCursor = 0
    private var activePoolHighWater = 0

    var stepIndex: Long = 0L
        private set
    var simTime: Float = 0f
        private set
    var rotationAngle: Float = 0f
        private set
    var cameraPunch: Float = 0f
        private set
    var flashPulse: Float = 0f
        private set
    private var lastKickTimeSec: Float = -10f
    private val recentKickTimes = floatArrayOf(-10f, -10f, -10f)
    private var recentKickCursor = 0
    private var kickCount = 0
    private val recentSnareTimes = floatArrayOf(-10f, -10f, -10f)
    private var recentSnareCursor = 0

    fun reset(seed: Int) {
        rng.restoreState(seed)
        flashGate.restore(emptyList())
        for (i in 0 until activePoolHighWater) {
            val p = particles[i]
            p.life = 0f
            p.x = 0f; p.y = 0f; p.z = 0f
            p.vx = 0f; p.vy = 0f; p.vz = 0f
        }
        activePoolHighWater = 0
        nextParticleCursor = 0
        stepIndex = 0L
        simTime = 0f
        rotationAngle = 0f
        cameraPunch = 0f
        flashPulse = 0f
        lastKickTimeSec = -10f
        recentKickTimes[0] = -10f; recentKickTimes[1] = -10f; recentKickTimes[2] = -10f
        recentKickCursor = 0
        kickCount = 0
        recentSnareTimes[0] = -10f; recentSnareTimes[1] = -10f; recentSnareTimes[2] = -10f
        recentSnareCursor = 0
    }

    /**
     * Warm-up from t=0 without rendering or allocating output ParticleState copies,
     * keeping preset switches and mid-song scrubbing jitter-free at 60 FPS.
     */
    fun warmUpTo(
        targetTimeSeconds: Float,
        timeline: FeatureTimelineV2,
        project: ProjectState
    ) {
        reset(project.seed)
        val steps = (targetTimeSeconds / FIXED_DT).roundToInt().coerceAtLeast(0)
        repeat(steps) {
            advanceStepInternal(timeline, project, allocateOutput = false)
        }
    }

    /**
     * Advances deterministic simulation state by one 1/60s tick without allocating output lists.
     * Used during accumulator catch-up in real-time preview.
     */
    fun stepAdvanceOnly(timeline: FeatureTimelineV2, project: ProjectState) {
        advanceStepInternal(timeline, project, allocateOutput = false)
    }

    fun stepSingle(timeline: FeatureTimelineV2, project: ProjectState): RenderFrameInput {
        return advanceStepInternal(timeline, project, allocateOutput = true)!!
    }

    private fun advanceStepInternal(
        timeline: FeatureTimelineV2,
        project: ProjectState,
        allocateOutput: Boolean
    ): RenderFrameInput? {
        val t = stepIndex * FIXED_DT
        simTime = t
        val sample = TimelineSampler.sample(timeline, t, FIXED_DT)
        val mapped = MappingEngine.evaluate(sample, project.mappings, stemsAvailable = true)
        val activeKeyframe = resolveActiveKeyframe(t, project.activeSceneId, project.keyframes)
        val sceneId = activeKeyframe.first
        val intensity = activeKeyframe.second
        val sceneDesc = SceneCatalog.find(sceneId)
        val sceneCap = sceneDesc.maxParticles

        if (sample.kickTriggered) {
            lastKickTimeSec = t
            recentKickTimes[recentKickCursor % 3] = t
            recentKickCursor++
            kickCount++
        }
        if (sample.snareTriggered) {
            recentSnareTimes[recentSnareCursor % 3] = t
            recentSnareCursor++
        }

        // Rotation advances deterministically
        rotationAngle = (rotationAngle + mapped.rotationSpeed * FIXED_DT * 1.4f * intensity) % 360f

        // Camera punch impulse + deterministic decay
        if (mapped.cameraPunchTriggered) {
            cameraPunch = maxOf(cameraPunch, mapped.cameraPunchIntensity * 0.35f * intensity)
        }
        cameraPunch *= exp(-FIXED_DT / 0.14f)

        // Flash pulse gated by FlashLimiter
        val flashAllowed = !project.limiterConfig.enabled || flashGate.tryTriggerFlash(t)
        if (mapped.colorPulse > 0.25f && sample.beatTriggered && flashAllowed) {
            val maxFlash = if (project.limiterConfig.enabled) 0.52f else 0.95f
            flashPulse = maxOf(flashPulse, mapped.colorPulse * maxFlash * intensity)
        }
        flashPulse *= exp(-FIXED_DT / 0.11f)

        // Particle burst + ambient subtle drift (bounded by active scene particle cap)
        if (sceneCap > 0 && particles.isNotEmpty()) {
            val activeLimit = minOf(particles.size, sceneCap)
            if (activeLimit > activePoolHighWater) {
                activePoolHighWater = activeLimit
            }
            val burstCount = if (mapped.particleBurstTriggered) mapped.particleBurstCount else 0
            for (i in 0 until burstCount) {
                val p = particles[nextParticleCursor % activeLimit]
                nextParticleCursor = (nextParticleCursor + 1) % activeLimit
                val theta = rng.nextRange(0f, 6.283185f)
                val phi = rng.nextRange(-1.2f, 1.2f)
                val speed = rng.nextRange(1.2f, 3.6f) * intensity
                p.x = rng.nextRange(-0.15f, 0.15f)
                p.y = rng.nextRange(-0.15f, 0.15f)
                p.z = rng.nextRange(-0.15f, 0.15f)
                p.vx = cos(theta) * cos(phi) * speed
                p.vy = sin(phi) * speed
                p.vz = sin(theta) * cos(phi) * speed
                p.maxLife = rng.nextRange(0.55f, 1.35f)
                p.life = p.maxLife
                p.size = rng.nextRange(0.7f, 1.8f)
            }

            if (sample.treble > 0.3f) {
                val p = particles[nextParticleCursor % activeLimit]
                nextParticleCursor = (nextParticleCursor + 1) % activeLimit
                p.x = rng.nextRange(-1.8f, 1.8f)
                p.y = rng.nextRange(-1.4f, 1.4f)
                p.z = rng.nextRange(-2.2f, 0.2f)
                p.vx = rng.nextRange(-0.2f, 0.2f)
                p.vy = rng.nextRange(0.1f, 0.45f)
                p.vz = rng.nextRange(0.4f, 1.1f)
                p.maxLife = 1.2f
                p.life = 1.2f
                p.size = rng.nextRange(0.4f, 1.0f)
            }

            for (i in 0 until activePoolHighWater) {
                val p = particles[i]
                if (p.life > 0f) {
                    p.x += p.vx * FIXED_DT
                    p.y += p.vy * FIXED_DT
                    p.z += p.vz * FIXED_DT
                    p.vx *= 0.985f
                    p.vy *= 0.985f
                    p.vz *= 0.985f
                    p.life = (p.life - FIXED_DT).coerceAtLeast(0f)
                }
            }
        }

        stepIndex++
        if (!allocateOutput) return null

        var aliveCount = 0
        if (sceneCap > 0) {
            for (i in 0 until activePoolHighWater) {
                if (particles[i].life > 0f) aliveCount++
            }
        }
        val activeParticlesRatio = if (sceneCap <= 0) 0f else aliveCount.toFloat() / maxOf(1, sceneCap).toFloat()
        val estimatedLuma = (0.12f + mapped.bloom * 0.22f + flashPulse * 0.50f + activeParticlesRatio * 0.12f)
            .coerceIn(0f, 1f)

        val liveParticlesSnapshot = if (sceneCap <= 0 || aliveCount == 0) {
            emptyList()
        } else {
            ArrayList<ParticleState>(aliveCount).apply {
                for (i in 0 until activePoolHighWater) {
                    val p = particles[i]
                    if (p.life > 0f) add(p.copy())
                }
            }
        }

        val input = RenderFrameInput(
            t = t,
            sceneId = sceneId,
            intensity = intensity,
            scale = mapped.scale,
            rotationAngle = rotationAngle,
            colorPulse = mapped.colorPulse,
            opacity = mapped.opacity,
            bloom = if (project.limiterConfig.enabled) mapped.bloom.coerceAtMost(0.85f) else mapped.bloom,
            cameraPunch = cameraPunch,
            positionOffset = mapped.positionOffset,
            hueShift = mapped.hueShift,
            flashPulse = flashPulse,
            bass = sample.bass,
            mid = sample.mid,
            treble = sample.treble,
            energy = sample.energy,
            estimatedLuma = estimatedLuma,
            particles = liveParticlesSnapshot,
            sceneSnapshot = project.renderSnapshot.copy(
                sceneId = sceneId,
                visualMode = sceneDesc.mode
            ),
            lowMid = sample.lowMid,
            highMid = sample.highMid,
            kickTriggered = sample.kickTriggered,
            snareTriggered = sample.snareTriggered,
            lastKickAgeSec = (t - lastKickTimeSec).coerceAtLeast(0f),
            kickPunch = TemplateEnvelopeMath.kickPunch(t, recentKickTimes),
            snareAccent = TemplateEnvelopeMath.snareAccent(t, recentSnareTimes),
            kickIndex = kickCount,
            rms = sample.rms,
            songTitle = project.title,
            seed = project.seed
        )
        return input
    }

    /**
     * Blends two RenderFrameInputs for Spotify Canvas Continuous Loop 200ms end-to-start crossfade.
     */
    fun blendFrames(a: RenderFrameInput, b: RenderFrameInput, alpha: Float): RenderFrameInput {
        val t = alpha.coerceIn(0f, 1f)
        fun mix(x: Float, y: Float) = x + (y - x) * t
        val blendedSnapshot = a.sceneSnapshot.copy(
            backdropOpacity = mix(a.sceneSnapshot.backdropOpacity, b.sceneSnapshot.backdropOpacity),
            dropShadowStrength = mix(a.sceneSnapshot.dropShadowStrength, b.sceneSnapshot.dropShadowStrength),
            fogDensity = mix(a.sceneSnapshot.fogDensity, b.sceneSnapshot.fogDensity),
            bloomIntensity = mix(a.sceneSnapshot.bloomIntensity, b.sceneSnapshot.bloomIntensity),
            vignetteIntensity = mix(a.sceneSnapshot.vignetteIntensity, b.sceneSnapshot.vignetteIntensity)
        )
        return a.copy(
            scale = mix(a.scale, b.scale),
            rotationAngle = mix(a.rotationAngle, b.rotationAngle),
            colorPulse = mix(a.colorPulse, b.colorPulse),
            opacity = mix(a.opacity, b.opacity),
            bloom = mix(a.bloom, b.bloom),
            cameraPunch = mix(a.cameraPunch, b.cameraPunch),
            positionOffset = mix(a.positionOffset, b.positionOffset),
            hueShift = mix(a.hueShift, b.hueShift),
            flashPulse = mix(a.flashPulse, b.flashPulse),
            bass = mix(a.bass, b.bass),
            mid = mix(a.mid, b.mid),
            treble = mix(a.treble, b.treble),
            energy = mix(a.energy, b.energy),
            lowMid = mix(a.lowMid, b.lowMid),
            highMid = mix(a.highMid, b.highMid),
            lastKickAgeSec = mix(a.lastKickAgeSec, b.lastKickAgeSec),
            kickPunch = mix(a.kickPunch, b.kickPunch),
            snareAccent = mix(a.snareAccent, b.snareAccent),
            rms = mix(a.rms, b.rms),
            sceneSnapshot = blendedSnapshot
        )
    }

    /**
     * Sub-frame temporal interpolation between fixed 1/60s simulation ticks
     * so 24, 30, 60, 90, 120, and 144 FPS exports keep identical speed and smooth motion.
     */
    fun sampleSubFrame(a: RenderFrameInput, b: RenderFrameInput, alpha: Float): RenderFrameInput {
        val frac = alpha.coerceIn(0f, 1f)
        if (frac <= 0.0001f) return a
        if (frac >= 0.9999f) return b
        fun mix(x: Float, y: Float) = x + (y - x) * frac
        return blendFrames(a, b, frac).copy(
            t = mix(a.t, b.t),
            estimatedLuma = mix(a.estimatedLuma, b.estimatedLuma)
        )
    }

    fun createCheckpoint(): SimulationCheckpoint = SimulationCheckpoint(
        stepIndex = stepIndex,
        simTime = simTime,
        rngState = rng.state,
        rotationAngle = rotationAngle,
        cameraPunch = cameraPunch,
        flashPulse = flashPulse,
        flashTimestamps = flashGate.snapshot(),
        particles = particles.map { it.copy() },
        nextParticleCursor = nextParticleCursor,
        lastKickTimeSec = lastKickTimeSec,
        recentKickTimes = recentKickTimes.toList(),
        recentSnareTimes = recentSnareTimes.toList(),
        kickCount = kickCount
    )

    fun restoreCheckpoint(cp: SimulationCheckpoint) {
        stepIndex = cp.stepIndex
        simTime = cp.simTime
        rng.restoreState(cp.rngState)
        rotationAngle = cp.rotationAngle
        cameraPunch = cp.cameraPunch
        flashPulse = cp.flashPulse
        lastKickTimeSec = cp.lastKickTimeSec
        for (i in 0 until 3) {
            recentKickTimes[i] = cp.recentKickTimes.getOrElse(i) { -10f }
            recentSnareTimes[i] = cp.recentSnareTimes.getOrElse(i) { -10f }
        }
        kickCount = cp.kickCount
        flashGate.restore(cp.flashTimestamps)
        nextParticleCursor = cp.nextParticleCursor.coerceIn(0, (particles.size - 1).coerceAtLeast(0))
        for (i in particles.indices) {
            if (i < cp.particles.size) {
                particles[i] = cp.particles[i].copy()
            } else {
                particles[i] = ParticleState()
            }
        }
        activePoolHighWater = particles.size
    }

    fun computeDeterministicStateHash(): Long {
        var h = 1125899906842597L
        h = 31 * h + stepIndex
        h = 31 * h + rng.state.toLong()
        h = 31 * h + java.lang.Float.floatToRawIntBits(rotationAngle)
        h = 31 * h + java.lang.Float.floatToRawIntBits(cameraPunch)
        h = 31 * h + java.lang.Float.floatToRawIntBits(flashPulse)
        for (i in 0 until minOf(32, particles.size)) {
            val p = particles[i]
            h = 31 * h + java.lang.Float.floatToRawIntBits(p.x)
            h = 31 * h + java.lang.Float.floatToRawIntBits(p.y)
            h = 31 * h + java.lang.Float.floatToRawIntBits(p.life)
        }
        return h
    }

    private fun resolveActiveKeyframe(
        t: Float,
        defaultSceneId: String,
        keyframes: List<KeyframeItem>
    ): Pair<String, Float> {
        if (keyframes.isEmpty()) return defaultSceneId to 1f
        val tMs = (t * 1000f).toLong()
        var best: KeyframeItem? = null
        for (i in keyframes.indices) {
            val kf = keyframes[i]
            if (kf.timestampMs <= tMs && (best == null || kf.timestampMs > best.timestampMs)) {
                best = kf
            }
        }
        return if (best != null) best.sceneId to best.intensity else defaultSceneId to 1f
    }
}
