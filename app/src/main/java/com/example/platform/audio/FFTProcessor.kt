package com.example.platform.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Window functions supported by [FFTProcessor] to reduce spectral leakage during
 * real-time STFT analysis.
 */
enum class FftWindowType {
    HANN,
    HAMMING,
    BLACKMAN,
    RECTANGULAR
}

/**
 * Frequency-domain snapshot extracted from a single real-time audio frame.
 *
 * Note: For zero-allocation real-time rendering, array properties inside [FftFrameResult]
 * may point to internal scratch buffers reused across calls to [FFTProcessor.processFrame].
 * Copy any needed arrays if retaining snapshots across frames.
 */
data class FftFrameResult(
    val sampleRate: Int,
    val fftSize: Int,
    val magnitudes: FloatArray,
    val decibels: FloatArray,
    val normalizedBins: FloatArray,
    val logBands: FloatArray,
    val bass: Float,
    val lowMid: Float,
    val mid: Float,
    val highMid: Float,
    val treble: Float,
    val overallEnergy: Float,
    val spectralFlux: Float,
    val peakFrequencyHz: Float,
    val spectralCentroidHz: Float
)

/**
 * Real-time Radix-2 Cooley-Tukey FFT processor for extracting frequency-domain data
 * from live or streaming PCM audio input ([FloatArray], [ShortArray], or unsigned 8-bit [ByteArray]).
 *
 * Precomputes twiddle tables, bit-reversal indices, window coefficients, and logarithmic
 * equalizer band mappings at construction time so per-frame analysis runs without heap churn.
 */
