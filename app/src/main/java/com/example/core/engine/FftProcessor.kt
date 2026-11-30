package com.example.core.engine

import com.example.core.model.FeatureTimelineV2
import com.example.core.model.TimelineFrame
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin offline audio pre-analyzer implementing v1.3.1 specifications:
 * - Custom Radix-2 FFT with Hann window (max 4096 samples for bass resolution <= 85.33 ms @ 48 kHz)
 * - Low-pass (~150 Hz) rectified envelope + adaptive onset threshold for kick detection
 * - Spectral flux adaptive threshold for beat & snare detection
 * - Per-band dB percentile normalization: clamp((dB - p50) / (p97 - p50), 0, 1)
 * - Deterministic attack (80 ms) / release (250 ms) smoothing computed at hop rate
 */
class FftProcessor(
    private val sampleRate: Int = 48000,
    private val fftSize: Int = 4096,
    private val hopSize: Int = 1024
) {
    init {
        require(fftSize <= 4096 && (fftSize and (fftSize - 1)) == 0) {
            "FFT size must be a power of 2 and <= 4096 per v1.3.1 spec"
        }
    }

    private val hannWindow = FloatArray(fftSize) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))).toFloat()
    }

    private val cosTable = FloatArray(fftSize / 2) { k -> cos(2.0 * PI * k / fftSize).toFloat() }
    private val sinTable = FloatArray(fftSize / 2) { k -> -sin(2.0 * PI * k / fftSize).toFloat() }

    private val hopSeconds: Float = hopSize.toFloat() / sampleRate.toFloat()

    /**
     * Analyzes mono/downmixed 48 kHz float PCM samples in [-1f, 1f] into FeatureTimelineV2.
     */
    fun analyzePcm(
        monoSamples: FloatArray,
        audioHash: String,
        peakClipCount: Int = 0,
        onProgress: (Float) -> Unit = {}
    ): FeatureTimelineV2 {
        val totalSamples = monoSamples.size
        val durationSeconds = totalSamples.toFloat() / sampleRate.toFloat()
        if (totalSamples < fftSize) {
            onProgress(1.0f)
            return FeatureTimelineV2(
                audioHash = audioHash,
                sampleRate = sampleRate,
                hopSize = hopSize,
                hopSeconds = hopSeconds,
                durationSeconds = durationSeconds,
                bpmEstimate = 120f,
                peakClipCount = peakClipCount,
                beatGrid = emptyList(),
                frames = listOf(
                    TimelineFrame(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, false, false, false, 0f, 120f, false)
                )
            )
        }

        val session = newStreamingSession(expectedDurationSeconds = durationSeconds)
        val chunkSize = 65_536
        var offset = 0
        while (offset < totalSamples) {
            val len = min(chunkSize, totalSamples - offset)
            session.pushSamples(monoSamples, offset, len)
            offset += len
            onProgress(0.15f + 0.65f * (offset.toFloat() / totalSamples.toFloat()))
        }
        return session.finish(
            audioHash = audioHash,
            peakClipCount = peakClipCount,
            minDurationSeconds = durationSeconds,
            onProgress = { p -> onProgress(0.80f + p * 0.20f) }
        )
    }

    fun newStreamingSession(expectedDurationSeconds: Float = 0f): StreamingSession =
        StreamingSession(expectedDurationSeconds)

    inner class StreamingSession(expectedDurationSeconds: Float = 0f) {
        private val estimatedFrames = if (expectedDurationSeconds > 0f) {
            ((expectedDurationSeconds / hopSeconds).toInt() + 16).coerceIn(256, 524_288)
        } else {
            1024
        }

        private val rawBassDb = PrimitiveFloatList(estimatedFrames)
        private val rawLowMidDb = PrimitiveFloatList(estimatedFrames)
        private val rawMidDb = PrimitiveFloatList(estimatedFrames)
        private val rawHighMidDb = PrimitiveFloatList(estimatedFrames)
        private val rawTrebleDb = PrimitiveFloatList(estimatedFrames)
        private val rawEnergyDb = PrimitiveFloatList(estimatedFrames)
        private val rawRms = PrimitiveFloatList(estimatedFrames)
        private val rawFlux = PrimitiveFloatList(estimatedFrames)
        private val rawHighFlux = PrimitiveFloatList(estimatedFrames)
        private val rawLowPassEnv = PrimitiveFloatList(estimatedFrames)

        private var slidingBuf = FloatArray(fftSize + hopSize * 16)
        private var bufferedCount = 0
        private var totalPcmSamples = 0L

        private val real = FloatArray(fftSize)
        private val imag = FloatArray(fftSize)
        private val magnitudes = FloatArray(fftSize / 2)
        private val prevMagnitudes = FloatArray(fftSize / 2)

        // Simple 1-pole low-pass filter (~150 Hz cutoff) for kick envelope extraction
        private val rc = 1.0f / (2.0f * PI.toFloat() * 150.0f)
        private val dtSample = 1.0f / sampleRate.toFloat()
        private val lpAlpha = dtSample / (rc + dtSample)
        private var lpState = 0f
        private var envState = 0f

        private val binHz = sampleRate.toFloat() / fftSize.toFloat()
        private val bassStart = binForFreq(20f, binHz)
        private val bassEnd = binForFreq(250f, binHz)
        private val lowMidEnd = binForFreq(500f, binHz)
        private val midEnd = binForFreq(2000f, binHz)
        private val highMidEnd = binForFreq(6000f, binHz)
        private val trebleEnd = min(fftSize / 2 - 1, binForFreq(16000f, binHz))
        private val snareStart = binForFreq(1800f, binHz)
        private val snareEnd = binForFreq(7500f, binHz)

        fun totalSamplesProcessed(): Long = totalPcmSamples

        fun decodedDurationSeconds(): Float = totalPcmSamples.toDouble().div(sampleRate.toDouble()).toFloat()

        fun pushSamples(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset) {
            if (length <= 0) return
            totalPcmSamples += length.toLong()
            var srcPos = offset
            var remaining = length
            while (remaining > 0) {
                if (bufferedCount == slidingBuf.size) {
                    slidingBuf = slidingBuf.copyOf(slidingBuf.size * 2)
                }
                val copyLen = min(remaining, slidingBuf.size - bufferedCount)
                System.arraycopy(samples, srcPos, slidingBuf, bufferedCount, copyLen)
                bufferedCount += copyLen
                srcPos += copyLen
                remaining -= copyLen
                processAvailableFrames()
            }
        }

        private fun processAvailableFrames() {
            var readCursor = 0
            while (readCursor + fftSize <= bufferedCount) {
                for (i in 0 until hopSize) {
                    lpState += lpAlpha * (slidingBuf[readCursor + i] - lpState)
                    val rect = kotlin.math.abs(lpState)
                    envState = envState * 0.992f + rect * 0.008f
                }
                rawLowPassEnv.add(envState)

                var sumSq = 0.0
                for (i in 0 until fftSize) {
                    val s = slidingBuf[readCursor + i]
                    sumSq += (s * s)
                    real[i] = s * hannWindow[i]
                    imag[i] = 0f
                }
                rawRms.add(sqrt(sumSq / fftSize).toFloat())

                fftInPlace(real, imag)

                var fluxSum = 0f
                var highFluxSum = 0f
                for (b in 1 until fftSize / 2) {
                    val mag = sqrt(real[b] * real[b] + imag[b] * imag[b]) / (fftSize / 2f)
                    magnitudes[b] = mag
                    val diff = mag - prevMagnitudes[b]
                    if (diff > 0f) {
                        fluxSum += diff
                        if (b in snareStart..snareEnd) {
                            highFluxSum += diff
                        }
                    }
                    prevMagnitudes[b] = mag
                }

                rawBassDb.add(bandDb(magnitudes, bassStart, bassEnd))
                rawLowMidDb.add(bandDb(magnitudes, bassEnd, lowMidEnd))
                rawMidDb.add(bandDb(magnitudes, lowMidEnd, midEnd))
                rawHighMidDb.add(bandDb(magnitudes, midEnd, highMidEnd))
                rawTrebleDb.add(bandDb(magnitudes, highMidEnd, trebleEnd))
                rawEnergyDb.add(bandDb(magnitudes, bassStart, trebleEnd))
                rawFlux.add(fluxSum)
                rawHighFlux.add(highFluxSum)

                readCursor += hopSize
            }
            if (readCursor > 0) {
                val leftover = bufferedCount - readCursor
                if (leftover > 0) {
                    System.arraycopy(slidingBuf, readCursor, slidingBuf, 0, leftover)
                }
                bufferedCount = leftover
            }
        }

        fun finish(
            audioHash: String,
            peakClipCount: Int = 0,
            minDurationSeconds: Float = 0f,
            onProgress: (Float) -> Unit = {}
        ): FeatureTimelineV2 {
            val decodedDurationSec = totalPcmSamples.toDouble().div(sampleRate.toDouble()).toFloat()
            val durationSeconds = max(decodedDurationSec, minDurationSeconds)
            val frameCount = rawBassDb.size
            if (frameCount == 0) {
                onProgress(1.0f)
                val padded = padTimelineToDuration(
                    FeatureTimelineV2(
                        schemaVersion = 2,
                        analysisVersion = 1,
                        audioHash = audioHash,
                        sampleRate = sampleRate,
                        hopSize = hopSize,
                        hopSeconds = hopSeconds,
                        durationSeconds = durationSeconds,
                        bpmEstimate = 120f,
                        peakClipCount = peakClipCount,
                        beatGrid = emptyList(),
                        frames = listOf(
                            TimelineFrame(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, false, false, false, 0f, 120f, false)
                        )
                    ),
                    targetDurationSeconds = durationSeconds
                )
                return padded
            }

            onProgress(0.20f)
            val normBass = normalizePercentileDb(rawBassDb.toExactArray())
            val normLowMid = normalizePercentileDb(rawLowMidDb.toExactArray())
            val normMid = normalizePercentileDb(rawMidDb.toExactArray())
            val normHighMid = normalizePercentileDb(rawHighMidDb.toExactArray())
            val normTreble = normalizePercentileDb(rawTrebleDb.toExactArray())
            val normEnergy = normalizePercentileDb(rawEnergyDb.toExactArray())
            val normFlux = normalizeLinearPeak(rawFlux.toExactArray())
            val normRms = normalizeLinearPeak(rawRms.toExactArray())

            onProgress(0.50f)
            val smoothBass = applyAttackRelease(normBass, hopSeconds)
            val smoothLowMid = applyAttackRelease(normLowMid, hopSeconds)
            val smoothMid = applyAttackRelease(normMid, hopSeconds)
            val smoothHighMid = applyAttackRelease(normHighMid, hopSeconds)
            val smoothTreble = applyAttackRelease(normTreble, hopSeconds)
            val smoothEnergy = applyAttackRelease(normEnergy, hopSeconds)
            val smoothFlux = applyAttackRelease(normFlux, hopSeconds)
            val smoothRms = applyAttackRelease(normRms, hopSeconds)

            val kickEvents = detectAdaptiveOnsets(
                rawLowPassEnv.toExactArray(),
                minGapFrames = max(3, (0.14f / hopSeconds).roundToInt()),
                multiplier = 1.38f
            )
            val snareEvents = detectAdaptiveOnsets(
                rawHighFlux.toExactArray(),
                minGapFrames = max(3, (0.14f / hopSeconds).roundToInt()),
                multiplier = 1.65f
            )
            val beatEvents = detectAdaptiveOnsets(
                rawFlux.toExactArray(),
                minGapFrames = max(5, (0.24f / hopSeconds).roundToInt()),
                multiplier = 1.45f
            )

            val (bpmEstimate, beatGrid) = estimateBpmAndGrid(beatEvents, hopSeconds, durationSeconds)

            onProgress(0.80f)
            val frames = ArrayList<TimelineFrame>(frameCount)
            var gridIndex = 0
            for (f in 0 until frameCount) {
                val t = f * hopSeconds
                var inGrid = false
                while (gridIndex < beatGrid.size && beatGrid[gridIndex] < t - hopSeconds * 0.5f) {
                    gridIndex++
                }
                if (gridIndex < beatGrid.size && kotlin.math.abs(beatGrid[gridIndex] - t) <= hopSeconds * 0.55f) {
                    inGrid = true
                }
                frames.add(
                    TimelineFrame(
                        t = t,
                        bass = smoothBass[f],
                        lowMid = smoothLowMid[f],
                        mid = smoothMid[f],
                        highMid = smoothHighMid[f],
                        treble = smoothTreble[f],
                        energy = smoothEnergy[f],
                        flux = smoothFlux[f],
                        beat = beatEvents[f],
                        kick = kickEvents[f],
                        snare = snareEvents[f],
                        rms = smoothRms[f],
                        bpm = bpmEstimate,
                        inBeatGrid = inGrid
                    )
                )
            }

            onProgress(1.0f)
            val baseTimeline = FeatureTimelineV2(
                schemaVersion = 2,
                analysisVersion = 1,
                audioHash = audioHash,
                sampleRate = sampleRate,
                hopSize = hopSize,
                hopSeconds = hopSeconds,
                durationSeconds = durationSeconds,
                bpmEstimate = bpmEstimate,
                peakClipCount = peakClipCount,
                beatGrid = beatGrid,
                frames = frames
            )
            return padTimelineToDuration(baseTimeline, targetDurationSeconds = durationSeconds)
        }
    }

    companion object {
        fun padTimelineToDuration(
            timeline: FeatureTimelineV2,
            targetDurationSeconds: Float
        ): FeatureTimelineV2 {
            val safeTarget = max(timeline.durationSeconds, targetDurationSeconds)
            val hop = timeline.hopSeconds.takeIf { it.isFinite() && it > 0f } ?: (1024f / 48000f)
            val existing = timeline.frames
            val lastT = existing.lastOrNull()?.t ?: 0f
            if (safeTarget <= lastT + hop * 1.5f) {
                return if (safeTarget > timeline.durationSeconds) {
                    timeline.copy(durationSeconds = safeTarget)
                } else {
                    timeline
                }
            }

            val padded = ArrayList<TimelineFrame>(existing.size + ((safeTarget - lastT) / hop).toInt() + 2)
            padded.addAll(existing)
            var nextIdx = existing.size
            val bpm = timeline.bpmEstimate.takeIf { it.isFinite() && it > 0f } ?: 120f
            while (true) {
                val t = nextIdx * hop
                if (t > safeTarget) break
                padded.add(
                    TimelineFrame(
                        t = t,
                        bass = 0f,
                        lowMid = 0f,
                        mid = 0f,
                        highMid = 0f,
                        treble = 0f,
                        energy = 0f,
                        flux = 0f,
                        beat = false,
                        kick = false,
                        snare = false,
                        rms = 0f,
                        bpm = bpm,
                        inBeatGrid = false
                    )
                )
                nextIdx++
            }
            return timeline.copy(
                durationSeconds = safeTarget,
                frames = padded
            )
        }
    }

    private class PrimitiveFloatList(initialCapacity: Int) {
        private var data = FloatArray(initialCapacity.coerceAtLeast(64))
        var size: Int = 0
            private set

        fun add(value: Float) {
            if (size == data.size) {
                data = data.copyOf(data.size + (data.size ushr 1).coerceAtLeast(256))
            }
            data[size++] = value
        }

        fun toExactArray(): FloatArray = if (size == data.size) data else data.copyOf(size)
    }

    private fun binForFreq(freqHz: Float, binHz: Float): Int =
        max(1, min(fftSize / 2 - 1, (freqHz / binHz).roundToInt()))

    private fun bandDb(magnitudes: FloatArray, startBin: Int, endBin: Int): Float {
        if (endBin <= startBin) return -90f
        var sumSq = 0.0
        for (i in startBin..endBin) {
            val m = magnitudes[i]
            sumSq += m * m
        }
        val rms = sqrt(sumSq / (endBin - startBin + 1).toDouble()).toFloat()
        return 20f * kotlin.math.log10(max(rms, 1e-6f))
    }

    private fun normalizePercentileDb(values: FloatArray): FloatArray {
        if (values.isEmpty()) return floatArrayOf()
        val sorted = values.sortedArray()
        val p50 = sorted[(sorted.size * 0.50f).toInt().coerceIn(0, sorted.lastIndex)]
        val p97 = sorted[(sorted.size * 0.97f).toInt().coerceIn(0, sorted.lastIndex)]
        val span = max(6.0f, p97 - p50)
        return FloatArray(values.size) { i ->
            ((values[i] - p50) / span).coerceIn(0f, 1f)
        }
    }

    private fun normalizeLinearPeak(values: FloatArray): FloatArray {
        if (values.isEmpty()) return floatArrayOf()
        val sorted = values.sortedArray()
        val p98 = max(1e-5f, sorted[(sorted.size * 0.98f).toInt().coerceIn(0, sorted.lastIndex)])
        return FloatArray(values.size) { i -> (values[i] / p98).coerceIn(0f, 1f) }
    }

    fun applyAttackRelease(
        values: FloatArray,
        dt: Float,
        tauAttack: Float = 0.080f,
        tauRelease: Float = 0.250f
    ): FloatArray {
        if (values.isEmpty()) return floatArrayOf()
        val out = FloatArray(values.size)
        var cur = values[0]
        out[0] = cur
        val alphaAttack = 1f - exp(-dt / tauAttack)
        val alphaRelease = 1f - exp(-dt / tauRelease)
        for (i in 1 until values.size) {
            val target = values[i]
            val alpha = if (target >= cur) alphaAttack else alphaRelease
            cur += (target - cur) * alpha
            out[i] = cur.coerceIn(0f, 1f)
        }
        return out
    }

    private fun detectAdaptiveOnsets(
        signal: FloatArray,
        windowRadius: Int = 10,
        minGapFrames: Int = 6,
        multiplier: Float = 1.45f
    ): BooleanArray {
        val out = BooleanArray(signal.size)
        if (signal.size < 3) return out
        var lastTrigger = -minGapFrames
        var totalSum = 0.0
        for (v in signal) totalSum += v
        val globalMean = (totalSum / signal.size).toFloat()

        var winStart = 0
        var winEnd = min(signal.lastIndex, 1 + windowRadius)
        var runningSum = 0.0
        for (j in winStart..winEnd) runningSum += signal[j]

        for (i in 1 until signal.lastIndex) {
            val nextStart = max(0, i - windowRadius)
            val nextEnd = min(signal.lastIndex, i + windowRadius)
            while (winStart < nextStart) {
                runningSum -= signal[winStart]
                winStart++
            }
            while (winEnd < nextEnd) {
                winEnd++
                runningSum += signal[winEnd]
            }
            val localMean = (runningSum / (winEnd - winStart + 1)).toFloat()
            val threshold = max(localMean * multiplier, globalMean * 0.85f + 1e-4f)
            val isLocalPeak = signal[i] >= signal[i - 1] && signal[i] > signal[i + 1]
            if (isLocalPeak && signal[i] > threshold && (i - lastTrigger) >= minGapFrames) {
                out[i] = true
                lastTrigger = i
            }
        }
        return out
    }

    private fun estimateBpmAndGrid(
        beatEvents: BooleanArray,
        hopSeconds: Float,
        durationSeconds: Float
    ): Pair<Float, List<Float>> {
        val beatTimes = ArrayList<Float>()
        for (i in beatEvents.indices) {
            if (beatEvents[i]) beatTimes.add(i * hopSeconds)
        }
        if (beatTimes.size < 4) return 120f to emptyList()

        val intervals = ArrayList<Float>()
        for (i in 1 until beatTimes.size) {
            var dt = beatTimes[i] - beatTimes[i - 1]
            while (dt < 0.30f) dt *= 2f
            while (dt > 1.0f) dt *= 0.5f
            if (dt in 0.30f..1.0f) intervals.add(dt)
        }
        if (intervals.isEmpty()) return 120f to emptyList()

        intervals.sort()
        val medianBeatSec = intervals[intervals.size / 2]
        val bpm = (60f / medianBeatSec).coerceIn(60f, 190f)
        val beatPeriod = 60f / bpm
        val firstOffset = beatTimes.first() % beatPeriod

        val grid = ArrayList<Float>()
        var t = firstOffset
        while (t <= durationSeconds) {
            grid.add(t)
            t += beatPeriod
        }
        return bpm to grid
    }

    private fun fftInPlace(real: FloatArray, imag: FloatArray) {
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
            for (i in 0 until n step len) {
                var k = 0
                for (m in 0 until halfLen) {
                    val idx = i + m + halfLen
                    val c = cosTable[k]
                    val s = sinTable[k]
                    val tReal = real[idx] * c - imag[idx] * s
                    val tImag = real[idx] * s + imag[idx] * c
                    real[idx] = real[i + m] - tReal
                    imag[idx] = imag[i + m] - tImag
                    real[i + m] += tReal
                    imag[i + m] += tImag
                    k += step
                }
            }
            len = len shl 1
        }
    }
}
