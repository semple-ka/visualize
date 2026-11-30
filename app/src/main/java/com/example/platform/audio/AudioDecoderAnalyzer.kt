package com.example.platform.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.core.engine.FftProcessor
import com.example.core.model.FeatureTimelineV2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class ImportStage {
    READING,
    DECODING,
    ANALYZING,
    SAVING
}

sealed interface AudioImportError {
    data class TooLong(val durationMs: Long) : AudioImportError
    data object TooLarge : AudioImportError
    data object DecodeFailed : AudioImportError
}

data class MediaTrackProbe(
    val hasAudio: Boolean,
    val hasVideo: Boolean,
    val durationMs: Long,
    val videoExtension: String = "mp4"
)

data class AudioAnalysisResult(
    val title: String,
    val audioHash: String,
    val durationMs: Long,
    val timeline: FeatureTimelineV2,
    val localAudioUri: String = "",
    val hasVideoTrack: Boolean = false,
    val sourceVideoPath: String = "",
    val videoExtension: String = "mp4"
)

object AudioDecoderAnalyzer {

    private const val TAG = "AudioDecoderAnalyzer"
    const val TARGET_SAMPLE_RATE = 48000
    private const val DURATION_TOLERANCE_MS = 1500L
    // Mirrors AudioFormat.ENCODING_PCM_24BIT_PACKED (21) and ENCODING_PCM_32BIT (22) added in API 31
    private const val ENCODING_PCM_24BIT_PACKED_COMPAT = 21
    private const val ENCODING_PCM_32BIT_COMPAT = 22

    suspend fun decodeAndAnalyze(
        context: Context,
        uri: Uri,
        cachedTimelineLookup: suspend (String) -> FeatureTimelineV2?,
        onStage: (ImportStage, Float) -> Unit
    ): Result<AudioAnalysisResult> = withContext(Dispatchers.IO) {
        try {
            onStage(ImportStage.READING, 0.05f)
            val copied = AudioRecoveryEngine.copyUriVerifiedToLocalAudio(context, uri) {
                // Safe non-suspending hook checked inside copy loop via thread interruption / job check
            } ?: return@withContext Result.failure(AudioImportException(AudioImportError.DecodeFailed))
            coroutineContext.ensureActive()

            val audioHash = copied.audioHash
            val localFile = copied.localFile
            val repairedFile = AudioRecoveryEngine.repairedAudioFile(context, audioHash)
            val effectiveUri = when {
                repairedFile.exists() && repairedFile.canRead() && repairedFile.length() > 0L -> Uri.fromFile(repairedFile)
                localFile.exists() && localFile.canRead() && localFile.length() > 0L -> Uri.fromFile(localFile)
                else -> uri
            }
            val cleanTitle = copied.displayName.substringBeforeLast('.').ifBlank { "Untitled Track" }.take(120)

            val localVideoFile = localFile.takeIf { it.exists() && it.canRead() && it.length() > 0L }
            val mediaProbe = if (localVideoFile != null) {
                probeMediaTracks(context, Uri.fromFile(localVideoFile))
            } else {
                probeMediaTracks(context, uri, audioHash)
            }
            val detectedHasVideo = mediaProbe.hasVideo && localVideoFile != null
            val detectedSourceVideoPath = if (mediaProbe.hasVideo && localVideoFile != null) localVideoFile.absolutePath else ""
            val detectedVideoExt = mediaProbe.videoExtension

            val containerDurationMs = max(
                mediaProbe.durationMs,
                max(
                    readContainerDurationMs(context, effectiveUri, audioHash),
                    if (effectiveUri != uri) readContainerDurationMs(context, uri, "") else 0L
                )
            )

            // Check cached timeline first — bypass stale truncated cache OR unverified raw cache if container is longer
            val cached = cachedTimelineLookup(audioHash)
            val meta = AudioRecoveryEngine.readVerificationMeta(context, audioHash)
            if (cached != null) {
                val cachedDurationMs = (cached.durationSeconds * 1000.0).toLong()
                val cacheCoversContainer = containerDurationMs <= 0L ||
                    cachedDurationMs + DURATION_TOLERANCE_MS >= containerDurationMs
                val audioVerifiedOrRepaired = repairedFile.exists() ||
                    meta == null && !localFile.exists() ||
                    (meta != null && (containerDurationMs <= 0L || meta.recoveredDecodedMs + DURATION_TOLERANCE_MS >= containerDurationMs))

                if (cacheCoversContainer && audioVerifiedOrRepaired) {
                    val authoritativeMs = resolveAuthoritativeDurationMs(cachedDurationMs, containerDurationMs)
                    val alignedTimeline = if (authoritativeMs > cachedDurationMs + 250L) {
                        FftProcessor.padTimelineToDuration(cached, authoritativeMs / 1000f)
                    } else {
                        cached
                    }
                    onStage(ImportStage.SAVING, 1.0f)
                    return@withContext Result.success(
                        AudioAnalysisResult(
                            title = cleanTitle,
                            audioHash = audioHash,
                            durationMs = authoritativeMs,
                            timeline = alignedTimeline,
                            localAudioUri = effectiveUri.toString(),
                            hasVideoTrack = detectedHasVideo,
                            sourceVideoPath = detectedSourceVideoPath,
                            videoExtension = detectedVideoExt
                        )
                    )
                } else {
                    Log.w(
                        TAG,
                        "Bypassing stale/unverified cache (cached=${cachedDurationMs}ms, metaRec=${meta?.recoveredDecodedMs}ms, container=${containerDurationMs}ms)"
                    )
                }
            }

            onStage(ImportStage.DECODING, 0.15f)
            val streamingResult = decodeAndAnalyzeStreaming(
                context = context,
                uri = effectiveUri,
                audioHash = audioHash,
                containerDurationHintMs = containerDurationMs,
                onDecodeProgress = { p ->
                    onStage(ImportStage.DECODING, 0.15f + p * 0.55f)
                },
                onAnalyzeProgress = { p ->
                    onStage(ImportStage.ANALYZING, 0.70f + p * 0.27f)
                }
            )

            val finalPlayableUri = AudioRecoveryEngine.resolvePlayableAudioUri(
                context = context,
                uriString = effectiveUri.toString(),
                audioHash = audioHash
            )

            onStage(ImportStage.SAVING, 0.98f)
            Result.success(
                AudioAnalysisResult(
                    title = cleanTitle,
                    audioHash = audioHash,
                    durationMs = streamingResult.durationMs,
                    timeline = streamingResult.timeline,
                    localAudioUri = finalPlayableUri,
                    hasVideoTrack = detectedHasVideo,
                    sourceVideoPath = detectedSourceVideoPath,
                    videoExtension = detectedVideoExt
                )
            )
        } catch (e: AudioImportException) {
            Result.failure(e)
        } catch (e: OutOfMemoryError) {
            Result.failure(AudioImportException(AudioImportError.TooLarge, e))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Result.failure(AudioImportException(AudioImportError.DecodeFailed, e))
        }
    }

    fun localAudioFile(context: Context, audioHash: String): File =
        AudioRecoveryEngine.localAudioFile(context, audioHash)