class FFTProcessor(
    val sampleRate: Int = 48_000,
    val fftSize: Int = 2048,
    val hopSize: Int = fftSize / 2,
    val bandCount: Int = 64,
    val minFreqHz: Float = 40f,
    val maxFreqHz: Float = 16_000f,
    val minDb: Float = -90f,
    val maxDb: Float = 0f,
    val windowType: FftWindowType = FftWindowType.HANN,
    attackSeconds: Float = 0.050f,
    releaseSeconds: Float = 0.180f
) {
    init {
        require(sampleRate > 0) { "sampleRate must be > 0, was $sampleRate" }
        require(fftSize >= 32 && (fftSize and (fftSize - 1)) == 0) {
            "fftSize must be a power of 2 >= 32, was $fftSize"
        }
        require(hopSize in 1..fftSize) { "hopSize must be in 1..fftSize ($fftSize), was $hopSize" }
        require(bandCount >= 1) { "bandCount must be >= 1, was $bandCount" }
        require(minFreqHz > 0f && maxFreqHz > minFreqHz) {
            "Invalid frequency range [$minFreqHz, $maxFreqHz]"
        }
        require(maxDb > minDb) { "maxDb ($maxDb) must be greater than minDb ($minDb)" }
    }

    val binCount: Int = fftSize / 2
    val binResolutionHz: Float = sampleRate.toFloat() / fftSize.toFloat()

    private val window: FloatArray
    private val windowCoherentGain: Float
    private val bitReverseTable: IntArray
    private val cosTable: FloatArray
    private val sinTable: FloatArray

    private val real = FloatArray(fftSize)
    private val imag = FloatArray(fftSize)
    private val magnitudes = FloatArray(binCount)
    private val prevMagnitudes = FloatArray(binCount)
    private val decibels = FloatArray(binCount)
    private val normalizedBins = FloatArray(binCount)
    private val logBands = FloatArray(bandCount)
    private val smoothedBands = FloatArray(bandCount)

    // Streaming ring buffer for arbitrary chunk sizes from AudioRecord / audio streams
    private val ringBuffer = FloatArray(fftSize)
    private var ringWritePos = 0
    private var ringFilled = 0
    private var samplesSinceLastHop = 0

    // Precomputed logarithmic band center bins
    private val bandExactBins: FloatArray

    // Precomputed 5-band ranges (Bass, LowMid, Mid, HighMid, Treble)
    private val bassStartBin: Int
    private val bassEndBin: Int
    private val lowMidEndBin: Int
    private val midEndBin: Int
    private val highMidEndBin: Int
    private val trebleEndBin: Int

    private val attackCoeff: Float
    private val releaseCoeff: Float
    private var smoothBass = 0f
    private var smoothLowMid = 0f
    private var smoothMid = 0f
    private var smoothHighMid = 0f
    private var smoothTreble = 0f
    private var smoothEnergy = 0f

    private val dbRange: Float = max(1f, maxDb - minDb)

    init {
        var gainSum = 0.0
        window = FloatArray(fftSize) { i ->
            val w = when (windowType) {
                FftWindowType.HANN ->
                    0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))
                FftWindowType.HAMMING ->
                    0.54 - 0.46 * cos(2.0 * PI * i / (fftSize - 1))
                FftWindowType.BLACKMAN ->
                    0.42 - 0.5 * cos(2.0 * PI * i / (fftSize - 1)) +
                        0.08 * cos(4.0 * PI * i / (fftSize - 1))
                FftWindowType.RECTANGULAR -> 1.0
            }
            gainSum += w
            w.toFloat()
        }
        windowCoherentGain = max(0.05f, (gainSum / fftSize).toFloat())

        val log2N = Integer.numberOfTrailingZeros(fftSize)
        bitReverseTable = IntArray(fftSize) { i ->
            var x = i
            var rev = 0
            for (b in 0 until log2N) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            rev
        }

        cosTable = FloatArray(binCount) { k -> cos(2.0 * PI * k / fftSize).toFloat() }
        sinTable = FloatArray(binCount) { k -> -sin(2.0 * PI * k / fftSize).toFloat() }

        val nyquistClamp = min(maxFreqHz, sampleRate * 0.5f - binResolutionHz).coerceAtLeast(minFreqHz)
        bandExactBins = FloatArray(bandCount) { i ->
            val ratio = if (bandCount == 1) 0f else i.toFloat() / (bandCount - 1).toFloat()
            val freq = minFreqHz * (nyquistClamp / minFreqHz).pow(ratio)
            (freq / binResolutionHz).coerceIn(1f, (binCount - 2).toFloat().coerceAtLeast(1f))
        }

        bassStartBin = freqToBin(20f)
        bassEndBin = freqToBin(250f)
        lowMidEndBin = freqToBin(500f)
        midEndBin = freqToBin(2000f)
        highMidEndBin = freqToBin(6000f)
        trebleEndBin = min(binCount - 1, freqToBin(16000f))

        val hopSec = hopSize.toFloat() / sampleRate.toFloat()
        attackCoeff = if (attackSeconds <= 0f) 1f else (1f - exp(-hopSec / attackSeconds)).coerceIn(0f, 1f)
        releaseCoeff = if (releaseSeconds <= 0f) 1f else (1f - exp(-hopSec / releaseSeconds)).coerceIn(0f, 1f)
    }

    /**
     * Converts an FFT bin index into its center frequency in Hz.
     */
    fun binFrequencyHz(binIndex: Int): Float =
        binIndex.coerceIn(0, binCount - 1) * binResolutionHz

    /**
     * Converts a frequency in Hz to the nearest non-DC FFT bin index.
     */
    fun freqToBin(freqHz: Float): Int =
        (freqHz / binResolutionHz).roundToInt().coerceIn(1, binCount - 1)

    /**
     * Clears streaming buffer, previous spectrum state, and envelope smoothing.
     */
    fun reset() {
        ringBuffer.fill(0f)
        ringWritePos = 0
        ringFilled = 0
        samplesSinceLastHop = 0
        prevMagnitudes.fill(0f)
        magnitudes.fill(0f)
        decibels.fill(minDb)
        normalizedBins.fill(0f)
        logBands.fill(0f)
        smoothedBands.fill(0f)
        smoothBass = 0f
        smoothLowMid = 0f
        smoothMid = 0f
        smoothHighMid = 0f
        smoothTreble = 0f
        smoothEnergy = 0f
    }

    /**
     * Processes a single frame of normalized mono float PCM samples (`[-1f, 1f]`) starting at [offset].
     * If fewer than [fftSize] samples remain after [offset], remaining slots are zero-padded.
     */
    fun processFrame(pcmFloat: FloatArray, offset: Int = 0): FftFrameResult {
        val available = (pcmFloat.size - offset).coerceAtLeast(0)
        val copyCount = min(fftSize, available)
        for (i in 0 until copyCount) {
            val s = pcmFloat[offset + i]
            val clean = if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
            real[i] = clean * window[i]
            imag[i] = 0f
        }
        for (i in copyCount until fftSize) {
            real[i] = 0f
            imag[i] = 0f
        }
        return analyzePreparedWindow()
    }

    /**
     * Processes a single frame of signed 16-bit PCM [ShortArray] samples, downmixing interleaved
     * channels (e.g. stereo) to mono on the fly without intermediate allocations.
     */
    fun processFrame(
        pcm16: ShortArray,
        offset: Int = 0,
        channels: Int = 1
    ): FftFrameResult {
        val ch = channels.coerceAtLeast(1)
        val invScale = 1f / (32768f * ch)
        for (i in 0 until fftSize) {
            val frameBase = offset + i * ch
            if (frameBase + ch <= pcm16.size && frameBase >= 0) {
                var sum = 0
                for (c in 0 until ch) {
                    sum += pcm16[frameBase + c].toInt()
                }
                real[i] = (sum * invScale).coerceIn(-1f, 1f) * window[i]
            } else {
                real[i] = 0f
            }
            imag[i] = 0f
        }
        return analyzePreparedWindow()
    }

    /**
     * Processes raw PCM bytes (commonly emitted by Android's `Visualizer.getWaveForm(byte[])`
     * as unsigned 8-bit PCM centered at 128, or signed 8-bit bytes when [isUnsignedPcm8] is false).
     */
    fun processPcmBytes(
        pcmBytes: ByteArray,
        offset: Int = 0,
        isUnsignedPcm8: Boolean = true
    ): FftFrameResult {
        val available = (pcmBytes.size - offset).coerceAtLeast(0)
        val copyCount = min(fftSize, available)
        for (i in 0 until copyCount) {
            val raw = pcmBytes[offset + i]
            val normalized = if (isUnsignedPcm8) {
                ((raw.toInt() and 0xFF) - 128) / 128f
            } else {
                raw.toInt() / 128f
            }
            real[i] = normalized.coerceIn(-1f, 1f) * window[i]
            imag[i] = 0f
        }
        for (i in copyCount until fftSize) {
            real[i] = 0f
            imag[i] = 0f
        }
        return analyzePreparedWindow()
    }

    /**
     * Pushes a live stream chunk of normalized mono floats into an internal ring buffer and invokes
     * [onFrame] whenever [hopSize] new samples have accumulated after the initial [fftSize] fill.
     */
    fun pushSamples(
        samples: FloatArray,
        length: Int = samples.size,
        onFrame: (FftFrameResult) -> Unit
    ) {
        val count = min(length, samples.size).coerceAtLeast(0)
        for (i in 0 until count) {
            val s = samples[i]
            ringBuffer[ringWritePos] = if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
            ringWritePos = (ringWritePos + 1) % fftSize
            if (ringFilled < fftSize) ringFilled++
            samplesSinceLastHop++

            if (ringFilled == fftSize && samplesSinceLastHop >= hopSize) {
                samplesSinceLastHop = 0
                prepareWindowFromRing()
                onFrame(analyzePreparedWindow())
            }
        }
    }

    /**
     * Pushes a live stream chunk of 16-bit PCM [ShortArray] samples (mono or interleaved multi-channel)
     * into the internal ring buffer and invokes [onFrame] at every [hopSize] step.
     */
    fun pushSamples(
        pcm16: ShortArray,
        length: Int = pcm16.size,
        channels: Int = 1,
        onFrame: (FftFrameResult) -> Unit
    ) {
        val ch = channels.coerceAtLeast(1)
        val frameCount = (min(length, pcm16.size) / ch).coerceAtLeast(0)
        val invScale = 1f / (32768f * ch)
        for (f in 0 until frameCount) {
            val base = f * ch
            var sum = 0
            for (c in 0 until ch) {
                sum += pcm16[base + c].toInt()
            }
            ringBuffer[ringWritePos] = (sum * invScale).coerceIn(-1f, 1f)
            ringWritePos = (ringWritePos + 1) % fftSize
            if (ringFilled < fftSize) ringFilled++
            samplesSinceLastHop++

            if (ringFilled == fftSize && samplesSinceLastHop >= hopSize) {
                samplesSinceLastHop = 0
                prepareWindowFromRing()
                onFrame(analyzePreparedWindow())
            }
        }
    }

    private fun prepareWindowFromRing() {
        var idx = ringWritePos
        for (i in 0 until fftSize) {
            real[i] = ringBuffer[idx] * window[i]
            imag[i] = 0f
            idx++
            if (idx == fftSize) idx = 0
        }
    }

    private fun analyzePreparedWindow(): FftFrameResult {
        fftInPlace()

        // Single-sided amplitude normalization accounting for window coherent gain
        val ampScale = 2f / (fftSize.toFloat() * windowCoherentGain)
        var peakMag = 0f
        var peakBin = 0
        var magSum = 0.0
        var weightedFreqSum = 0.0
        var fluxSum = 0f

        magnitudes[0] = abs(real[0]) / (fftSize.toFloat() * windowCoherentGain)
        decibels[0] = magToDb(magnitudes[0])
        normalizedBins[0] = dbToNormalized(decibels[0])

        for (b in 1 until binCount) {
            val re = real[b]
            val im = imag[b]
            val mag = sqrt(re * re + im * im) * ampScale
            magnitudes[b] = mag
            val db = magToDb(mag)
            decibels[b] = db
            normalizedBins[b] = dbToNormalized(db)

            val diff = mag - prevMagnitudes[b]
            if (diff > 0f) fluxSum += diff
            prevMagnitudes[b] = mag

            if (mag > peakMag) {
                peakMag = mag
                peakBin = b
            }
            val binFreq = b * binResolutionHz
            magSum += mag
            weightedFreqSum += mag * binFreq
        }

        // Logarithmic band extraction with linear bin interpolation & attack/release smoothing
        for (i in 0 until bandCount) {
            val exactBin = bandExactBins[i]
            val b0 = exactBin.toInt().coerceIn(1, max(1, binCount - 2))
            val b1 = min(binCount - 1, b0 + 1)
            val frac = (exactBin - b0).coerceIn(0f, 1f)
            val interpMag = magnitudes[b0] + (magnitudes[b1] - magnitudes[b0]) * frac
            val norm = dbToNormalized(magToDb(interpMag))
            val coeff = if (norm >= smoothedBands[i]) attackCoeff else releaseCoeff
            smoothedBands[i] = (smoothedBands[i] + coeff * (norm - smoothedBands[i])).coerceIn(0f, 1f)
            logBands[i] = smoothedBands[i]
        }

        val rawBass = normalizedBandLevel(bassStartBin, bassEndBin)
        val rawLowMid = normalizedBandLevel(bassEndBin, lowMidEndBin)
        val rawMid = normalizedBandLevel(lowMidEndBin, midEndBin)
        val rawHighMid = normalizedBandLevel(midEndBin, highMidEndBin)
        val rawTreble = normalizedBandLevel(highMidEndBin, trebleEndBin)
        val rawEnergy = normalizedBandLevel(bassStartBin, trebleEndBin)

        smoothBass = smoothEnvelope(smoothBass, rawBass)
        smoothLowMid = smoothEnvelope(smoothLowMid, rawLowMid)
        smoothMid = smoothEnvelope(smoothMid, rawMid)
        smoothHighMid = smoothEnvelope(smoothHighMid, rawHighMid)
        smoothTreble = smoothEnvelope(smoothTreble, rawTreble)
        smoothEnergy = smoothEnvelope(smoothEnergy, rawEnergy)

        val centroid = if (magSum > 1e-7) (weightedFreqSum / magSum).toFloat() else 0f
        val peakFreq = if (peakMag > 1e-6f) peakBin * binResolutionHz else 0f

        return FftFrameResult(
            sampleRate = sampleRate,
            fftSize = fftSize,
            magnitudes = magnitudes,
            decibels = decibels,
            normalizedBins = normalizedBins,
            logBands = logBands,
            bass = smoothBass,
            lowMid = smoothLowMid,
            mid = smoothMid,
            highMid = smoothHighMid,
            treble = smoothTreble,
            overallEnergy = smoothEnergy,
            spectralFlux = fluxSum,
            peakFrequencyHz = peakFreq,
            spectralCentroidHz = centroid
        )
    }

    private fun normalizedBandLevel(startBin: Int, endBin: Int): Float {
        if (endBin < startBin) return 0f
        var sumSq = 0.0
        val count = endBin - startBin + 1
        for (b in startBin..endBin) {
            val m = magnitudes[b]
            sumSq += m * m
        }
        val rms = sqrt(sumSq / count.toDouble()).toFloat()
        return dbToNormalized(magToDb(rms))
    }

    private fun smoothEnvelope(current: Float, target: Float): Float {
        val coeff = if (target >= current) attackCoeff else releaseCoeff
        return (current + coeff * (target - current)).coerceIn(0f, 1f)
    }

    private fun magToDb(mag: Float): Float {
        val db = 20f * log10(max(mag, 1e-7f))
        return db.coerceIn(minDb, maxDb)
    }

    private fun dbToNormalized(db: Float): Float =
        ((db - minDb) / dbRange).coerceIn(0f, 1f)

    private fun fftInPlace() {
        val n = fftSize
        for (i in 0 until n) {
            val j = bitReverseTable[i]
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val halfLen = len shr 1
            val step = n / len
            var i = 0
            while (i < n) {
                var k = 0
                for (m in 0 until halfLen) {
                    val idx1 = i + m
                    val idx2 = idx1 + halfLen
                    val c = cosTable[k]
                    val s = sinTable[k]
                    val tReal = real[idx2] * c - imag[idx2] * s
                    val tImag = real[idx2] * s + imag[idx2] * c
                    real[idx2] = real[idx1] - tReal
                    imag[idx2] = imag[idx1] - tImag
                    real[idx1] += tReal
                    imag[idx1] += tImag
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }
}
