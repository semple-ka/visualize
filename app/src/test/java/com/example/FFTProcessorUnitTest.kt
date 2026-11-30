package com.example

import com.example.platform.audio.FFTProcessor
import com.example.platform.audio.FftWindowType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class FFTProcessorUnitTest {

    private fun generateSineFloat(
        freqHz: Float,
        sampleCount: Int,
        sampleRate: Int = 48_000,
        amplitude: Float = 0.8f
    ): FloatArray = FloatArray(sampleCount) { i ->
        (sin(2.0 * PI * freqHz * i / sampleRate) * amplitude).toFloat()
    }

    @Test
    fun detectsSinePeakFrequencyAndDominantBands() {
        val processor = FFTProcessor(
            sampleRate = 48_000,
            fftSize = 2048,
            hopSize = 1024,
            bandCount = 64,
            attackSeconds = 0f,
            releaseSeconds = 0f
        )

        // 1000 Hz -> mid band
        val midSine = generateSineFloat(1000f, 2048)
        val midResult = processor.processFrame(midSine)
        assertTrue(
            "Expected peak near 1000 Hz, got ${midResult.peakFrequencyHz}",
            abs(midResult.peakFrequencyHz - 1000f) <= processor.binResolutionHz
        )
        assertTrue("Expected mid (${midResult.mid}) > bass (${midResult.bass})", midResult.mid > midResult.bass)
        assertTrue("Expected mid (${midResult.mid}) > treble (${midResult.treble})", midResult.mid > midResult.treble)
        assertEquals(64, midResult.logBands.size)
        assertTrue(midResult.logBands.all { it.isFinite() && it in 0f..1f })

        // 100 Hz -> bass band
        processor.reset()
        val bassSine = generateSineFloat(100f, 2048)
        val bassResult = processor.processFrame(bassSine)
        assertTrue(
            "Expected peak near 100 Hz, got ${bassResult.peakFrequencyHz}",
            abs(bassResult.peakFrequencyHz - 100f) <= processor.binResolutionHz
        )
        assertTrue("Expected bass (${bassResult.bass}) > treble (${bassResult.treble})", bassResult.bass > bassResult.treble)

        // 9000 Hz -> treble band
        processor.reset()
        val trebleSine = generateSineFloat(9000f, 2048)
        val trebleResult = processor.processFrame(trebleSine)
        assertTrue(
            "Expected peak near 9000 Hz, got ${trebleResult.peakFrequencyHz}",
            abs(trebleResult.peakFrequencyHz - 9000f) <= processor.binResolutionHz
        )
        assertTrue("Expected treble (${trebleResult.treble}) > bass (${trebleResult.bass})", trebleResult.treble > trebleResult.bass)
        assertTrue(
            "Expected centroid (${trebleResult.spectralCentroidHz}) > 7000 Hz",
            trebleResult.spectralCentroidHz > 7000f
        )
    }

    @Test
    fun silenceProducesZeroEnergyWithoutNans() {
        val processor = FFTProcessor(attackSeconds = 0f, releaseSeconds = 0f)
        val silence = FloatArray(2048)
        val result = processor.processFrame(silence)

        assertEquals(0f, result.overallEnergy, 1e-6f)
        assertEquals(0f, result.bass, 1e-6f)
        assertEquals(0f, result.treble, 1e-6f)
        assertEquals(0f, result.peakFrequencyHz, 1e-6f)
        assertEquals(0f, result.spectralCentroidHz, 1e-6f)
        assertTrue(result.magnitudes.all { it.isFinite() && it == 0f })
        assertTrue(result.normalizedBins.all { it.isFinite() && it == 0f })
        assertTrue(result.logBands.all { it.isFinite() && it == 0f })
    }

    @Test
    fun processesStereo16BitAndUnsigned8BitPcmInputs() {
        val sampleRate = 48_000
        val fftSize = 1024
        val targetFreq = 1500f

        val processor16 = FFTProcessor(
            sampleRate = sampleRate,
            fftSize = fftSize,
            attackSeconds = 0f,
            releaseSeconds = 0f
        )
        // Interleaved stereo: identical L and R 1500 Hz sine
        val stereoPcm16 = ShortArray(fftSize * 2) { idx ->
            val frame = idx / 2
            val s = (sin(2.0 * PI * targetFreq * frame / sampleRate) * 24_000.0).roundToInt().toShort()
            s
        }
        val res16 = processor16.processFrame(stereoPcm16, offset = 0, channels = 2)
        assertTrue(
            "Stereo PCM16 peak expected near $targetFreq Hz, got ${res16.peakFrequencyHz}",
            abs(res16.peakFrequencyHz - targetFreq) <= processor16.binResolutionHz
        )
        assertTrue(res16.overallEnergy > 0.3f)

        // Unsigned 8-bit PCM (0..255 centered at 128, like Android Visualizer waveform)
        val processor8 = FFTProcessor(
            sampleRate = sampleRate,
            fftSize = fftSize,
            attackSeconds = 0f,
            releaseSeconds = 0f
        )
        val pcm8 = ByteArray(fftSize) { i ->
            val v = (128.0 + sin(2.0 * PI * 2400.0 * i / sampleRate) * 100.0).roundToInt().coerceIn(0, 255)
            v.toByte()
        }
        val res8 = processor8.processPcmBytes(pcm8, offset = 0, isUnsignedPcm8 = true)
        assertTrue(
            "PCM8 peak expected near 2400 Hz, got ${res8.peakFrequencyHz}",
            abs(res8.peakFrequencyHz - 2400f) <= processor8.binResolutionHz
        )
        assertTrue(res8.overallEnergy > 0.3f)
    }

    @Test
    fun streamingPushSamplesHandlesArbitraryChunkSizesAndResetsCleanly() {
        val fftSize = 512
        val hopSize = 256
        val processor = FFTProcessor(
            sampleRate = 44_100,
            fftSize = fftSize,
            hopSize = hopSize,
            bandCount = 32,
            attackSeconds = 0f,
            releaseSeconds = 0f
        )

        val totalSamples = 2048 // Expected frames = 1 + (2048 - 512) / 256 = 7
        val signal = generateSineFloat(660f, totalSamples, sampleRate = 44_100, amplitude = 0.7f)

        var frameCount = 0
        val peakFreqs = mutableListOf<Float>()
        // Feed irregular chunks (100, 300, 700, remainder)
        val chunkSizes = intArrayOf(100, 300, 700, 150, 798)
        var cursor = 0
        for (chunkLen in chunkSizes) {
            val chunk = signal.copyOfRange(cursor, cursor + chunkLen)
            cursor += chunkLen
            processor.pushSamples(chunk) { frame ->
                frameCount++
                peakFreqs += frame.peakFrequencyHz
            }
        }

        assertEquals(7, frameCount)
        assertTrue(peakFreqs.all { abs(it - 660f) <= processor.binResolutionHz })

        // Verify reset clears ring buffer and envelope state
        processor.reset()
        var postResetFrames = 0
        processor.pushSamples(FloatArray(fftSize - 1)) {
            postResetFrames++
        }
        assertEquals(0, postResetFrames)
    }

    @Test
    fun spectralFluxSpikesOnOnsetAndAllWindowsProduceFiniteResults() {
        for (window in FftWindowType.values()) {
            val processor = FFTProcessor(
                sampleRate = 48_000,
                fftSize = 1024,
                hopSize = 512,
                windowType = window,
                attackSeconds = 0.02f,
                releaseSeconds = 0.1f
            )
            val silenceRes = processor.processFrame(FloatArray(1024))
            assertEquals(0f, silenceRes.spectralFlux, 1e-6f)

            val onsetRes = processor.processFrame(generateSineFloat(440f, 1024, amplitude = 0.9f))
            assertTrue("Expected positive spectral flux on onset for $window", onsetRes.spectralFlux > 0f)
            assertTrue(onsetRes.logBands.all { it.isFinite() && it in 0f..1f })
        }
    }
}