    fun repairedAudioFile(context: Context, audioHash: String): File =
        AudioRecoveryEngine.repairedAudioFile(context, audioHash)

    fun resolvePlayableAudioUri(context: Context, uriString: String, audioHash: String): String =
        AudioRecoveryEngine.resolvePlayableAudioUri(context, uriString, audioHash)

    fun needsAudioVerificationOrRepair(
        context: Context,
        audioHash: String,
        expectedDurationMs: Long
    ): Boolean {
        if (audioHash.isBlank() || expectedDurationMs <= 3000L) return false
        val repaired = AudioRecoveryEngine.repairedAudioFile(context, audioHash)
        if (repaired.exists() && repaired.length() > 0L) return false
        val local = AudioRecoveryEngine.localAudioFile(context, audioHash)
        if (!local.exists() || local.length() <= 0L) return false
        val meta = AudioRecoveryEngine.readVerificationMeta(context, audioHash) ?: return true
        return meta.rawDecodedMs + DURATION_TOLERANCE_MS < expectedDurationMs &&
            meta.recoveredDecodedMs + DURATION_TOLERANCE_MS >= expectedDurationMs
    }

    /**
     * Checks an existing local audio file for mid-stream stalls and repairs it into a clean
     * `_repaired.m4a` when recovery extracts audio past the stall point.
     */
    suspend fun ensurePlayableOrRepairExistingAudio(
        context: Context,
        uriString: String,
        audioHash: String,
        expectedDurationMs: Long
    ): String = withContext(Dispatchers.IO) {
        val current = AudioRecoveryEngine.resolvePlayableAudioUri(context, uriString, audioHash)
        if (audioHash.isBlank()) return@withContext current
        val repaired = AudioRecoveryEngine.repairedAudioFile(context, audioHash)
        if (repaired.exists() && repaired.canRead() && repaired.length() > 0L) {
            return@withContext Uri.fromFile(repaired).toString()
        }

        // If local file was truncated on an earlier import and source SAF URI is still readable, re-copy first
        val local = AudioRecoveryEngine.localAudioFile(context, audioHash)
        val sourceHint = AudioRecoveryEngine.readSourceUriHint(context, audioHash)
        if (sourceHint != null) {
            val expectedBytes = AudioRecoveryEngine.probeExpectedUriByteSize(context, sourceHint)
            if (expectedBytes > 0L && (!local.exists() || local.length() < expectedBytes)) {
                runCatching {
                    val recopied = AudioRecoveryEngine.copyUriVerifiedToLocalAudio(context, sourceHint) {}
                    if (recopied != null && recopied.localFile.exists()) {
                        return@withContext Uri.fromFile(recopied.localFile).toString()
                    }
                }
            }
        }

        if (expectedDurationMs > 3000L && current.isNotBlank()) {
            materializeRepairedM4a(context, Uri.parse(current), audioHash, expectedDurationMs)
            if (repaired.exists() && repaired.canRead() && repaired.length() > 0L) {
                return@withContext Uri.fromFile(repaired).toString()
            }
        }
        current
    }

    fun probeMediaTracks(
        context: Context,
        uri: Uri,
        audioHash: String = ""
    ): MediaTrackProbe {
        var retrieverHasAudio = false
        var retrieverHasVideo = false
        var retrieverDurMs = 0L
        val retriever = MediaMetadataRetriever()
        try {
            val path = when {
                uri.scheme == "file" && !uri.path.isNullOrBlank() -> uri.path
                audioHash.isNotBlank() -> {
                    AudioRecoveryEngine.localAudioFile(context, audioHash)
                        .takeIf { it.exists() && it.length() > 0L }?.absolutePath
                }
                else -> null
            }
            if (path != null) {
                retriever.setDataSource(path)
            } else {
                retriever.setDataSource(context, uri)
            }
            val rawAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
            val rawVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
            val rawDur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            retrieverHasAudio = rawAudio.equals("yes", ignoreCase = true)
            retrieverHasVideo = rawVideo.equals("yes", ignoreCase = true)
            retrieverDurMs = rawDur?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }

        var extractorHasAudio = false
        var extractorHasVideo = false
        var extractorDurMs = 0L
        var videoMime = ""
        val extractor = MediaExtractor()
        var tempFile: File? = null
        try {
            tempFile = setExtractorDataSourceSafely(context, extractor, uri, audioHash)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                if (mime.startsWith("audio/")) {
                    extractorHasAudio = true
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        extractorDurMs = max(extractorDurMs, fmt.getLong(MediaFormat.KEY_DURATION) / 1000L)
                    }
                } else if (mime.startsWith("video/")) {
                    extractorHasVideo = true
                    if (videoMime.isBlank()) videoMime = mime
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        extractorDurMs = max(extractorDurMs, fmt.getLong(MediaFormat.KEY_DURATION) / 1000L)
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { extractor.release() }
            runCatching { tempFile?.delete() }
        }

        val mimeHint = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
        val pathHint = uri.toString().lowercase()
        val isWebm = mimeHint.contains("webm") ||
            pathHint.endsWith(".webm") ||
            videoMime.contains("vp8") ||
            videoMime.contains("vp9")
        val ext = if (isWebm) "webm" else "mp4"

        return MediaTrackProbe(
            hasAudio = retrieverHasAudio || extractorHasAudio,
            hasVideo = retrieverHasVideo || extractorHasVideo,
            durationMs = max(retrieverDurMs, extractorDurMs),
            videoExtension = ext
        )
    }

    fun readContainerDurationMs(
        context: Context,
        uri: Uri,
        audioHash: String = ""
    ): Long {
        var retrieverDurMs = 0L
        val retriever = MediaMetadataRetriever()
        try {
            val path = when {
                uri.scheme == "file" && !uri.path.isNullOrBlank() -> uri.path
                audioHash.isNotBlank() -> {
                    val rep = AudioRecoveryEngine.repairedAudioFile(context, audioHash)
                    if (rep.exists() && rep.length() > 0L) rep.absolutePath
                    else AudioRecoveryEngine.localAudioFile(context, audioHash)
                        .takeIf { it.exists() && it.length() > 0L }?.absolutePath
                }
                else -> null
            }
            if (path != null) {
                retriever.setDataSource(path)
            } else {
                retriever.setDataSource(context, uri)
            }
            val raw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            retrieverDurMs = raw?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }

        var extractorDurMs = 0L
        val extractor = MediaExtractor()
        var tempFile: File? = null
        try {
            tempFile = setExtractorDataSourceSafely(context, extractor, uri, audioHash)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/") && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    extractorDurMs = max(extractorDurMs, fmt.getLong(MediaFormat.KEY_DURATION) / 1000L)
                    break
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { extractor.release() }
            runCatching { tempFile?.delete() }
        }
        return max(retrieverDurMs, extractorDurMs)
    }

    internal fun resolveAuthoritativeDurationMs(
        decodedDurationMs: Long,
        containerDurationMs: Long
    ): Long {
        val safeDecoded = decodedDurationMs.coerceAtLeast(0L)
        val safeContainer = containerDurationMs.coerceAtLeast(0L)
        if (safeContainer <= 0L) return safeDecoded
        if (safeDecoded <= 0L) return safeContainer
        return max(safeDecoded, safeContainer)
    }

