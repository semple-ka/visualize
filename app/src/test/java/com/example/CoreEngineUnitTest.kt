package com.example

import com.example.core.engine.DeterministicSimulator
import com.example.core.engine.FftProcessor
import com.example.core.engine.FlashLimiter
import com.example.core.engine.MappingEngine
import com.example.core.engine.SampledTimelineState
import com.example.core.engine.SpectrumTrack
import com.example.core.engine.SpectrumTrackCalculator
import com.example.core.engine.TemplateEnvelopeMath
import com.example.core.engine.TimelineSampler
import com.example.core.model.BackdropMode
import com.example.core.model.CanvasLoopMode
import com.example.core.model.FeatureTimelineV2
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.FormatPreset
import com.example.core.model.KeyframeItem
import com.example.core.model.MappingCurve
import com.example.core.model.MappingItem
import com.example.core.model.MappingSource
import com.example.core.model.MappingTarget
import com.example.core.model.PlanConfigs
import com.example.core.model.ProjectState
import com.example.core.model.SceneCatalog
import com.example.core.model.SceneRenderSnapshot
import com.example.core.model.TemplateKind
import com.example.core.model.TemplateVariant
import com.example.core.model.TimelineFrame
import com.example.core.model.VisualMode
import com.example.platform.render.GlBackend
import com.example.platform.render.GlResourceTracker
import com.example.platform.render.MoireMotionMath
import com.example.platform.render.TemplatePickerGridLayout
import com.example.platform.render.VisualModeRegistry
import com.example.platform.render.hsvToRgb
import com.example.platform.render.hsvToRgbInto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class CoreEngineUnitTest {

    private fun buildSyntheticPcm(durationSec: Float = 6f, sampleRate: Int = 48000): FloatArray {
        val total = (durationSec * sampleRate).toInt()
        val out = FloatArray(total)
        val beatIntervalSec = 0.5f // 120 BPM
        for (i in 0 until total) {
            val t = i.toFloat() / sampleRate.toFloat()
            val beatPhase = t % beatIntervalSec
            val kickEnv = exp(-beatPhase * 18f)
            val kick = sin(2.0 * PI * 60.0 * t).toFloat() * kickEnv * 0.85f

            val snarePhase = (t + 0.25f) % beatIntervalSec
            val snareEnv = exp(-snarePhase * 28f)
            val snare = sin(2.0 * PI * 4200.0 * t).toFloat() * snareEnv * 0.45f

            out[i] = (kick + snare).coerceIn(-1f, 1f)
        }
        return out
    }

    @Test
    fun fftProcessorProducesValidTimelineV2WithoutNans() {
        val pcm = buildSyntheticPcm(durationSec = 6f)
        val processor = FftProcessor()
        val timeline = processor.analyzePcm(pcm, audioHash = "test_hash_01", peakClipCount = 0)

        assertEquals(2, timeline.schemaVersion)
        assertEquals(1, timeline.analysisVersion)
        assertEquals(48000, timeline.sampleRate)
        assertEquals(1024, timeline.hopSize)
        assertEquals(1024f / 48000f, timeline.hopSeconds, 1e-6f)
        assertTrue(timeline.frames.size > 100)

        var anyKick = false
        var anyBeat = false
        for (f in timeline.frames) {
            assertFalse(f.bass.isNaN())
            assertFalse(f.treble.isNaN())
            assertFalse(f.energy.isNaN())
            assertTrue(f.bass in 0f..1f)
            assertTrue(f.energy in 0f..1f)
            if (f.kick) anyKick = true
            if (f.beat) anyBeat = true
        }
        assertTrue("Expected kick onsets in synthetic beat PCM", anyKick)
        assertTrue("Expected beat onsets in synthetic beat PCM", anyBeat)
    }

    @Test
    fun timelineSamplerInterpolatesContinuousBandsButNotEvents() {
        val hop = 1024f / 48000f
        val timeline = FeatureTimelineV2(
            audioHash = "sample_test",
            hopSeconds = hop,
            durationSeconds = hop * 3,
            bpmEstimate = 120f,
            peakClipCount = 0,
            beatGrid = emptyList(),
            frames = listOf(
                TimelineFrame(0f, 0.0f, 0f, 0f, 0f, 0f, 0.2f, 0f, beat = false, kick = false, snare = false, 0.1f, 120f, false),
                TimelineFrame(hop, 1.0f, 0f, 0f, 0f, 0f, 0.8f, 0f, beat = true, kick = true, snare = false, 0.5f, 120f, true),
                TimelineFrame(hop * 2, 0.0f, 0f, 0f, 0f, 0f, 0.2f, 0f, beat = false, kick = false, snare = false, 0.1f, 120f, false)
            )
        )

        val midSample = TimelineSampler.sample(timeline, hop * 0.5f, stepDt = 1f / 60f)
        assertEquals(0.5f, midSample.bass, 0.02f)
        assertEquals(0.5f, midSample.energy, 0.02f)

        val atEvent = TimelineSampler.sample(timeline, hop, stepDt = 1f / 60f)
        assertTrue(atEvent.beatTriggered)
        assertTrue(atEvent.kickTriggered)
        assertFalse(atEvent.snareTriggered)
    }

    @Test
    fun flashLimiterEnforcesMaxTwoFlashesPerSlidingSecond() {
        val gate = FlashLimiter.SlidingWindowGate(maxFlashesPerSecond = 2)
        var allowedCount = 0
        val luma = ArrayList<Float>()

        // Simulate 10 rapid flash attempts every 0.10s inside 1 second
        for (step in 0 until 120) {
            val t = step / 60f
            val isImpulse = (step % 6) == 0
            val flash = if (isImpulse && gate.tryTriggerFlash(t)) {
                allowedCount++
                0.75f
            } else {
                0.10f
            }
            luma.add(flash)
        }

        val measured = FlashLimiter.measureMaxFlashesPerSecond(luma, fps = 60f)
        assertTrue("Allowed flashes should be bounded (was $allowedCount)", allowedCount <= 4)
        assertTrue("Measured max flashes/sec must be <= 2, was $measured", measured <= 2)
    }

    @Test
    fun deterministicSimulatorWarmupAndCheckpointMatchContinuousRun() {
        val timeline = FftProcessor().analyzePcm(buildSyntheticPcm(durationSec = 5f), audioHash = "det_hash")
        val project = ProjectState(
            id = "proj_det",
            ownerId = "user_1",
            title = "Determinism Test",
            audioHash = "det_hash",
            audioUri = "",
            durationMs = 5000L,
            seed = 987654
        )

        // Continuous run to step 240 (4.0 seconds @ 60 Hz)
        val simA = DeterministicSimulator(project.seed, maxParticles = 300)
        for (i in 0 until 240) {
            simA.stepSingle(timeline, project)
        }
        val hashA = simA.computeDeterministicStateHash()

        // Run B with exact same seed
        val simB = DeterministicSimulator(project.seed, maxParticles = 300)
        for (i in 0 until 240) {
            simB.stepSingle(timeline, project)
        }
        assertEquals(hashA, simB.computeDeterministicStateHash())

        // Warm-up from t=0 to 3.0s (180 steps), then step 60 more steps
        val simWarm = DeterministicSimulator(project.seed, maxParticles = 300)
        simWarm.warmUpTo(3.0f, timeline, project)
        for (i in 0 until 60) {
            simWarm.stepSingle(timeline, project)
        }
        assertEquals(hashA, simWarm.computeDeterministicStateHash())

        // Checkpoint at step 120, restore on fresh simulator, continue to step 240
        val simCpSource = DeterministicSimulator(project.seed, maxParticles = 300)
        for (i in 0 until 120) {
            simCpSource.stepSingle(timeline, project)
        }
        val cp = simCpSource.createCheckpoint()

        val simResumed = DeterministicSimulator(seed = 1, maxParticles = 300)
        simResumed.restoreCheckpoint(cp)
        for (i in 120 until 240) {
            simResumed.stepSingle(timeline, project)
        }
        assertEquals(hashA, simResumed.computeDeterministicStateHash())

        // Catch-up stepAdvanceOnly followed by final stepSingle matches continuous run
        val simAdvance = DeterministicSimulator(project.seed, maxParticles = 300)
        for (i in 0 until 239) {
            simAdvance.stepAdvanceOnly(timeline, project)
        }
        simAdvance.stepSingle(timeline, project)
        assertEquals(hashA, simAdvance.computeDeterministicStateHash())
    }

    @Test
    fun freeBetaPlanAndReboundSceneRulesMatchV131Spec() {
        val plan = PlanConfigs.freeBeta
        assertEquals(Int.MAX_VALUE, plan.maxProjects)
        assertEquals(Int.MAX_VALUE, plan.maxExportsPerMonth)
        assertEquals(Int.MAX_VALUE, plan.maxCanvasExportsPerMonth)
        assertFalse(plan.watermarkOnStandard)
        assertFalse(plan.watermarkOnCanvas)
        assertEquals(1080, FormatPreset.CANVAS.effectiveWidth(plan))
        assertEquals(1920, FormatPreset.CANVAS.effectiveHeight(plan))
        assertEquals(1080, FormatPreset.TIKTOK.effectiveWidth(plan))
        assertEquals(1920, FormatPreset.TIKTOK.effectiveHeight(plan))

        assertTrue(plan.stemsEnabled)
        val reactiveScene = SceneCatalog.find("neon_tunnel")
        val ambientScene = SceneCatalog.find("ambient_horizon")
        assertTrue(CanvasLoopMode.REBOUND.isAllowed(reactiveScene.isAmbientNonReactive))
        assertTrue(CanvasLoopMode.REBOUND.isAllowed(ambientScene.isAmbientNonReactive))
        assertTrue(CanvasLoopMode.CONTINUOUS_LOOP.isAllowed(reactiveScene.isAmbientNonReactive))
    }

    @Test
    fun flagshipScenesIncludeGununganWaveSphereAndNeonStageWithGununganDefault() {
        assertEquals("gunungan_horizon", SceneCatalog.DEFAULT_SCENE_ID)
        val flagshipIds = SceneCatalog.flagshipScenes.map { it.id }.toSet()
        assertTrue(flagshipIds.contains("gunungan_horizon"))
        assertTrue(flagshipIds.contains("harmonic_sphere"))
        assertTrue(flagshipIds.contains("neon_stage"))
        assertEquals("gunungan_horizon", ProjectState(
            id = "p1", ownerId = "u1", title = "T", audioHash = "h", audioUri = "", durationMs = 1000L
        ).activeSceneId)
    }

    @Test
    fun sceneRenderSnapshot_propagatesAndInterpolatesDeterministically() {
        val snap = SceneRenderSnapshot(
            sceneId = "neon_stage",
            backdropMode = BackdropMode.CUSTOM_IMAGE,
            customBackdropUri = "https://example.com/stage.jpg",
            customBackdropLocalPath = "/data/user/0/com.example/files/backdrops/p_abc.jpg",
            customBackdropHash = "abcdef123456",
            backdropOpacity = 0.72f,
            foregroundBlendMode = ForegroundBlendMode.ALPHA_BLEND,
            dropShadowStrength = 0.48f,
            fogDensity = 0.81f,
            bloomIntensity = 0.90f,
            vignetteIntensity = 0.35f
        )

        val timeline = FftProcessor().analyzePcm(buildSyntheticPcm(durationSec = 2f), audioHash = "snap_hash")
        val projectA = ProjectState(
            id = "proj_snap",
            ownerId = "u1",
            title = "Snapshot Parity",
            audioHash = "snap_hash",
            audioUri = "",
            durationMs = 2000L,
            activeSceneId = "neon_stage",
            renderSnapshot = snap
        )
        val sim = DeterministicSimulator(projectA.seed, maxParticles = 60)
        val frameA = sim.stepSingle(timeline, projectA)
        val frameB = frameA.copy(
            sceneSnapshot = snap.copy(bloomIntensity = 0.30f, fogDensity = 0.21f, vignetteIntensity = 0.75f)
        )
        val mid = sim.blendFrames(frameA, frameB, alpha = 0.5f)
        assertEquals("neon_stage", frameA.sceneSnapshot.sceneId)
        assertEquals(BackdropMode.CUSTOM_IMAGE, mid.sceneSnapshot.backdropMode)
        assertEquals(ForegroundBlendMode.ALPHA_BLEND, mid.sceneSnapshot.foregroundBlendMode)
        assertEquals(0.60f, mid.sceneSnapshot.bloomIntensity, 1e-4f)
        assertEquals(0.51f, mid.sceneSnapshot.fogDensity, 1e-4f)
        assertEquals(0.55f, mid.sceneSnapshot.vignetteIntensity, 1e-4f)
    }

    @Test
    fun spectrumTrackCalculatorProduces64FiniteBandsAndWaveformWindow() {
        val pcm = buildSyntheticPcm(durationSec = 3f)
        val spectrum = SpectrumTrackCalculator.computeFromPcm(pcm, sampleRate = 48000)

        assertEquals(1, spectrum.spectrumVersion)
        assertEquals(SpectrumTrack.BAND_COUNT, spectrum.bandCount)
        assertTrue(spectrum.frames.isNotEmpty())

        for (frame in spectrum.frames) {
            assertEquals(64, frame.size)
            for (v in frame) {
                assertFalse("NaN detected in SpectrumTrack band", v.isNaN())
                assertTrue("Band energy out of [0,1]: $v", v in 0f..1f)
            }
        }

        val sampled = spectrum.sampleBandsAt(1.25f)
        assertEquals(64, sampled.size)
        assertTrue(sampled.none { it.isNaN() })

        val window = SpectrumTrackCalculator.waveformWindow(pcm, t = 1.0f, n = 1024, sampleRate = 48000)
        assertEquals(1024, window.size)
        assertTrue(window.any { kotlin.math.abs(it) > 0.01f })
    }

    @Test
    fun moireMotionMathClampsPhaseVelocityToMaxOnePointFiveCyclesPerSecond() {
        val dt = 1f / 60f
        val next = MoireMotionMath.stepClampedCycles(prevPhaseCycles = 0f, targetPhaseCycles = 10f, dtSec = dt)
        val maxStep = MoireMotionMath.MAX_CYCLES_PER_SECOND * dt
        assertEquals(maxStep, next, 1e-5f)

        val down = MoireMotionMath.stepClampedCycles(prevPhaseCycles = 5f, targetPhaseCycles = -5f, dtSec = dt)
        assertEquals(5f - maxStep, down, 1e-5f)
    }

    @Test
    fun visualModeRegistryEnforcesSingleMountedUnitAndZeroResourceLeaksAcross20Switches() {
        val fakeBackend = object : GlBackend {
            var nextId = 1
            val debugLogs = ArrayList<String>()
            override fun genBuffer(): Int = nextId++
            override fun deleteBuffer(id: Int) {}
            override fun uploadStaticFloatBuffer(vboId: Int, data: FloatArray) {}
            override fun genVertexArray(): Int = nextId++
            override fun bindVertexArray(vaoId: Int) {}
            override fun setupPosNormalVao(vaoId: Int, vboId: Int) {}
            override fun setupPosUvQuadVao(vaoId: Int, vboId: Int) {}
            override fun setupFloat2Vao(vaoId: Int, vboId: Int) {}
            override fun setupTemplateInstancedVao(vaoId: Int, quadVboId: Int, instanceVboId: Int) {}
            override fun deleteVertexArray(id: Int) {}
            override fun createProgram(vsSource: String, fsSource: String, tag: String): Int = nextId++
            override fun deleteProgram(id: Int) {}
            override fun genTexture(): Int = nextId++
            override fun deleteTexture(id: Int) {}
            override fun genFramebuffer(): Int = nextId++
            override fun deleteFramebuffer(id: Int) {}
            override fun genRenderbuffer(): Int = nextId++
            override fun deleteRenderbuffer(id: Int) {}
            override fun getError(): Int = 0
            override fun logDebug(tag: String, msg: String) { debugLogs.add("$tag: $msg") }
            override fun logError(tag: String, msg: String) { debugLogs.add("ERROR/$tag: $msg") }
        }

        val tracker = GlResourceTracker(fakeBackend)
        val registry = VisualModeRegistry()
        val sequence = listOf(
            "gunungan_horizon", "harmonic_sphere", "neon_stage", "two_d_template_blob", "two_d_string_art",
            "neon_tunnel", "geometric_core", "orbital_nebula", "terrain_grid", "cyber_prism",
            "starfield_warp", "ambient_horizon", "two_d_moire_lens", "gunungan_horizon", "two_d_string_art",
            "neon_stage", "harmonic_sphere", "two_d_template_horns", "neon_tunnel", "gunungan_horizon"
        )
        assertEquals(20, sequence.size)

        for (sceneId in sequence) {
            val unit = registry.ensureMounted(sceneId, tracker)
            assertEquals(sceneId, unit.sceneId)
            assertTrue(unit.isMounted)
            assertEquals("Leaked GPU delta on switch to $sceneId", 0, tracker.lastLeakDelta)
            assertEquals(0, tracker.lastGlError)

            val mem = tracker.memorySnapshot()
            if (sceneId.startsWith("two_d_template_")) {
                assertEquals(VisualMode.TWO_D, unit.mode)
                assertEquals(2, mem.vbos)
                assertEquals(1, mem.vaos)
                assertEquals(1, mem.programs)
                assertEquals(2, mem.textures)
            } else if (sceneId == "two_d_moire_lens" || sceneId == "two_d_string_art") {
                assertEquals(VisualMode.TWO_D, unit.mode)
                assertEquals(1, mem.vbos)
                assertEquals(1, mem.vaos)
                assertEquals(1, mem.programs)
                assertEquals(0, mem.textures)
            } else {
                assertEquals(VisualMode.THREE_D, unit.mode)
                assertTrue(mem.vbos in 1..5)
                assertEquals(mem.vbos, mem.vaos)
            }
        }

        registry.disposeActive(tracker)
        val empty = tracker.memorySnapshot()
        assertEquals(0, empty.vbos)
        assertEquals(0, empty.vaos)
        assertEquals(0, empty.programs)
        assertEquals(0, empty.textures)
        assertTrue(fakeBackend.debugLogs.any { it.contains("clearGLResources") })
        assertTrue(fakeBackend.debugLogs.any { it.contains("Clean dispose verified") })
    }

    @Test
    fun twoDLooksEmitZeroParticlesDuringSimulation() {
        val timeline = FftProcessor().analyzePcm(buildSyntheticPcm(durationSec = 2f), audioHash = "2d_hash")
        val project2D = ProjectState(
            id = "proj_2d",
            ownerId = "u1",
            title = "Template 2D Test",
            audioHash = "2d_hash",
            audioUri = "",
            durationMs = 2000L,
            activeSceneId = "two_d_template_blob"
        )
        val sim = DeterministicSimulator(project2D.seed, maxParticles = 1600)
        sim.warmUpTo(1.0f, timeline, project2D)
        val frame = sim.stepSingle(timeline, project2D)
        assertTrue(frame.particles.isEmpty())
        assertEquals(VisualMode.TWO_D, frame.sceneSnapshot.visualMode)
    }

    @Test
    fun timelineSamplerGuardsNonPositiveAndNonFiniteHopSeconds() {
        val frames = listOf(
            TimelineFrame(0f, 0.1f, 0f, 0f, 0f, 0f, 0.2f, 0f, false, false, false, 0.1f, 120f, false),
            TimelineFrame(0.5f, 0.9f, 0f, 0f, 0f, 0f, 0.8f, 0f, true, true, false, 0.5f, 120f, true)
        )
        val zeroHopTimeline = FeatureTimelineV2(
            audioHash = "zero_hop",
            hopSeconds = 0f,
            durationSeconds = 0.5f,
            bpmEstimate = 120f,
            peakClipCount = 0,
            beatGrid = emptyList(),
            frames = frames
        )
        val sampledZero = TimelineSampler.sample(zeroHopTimeline, 0.25f, stepDt = 0f)
        assertFalse(sampledZero.bass.isNaN())
        assertFalse(sampledZero.energy.isNaN())
        assertEquals(0.5f, sampledZero.bass, 0.02f)

        val nanHopTimeline = zeroHopTimeline.copy(hopSeconds = Float.NaN)
        val sampledNan = TimelineSampler.sample(nanHopTimeline, 0.25f)
        assertFalse(sampledNan.bass.isNaN())
        assertEquals(0.5f, sampledNan.bass, 0.02f)
    }

    @Test
    fun deterministicSimulatorResolvesKeyframesWithoutAllocation() {
        val timeline = FftProcessor().analyzePcm(buildSyntheticPcm(durationSec = 3f), audioHash = "kf_hash")
        val project = ProjectState(
            id = "proj_kf",
            ownerId = "u1",
            title = "Keyframe Scan",
            audioHash = "kf_hash",
            audioUri = "",
            durationMs = 3000L,
            activeSceneId = "gunungan_horizon",
            keyframes = listOf(
                KeyframeItem(id = "k2", timestampMs = 1500L, sceneId = "two_d_template_blob", intensity = 0.8f),
                KeyframeItem(id = "k1", timestampMs = 500L, sceneId = "neon_stage", intensity = 1.2f)
            )
        )
        val sim = DeterministicSimulator(project.seed, maxParticles = 60)
        val f0 = sim.stepSingle(timeline, project)
        assertEquals("gunungan_horizon", f0.sceneId)
        assertEquals(1f, f0.intensity, 1e-5f)

        sim.warmUpTo(0.6f, timeline, project)
        val f1 = sim.stepSingle(timeline, project)
        assertEquals("neon_stage", f1.sceneId)
        assertEquals(1.2f, f1.intensity, 1e-5f)

        sim.warmUpTo(1.6f, timeline, project)
        val f2 = sim.stepSingle(timeline, project)
        assertEquals("two_d_template_blob", f2.sceneId)
        assertEquals(0.8f, f2.intensity, 1e-5f)
        assertEquals(VisualMode.TWO_D, f2.sceneSnapshot.visualMode)
    }

    @Test
    fun hsvToRgbIntoMatchesHsvToRgbAcrossAllHueSectors() {
        val out = FloatArray(3)
        for (step in 0..12) {
            val h = step / 12f
            val expected = hsvToRgb(h, 0.8f, 0.9f)
            hsvToRgbInto(h, 0.8f, 0.9f, out)
            assertEquals(expected[0], out[0], 1e-6f)
            assertEquals(expected[1], out[1], 1e-6f)
            assertEquals(expected[2], out[2], 1e-6f)
        }
    }

    @Test
    fun visualModeRegistryIgnoresSharedEngineFboAllocations() {
        var nextId = 1
        val errorLogs = mutableListOf<String>()
        val fakeBackend = object : GlBackend {
            override fun genBuffer(): Int = nextId++
            override fun deleteBuffer(id: Int) {}
            override fun uploadStaticFloatBuffer(vboId: Int, data: FloatArray) {}
            override fun genVertexArray(): Int = nextId++
            override fun bindVertexArray(vaoId: Int) {}
            override fun setupPosNormalVao(vaoId: Int, vboId: Int) {}
            override fun setupPosUvQuadVao(vaoId: Int, vboId: Int) {}
            override fun setupFloat2Vao(vaoId: Int, vboId: Int) {}
            override fun setupTemplateInstancedVao(vaoId: Int, quadVboId: Int, instanceVboId: Int) {}
            override fun deleteVertexArray(id: Int) {}
            override fun createProgram(vsSource: String, fsSource: String, tag: String): Int = nextId++
            override fun deleteProgram(id: Int) {}
            override fun genTexture(): Int = nextId++
            override fun deleteTexture(id: Int) {}
            override fun genFramebuffer(): Int = nextId++
            override fun deleteFramebuffer(id: Int) {}
            override fun genRenderbuffer(): Int = nextId++
            override fun deleteRenderbuffer(id: Int) {}
            override fun getError(): Int = 0
            override fun logDebug(tag: String, msg: String) {}
            override fun logError(tag: String, msg: String) { errorLogs.add("$tag: $msg") }
        }

        val tracker = GlResourceTracker(fakeBackend)
        val registry = VisualModeRegistry()

        // Simulate RenderFrameEngine.initGl() baseline resources (3 VBOs, 5 programs)
        repeat(3) { tracker.genDynamicBuffer() }
        repeat(5) { tracker.createProgram("", "", "engine") }

        registry.ensureMounted("gunungan_horizon", tracker)

        // Simulate PostProcessingPipeline allocating shared scene FBO + texture + RBO on first frame
        tracker.genFramebuffer()
        tracker.genTexture()
        tracker.genRenderbuffer()

        // Switching scene disposes gunungan_horizon without counting shared FBO/texture/RBO as a leak
        registry.ensureMounted("two_d_template_blob", tracker)
        assertEquals(0, tracker.lastLeakDelta)
        assertTrue("Unexpected VisualModeRegistry error logs: $errorLogs", errorLogs.isEmpty())
    }

    @Test
    fun mappingEngineEvaluatesAllUnlockedSourcesDeterministically() {
        val sample = SampledTimelineState(
            t = 1.0f,
            bass = 0.4f,
            lowMid = 0.6f,
            mid = 0.7f,
            highMid = 0.8f,
            treble = 0.5f,
            energy = 0.7f,
            flux = 0.3f,
            rms = 0.5f,
            bpm = 120f,
            beatTriggered = true,
            kickTriggered = false,
            snareTriggered = true,
            beatGridTriggered = true
        )

        val vocalSources = listOf(
            MappingSource.VOCAL to MappingTarget.SCALE,
            MappingSource.OTHER to MappingTarget.BLOOM,
            MappingSource.GUITAR to MappingTarget.HUE,
            MappingSource.PIANO to MappingTarget.COLOR
        )

        val mappings = vocalSources.mapIndexed { idx, (source, target) ->
            MappingItem(
                id = "m_$idx",
                source = source,
                target = target,
                min = 0.1f,
                max = 1.0f,
                curve = MappingCurve.LINEAR,
                threshold = 0.05f,
                enabled = true
            )
        }

        val evalA = MappingEngine.evaluate(sample, mappings)
        val evalB = MappingEngine.evaluate(sample, mappings)
        assertEquals(evalA, evalB)
        assertTrue("Expected VOCAL mapping to drive scale > 0.5, got ${evalA.scale}", evalA.scale > 0.5f)
        assertTrue("Expected OTHER mapping to drive bloom > 0.5, got ${evalA.bloom}", evalA.bloom > 0.5f)
        assertTrue("Expected GUITAR mapping to drive hueShift > 0.5, got ${evalA.hueShift}", evalA.hueShift > 0.5f)
        assertTrue("Expected PIANO mapping to drive colorPulse > 0.5, got ${evalA.colorPulse}", evalA.colorPulse > 0.5f)
    }

    @Test
    fun deterministicSimulatorResolveReboundSourceIndexMirrorsSymmetrically() {
        // Even frame count (6 frames: 0, 1, 2, 2, 1, 0)
        val evenIndices = (0 until 6).map { DeterministicSimulator.resolveReboundSourceIndex(it, 6) }
        assertEquals(listOf(0, 1, 2, 2, 1, 0), evenIndices)
        assertEquals(evenIndices.first(), evenIndices.last())

        // Odd frame count (7 frames: 0, 1, 2, 3, 2, 1, 0)
        val oddIndices = (0 until 7).map { DeterministicSimulator.resolveReboundSourceIndex(it, 7) }
        assertEquals(listOf(0, 1, 2, 3, 2, 1, 0), oddIndices)
        assertEquals(oddIndices.first(), oddIndices.last())

        // Edge case: 1 frame
        assertEquals(0, DeterministicSimulator.resolveReboundSourceIndex(0, 1))
    }

    @Test
    fun templateEnvelopeMathEvaluatesEnvelopesBlobBoundsWaveformAndSpectrumDeterministically() {
        // 1. Kick envelope: attack 40ms, decay 200ms over last 3 kicks
        val kicks = floatArrayOf(1.0f, 2.0f, -10f)
        assertEquals(0.5f, TemplateEnvelopeMath.kickPunch(1.02f, kicks), 1e-4f)
        assertEquals(1.0f, TemplateEnvelopeMath.kickPunch(2.04f, kicks), 1e-4f)
        assertEquals(exp(-1.0f), TemplateEnvelopeMath.kickPunch(2.24f, kicks), 1e-4f)

        // 2. Snare envelope: attack 20ms, decay 120ms
        val snares = floatArrayOf(0.5f, -10f, -10f)
        assertEquals(0.5f, TemplateEnvelopeMath.snareAccent(0.51f, snares), 1e-4f)
        assertEquals(1.0f, TemplateEnvelopeMath.snareAccent(0.52f, snares), 1e-4f)
        assertEquals(exp(-1.0f), TemplateEnvelopeMath.snareAccent(0.64f, snares), 1e-4f)

        // 3. Blob deviation bounded within +-0.35 even under saturated bands & kick punch
        for (deg in -180..180 step 15) {
            val theta = (deg * PI / 180.0).toFloat()
            val dev = TemplateEnvelopeMath.computeBlobDeviation(
                thetaRad = theta,
                bass = 1f,
                lowMid = 1f,
                mid = 1f,
                kickPunch = 1f,
                t = 3.5f,
                seed = 77
            )
            assertTrue(
                "Blob deviation $dev exceeded +-0.35 bound",
                kotlin.math.abs(dev) <= TemplateEnvelopeMath.MAX_BLOB_DEVIATION + 1e-5f
            )
        }

        // 4. Waveform 256 & Spectrum 12 are finite and normalized
        val wf = FloatArray(TemplateEnvelopeMath.WAVEFORM_SAMPLES)
        TemplateEnvelopeMath.fillWaveform256(
            t = 1.25f, rms = 0.7f, bass = 0.8f, lowMid = 0.5f,
            mid = 0.6f, highMid = 0.4f, treble = 0.7f, seed = 42, out = wf
        )
        assertTrue(wf.all { !it.isNaN() && it in -1f..1f })
        assertTrue(wf.any { kotlin.math.abs(it) > 0.05f })

        val spec = FloatArray(TemplateEnvelopeMath.SPECTRUM_BANDS)
        TemplateEnvelopeMath.fillSpectrum12(
            bass = 0.9f, lowMid = 0.6f, mid = 0.5f, highMid = 0.4f,
            treble = 0.7f, energy = 0.8f, t = 1.25f, out = spec
        )
        assertTrue(spec.all { !it.isNaN() && it in 0f..1f })

        // 5. Safe offset keeps template within frame boundaries
        val clamped = TemplateEnvelopeMath.clampSafeOffset(
            offsetX = 5f,
            offsetY = -5f,
            aspectRatio = 9f / 16f,
            sizeScale = 1.8f
        )
        assertTrue(kotlin.math.abs(clamped.first) < 1.0f)
        assertTrue(kotlin.math.abs(clamped.second) < 1.8f)
    }

    @Test
    fun templatePickerGridLayoutComputes4x5PortraitAnd6ColLandscapeCells() {
        assertEquals(20, TemplatePickerGridLayout.totalCells())
        assertEquals(4, TemplatePickerGridLayout.columnsForAspect(1080, 1920))
        assertEquals(5, TemplatePickerGridLayout.visibleRowsForAspect(1080, 1920))
        assertEquals(6, TemplatePickerGridLayout.columnsForAspect(1920, 1080))

        val portraitCells = TemplatePickerGridLayout.computeCells(1080, 1920, scrollRows = 0f)
        assertEquals(20, portraitCells.size)
        for (cell in portraitCells) {
            assertTrue(cell.leftFrac >= 0f && cell.rightFrac <= 1f)
            assertTrue(cell.topFrac >= 0f && cell.bottomFrac <= 1f)
            assertTrue(cell.rightFrac > cell.leftFrac)
            assertTrue(cell.bottomFrac > cell.topFrac)
        }
        assertEquals(
            TemplateKind.BLOB to TemplateVariant.V1_FRINGE,
            TemplatePickerGridLayout.cellAt(0)
        )
        assertEquals(
            TemplateKind.TRIANGLE to TemplateVariant.V4_WARM,
            TemplatePickerGridLayout.cellAt(19)
        )
    }
}
