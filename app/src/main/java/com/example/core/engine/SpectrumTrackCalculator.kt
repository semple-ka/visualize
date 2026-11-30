package com.example.core.engine

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Side-channel 64-band logarithmic SpectrumTrack (40 Hz .. 16 kHz) with Master A attack/release
 * smoothing (80ms attack / 250ms release) and neighbor FFT bin interpolation so narrow low bands
 * never emit NaN or empty values. Keeps FeatureTimelineV2 schema untouched.
 */
data class SpectrumTrack(
    val spectrumVersion: Int = 1,
    val bandCount: Int = BAND_COUNT,
    val hopSeconds: Float,
    val frames: List<FloatArray>
) {
    companion object {
        const val BAND_COUNT = 64
        const val MIN_FREQ_HZ = 40f
        const val MAX_FREQ_HZ = 16_000f
    }

    fun sampleBandsAt(t: Float, out: FloatArray = FloatArray(bandCount)): FloatArray {
        if (frames.isEmpty()) {
            out.fill(0f)
            return out
        }
        val exact = (t / max(1e-5f, hopSeconds)).coerceIn(0f, (frames.size - 1).toFloat())
        val idxA = exact.toInt().coerceIn(0, frames.lastIndex)
        val idxB = (idxA + 1).coerceIn(0, frames.lastIndex)
        val alpha = (exact - idxA).coerceIn(0f, 1f)
        val fa = frames[idxA]
        val fb = frames[idxB]
        for (b in 0 until min(bandCount, out.size)) {
            val va = if (b < fa.size && !fa[b].isNaN()) fa[b] else 0f
            val vb = if (b < fb.size && !fb[b].isNaN()) fb[b] else 0f
            out[b] = (va + (vb - va) * alpha).coerceIn(0f, 1f)
        }
        return out
    }
}

object SpectrumTrackCalculator {

    /**
     * Pure function computing a 64-band logarithmic spectrum from FFT magnitudes across hops,
     * interpolating sub-bin low-frequency bands cleanly with 80ms attack / 250ms release smoothing.
     */
    fun computeFromPcm(
        monoSamples: FloatArray,
        sampleRate: Int = 48000,
        fftSize: Int = 4096,
        hopSize: Int = 1024
    ): SpectrumTrack {
        val hopSeconds = hopSize.toFloat() / sampleRate.toFloat()
        if (monoSamples.size < fftSize) {
            return SpectrumTrack(hopSeconds = hopSeconds, frames = listOf(FloatArray(SpectrumTrack.BAND_COUNT)))
        }

        val frameCount = ((monoSamples.size - fftSize) / hopSize) + 1
        val binHz = sampleRate.toFloat() / fftSize.toFloat()
        val halfBins = fftSize / 2
        val bandCenters = FloatArray(SpectrumTrack.BAND_COUNT) { i ->
            val ratio = i.toFloat() / (SpectrumTrack.BAND_COUNT - 1).toFloat()
            SpectrumTrack.MIN_FREQ_HZ * (SpectrumTrack.MAX_FREQ_HZ / SpectrumTrack.MIN_FREQ_HZ).pow(ratio)
        }

        val hann = FloatArray(fftSize) { i ->
            (0.5 * (1.0 - kotlin.math.cos(2.0 * PI * i / (fftSize - 1)))).toFloat()
        }
        val cosTbl = FloatArray(halfBins) { k -> kotlin.math.cos(2.0 * PI * k / fftSize).toFloat() }
        val sinTbl = FloatArray(halfBins) { k -> -kotlin.math.sin(2.0 * PI * k / fftSize).toFloat() }

        val real = FloatArray(fftSize)
        val imag = FloatArray(fftSize)
        val mags = FloatArray(halfBins)
        val rawFrames = ArrayList<FloatArray>(frameCount)

        for (f in 0 until frameCount) {
            val offset = f * hopSize
            for (i in 0 until fftSize) {
                real[i] = monoSamples[offset + i] * hann[i]
                imag[i] = 0f
            }
            fftRadix2(real, imag, cosTbl, sinTbl)
            for (b in 1 until halfBins) {
                mags[b] = sqrt(real[b] * real[b] + imag[b] * imag[b]) / halfBins.toFloat()
            }

            val bands = FloatArray(SpectrumTrack.BAND_COUNT)
            for (i in 0 until SpectrumTrack.BAND_COUNT) {
                val exactBin = (bandCenters[i] / binHz).coerceIn(1f, (halfBins - 2).toFloat())
                val b0 = exactBin.toInt().coerceIn(1, halfBins - 2)
                val b1 = (b0 + 1).coerceIn(1, halfBins - 1)
                val frac = (exactBin - b0).coerceIn(0f, 1f)
                val mag = mags[b0] + (mags[b1] - mags[b0]) * frac
                val db = 20f * kotlin.math.log10(max(mag, 1e-6f))
                val norm = ((db + 66f) / 54f).coerceIn(0f, 1f)
                bands[i] = if (norm.isNaN()) 0f else norm
            }
            rawFrames.add(bands)
        }

        // Smooth each band across time using 80ms attack and 250ms release
        val attackCoeff = 1f - exp(-hopSeconds / 0.080f)
        val releaseCoeff = 1f - exp(-hopSeconds / 0.250f)
        val state = FloatArray(SpectrumTrack.BAND_COUNT)
        val smoothed = ArrayList<FloatArray>(frameCount)
        for (raw in rawFrames) {
            val out = FloatArray(SpectrumTrack.BAND_COUNT)
            for (b in 0 until SpectrumTrack.BAND_COUNT) {
                val target = raw[b]
                val coeff = if (target > state[b]) attackCoeff else releaseCoeff
                state[b] = (state[b] + coeff * (target - state[b])).coerceIn(0f, 1f)
                out[b] = state[b]
            }
            smoothed.add(out)
        }
        return SpectrumTrack(hopSeconds = hopSeconds, frames = smoothed)
    }

    /**
     * Pure deterministic WaveformWindow(t, n): returns n 48 kHz samples centered around time t.
     */
    fun waveformWindow(
        monoSamples: FloatArray,
        t: Float,
        n: Int = 1024,
        sampleRate: Int = 48000
    ): FloatArray {
        val out = FloatArray(n)
        if (monoSamples.isEmpty() || n <= 0) return out
        val center = (t * sampleRate).toInt()
        val start = center - n / 2
        for (i in 0 until n) {
            val idx = start + i
            out[i] = if (idx in monoSamples.indices) monoSamples[idx].coerceIn(-1f, 1f) else 0f
        }
        return out
    }

    private fun fftRadix2(
        real: FloatArray,
        imag: FloatArray,
        cosTbl: FloatArray,
        sinTbl: FloatArray
    ) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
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
                    val c = cosTbl[k]
                    val s = sinTbl[k]
                    val idx1 = i + m
                    val idx2 = idx1 + halfLen
                    val tr = real[idx2] * c - imag[idx2] * s
                    val ti = real[idx2] * s + imag[idx2] * c
                    real[idx2] = real[idx1] - tr
                    imag[idx2] = imag[idx1] - ti
                    real[idx1] += tr
                    imag[idx1] += ti
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }
}