    internal fun shouldAcceptAudioBuffer(
        presentationTimeUs: Long,
        bufferDurationUs: Long,
        startUs: Long
    ): Boolean {
        if (startUs <= 0L) return true
        return presentationTimeUs + max(0L, bufferDurationUs) + 50_000L >= startUs
    }

    internal fun shouldTerminateInputByPts(
        anchoredPtsUs: Long,
        targetDurationUs: Long,
        startMs: Long,
        emittedFrames: Long,
        maxTargetFrames: Long
    ): Boolean {
        if (anchoredPtsUs < 0L || targetDurationUs <= 0L) return false
        val endThresholdUs = (startMs * 1000L) + targetDurationUs + 500_000L
        if (anchoredPtsUs <= endThresholdUs) return false
        if (startMs > 0L) return true
        return maxTargetFrames <= 0L || emittedFrames >= (maxTargetFrames * 98L) / 100L
    }

    private fun setExtractorDataSourceSafely(
        context: Context,
        extractor: MediaExtractor,
        uri: Uri,
        audioHash: String = ""
    ): File? {
        if (audioHash.isNotBlank()) {
            val repaired = AudioRecoveryEngine.repairedAudioFile(context, audioHash)
            if (repaired.exists() && repaired.canRead() && repaired.length() > 0L) {
                extractor.setDataSource(repaired.absolutePath)
                return null
            }
        }
        if (uri.scheme == "file") {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val f = File(path)
                if (f.exists() && f.canRead() && f.length() > 0L) {
                    extractor.setDataSource(f.absolutePath)
                    return null
                }
            }
        }
        if (audioHash.isNotBlank()) {
            val cached = localAudioFile(context, audioHash)
            if (cached.exists() && cached.canRead() && cached.length() > 0L) {
                extractor.setDataSource(cached.absolutePath)
                return null
            }
        }
        var primaryErr: Throwable? = null
        try {
            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            if (afd != null) {
                afd.use {
                    if (it.length < 0L) {
                        extractor.setDataSource(it.fileDescriptor)
                    } else {
                        extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                    }
                }
                return null
            }
        } catch (t: Throwable) {
            primaryErr = t
        }
        try {
            extractor.setDataSource(context, uri, null)
            return null
        } catch (t: Throwable) {
            if (primaryErr == null) primaryErr = t
        }
        val tmp = File(context.cacheDir, "audio_decode_tmp_${System.nanoTime()}.bin")
        return try {
            val copied = context.contentResolver.openInputStream(uri)?.use { inp ->
                tmp.outputStream().use { out -> inp.copyTo(out) }
                true
            } ?: false
            if (!copied || tmp.length() <= 0L) {
                runCatching { tmp.delete() }
                throw primaryErr
            }
            extractor.setDataSource(tmp.absolutePath)
            tmp
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
            throw primaryErr
        }
    }

    private data class StreamingAnalysisResult(
        val timeline: FeatureTimelineV2,
        val durationMs: Long
    )

    private suspend fun decodeAndAnalyzeStreaming(
        context: Context,
        uri: Uri,
        audioHash: String = "",
        containerDurationHintMs: Long = 0L,
        onDecodeProgress: (Float) -> Unit,
        onAnalyzeProgress: (Float) -> Unit
    ): StreamingAnalysisResult {
        var cleanupExtractor: MediaExtractor? = null
        var cleanupCodec: MediaCodec? = null
        var tempSourceFile: File? = null
        var activePfd: ParcelFileDescriptor? = null

        try {
            var extractor = MediaExtractor().also { cleanupExtractor = it }
            tempSourceFile = setExtractorDataSourceSafely(context, extractor, uri, audioHash)

            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || trackFormat == null) {
                throw AudioImportException(AudioImportError.DecodeFailed)
            }

            extractor.selectTrack(audioTrackIndex)
            val formatDurationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                trackFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }
            val expectedDurationMs = max(containerDurationHintMs, formatDurationUs / 1000L)
            val expectedDurationUs = expectedDurationMs * 1000L

            var mime = trackFormat.getString(MediaFormat.KEY_MIME)
                ?: throw AudioImportException(AudioImportError.DecodeFailed)
            var codec = MediaCodec.createDecoderByType(mime).also { cleanupCodec = it }
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            var sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
            } else TARGET_SAMPLE_RATE
            var channels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 2
            var pcmEncoding = readPcmEncoding(trackFormat)

            runCatching { codec.outputFormat }.getOrNull()?.let { initialOutFmt ->
                if (initialOutFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sampleRate = initialOutFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                }
                if (initialOutFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    channels = initialOutFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                }
                pcmEncoding = readPcmEncoding(initialOutFmt, defaultEncoding = pcmEncoding)
            }

            val fftProcessor = FftProcessor(sampleRate = TARGET_SAMPLE_RATE, fftSize = 4096, hopSize = 1024)
            val fftSession = fftProcessor.newStreamingSession(
                expectedDurationSeconds = if (expectedDurationMs > 0L) expectedDurationMs / 1000f else 0f
            )
            val resampler = StreamingMonoResampler(targetSampleRate = TARGET_SAMPLE_RATE)

            var peakClipCount = 0
            var scratchFloats = FloatArray(8192)
            var scratchBytes = ByteArray(16384)
            var scratchMono = FloatArray(8192)
            var resampledChunk = FloatArray(16384)
            val silenceChunk = FloatArray(4096)

            fun pushSilenceUs(gapUs: Long) {
                var remaining = ((gapUs.coerceAtLeast(0L) * TARGET_SAMPLE_RATE) / 1_000_000L)
                while (remaining > 0L) {
                    val block = min(silenceChunk.size.toLong(), remaining).toInt()
                    fftSession.pushSamples(silenceChunk, 0, block)
                    remaining -= block.toLong()
                }
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var eosIdleTries = 0
            var lastInputPtsUs = 0L
            var firstInputPtsUs = -1L
            var ptsBaseOffsetUs = 0L
            var glitchRecoveryAttempts = 0
            var rawDecodedBeforeRecoveryMs = -1L

            fun currentDecodedMs(): Long =
                ((fftSession.totalSamplesProcessed().toDouble() / TARGET_SAMPLE_RATE.toDouble()) * 1000.0).toLong()

            fun attemptRecoveryAndSwap(): Boolean {
                if (glitchRecoveryAttempts >= 12) return false
                if (expectedDurationUs <= 0L || lastInputPtsUs >= expectedDurationUs - 1_500_000L) return false
                if (rawDecodedBeforeRecoveryMs < 0L) {
                    rawDecodedBeforeRecoveryMs = currentDecodedMs()
                }
                glitchRecoveryAttempts++

                if (ptsBaseOffsetUs == 0L) {
                    val gapPts = recoverSameExtractorPastGlitch(
                        extractor = extractor,
                        lastKnownPtsUs = lastInputPtsUs,
                        limitUs = expectedDurationUs
                    )
                    if (gapPts != null) {
                        val gapUs = (gapPts - lastInputPtsUs).coerceAtLeast(0L)
                        pushSilenceUs(gapUs)
                        lastInputPtsUs = gapPts
                        runCatching { codec.flush() }
                        return true
                    }
                }

                val recovered = AudioRecoveryEngine.recoverFreshExtractorAndCodec(
                    context = context,
                    uri = uri,
                    audioHash = audioHash,
                    lastKnownPtsUs = lastInputPtsUs,
                    expectedLimitUs = expectedDurationUs,
                    preferredTrackIndex = audioTrackIndex,
                    setDataSourceFn = { ext -> setExtractorDataSourceSafely(context, ext, uri, audioHash) },
                    mimeHint = mime
                ) ?: return false

                runCatching { codec.stop() }
                runCatching { codec.release() }
                runCatching { extractor.release() }
                runCatching { activePfd?.close() }
                runCatching { tempSourceFile?.delete() }

                extractor = recovered.extractor
                cleanupExtractor = extractor
                codec = recovered.codec
                cleanupCodec = codec
                activePfd = recovered.pfdToClose
                tempSourceFile = recovered.tempFileToDelete
                ptsBaseOffsetUs = recovered.ptsBaseOffsetUs
                mime = recovered.trackFormat.getString(MediaFormat.KEY_MIME) ?: mime

                if (recovered.trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sampleRate = recovered.trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                }
                if (recovered.trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    channels = recovered.trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                }
                pcmEncoding = readPcmEncoding(recovered.trackFormat, defaultEncoding = pcmEncoding)
                runCatching { recovered.codec.outputFormat }.getOrNull()?.let { outFmt ->
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    }
                    pcmEncoding = readPcmEncoding(outFmt, defaultEncoding = pcmEncoding)
                }

                if (recovered.estimatedGapUs > 0L) {
                    pushSilenceUs(recovered.estimatedGapUs)
                    lastInputPtsUs += recovered.estimatedGapUs
                }
                return true
            }

            while (!outputDone) {
                coroutineContext.ensureActive()
                val activeCodec = codec
                val activeExtractor = extractor

                if (!inputDone) {
                    val inIdx = runCatching { activeCodec.dequeueInputBuffer(10_000) }.getOrElse { -1 }
                    if (inIdx >= 0) {
                        val inBuf = runCatching { activeCodec.getInputBuffer(inIdx) }.getOrNull()
                        if (inBuf != null) {
                            inBuf.clear()
                            var sampleSize = activeExtractor.readSampleData(inBuf, 0)
                            var zeroSkipCount = 0
                            while (sampleSize == 0 && zeroSkipCount < 256) {
                                zeroSkipCount++
                                if (!activeExtractor.advance()) {
                                    sampleSize = -1
                                    break
                                }
                                inBuf.clear()
                                sampleSize = activeExtractor.readSampleData(inBuf, 0)
                            }
                            if (sampleSize <= 0) {
                                if (attemptRecoveryAndSwap()) {
                                    continue
                                }
                                runCatching {
                                    activeCodec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                }
                                inputDone = true
                            } else {
                                val rawPts = activeExtractor.sampleTime
                                if (firstInputPtsUs < 0L && rawPts >= 0L && ptsBaseOffsetUs == 0L) {
                                    firstInputPtsUs = rawPts
                                }
                                val relPts = if (rawPts >= 0L) {
                                    if (ptsBaseOffsetUs > 0L) ptsBaseOffsetUs + rawPts
                                    else max(0L, rawPts - max(0L, firstInputPtsUs))
                                } else {
                                    lastInputPtsUs
                                }
                                lastInputPtsUs = max(lastInputPtsUs, relPts)
                                try {
                                    activeCodec.queueInputBuffer(inIdx, 0, sampleSize, relPts, 0)
                                    activeExtractor.advance()
                                } catch (codecErr: Throwable) {
                                    Log.w(TAG, "Codec input error at ${relPts / 1000}ms: ${codecErr.message}")
                                    activeExtractor.advance()
                                    if (!attemptRecoveryAndSwap()) {
                                        runCatching {
                                            activeCodec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                        }
                                        inputDone = true
                                    }
                                    continue
                                }
                                if (expectedDurationUs > 0L) {
                                    onDecodeProgress((lastInputPtsUs.toFloat() / expectedDurationUs.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                }

                val currentCodec = codec
                val outIdx = try {
                    currentCodec.dequeueOutputBuffer(bufferInfo, 10_000)
                } catch (codecErr: Throwable) {
                    Log.w(TAG, "Codec output error at ${lastInputPtsUs / 1000}ms: ${codecErr.message}")
                    if (attemptRecoveryAndSwap()) {
                        inputDone = false
                        continue
                    }
                    break
                }
                if (outIdx >= 0) {
                    eosIdleTries = 0
                    val isEosFlag = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val outBuf = currentCodec.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val requiredSamples = estimateSampleCount(bufferInfo.size, pcmEncoding)
                        if (requiredSamples > scratchFloats.size) {
                            scratchFloats = FloatArray(requiredSamples)
                        }
                        if (bufferInfo.size > scratchBytes.size) {
                            scratchBytes = ByteArray(bufferInfo.size)
                        }
                        val sampleCount = decodePcmBufferToNormalizedFloats(
                            outBuf = outBuf,
                            pcmEncoding = pcmEncoding,
                            outFloats = scratchFloats,
                            scratchBytes = scratchBytes
                        )

                        val ch = maxOf(1, channels)
                        val frameCount = sampleCount / ch
                        if (frameCount > 0) {
                            if (frameCount > scratchMono.size) {
                                scratchMono = FloatArray(frameCount)
                            }
                            for (f in 0 until frameCount) {
                                var sum = 0f
                                var clipped = false
                                val base = f * ch
                                for (c in 0 until ch) {
                                    val s = scratchFloats[base + c]
                                    if (abs(s) >= 0.999f) clipped = true
                                    sum += s
                                }
                                if (clipped) peakClipCount++
                                scratchMono[f] = sum / ch
                            }

                            val maxOut = resampler.maxOutputSamples(frameCount, sampleRate)
                            if (maxOut > resampledChunk.size) {
                                resampledChunk = FloatArray(maxOut)
                            }
                            val emitted = resampler.process(
                                input = scratchMono,
                                frameCount = frameCount,
                                srcSampleRate = sampleRate,
                                out = resampledChunk
                            )
                            if (emitted > 0) {
                                fftSession.pushSamples(resampledChunk, 0, emitted)
                            }
                        }
                    }
                    currentCodec.releaseOutputBuffer(outIdx, false)
                    if (isEosFlag) {
                        if (!inputDone && attemptRecoveryAndSwap()) {
                            continue
                        }
                        outputDone = true
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    eosIdleTries = 0
                    val outFmt = currentCodec.outputFormat
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    }
                    pcmEncoding = readPcmEncoding(outFmt, defaultEncoding = pcmEncoding)
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                    eosIdleTries++
                    if (eosIdleTries > 1500) break
                }
            }

            onDecodeProgress(1.0f)
            val decodedDurationMs = currentDecodedMs()
            val rawMs = if (rawDecodedBeforeRecoveryMs >= 0L) rawDecodedBeforeRecoveryMs else decodedDurationMs
            if (audioHash.isNotBlank()) {
                AudioRecoveryEngine.saveVerificationMeta(
                    context = context,
                    audioHash = audioHash,
                    rawDecodedMs = rawMs,
                    recoveredDecodedMs = decodedDurationMs,
                    containerDurationMs = expectedDurationMs
                )
            }
            if (rawDecodedBeforeRecoveryMs >= 0L && decodedDurationMs > rawDecodedBeforeRecoveryMs + DURATION_TOLERANCE_MS && audioHash.isNotBlank()) {
                // Materialize a clean AAC .m4a so MediaPlayer preview and MP4 export both play glitch-free
                runCatching {
                    materializeRepairedM4a(context, uri, audioHash, max(expectedDurationMs, decodedDurationMs))
                }
            }
            if (expectedDurationMs > decodedDurationMs + DURATION_TOLERANCE_MS) {
                Log.w(
                    TAG,
                    "Decoded audio duration (${decodedDurationMs}ms) is shorter than container duration (${expectedDurationMs}ms); preserving full container timeline duration."
                )
            }
            val authoritativeDurationMs = resolveAuthoritativeDurationMs(decodedDurationMs, expectedDurationMs)
            val timeline = fftSession.finish(
                audioHash = audioHash,
                peakClipCount = peakClipCount,
                minDurationSeconds = authoritativeDurationMs / 1000f,
                onProgress = onAnalyzeProgress
            )
            return StreamingAnalysisResult(
                timeline = timeline,
                durationMs = authoritativeDurationMs
            )
        } finally {
            runCatching { cleanupCodec?.stop() }
            runCatching { cleanupCodec?.release() }
            runCatching { cleanupExtractor?.release() }
            runCatching { activePfd?.close() }
            runCatching { tempSourceFile?.delete() }
        }
    }

    private fun recoverSameExtractorPastGlitch(
        extractor: MediaExtractor,
        lastKnownPtsUs: Long,
        limitUs: Long
    ): Long? {
        val jumpStepsUs = longArrayOf(250_000L, 750_000L, 1_500_000L, 3_000_000L, 6_000_000L)
        val modes = intArrayOf(
            MediaExtractor.SEEK_TO_NEXT_SYNC,
            MediaExtractor.SEEK_TO_CLOSEST_SYNC,
            MediaExtractor.SEEK_TO_PREVIOUS_SYNC
        )
        for (stepUs in jumpStepsUs) {
            val targetUs = lastKnownPtsUs + stepUs
            if (targetUs >= limitUs) break
            for (mode in modes) {
                extractor.seekTo(targetUs, mode)
                var guard = 0
                var nextPts = extractor.sampleTime
                while (nextPts >= 0L && nextPts <= lastKnownPtsUs && guard < 256) {
                    if (!extractor.advance()) {
                        nextPts = -1L
                        break
                    }
                    nextPts = extractor.sampleTime
                    guard++
                }
                if (nextPts > lastKnownPtsUs && extractor.sampleFlags >= 0) {
                    return nextPts
                }
            }
        }
        return null
    }

    internal class StreamingMonoResampler(private val targetSampleRate: Int = TARGET_SAMPLE_RATE) {
        private var lastSrcRate = -1
        private var sourceFrameIdx = 0L
        private var prevSample = 0f
        private var nextTargetSrcPos = 0.0

        fun maxOutputSamples(frameCount: Int, srcSampleRate: Int): Int {
            if (frameCount <= 0 || srcSampleRate <= 0) return 0
            if (srcSampleRate == targetSampleRate) return frameCount
            val ratio = targetSampleRate.toDouble() / srcSampleRate.toDouble()
            return kotlin.math.ceil(frameCount * ratio).toInt() + 4
        }

        fun process(
            input: FloatArray,
            frameCount: Int,
            srcSampleRate: Int,
            out: FloatArray
        ): Int {
            if (frameCount <= 0 || srcSampleRate <= 0) return 0
            if (srcSampleRate == targetSampleRate) {
                val count = min(frameCount, out.size)
                System.arraycopy(input, 0, out, 0, count)
                lastSrcRate = srcSampleRate
                sourceFrameIdx += count
                prevSample = input[count - 1]
                nextTargetSrcPos = sourceFrameIdx.toDouble()
                return count
            }

            val ratio = srcSampleRate.toDouble() / targetSampleRate.toDouble()
            if (lastSrcRate != srcSampleRate) {
                lastSrcRate = srcSampleRate
                if (sourceFrameIdx > 0L) {
                    nextTargetSrcPos = sourceFrameIdx.toDouble()
                }
            }

            var outIdx = 0
            for (f in 0 until frameCount) {
                val s = input[f]
                if (sourceFrameIdx == 0L) {
                    if (outIdx < out.size) out[outIdx++] = s
                    nextTargetSrcPos = ratio
                } else {
                    val prevIdxD = (sourceFrameIdx - 1L).toDouble()
                    val currIdxD = sourceFrameIdx.toDouble()
                    while (nextTargetSrcPos <= currIdxD && outIdx < out.size) {
                        val frac = (nextTargetSrcPos - prevIdxD).toFloat().coerceIn(0f, 1f)
                        out[outIdx++] = prevSample + (s - prevSample) * frac
                        nextTargetSrcPos += ratio
                    }
                }
                prevSample = s
                sourceFrameIdx++
            }
            return outIdx
        }
    }

    /**
     * Decodes [startMs, startMs + durationMs] to 48 kHz interleaved stereo 16-bit PCM
     * with timestamps starting strictly at 0 for deterministic AAC-LC encoding.
     */
    suspend fun decodeSegmentTo48kStereoPcm(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        audioHash: String = ""
    ): ShortArray {
        val targetFrames = ((durationMs * TARGET_SAMPLE_RATE) / 1000L).toInt().coerceAtLeast(0)
        if (targetFrames <= 0) return ShortArray(0)
        val out = ShortArray(targetFrames * 2)
        var cursor = 0
        streamSegmentTo48kStereoPcm(context, uri, startMs, durationMs, audioHash) { chunk, shortCount ->
            val copyCount = min(shortCount, out.size - cursor)
            if (copyCount > 0) {
                System.arraycopy(chunk, 0, out, cursor, copyCount)
                cursor += copyCount
            }
        }
        return if (cursor == 0) ShortArray(0) else if (cursor == out.size) out else out.copyOf(cursor)
    }

    /**
     * Streams [startMs, startMs + durationMs] as 48 kHz interleaved stereo 16-bit PCM
     * chunks (32 KB max per chunk) without buffering huge arrays on the heap.
     * Recovers across mid-stream packet glitches, PTS resets, and unseekable MP3/ADTS chunks.
     * Returns total emitted 48 kHz stereo frames.
     */
    suspend fun streamSegmentTo48kStereoPcm(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        audioHash: String = "",
        onChunk: suspend (ShortArray, Int) -> Unit
    ): Long {
        if (durationMs <= 0L) return 0L
        val maxTargetFrames = ((durationMs * TARGET_SAMPLE_RATE) / 1000L).coerceAtLeast(0L)
        if (maxTargetFrames <= 0L) return 0L

        val effectiveUri = Uri.parse(AudioRecoveryEngine.resolvePlayableAudioUri(context, uri.toString(), audioHash))
        var cleanupExtractor: MediaExtractor? = null
        var cleanupCodec: MediaCodec? = null
        var tempSourceFile: File? = null
        var activePfd: ParcelFileDescriptor? = null

        try {
            var extractor = MediaExtractor().also { cleanupExtractor = it }
            tempSourceFile = setExtractorDataSourceSafely(context, extractor, effectiveUri, audioHash)

            var trackIdx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    trackIdx = i; fmt = f; break
                }
            }
            if (trackIdx < 0 || fmt == null) return 0L
            extractor.selectTrack(trackIdx)
            val streamOriginPtsUs = extractor.sampleTime.takeIf { it >= 0L } ?: 0L
            val trackDurationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                fmt.getLong(MediaFormat.KEY_DURATION)
            } else 0L
            val effectiveLimitUs = max(trackDurationUs, (startMs + durationMs) * 1000L)

            if (startMs > 0L) {
                extractor.seekTo(maxOf(0L, streamOriginPtsUs + (startMs - 500L) * 1000L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            var mime = fmt.getString(MediaFormat.KEY_MIME) ?: return 0L
            var codec = MediaCodec.createDecoderByType(mime).also { cleanupCodec = it }
            codec.configure(fmt, null, null, 0)
            codec.start()

            var sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
            } else TARGET_SAMPLE_RATE
            var channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 2
            var pcmEncoding = readPcmEncoding(fmt)

            runCatching { codec.outputFormat }.getOrNull()?.let { initialOutFmt ->
                if (initialOutFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sampleRate = initialOutFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                }
                if (initialOutFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    channels = initialOutFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                }
                pcmEncoding = readPcmEncoding(initialOutFmt, defaultEncoding = pcmEncoding)
            }

            val startUs = startMs * 1000L
            val endUs = (startMs + durationMs) * 1000L

            val chunkFramesCap = 8192
            val chunkShorts = ShortArray(chunkFramesCap * 2)
            var chunkFrameCount = 0

            var scratchFloats = FloatArray(8192)
            var scratchBytes = ByteArray(16384)

            var sourceFrameIdx = 0L
            var prevL = 0f
            var prevR = 0f
            var nextTargetSrcPos = 0.0
            var emittedFrames = 0L
            var lastSrcRate = sampleRate
            var lastInputPtsUs = startUs
            var ptsBaseOffsetUs = 0L
            var glitchRecoveryAttempts = 0

            suspend fun emitStereoSample(l: Float, r: Float) {
                if (emittedFrames >= maxTargetFrames) return
                val pos = chunkFrameCount * 2
                chunkShorts[pos] = (l.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                chunkShorts[pos + 1] = (r.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                chunkFrameCount++
                emittedFrames++
                if (chunkFrameCount >= chunkFramesCap) {
                    onChunk(chunkShorts, chunkFrameCount * 2)
                    chunkFrameCount = 0
                }
            }

            suspend fun emitSilenceGapUs(gapUs: Long) {
                var remain = ((gapUs.coerceAtLeast(0L) * TARGET_SAMPLE_RATE) / 1_000_000L)
                while (remain > 0L && emittedFrames < maxTargetFrames) {
                    emitStereoSample(0f, 0f)
                    remain--
                }
            }

            suspend fun attemptRecoveryAndSwap(): Boolean {
                if (glitchRecoveryAttempts >= 12 || emittedFrames >= maxTargetFrames) return false
                val endGoalUs = min(effectiveLimitUs, endUs)
                if (lastInputPtsUs >= endGoalUs - 1_500_000L) return false
                glitchRecoveryAttempts++

                if (ptsBaseOffsetUs == 0L) {
                    val absoluteLastPts = streamOriginPtsUs + lastInputPtsUs
                    val recoveredAbsPts = recoverSameExtractorPastGlitch(
                        extractor = extractor,
                        lastKnownPtsUs = absoluteLastPts,
                        limitUs = streamOriginPtsUs + endGoalUs
                    )
                    if (recoveredAbsPts != null) {
                        val relPts = max(lastInputPtsUs, recoveredAbsPts - streamOriginPtsUs)
                        val gapUs = (relPts - lastInputPtsUs).coerceAtLeast(0L)
                        if (emittedFrames > 0L || relPts >= startUs) {
                            emitSilenceGapUs(gapUs)
                        }
                        lastInputPtsUs = relPts
                        runCatching { codec.flush() }
                        return true
                    }
                }

                val recovered = AudioRecoveryEngine.recoverFreshExtractorAndCodec(
                    context = context,
                    uri = effectiveUri,
                    audioHash = audioHash,
                    lastKnownPtsUs = lastInputPtsUs,
                    expectedLimitUs = endGoalUs,
                    preferredTrackIndex = trackIdx,
                    setDataSourceFn = { ext -> setExtractorDataSourceSafely(context, ext, effectiveUri, audioHash) },
                    mimeHint = mime
                ) ?: return false

                runCatching { codec.stop() }
                runCatching { codec.release() }
                runCatching { extractor.release() }
                runCatching { activePfd?.close() }
                runCatching { tempSourceFile?.delete() }

                extractor = recovered.extractor
                cleanupExtractor = extractor
                codec = recovered.codec
                cleanupCodec = codec
                activePfd = recovered.pfdToClose
                tempSourceFile = recovered.tempFileToDelete
                ptsBaseOffsetUs = recovered.ptsBaseOffsetUs
                mime = recovered.trackFormat.getString(MediaFormat.KEY_MIME) ?: mime

                if (recovered.trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sampleRate = recovered.trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                }
                if (recovered.trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    channels = recovered.trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                }
                pcmEncoding = readPcmEncoding(recovered.trackFormat, defaultEncoding = pcmEncoding)
                runCatching { recovered.codec.outputFormat }.getOrNull()?.let { of ->
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    pcmEncoding = readPcmEncoding(of, defaultEncoding = pcmEncoding)
                }

                if (recovered.estimatedGapUs > 0L) {
                    if (emittedFrames > 0L || lastInputPtsUs + recovered.estimatedGapUs >= startUs) {
                        emitSilenceGapUs(recovered.estimatedGapUs)
                    }
                    lastInputPtsUs += recovered.estimatedGapUs
                }
                return true
            }

            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var eosIdleTries = 0
            while (!outDone && emittedFrames < maxTargetFrames) {
                coroutineContext.ensureActive()
                val activeCodec = codec
                val activeExtractor = extractor

                if (!inDone) {
                    val idx = runCatching { activeCodec.dequeueInputBuffer(10_000) }.getOrElse { -1 }
                    if (idx >= 0) {
                        val buf = runCatching { activeCodec.getInputBuffer(idx) }.getOrNull()
                        if (buf != null) {
                            buf.clear()
                            var sz = activeExtractor.readSampleData(buf, 0)
                            var zeroSkipCount = 0
                            while (sz == 0 && zeroSkipCount < 256) {
                                zeroSkipCount++
                                if (!activeExtractor.advance()) {
                                    sz = -1
                                    break
                                }
                                buf.clear()
                                sz = activeExtractor.readSampleData(buf, 0)
                            }
                            val rawPts = activeExtractor.sampleTime
                            val anchoredPts = if (rawPts >= 0L) {
                                if (ptsBaseOffsetUs > 0L) ptsBaseOffsetUs + rawPts
                                else max(0L, rawPts - streamOriginPtsUs)
                            } else -1L

                            if (sz <= 0) {
                                if (attemptRecoveryAndSwap()) {
                                    continue
                                }
                                runCatching {
                                    activeCodec.queueInputBuffer(idx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                }
                                inDone = true
                            } else if (shouldTerminateInputByPts(
                                    anchoredPtsUs = anchoredPts,
                                    targetDurationUs = durationMs * 1000L,
                                    startMs = startMs,
                                    emittedFrames = emittedFrames,
                                    maxTargetFrames = maxTargetFrames
                                )
                            ) {
                                runCatching {
                                    activeCodec.queueInputBuffer(idx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                }
                                inDone = true
                            } else {
                                val safePts = if (anchoredPts >= 0L) anchoredPts else lastInputPtsUs
                                lastInputPtsUs = max(lastInputPtsUs, safePts)
                                try {
                                    activeCodec.queueInputBuffer(idx, 0, sz, safePts, 0)
                                    activeExtractor.advance()
                                } catch (codecErr: Throwable) {
                                    Log.w(TAG, "Segment codec input error at ${safePts / 1000}ms: ${codecErr.message}")
                                    activeExtractor.advance()
                                    if (!attemptRecoveryAndSwap()) {
                                        runCatching {
                                            activeCodec.queueInputBuffer(idx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                        }
                                        inDone = true
                                    }
                                    continue
                                }
                            }
                        }
                    }
                }

                val currentCodec = codec
                val outIdx = try {
                    currentCodec.dequeueOutputBuffer(info, 10_000)
                } catch (codecErr: Throwable) {
                    Log.w(TAG, "Segment codec output error at ${lastInputPtsUs / 1000}ms: ${codecErr.message}")
                    if (attemptRecoveryAndSwap()) {
                        inDone = false
                        continue
                    }
                    break
                }
                if (outIdx >= 0) {
                    eosIdleTries = 0
                    val isEosFlag = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val outBuf = currentCodec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        val ch = maxOf(1, channels)
                        val estSamples = estimateSampleCount(info.size, pcmEncoding)
                        val estFrames = estSamples / ch
                        val bufferDurationUs = ((estFrames.toDouble() / sampleRate.toDouble()) * 1_000_000.0).toLong()
                        if (shouldAcceptAudioBuffer(info.presentationTimeUs, bufferDurationUs, startUs)) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            if (estSamples > scratchFloats.size) {
                                scratchFloats = FloatArray(estSamples)
                            }
                            if (info.size > scratchBytes.size) {
                                scratchBytes = ByteArray(info.size)
                            }
                            val sampleCount = decodePcmBufferToNormalizedFloats(
                                outBuf = outBuf,
                                pcmEncoding = pcmEncoding,
                                outFloats = scratchFloats,
                                scratchBytes = scratchBytes
                            )
                            val fc = sampleCount / ch
                            val frameDurationUs = 1_000_000.0 / sampleRate.toDouble()
                            val ratio = sampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
                            if (lastSrcRate != sampleRate) {
                                lastSrcRate = sampleRate
                                if (sourceFrameIdx > 0L) nextTargetSrcPos = sourceFrameIdx.toDouble()
                            }
                            for (f in 0 until fc) {
                                if (emittedFrames >= maxTargetFrames) break
                                val samplePtsUs = info.presentationTimeUs + (f * frameDurationUs).toLong()
                                val inSegment = if (startUs <= 0L) true else (samplePtsUs in startUs..endUs)
                                if (inSegment) {
                                    val base = f * ch
                                    val lVal = scratchFloats[base]
                                    val rVal = if (ch > 1) scratchFloats[base + 1] else lVal
                                    if (sampleRate == TARGET_SAMPLE_RATE) {
                                        emitStereoSample(lVal, rVal)
                                        prevL = lVal
                                        prevR = rVal
                                        sourceFrameIdx++
                                        nextTargetSrcPos = sourceFrameIdx.toDouble()
                                    } else {
                                        if (sourceFrameIdx == 0L) {
                                            emitStereoSample(lVal, rVal)
                                            nextTargetSrcPos = ratio
                                        } else {
                                            val prevIdxD = (sourceFrameIdx - 1L).toDouble()
                                            val currIdxD = sourceFrameIdx.toDouble()
                                            while (nextTargetSrcPos <= currIdxD && emittedFrames < maxTargetFrames) {
                                                val frac = (nextTargetSrcPos - prevIdxD).toFloat().coerceIn(0f, 1f)
                                                val outL = prevL + (lVal - prevL) * frac
                                                val outR = prevR + (rVal - prevR) * frac
                                                emitStereoSample(outL, outR)
                                                nextTargetSrcPos += ratio
                                            }
                                        }
                                        prevL = lVal
                                        prevR = rVal
                                        sourceFrameIdx++
                                    }
                                }
                            }
                        }
                    }
                    currentCodec.releaseOutputBuffer(outIdx, false)
                    if (isEosFlag) {
                        if (!inDone && attemptRecoveryAndSwap()) {
                            continue
                        }
                        outDone = true
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    eosIdleTries = 0
                    val of = currentCodec.outputFormat
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    pcmEncoding = readPcmEncoding(of, defaultEncoding = pcmEncoding)
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inDone) {
                    eosIdleTries++
                    if (eosIdleTries > 1500) break
                }
            }

            if (chunkFrameCount > 0) {
                onChunk(chunkShorts, chunkFrameCount * 2)
            }
            return emittedFrames
        } finally {
            runCatching { cleanupCodec?.stop() }
            runCatching { cleanupCodec?.release() }
            runCatching { cleanupExtractor?.release() }
            runCatching { activePfd?.close() }
            runCatching { tempSourceFile?.delete() }
        }
    }

    /**
     * Transcodes a full recovered 48 kHz stereo PCM stream into a clean AAC-LC `.m4a`
     * file (`filesDir/audio/<hash>_repaired.m4a`) when the original file required mid-stream
     * recovery so MediaPlayer preview and MP4 export both run glitch-free from 0:00 to end.
     */
    private suspend fun materializeRepairedM4a(
        context: Context,
        sourceUri: Uri,
        audioHash: String,
        targetDurationMs: Long
    ) {
        if (audioHash.isBlank() || targetDurationMs <= 0L) return
        val destFile = AudioRecoveryEngine.repairedAudioFile(context, audioHash)
        if (destFile.exists() && destFile.length() > 0L) return
        val tmpOut = File(destFile.parentFile, "${destFile.name}.tmp")

        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var audioTrackIdx = -1
        var totalQueuedFrames = 0L
        var lastPtsUs = -1L

        try {
            val encFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, TARGET_SAMPLE_RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(tmpOut.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()
            var capturedCsd0: ByteArray? = null

            fun drain(endOfStream: Boolean) {
                var idle = 0
                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000L else 0L)
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!endOfStream) break
                        idle++
                        if (idle > 300) break
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        idle = 0
                        if (!muxerStarted) {
                            val fmt = encoder.outputFormat
                            if (!fmt.containsKey("csd-0") && capturedCsd0 != null) {
                                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(capturedCsd0!!))
                            }
                            audioTrackIdx = muxer.addTrack(fmt)
                            muxer.start()
                            muxerStarted = true
                        }
                    } else if (outIdx >= 0) {
                        idle = 0
                        val outBuf = encoder.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                if (capturedCsd0 == null) {
                                    outBuf.position(info.offset)
                                    outBuf.limit(info.offset + info.size)
                                    capturedCsd0 = ByteArray(info.size).also { outBuf.get(it) }
                                }
                            } else if (muxerStarted && audioTrackIdx >= 0) {
                                val pts = info.presentationTimeUs.coerceAtLeast(0L)
                                val monoPts = if (lastPtsUs >= 0L && pts <= lastPtsUs) lastPtsUs + 1L else pts
                                lastPtsUs = monoPts
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val cleanFlags = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                                val bi = MediaCodec.BufferInfo().apply { set(0, info.size, monoPts, cleanFlags) }
                                muxer.writeSampleData(audioTrackIdx, outBuf, bi)
                            }
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }

            streamSegmentTo48kStereoPcm(
                context = context,
                uri = sourceUri,
                startMs = 0L,
                durationMs = targetDurationMs,
                audioHash = audioHash
            ) { chunkShorts, shortCount ->
                var cursor = 0
                while (cursor < shortCount) {
                    coroutineContext.ensureActive()
                    val inIdx = encoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = encoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val remainingPairs = (shortCount - cursor) / 2
                            val bufPairs = inBuf.remaining() / 4
                            val maxPairs = min(bufPairs, remainingPairs)
                            if (maxPairs > 0) {
                                val maxShorts = maxPairs * 2
                                val ptsUs = (totalQueuedFrames * 1_000_000L) / TARGET_SAMPLE_RATE
                                inBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(chunkShorts, cursor, maxShorts)
                                cursor += maxShorts
                                totalQueuedFrames += maxPairs.toLong()
                                encoder.queueInputBuffer(inIdx, 0, maxShorts * 2, ptsUs, 0)
                            } else {
                                encoder.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                                break
                            }
                        }
                    }
                    drain(endOfStream = false)
                }
            }

            var eosSent = false
            var tries = 0
            while (!eosSent && tries < 300) {
                val inIdx = encoder.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val endPtsUs = (totalQueuedFrames * 1_000_000L) / TARGET_SAMPLE_RATE
                    encoder.queueInputBuffer(inIdx, 0, 0, endPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosSent = true
                } else {
                    tries++
                    drain(endOfStream = false)
                }
            }
            drain(endOfStream = true)

            if (muxerStarted && totalQueuedFrames > 0L) {
                muxer.stop()
                muxerStarted = false
                if (destFile.exists()) destFile.delete()
                if (!tmpOut.renameTo(destFile)) {
                    tmpOut.copyTo(destFile, overwrite = true)
                    tmpOut.delete()
                }
                Log.i(TAG, "Materialized repaired M4A (${totalQueuedFrames / TARGET_SAMPLE_RATE}s) at ${destFile.name}")
            } else {
                runCatching { tmpOut.delete() }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Repaired M4A materialization skipped: ${t.message}")
            runCatching { tmpOut.delete() }
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }

    internal fun readPcmEncoding(
        format: MediaFormat,
        defaultEncoding: Int = AudioFormat.ENCODING_PCM_16BIT
    ): Int = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
        format.getInteger(MediaFormat.KEY_PCM_ENCODING)
    } else {
        defaultEncoding
    }

    internal fun estimateSampleCount(byteCount: Int, pcmEncoding: Int): Int {
        val bytesPerSample = when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            ENCODING_PCM_24BIT_PACKED_COMPAT -> 3
            AudioFormat.ENCODING_PCM_FLOAT, ENCODING_PCM_32BIT_COMPAT -> 4
            else -> 2
        }
        return (byteCount / bytesPerSample).coerceAtLeast(0)
    }

    internal fun decodePcmBufferToNormalizedFloats(
        outBuf: ByteBuffer,
        pcmEncoding: Int,
        outFloats: FloatArray,
        scratchBytes: ByteArray = ByteArray(outBuf.remaining().coerceAtLeast(1))
    ): Int {
        val remaining = outBuf.remaining()
        if (remaining <= 0) return 0
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val fb = outBuf.order(ByteOrder.nativeOrder()).asFloatBuffer()
                val count = min(fb.remaining(), outFloats.size)
                fb.get(outFloats, 0, count)
                for (i in 0 until count) {
                    val v = outFloats[i]
                    outFloats[i] = if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
                }
                count
            }
            ENCODING_PCM_32BIT_COMPAT -> {
                val ib = outBuf.order(ByteOrder.nativeOrder()).asIntBuffer()
                val count = min(ib.remaining(), outFloats.size)
                for (i in 0 until count) {
                    outFloats[i] = (ib.get() / 2147483648f).coerceIn(-1f, 1f)
                }
                count
            }
            ENCODING_PCM_24BIT_PACKED_COMPAT -> {
                val byteLen = min(remaining, scratchBytes.size)
                outBuf.get(scratchBytes, 0, byteLen)
                val count = min(byteLen / 3, outFloats.size)
                for (i in 0 until count) {
                    val off = i * 3
                    val b0 = scratchBytes[off].toInt() and 0xFF
                    val b1 = scratchBytes[off + 1].toInt() and 0xFF
                    val b2 = scratchBytes[off + 2].toInt()
                    val int24 = b0 or (b1 shl 8) or (b2 shl 16)
                    outFloats[i] = (int24 / 8388608f).coerceIn(-1f, 1f)
                }
                count
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val byteLen = min(remaining, scratchBytes.size)
                outBuf.get(scratchBytes, 0, byteLen)
                val count = min(byteLen, outFloats.size)
                for (i in 0 until count) {
                    val unsigned = scratchBytes[i].toInt() and 0xFF
                    outFloats[i] = ((unsigned - 128) / 128f).coerceIn(-1f, 1f)
                }
                count
            }
            else -> {
                val sb = outBuf.order(ByteOrder.nativeOrder()).asShortBuffer()
                val count = min(sb.remaining(), outFloats.size)
                for (i in 0 until count) {
                    outFloats[i] = (sb.get() / 32768f).coerceIn(-1f, 1f)
                }
                count
            }
        }
    }
}

class AudioImportException(
    val error: AudioImportError,
    cause: Throwable? = null
) : Exception(error.toString(), cause)
