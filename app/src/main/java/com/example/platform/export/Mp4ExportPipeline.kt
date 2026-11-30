package com.example.platform.export

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.core.engine.DeterministicSimulator
import com.example.core.engine.FlashLimiter
import com.example.core.engine.RenderFrameInput
import com.example.core.model.CanvasLoopMode
import com.example.core.model.ExportSettings
import com.example.core.model.FeatureTimelineV2
import com.example.core.model.FormatPreset
import com.example.core.model.PlanQuotaConfig
import com.example.core.model.ProjectState
import com.example.core.model.ResolutionTier
import com.example.core.model.SceneCatalog
import com.example.data.local.ExportCheckpointEntity
import com.example.data.repository.StudioRepository
import com.example.platform.audio.AudioDecoderAnalyzer
import com.example.platform.render.AiUpscalerHook
import com.example.platform.render.EglErrorHelper
import com.example.platform.render.EglRecordableConfigSpec
import com.example.platform.render.MediaCodecSurfaceValidator
import com.example.platform.render.OpenGlShaderUpscalerHook
import com.example.platform.render.RenderFrameEngine
import com.example.platform.render.SharedEglContextBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min

sealed interface ExportProgressEvent {
    data object WarmingUp : ExportProgressEvent
    data class Encoding(
        val frameIndex: Int,
        val totalFrames: Int,
        val etaSeconds: Int
    ) : ExportProgressEvent
}

data class ExportResult(
    val outputFile: File,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationSeconds: Float,
    val sizeBytes: Long,
    val measuredMaxFlashesPerSec: Int
)

class Mp4ExportException(
    val errorCode: String,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

object Mp4ExportPipeline {

    private const val TAG_EGL = "SonicForgeEGL"
    private val EMPTY_SAMPLE = ByteArray(0) to MediaCodec.BufferInfo()

    private fun safeGetEglError(): Int =
        runCatching { EGL14.eglGetError() }.getOrDefault(EGL14.EGL_NOT_INITIALIZED)

    suspend fun exportMp4(
        context: Context,
        project: ProjectState,
        timeline: FeatureTimelineV2,
        preset: FormatPreset,
        plan: PlanQuotaConfig,
        repository: StudioRepository,
        exportSettings: ExportSettings = ExportSettings.defaultForPreset(preset),
        aiUpscalerHook: AiUpscalerHook = OpenGlShaderUpscalerHook(),
        resumeCheckpoint: Pair<ExportCheckpointEntity, com.example.core.engine.SimulationCheckpoint>? = null,
        onProgress: (ExportProgressEvent) -> Unit
    ): Result<ExportResult> {
        val rawDims = exportSettings.resolutionTier.computeDimensions(preset.aspectRatio)
        val width = ResolutionTier.ensureEven(rawDims.first)
        val height = ResolutionTier.ensureEven(rawDims.second)
        val fps = exportSettings.fps.coerceIn(24, 144)
        val videoBitrateBps = exportSettings.videoBitrateMbps.coerceIn(5, 100) * 1_000_000
        val audioBitrateBps = exportSettings.audioBitrateKbps.coerceIn(128, 320) * 1_000
        val showWatermark = false

        val segmentStartMs: Long
        val segmentDurationMs: Long
        if (preset == FormatPreset.CANVAS) {
            segmentStartMs = project.canvasSegment.startMs.coerceIn(0L, max(0L, project.durationMs - 3000L))
            segmentDurationMs = project.canvasSegment.durationMs.coerceIn(3000L, 8000L)
        } else {
            segmentStartMs = project.trimStartMs.coerceIn(0L, max(0L, project.durationMs - 1000L))
            val endMs = project.trimEndMs.coerceIn(segmentStartMs + 1000L, max(segmentStartMs + 1000L, project.durationMs))
            segmentDurationMs = endMs - segmentStartMs
        }

        val durationSeconds = segmentDurationMs / 1000f
        val totalFrames = max(1, (durationSeconds * fps).toInt())
        val frameDt = 1.0f / fps.toFloat()

        val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
        val tempFile = File(exportDir, "${project.id}_${preset.name.lowercase()}_part.mp4")
        val finalFile = File(exportDir, "${project.id}_${preset.name.lowercase()}.mp4")

        val includeAudio = if (preset == FormatPreset.CANVAS) {
            project.canvasSegment.includeAudio
        } else {
            true
        } && project.audioUri.isNotBlank()

        // Step 1: Stream-decode and encode AAC-LC audio on Dispatchers.Default (32 KB PCM peak RAM)
        val encodedAudioTrack: EncodedAudioTrack? = try {
            withContext(Dispatchers.Default) {
                onProgress(ExportProgressEvent.WarmingUp)
                if (includeAudio) {
                    prepareEncodedAudioTrack(
                        context = context,
                        audioUriString = project.audioUri,
                        audioHash = project.audioHash,
                        startMs = segmentStartMs,
                        durationMs = segmentDurationMs,
                        audioBitrateBps = audioBitrateBps
                    )
                } else {
                    null
                }
            }
        } catch (e: Mp4ExportException) {
            return Result.failure(e)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e(TAG_EGL, "EXPORT_AUDIO_FAILED: ${t.message}", t)
            return Result.failure(Mp4ExportException("EXPORT_AUDIO_FAILED", t.localizedMessage ?: "Audio preparation failed", t))
        }
        val hasAudioTrack = encodedAudioTrack != null && encodedAudioTrack.samples.isNotEmpty()

        // Step 2: Pin all EGL + OpenGL ES 3.0 + MediaCodec operations to a single dedicated thread
        // so coroutine yield() never migrates worker threads across active EGL context bindings.
        val glExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "SonicForge-ExportGL").apply {
                priority = (Thread.NORM_PRIORITY + 1).coerceAtMost(Thread.MAX_PRIORITY)
            }
        }
        val glDispatcher = glExecutor.asCoroutineDispatcher()

        return try {
            withContext(glDispatcher) {
                var videoEncoder: MediaCodec? = null
                var muxer: MediaMuxer? = null
                var muxerStarted = false
                var muxerStopped = false
                var audioTrackIndex = -1
                var writtenVideoSamples = 0
                var writtenAudioSamples = 0
                var inputSurface: Surface? = null
                var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
                var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
                var ownsEglContext = false
                var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
                val renderEngine = RenderFrameEngine()

                try {
                    val maxParticles = maxOf(
                        SceneCatalog.find(project.activeSceneId).maxParticles,
                        project.keyframes.maxOfOrNull { SceneCatalog.find(it.sceneId).maxParticles } ?: 0
                    )
                    val simulator = DeterministicSimulator(project.seed, maxParticles = maxParticles)

                    // Validate checkpoint usability:
                    // Android MediaMuxer cannot append to an un-stopped/crashed MP4 file (missing moov atom).
                    // If no valid playable prior video chunk exists on disk, OR if dimensions/fps/preset changed,
                    // always perform full deterministic warm-up from t=0 and render all frames from frameIdx=0
                    // (PTS = 0) so the video track never starts late or plays black!
                    val validPriorChunkFile = resolvePlayablePriorChunk(resumeCheckpoint, preset, width, height, fps, totalFrames)
                    val stagedPriorChunkFile: File? = if (validPriorChunkFile != null) {
                        val staging = File(exportDir, "${project.id}_${preset.name.lowercase()}_prior_stage.mp4")
                        runCatching {
                            validPriorChunkFile.copyTo(staging, overwrite = true)
                            staging
                        }.onFailure {
                            runCatching { staging.delete() }
                        }.getOrNull()
                    } else {
                        null
                    }
                    if (tempFile.exists() && stagedPriorChunkFile == null) {
                        runCatching { tempFile.delete() }
                    }

                    val priorChunkStats: PriorChunkCopyResult?
                    val startFrameIdx: Int
                    var simAccumulatorSec = 0f

                    // Configure & start H.264 VideoEncoder BEFORE EGL setup (required for createInputSurface)
                    val (configuredEncoder, configuredSurface) = configureVideoEncoderWithFallback(
                        width = width,
                        height = height,
                        fps = fps,
                        videoBitrateBps = videoBitrateBps
                    )
                    videoEncoder = configuredEncoder
                    inputSurface = configuredSurface

                    // Strict MediaCodec Surface validation before eglCreateWindowSurface
                    if (!MediaCodecSurfaceValidator.isSurfaceUsable(inputSurface)) {
                        Log.e(TAG_EGL, "MediaCodec inputSurface invalid or null before eglCreateWindowSurface (surface=$inputSurface)")
                        throw Mp4ExportException(
                            "EXPORT_EGL_FAILED",
                            "MediaCodec input Surface is null or invalid before eglCreateWindowSurface"
                        )
                    }

                    // Acquire shared EGL display without terminating EGL_DEFAULT_DISPLAY in cleanup
                    eglDisplay = try {
                        EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                    } catch (t: Throwable) {
                        val err = safeGetEglError()
                        val msg = EglErrorHelper.formatEglFailure("eglGetDisplay", err, t.message.orEmpty())
                        Log.e(TAG_EGL, msg, t)
                        throw Mp4ExportException("EXPORT_EGL_FAILED", msg, t)
                    }
                    if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                        val err = safeGetEglError()
                        val msg = EglErrorHelper.formatEglFailure("eglGetDisplay", err, "EGL_NO_DISPLAY returned")
                        Log.e(TAG_EGL, msg)
                        throw Mp4ExportException("EXPORT_EGL_FAILED", msg)
                    }

                    val version = IntArray(2)
                    val eglInitOk = try {
                        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)
                    } catch (t: Throwable) {
                        val err = safeGetEglError()
                        val msg = EglErrorHelper.formatEglFailure("eglInitialize", err, t.message.orEmpty())
                        Log.e(TAG_EGL, msg, t)
                        throw Mp4ExportException("EXPORT_EGL_FAILED", msg, t)
                    }
                    if (!eglInitOk) {
                        val err = safeGetEglError()
                        val msg = EglErrorHelper.formatEglFailure("eglInitialize", err)
                        Log.e(TAG_EGL, msg)
                        throw Mp4ExportException("EXPORT_EGL_FAILED", msg)
                    }

                    val configSelection = EglRecordableConfigSpec.chooseRecordableConfig(eglDisplay)
                        ?: run {
                            val err = safeGetEglError()
                            val msg = EglErrorHelper.formatEglFailure(
                                "eglChooseConfig",
                                err,
                                "No matching recordable EGL config across ES3/ES2 tiers"
                            )
                            Log.e(TAG_EGL, msg)
                            throw Mp4ExportException("EXPORT_EGL_FAILED", msg)
                        }
                    val selectedConfig: EGLConfig = configSelection.config

                    // Only share context if preview context is actively alive on a live GLSurfaceView
                    // (otherwise ExportScreen disposed StudioEditorScreen's GLSurfaceView, so use standalone ES3 context)
                    val threadCurrentContext = runCatching { EGL14.eglGetCurrentContext() }
                        .getOrElse { EGL14.EGL_NO_CONTEXT }
                    val shareContext = SharedEglContextBridge.resolveShareContext(threadCurrentContext)
                    if (shareContext != EGL14.EGL_NO_CONTEXT) {
                        SharedEglContextBridge.flushBarrierOnCurrentGlThread()
                    }

                    val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
                    var createdContext = try {
                        EGL14.eglCreateContext(eglDisplay, selectedConfig, shareContext, contextAttribs, 0)
                    } catch (t: Throwable) {
                        val err = safeGetEglError()
                        Log.w(
                            TAG_EGL,
                            EglErrorHelper.formatEglFailure("eglCreateContext(shared)", err, t.message.orEmpty()),
                            t
                        )
                        EGL14.EGL_NO_CONTEXT
                    }

                    if (createdContext == EGL14.EGL_NO_CONTEXT && shareContext != EGL14.EGL_NO_CONTEXT) {
                        val shareErr = safeGetEglError()
                        Log.w(
                            TAG_EGL,
                            EglErrorHelper.formatEglFailure(
                                "eglCreateContext(shared)",
                                shareErr,
                                "Retrying standalone ES3 context without shared preview handle"
                            )
                        )
                        SharedEglContextBridge.invalidateCapturedContext()
                        createdContext = try {
                            EGL14.eglCreateContext(eglDisplay, selectedConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
                        } catch (t: Throwable) {
                            val err = safeGetEglError()
                            val msg = EglErrorHelper.formatEglFailure("eglCreateContext(fallback)", err, t.message.orEmpty())
                            Log.e(TAG_EGL, msg, t)
                            throw Mp4ExportException("EXPORT_EGL_FAILED", msg, t)
                        }
                    }

                    if (createdContext == EGL14.EGL_NO_CONTEXT) {
                        val err = safeGetEglError()
                        val msg = EglErrorHelper.formatEglFailure("eglCreateContext", err, "OpenGL ES 3.0 context creation failed")
                        Log.e(TAG_EGL, msg)
                        throw Mp4ExportException("EXPORT_EGL_FAILED", msg)
                    }
                    eglContext = createdContext
                    ownsEglContext = true
                    Log.d(
                        TAG_EGL,
                        "Export EGLContext ready (tier=${configSelection.tierName}, sharedWithPreview=${shareContext != EGL14.EGL_NO_CONTEXT})"
                    )

                    eglSurface = try {
                        EGL14.eglCreateWindowSurface(
                            eglDisplay,
                            selectedConfig,
                            inputSurface,
                            intArrayOf(EGL14.EGL_NONE),
                            0
                        )
                    } catch (t: Throwable) {
                        val err = safeGetEglError()
                        val msg = EglErrorHelper.formatEglFailure("eglCreateWindowSurface", err, t.message.orEmpty())
                        Log.e(TAG_EGL, msg, t)
                        throw Mp4ExportException("EXPORT_EGL_FAILED", msg, t)
                    }
                    if (eglSurface == EGL14.EGL_NO_SURFACE) {
                        val err = safeGetEglError()
                        val msg = EglErrorHelper.formatEglFailure("eglCreateWindowSurface", err)
                        Log.e(TAG_EGL, msg)
                        throw Mp4ExportException("EXPORT_EGL_FAILED", msg)
                    }

                    val madeCurrent = try {
                        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                    } catch (t: Throwable) {
                        val err = safeGetEglError()
                        val msg = EglErrorHelper.formatEglFailure("eglMakeCurrent", err, t.message.orEmpty())
                        Log.e(TAG_EGL, msg, t)
                        throw Mp4ExportException("EXPORT_EGL_FAILED", msg, t)
                    }
                    if (!madeCurrent) {
                        val err = safeGetEglError()
                        val msg = EglErrorHelper.formatEglFailure("eglMakeCurrent", err)
                        Log.e(TAG_EGL, msg)
                        throw Mp4ExportException("EXPORT_EGL_FAILED", msg)
                    }

                    // Verify we are strictly bound to MediaCodec's Input Surface
                    if (EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW) != eglSurface ||
                        EGL14.eglGetCurrentContext() != eglContext
                    ) {
                        throw Mp4ExportException(
                            "EXPORT_EGL_FAILED",
                            "EGL context failed verification against MediaCodec input Surface"
                        )
                    }

                    GLES30.glFinish()
                    GLES30.glViewport(0, 0, width, height)
                    renderEngine.initGl()

                    val activeMuxer = try {
                        MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    } catch (t: Throwable) {
                        throw Mp4ExportException("EXPORT_MUXER_FAILED", "Failed to create MediaMuxer output", t)
                    }
                    muxer = activeMuxer
                    var videoTrackIndex = -1
                    var expectAudioTrack = hasAudioTrack
                    var lastVideoPtsUs = -1L
                    var capturedVideoCsd0: ByteArray? = null
                    var pendingVideoFormat: MediaFormat? = null
                    var pendingAudioFormat: MediaFormat? = encodedAudioTrack?.format
                    var audioFlushCursor = 0
                    val pendingVideoSamples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
                    val pendingAudioSamples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>(
                        encodedAudioTrack?.samples?.size ?: 0
                    ).apply {
                        if (encodedAudioTrack != null) addAll(encodedAudioTrack.samples)
                    }

                    fun flushAudioSamplesUpTo(maxPtsUs: Long) {
                        if (!muxerStarted || audioTrackIndex < 0) return
                        while (audioFlushCursor < pendingAudioSamples.size) {
                            val (bytes, bi) = pendingAudioSamples[audioFlushCursor]
                            if (bi.presentationTimeUs > maxPtsUs) break
                            if (bytes.isNotEmpty() && bi.size > 0) {
                                activeMuxer.writeSampleData(audioTrackIndex, ByteBuffer.wrap(bytes), bi)
                                writtenAudioSamples++
                            }
                            pendingAudioSamples[audioFlushCursor] = EMPTY_SAMPLE
                            audioFlushCursor++
                        }
                    }

                    fun tryStartMuxerAndFlushPending() {
                        val vFmt = pendingVideoFormat ?: return
                        if (muxerStarted || pendingVideoSamples.isEmpty()) return

                        val pAudioFmt = pendingAudioFormat
                        if (expectAudioTrack && pAudioFmt != null && pendingAudioSamples.isNotEmpty()) {
                            if (audioTrackIndex < 0) {
                                audioTrackIndex = activeMuxer.addTrack(pAudioFmt)
                            }
                        } else {
                            expectAudioTrack = false
                        }
                        if (videoTrackIndex < 0) {
                            videoTrackIndex = activeMuxer.addTrack(vFmt)
                        }
                        activeMuxer.start()
                        muxerStarted = true

                        var maxVideoPtsUs = 0L
                        for ((bytes, bi) in pendingVideoSamples) {
                            activeMuxer.writeSampleData(videoTrackIndex, ByteBuffer.wrap(bytes), bi)
                            writtenVideoSamples++
                            if (bi.presentationTimeUs > maxVideoPtsUs) {
                                maxVideoPtsUs = bi.presentationTimeUs
                            }
                        }
                        pendingVideoSamples.clear()

                        if (audioTrackIndex >= 0 && audioFlushCursor < pendingAudioSamples.size) {
                            val firstAudioPtsUs = pendingAudioSamples[audioFlushCursor].second.presentationTimeUs
                            flushAudioSamplesUpTo(maxOf(maxVideoPtsUs, firstAudioPtsUs))
                        }
                    }

                    suspend fun drainVideoEncoder(
                        codec: MediaCodec,
                        info: MediaCodec.BufferInfo,
                        endOfStream: Boolean,
                        pollTimeoutUs: Long = 0L
                    ) {
                        if (endOfStream) codec.signalEndOfInputStream()
                        var eosIdleTries = 0
                        while (true) {
                            coroutineContext.ensureActive()
                            val waitUs = if (endOfStream) 10_000L else pollTimeoutUs
                            val outIdx = codec.dequeueOutputBuffer(info, waitUs)
                            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                                if (!endOfStream) break
                                eosIdleTries++
                                if (eosIdleTries > 500) break
                            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                eosIdleTries = 0
                                val fmt = codec.outputFormat
                                if (pendingVideoFormat == null && !muxerStarted) {
                                    if (!fmt.containsKey("csd-0") && capturedVideoCsd0 != null) {
                                        fmt.setByteBuffer("csd-0", ByteBuffer.wrap(capturedVideoCsd0!!))
                                    }
                                    pendingVideoFormat = fmt
                                    tryStartMuxerAndFlushPending()
                                }
                            } else if (outIdx >= 0) {
                                eosIdleTries = 0
                                val outBuf = codec.getOutputBuffer(outIdx)
                                if (outBuf != null && info.size > 0) {
                                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                        if (capturedVideoCsd0 == null) {
                                            outBuf.position(info.offset)
                                            outBuf.limit(info.offset + info.size)
                                            capturedVideoCsd0 = ByteArray(info.size).also { outBuf.get(it) }
                                        }
                                    } else {
                                        val ptsUs = info.presentationTimeUs.coerceAtLeast(0L)
                                        val monotonicPtsUs = if (lastVideoPtsUs >= 0L && ptsUs <= lastVideoPtsUs) lastVideoPtsUs + 1L else ptsUs
                                        lastVideoPtsUs = monotonicPtsUs
                                        outBuf.position(info.offset)
                                        outBuf.limit(info.offset + info.size)
                                        val copyInfo = MediaCodec.BufferInfo().apply {
                                            set(0, info.size, monotonicPtsUs, info.flags)
                                        }
                                        if (muxerStarted) {
                                            flushAudioSamplesUpTo(monotonicPtsUs)
                                            activeMuxer.writeSampleData(videoTrackIndex, outBuf, copyInfo)
                                            writtenVideoSamples++
                                        } else {
                                            val bytes = ByteArray(info.size)
                                            outBuf.get(bytes)
                                            pendingVideoSamples.add(bytes to copyInfo)
                                            tryStartMuxerAndFlushPending()
                                        }
                                    }
                                }
                                codec.releaseOutputBuffer(outIdx, false)
                                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                            }
                        }
                    }

                    // Restore checkpoint simulation or perform full warm-up from t = 0
                    if (resumeCheckpoint != null && stagedPriorChunkFile != null) {
                        var stagedPriorFormat: MediaFormat? = null
                        val stagedPriorSamples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
                        priorChunkStats = copyPlayableChunkSamples(
                            chunkFile = stagedPriorChunkFile,
                            onVideoFormat = { fmt -> stagedPriorFormat = fmt },
                            onSample = { bytes, copyInfo -> stagedPriorSamples.add(bytes to copyInfo) }
                        )
                        runCatching { stagedPriorChunkFile.delete() }
                        if (priorChunkStats.copiedFrames > 0 && stagedPriorFormat != null && stagedPriorSamples.isNotEmpty()) {
                            pendingVideoFormat = stagedPriorFormat
                            for ((bytes, copyInfo) in stagedPriorSamples) {
                                val ptsUs = copyInfo.presentationTimeUs.coerceAtLeast(0L)
                                val monotonicPtsUs = if (lastVideoPtsUs >= 0L && ptsUs <= lastVideoPtsUs) lastVideoPtsUs + 1L else ptsUs
                                lastVideoPtsUs = monotonicPtsUs
                                val normalizedInfo = MediaCodec.BufferInfo().apply {
                                    set(0, copyInfo.size, monotonicPtsUs, copyInfo.flags)
                                }
                                pendingVideoSamples.add(bytes to normalizedInfo)
                            }
                            tryStartMuxerAndFlushPending()
                            simulator.restoreCheckpoint(resumeCheckpoint.second)
                            startFrameIdx = resumeCheckpoint.first.frameIndex.coerceIn(1, totalFrames - 1)
                            simAccumulatorSec = ((startFrameIdx * frameDt) - (simulator.simTime - (segmentStartMs / 1000f)))
                                .coerceAtLeast(0f)
                            Log.d(
                                TAG_EGL,
                                "Resumed valid prior chunk: copied=${priorChunkStats.copiedFrames} startFrameIdx=$startFrameIdx/$totalFrames"
                            )
                        } else {
                            simulator.warmUpTo(segmentStartMs / 1000f, timeline, project)
                            startFrameIdx = 0
                        }
                    } else {
                        if (resumeCheckpoint != null) {
                            Log.w(
                                TAG_EGL,
                                "Checkpoint partial MP4 unfinalized/mismatched; performing full deterministic warm-up from frame 0"
                            )
                        }
                        simulator.warmUpTo(segmentStartMs / 1000f, timeline, project)
                        startFrameIdx = 0
                    }

                    // Capture Canvas start frame input for Continuous Loop 200ms crossfade
                    val loopStartSimulator = DeterministicSimulator(project.seed, maxParticles = maxParticles)
                    val isContinuousLoop = preset == FormatPreset.CANVAS &&
                        project.canvasSegment.loopMode == CanvasLoopMode.CONTINUOUS_LOOP
                    val isReboundLoop = preset == FormatPreset.CANVAS &&
                        project.canvasSegment.loopMode == CanvasLoopMode.REBOUND
                    val loopStartFrame: RenderFrameInput? = if (isContinuousLoop) {
                        loopStartSimulator.warmUpTo(segmentStartMs / 1000f, timeline, project)
                        loopStartSimulator.stepSingle(timeline, project)
                    } else null
                    val reboundForwardFrames: List<RenderFrameInput>? = if (isReboundLoop) {
                        val reboundSim = DeterministicSimulator(project.seed, maxParticles = maxParticles)
                        reboundSim.warmUpTo(segmentStartMs / 1000f, timeline, project)
                        val midFrameIdx = (totalFrames - 1) / 2
                        var rPrev = reboundSim.stepSingle(timeline, project)
                        var rNext = reboundSim.stepSingle(timeline, project)
                        var rAccum = 0f
                        ArrayList<RenderFrameInput>(midFrameIdx + 1).apply {
                            for (i in 0..midFrameIdx) {
                                while (rAccum >= DeterministicSimulator.FIXED_DT) {
                                    rPrev = rNext
                                    rNext = reboundSim.stepSingle(timeline, project)
                                    rAccum -= DeterministicSimulator.FIXED_DT
                                }
                                val rAlpha = (rAccum / DeterministicSimulator.FIXED_DT).coerceIn(0f, 1f)
                                add(reboundSim.sampleSubFrame(rPrev, rNext, rAlpha))
                                rAccum += frameDt
                            }
                        }
                    } else null

                    val videoInfo = MediaCodec.BufferInfo()
                    val lumaSamples = ArrayList<Float>(totalFrames)
                    val exportStartWallMs = System.currentTimeMillis()
                    val crossfadeFrames = (DeterministicSimulator.CROSSFADE_SECONDS * fps).toInt().coerceAtLeast(1)

                    // Encode video frames deterministically with 60Hz accumulator interpolation
                    var prevTickFrame: RenderFrameInput = simulator.stepSingle(timeline, project)
                    var nextTickFrame: RenderFrameInput = simulator.stepSingle(timeline, project)

                    for (frameIdx in startFrameIdx until totalFrames) {
                        coroutineContext.ensureActive()

                        var renderInput = if (isReboundLoop && reboundForwardFrames != null) {
                            val srcIdx = DeterministicSimulator.resolveReboundSourceIndex(frameIdx, totalFrames)
                            reboundForwardFrames[srcIdx.coerceIn(0, reboundForwardFrames.lastIndex)]
                        } else {
                            while (simAccumulatorSec >= DeterministicSimulator.FIXED_DT) {
                                prevTickFrame = nextTickFrame
                                nextTickFrame = simulator.stepSingle(timeline, project)
                                simAccumulatorSec -= DeterministicSimulator.FIXED_DT
                            }
                            val subAlpha = (simAccumulatorSec / DeterministicSimulator.FIXED_DT).coerceIn(0f, 1f)
                            simAccumulatorSec += frameDt
                            simulator.sampleSubFrame(prevTickFrame, nextTickFrame, subAlpha)
                        }

                        // Apply 200ms end-to-start crossfade for Spotify Canvas Continuous Loop
                        if (isContinuousLoop && loopStartFrame != null && frameIdx >= totalFrames - crossfadeFrames) {
                            val remain = (totalFrames - 1 - frameIdx).toFloat() / crossfadeFrames.toFloat()
                            val blendAlpha = (1f - remain).coerceIn(0f, 1f)
                            renderInput = simulator.blendFrames(renderInput, loopStartFrame, blendAlpha)
                        }

                        lumaSamples.add(renderInput.estimatedLuma)

                        // Guarantee EGL context & MediaCodec Input Surface are current and viewport matches export dims
                        if (EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW) != eglSurface) {
                            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                                val err = safeGetEglError()
                                throw Mp4ExportException("EXPORT_EGL_FAILED", EglErrorHelper.formatEglFailure("eglMakeCurrent(frame)", err))
                            }
                        }
                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
                        GLES30.glColorMask(true, true, true, true)
                        GLES30.glViewport(0, 0, width, height)
                        GLES30.glClearColor(0.02f, 0.02f, 0.04f, 1f)
                        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

                        renderEngine.renderFrame(renderInput, width, height, showWatermark, context, exportSettings)

                        // Invoke native AI SDK hook (e.g. RealCUGAN) when attached, keeping zero-copy GL fast path otherwise
                        if (exportSettings.superResolutionEnabled && aiUpscalerHook.isNativeAiBacked) {
                            applyNativeAiHookToCurrentSurface(width, height, aiUpscalerHook)
                        }

                        try {
                            GLES30.glFlush()
                            val ptsNs = ((frameIdx.toLong() * 1_000_000_000L) / fps.toLong())
                            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
                            if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                                val err = safeGetEglError()
                                val msg = EglErrorHelper.formatEglFailure("eglSwapBuffers", err, "frame=$frameIdx")
                                Log.e(TAG_EGL, msg)
                                throw Mp4ExportException("EXPORT_EGL_FAILED", msg)
                            }
                        } catch (e: Mp4ExportException) {
                            throw e
                        } catch (t: Throwable) {
                            if (t is kotlinx.coroutines.CancellationException) throw t
                            val err = safeGetEglError()
                            val msg = EglErrorHelper.formatEglFailure("eglSwapBuffers", err, "frame=$frameIdx ${t.message.orEmpty()}")
                            Log.e(TAG_EGL, msg, t)
                            throw Mp4ExportException("EXPORT_EGL_FAILED", msg, t)
                        }

                        drainVideoEncoder(
                            videoEncoder,
                            videoInfo,
                            endOfStream = false,
                            pollTimeoutUs = if (frameIdx % 4 == 0) 2_000L else 0L
                        )
                        if (frameIdx % 4 == 0) yield()

                        // Save deterministic 60-frame checkpoint
                        if (frameIdx > 0 && frameIdx % 60 == 0) {
                            repository.saveExportCheckpoint(
                                projectId = project.id,
                                preset = preset,
                                width = width,
                                height = height,
                                fps = fps,
                                frameIndex = frameIdx,
                                totalFrames = totalFrames,
                                cp = simulator.createCheckpoint(),
                                partialFilePath = tempFile.absolutePath
                            )
                        }

                        if (frameIdx % 5 == 0 || frameIdx == totalFrames - 1) {
                            val elapsedMs = max(1L, System.currentTimeMillis() - exportStartWallMs)
                            val doneFrames = max(1, frameIdx - startFrameIdx + 1)
                            val remainFrames = totalFrames - 1 - frameIdx
                            val etaSec = ((elapsedMs.toDouble() / doneFrames) * remainFrames / 1000.0).toInt()
                            onProgress(ExportProgressEvent.Encoding(frameIdx + 1, totalFrames, etaSec))
                        }
                    }

                    GLES30.glFinish()
                    drainVideoEncoder(videoEncoder, videoInfo, endOfStream = true)
                    tryStartMuxerAndFlushPending()
                    flushAudioSamplesUpTo(Long.MAX_VALUE)
                    pendingAudioSamples.clear()

                    Log.d(
                        TAG_EGL,
                        "Export encode finished: muxerStarted=$muxerStarted videoSamples=$writtenVideoSamples audioSamples=$writtenAudioSamples"
                    )

                    if (!muxerStarted || writtenVideoSamples <= 0 || (audioTrackIndex >= 0 && writtenAudioSamples <= 0)) {
                        throw Mp4ExportException(
                            "EXPORT_MUXER_FAILED",
                            "Incomplete muxed tracks (started=$muxerStarted videoSamples=$writtenVideoSamples audioSamples=$writtenAudioSamples)"
                        )
                    }

                    try {
                        activeMuxer.stop()
                        muxerStopped = true
                    } catch (t: Throwable) {
                        runCatching { activeMuxer.release() }
                        muxer = null
                        throw Mp4ExportException("EXPORT_MUXER_FAILED", "MediaMuxer failed to finalize MP4", t)
                    }
                    runCatching { activeMuxer.release() }
                    muxer = null

                    if (finalFile.exists()) finalFile.delete()
                    if (!tempFile.renameTo(finalFile)) {
                        try {
                            tempFile.copyTo(finalFile, overwrite = true)
                            tempFile.delete()
                        } catch (t: Throwable) {
                            throw Mp4ExportException("EXPORT_IO_FAILED", "Failed to finalize output MP4 file", t)
                        }
                    }
                    repository.clearExportCheckpoint(project.id)

                    val measuredFlashes = FlashLimiter.measureMaxFlashesPerSecond(lumaSamples, fps.toFloat())
                    Result.success(
                        ExportResult(
                            outputFile = finalFile,
                            width = width,
                            height = height,
                            fps = fps,
                            durationSeconds = durationSeconds,
                            sizeBytes = finalFile.length(),
                            measuredMaxFlashesPerSec = measuredFlashes
                        )
                    )
                } catch (e: Mp4ExportException) {
                    Result.failure(e)
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    Log.e(TAG_EGL, "Export pipeline failed unexpectedly: ${t.message}", t)
                    Result.failure(Mp4ExportException("EXPORT_FAILED", t.localizedMessage ?: "Export failed", t))
                } finally {
                    // Barrier flush and release all export GL & EGL resources on the pinned GL thread
                    // WITHOUT calling eglTerminate(EGL_DEFAULT_DISPLAY), preserving Preview/Compose EGL state.
                    runCatching { GLES30.glFinish() }
                    runCatching { renderEngine.releaseGl() }
                    if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                        try {
                            if (!EGL14.eglMakeCurrent(
                                    eglDisplay,
                                    EGL14.EGL_NO_SURFACE,
                                    EGL14.EGL_NO_SURFACE,
                                    EGL14.EGL_NO_CONTEXT
                                )
                            ) {
                                val err = safeGetEglError()
                                Log.w(TAG_EGL, EglErrorHelper.formatEglFailure("eglMakeCurrent(unbind)", err))
                            }
                        } catch (t: Throwable) {
                            val err = safeGetEglError()
                            Log.w(TAG_EGL, EglErrorHelper.formatEglFailure("eglMakeCurrent(unbind)", err, t.message.orEmpty()), t)
                        }

                        if (eglSurface != EGL14.EGL_NO_SURFACE) {
                            try {
                                if (!EGL14.eglDestroySurface(eglDisplay, eglSurface)) {
                                    val err = safeGetEglError()
                                    Log.w(TAG_EGL, EglErrorHelper.formatEglFailure("eglDestroySurface", err))
                                } else {
                                    Log.d(TAG_EGL, "eglDestroySurface completed cleanly")
                                }
                            } catch (t: Throwable) {
                                val err = safeGetEglError()
                                Log.w(TAG_EGL, EglErrorHelper.formatEglFailure("eglDestroySurface", err, t.message.orEmpty()), t)
                            } finally {
                                eglSurface = EGL14.EGL_NO_SURFACE
                            }
                        }

                        if (ownsEglContext && eglContext != EGL14.EGL_NO_CONTEXT) {
                            try {
                                if (!EGL14.eglDestroyContext(eglDisplay, eglContext)) {
                                    val err = safeGetEglError()
                                    Log.w(TAG_EGL, EglErrorHelper.formatEglFailure("eglDestroyContext", err))
                                } else {
                                    Log.d(TAG_EGL, "eglDestroyContext completed cleanly")
                                }
                            } catch (t: Throwable) {
                                val err = safeGetEglError()
                                Log.w(TAG_EGL, EglErrorHelper.formatEglFailure("eglDestroyContext", err, t.message.orEmpty()), t)
                            } finally {
                                eglContext = EGL14.EGL_NO_CONTEXT
                                ownsEglContext = false
                            }
                        }
                    }
                    runCatching { videoEncoder?.stop() }
                    runCatching { videoEncoder?.release() }
                    runCatching { inputSurface?.release() }
                    val activeMuxerRef = muxer
                    muxer = null
                    if (activeMuxerRef != null) {
                        if (muxerStarted && !muxerStopped) {
                            val hasAllTrackSamples = writtenVideoSamples > 0 &&
                                (audioTrackIndex < 0 || writtenAudioSamples > 0)
                            if (hasAllTrackSamples) {
                                runCatching {
                                    activeMuxerRef.stop()
                                    muxerStopped = true
                                }
                            }
                        }
                        runCatching { activeMuxerRef.release() }
                    }
                }
            }
        } catch (e: Mp4ExportException) {
            Result.failure(e)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Result.failure(Mp4ExportException("EXPORT_FAILED", t.localizedMessage ?: "Export failed", t))
        } finally {
            runCatching { glDispatcher.close() }
            runCatching { glExecutor.shutdown() }
        }
    }

    private data class EncodedAudioTrack(
        val format: MediaFormat,
        val samples: List<Pair<ByteArray, MediaCodec.BufferInfo>>
    )

    private suspend fun prepareEncodedAudioTrack(
        context: Context,
        audioUriString: String,
        audioHash: String,
        startMs: Long,
        durationMs: Long,
        audioBitrateBps: Int
    ): EncodedAudioTrack? {
        var audioEncoder: MediaCodec? = null
        var audioFormatOut: MediaFormat? = null
        var capturedCsd0: ByteArray? = null
        val encodedSamples = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
        val audioInfo = MediaCodec.BufferInfo()
        var lastAudioPtsUs = -1L
        var totalQueuedFrames = 0L

        fun drainAudio(codec: MediaCodec, endOfStream: Boolean) {
            var eosIdleTries = 0
            while (true) {
                val waitUs = if (endOfStream) 10_000L else 0L
                val outIdx = codec.dequeueOutputBuffer(audioInfo, waitUs)
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!endOfStream) break
                    eosIdleTries++
                    if (eosIdleTries > 500) break
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    eosIdleTries = 0
                    val fmt = codec.outputFormat
                    if (audioFormatOut == null) {
                        if (!fmt.containsKey("csd-0") && capturedCsd0 != null) {
                            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(capturedCsd0!!))
                        }
                        audioFormatOut = fmt
                    }
                } else if (outIdx >= 0) {
                    eosIdleTries = 0
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && audioInfo.size > 0) {
                        if ((audioInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            if (capturedCsd0 == null) {
                                outBuf.position(audioInfo.offset)
                                outBuf.limit(audioInfo.offset + audioInfo.size)
                                capturedCsd0 = ByteArray(audioInfo.size).also { outBuf.get(it) }
                            }
                        } else {
                            val ptsUs = audioInfo.presentationTimeUs.coerceAtLeast(0L)
                            val monotonicPtsUs = if (lastAudioPtsUs >= 0L && ptsUs <= lastAudioPtsUs) {
                                lastAudioPtsUs + 1L
                            } else {
                                ptsUs
                            }
                            lastAudioPtsUs = monotonicPtsUs
                            outBuf.position(audioInfo.offset)
                            outBuf.limit(audioInfo.offset + audioInfo.size)
                            val bytes = ByteArray(audioInfo.size)
                            outBuf.get(bytes)
                            val cleanFlags = audioInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                            val copyInfo = MediaCodec.BufferInfo().apply {
                                set(0, audioInfo.size, monotonicPtsUs, cleanFlags)
                            }
                            encodedSamples.add(bytes to copyInfo)
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((audioInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }

        try {
            audioEncoder = configureAudioEncoderWithFallback(audioBitrateBps)
            val encoder = audioEncoder
            val uri = Uri.parse(AudioDecoderAnalyzer.resolvePlayableAudioUri(context, audioUriString, audioHash))

            AudioDecoderAnalyzer.streamSegmentTo48kStereoPcm(
                context = context,
                uri = uri,
                startMs = startMs,
                durationMs = durationMs,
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
                                val ptsUs = (totalQueuedFrames * 1_000_000L) / 48000L
                                val sb = inBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                sb.put(chunkShorts, cursor, maxShorts)
                                cursor += maxShorts
                                totalQueuedFrames += maxPairs.toLong()
                                encoder.queueInputBuffer(inIdx, 0, maxShorts * 2, ptsUs, 0)
                            } else {
                                // Input buffer unexpectedly smaller than 4 bytes; break to avoid spin
                                encoder.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                                break
                            }
                        }
                    }
                    drainAudio(encoder, endOfStream = false)
                }
            }

            if (totalQueuedFrames <= 0L) {
                Log.w(TAG_EGL, "Decoded audio segment produced 0 frames; continuing with video track only")
                return null
            }

            var eosQueued = false
            var eosQueueTries = 0
            while (!eosQueued && eosQueueTries < 500) {
                coroutineContext.ensureActive()
                val inIdx = encoder.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val endPtsUs = (totalQueuedFrames * 1_000_000L) / 48000L
                    encoder.queueInputBuffer(inIdx, 0, 0, endPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosQueued = true
                } else {
                    eosQueueTries++
                    drainAudio(encoder, endOfStream = false)
                }
            }
            drainAudio(encoder, endOfStream = true)

            val finalFormat = audioFormatOut
            if (finalFormat == null || encodedSamples.isEmpty()) {
                Log.w(TAG_EGL, "AAC encoder produced no audio samples; continuing with video track only")
                return null
            }
            return EncodedAudioTrack(finalFormat, encodedSamples)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Mp4ExportException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG_EGL, "EXPORT_AUDIO_FAILED during audio decode/encode: ${t.message}", t)
            throw Mp4ExportException(
                "EXPORT_AUDIO_FAILED",
                "Failed to decode or encode audio track: ${t.localizedMessage ?: t.javaClass.simpleName}",
                t
            )
        } finally {
            runCatching { audioEncoder?.stop() }
            runCatching { audioEncoder?.release() }
        }
    }

    private fun configureAudioEncoderWithFallback(audioBitrateBps: Int): MediaCodec {
        val primaryFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, audioBitrateBps)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        var primaryEnc: MediaCodec? = null
        return try {
            primaryEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            primaryEnc.configure(primaryFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            primaryEnc.start()
            primaryEnc
        } catch (primaryErr: Throwable) {
            if (primaryErr is kotlinx.coroutines.CancellationException) throw primaryErr
            runCatching { primaryEnc?.stop() }
            runCatching { primaryEnc?.release() }
            Log.w(TAG_EGL, "Primary AAC encoder config (${audioBitrateBps}bps) failed: ${primaryErr.message}; retrying baseline 128kbps")
            val fallbackFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, min(audioBitrateBps, 128_000))
            }
            var fallbackEnc: MediaCodec? = null
            try {
                fallbackEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                fallbackEnc.configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                fallbackEnc.start()
                fallbackEnc
            } catch (fallbackErr: Throwable) {
                if (fallbackErr is kotlinx.coroutines.CancellationException) throw fallbackErr
                runCatching { fallbackEnc?.release() }
                throw Mp4ExportException(
                    "EXPORT_AUDIO_FAILED",
                    "AAC-LC audio encoder initialization failed",
                    fallbackErr
                )
            }
        }
    }

    private fun configureVideoEncoderWithFallback(
        width: Int,
        height: Int,
        fps: Int,
        videoBitrateBps: Int
    ): Pair<MediaCodec, Surface> {
        val primaryFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, videoBitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        }
        var primaryEnc: MediaCodec? = null
        var primarySurf: Surface? = null
        return try {
            primaryEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            primaryEnc.configure(primaryFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            primarySurf = primaryEnc.createInputSurface()
            primaryEnc.start()
            primaryEnc to primarySurf
        } catch (primaryErr: Throwable) {
            if (primaryErr is kotlinx.coroutines.CancellationException) throw primaryErr
            runCatching { primarySurf?.release() }
            runCatching { primaryEnc?.stop() }
            runCatching { primaryEnc?.release() }
            Log.w(
                TAG_EGL,
                "Primary H.264 encoder config (${width}x${height}@${fps}fps) failed: ${primaryErr.message}; retrying baseline config"
            )
            val fallbackFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, min(videoBitrateBps, 25_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, min(fps, 60))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            var fallbackEnc: MediaCodec? = null
            var fallbackSurf: Surface? = null
            try {
                fallbackEnc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                fallbackEnc.configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                fallbackSurf = fallbackEnc.createInputSurface()
                fallbackEnc.start()
                fallbackEnc to fallbackSurf
            } catch (fallbackErr: Throwable) {
                if (fallbackErr is kotlinx.coroutines.CancellationException) throw fallbackErr
                runCatching { fallbackSurf?.release() }
                runCatching { fallbackEnc?.release() }
                throw Mp4ExportException(
                    "EXPORT_CODEC_FAILED",
                    "H.264 video encoder initialization failed (${width}x${height}@${fps}fps)",
                    fallbackErr
                )
            }
        }
    }

    private data class PriorChunkCopyResult(
        val copiedFrames: Int
    )

    private fun resolvePlayablePriorChunk(
        resumeCheckpoint: Pair<ExportCheckpointEntity, com.example.core.engine.SimulationCheckpoint>?,
        preset: FormatPreset,
        width: Int,
        height: Int,
        fps: Int,
        totalFrames: Int
    ): File? {
        val entity = resumeCheckpoint?.first ?: return null
        if (entity.presetName != preset.name ||
            entity.width != width ||
            entity.height != height ||
            entity.fps != fps ||
            entity.totalFrames != totalFrames ||
            entity.frameIndex <= 0 ||
            entity.frameIndex >= totalFrames
        ) {
            return null
        }
        val file = File(entity.partialFilePath)
        if (!file.exists() || file.length() <= 0L) return null
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var hasVideo = false
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    hasVideo = true
                    break
                }
            }
            if (hasVideo) file else null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun copyPlayableChunkSamples(
        chunkFile: File,
        onVideoFormat: (MediaFormat) -> Unit,
        onSample: (ByteArray, MediaCodec.BufferInfo) -> Unit
    ): PriorChunkCopyResult {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(chunkFile.absolutePath)
            var videoTrack = -1
            var maxBufBytes = 4 * 1024 * 1024
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("video/")) {
                    videoTrack = i
                    if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxBufBytes = maxOf(maxBufBytes, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                    onVideoFormat(fmt)
                    break
                }
            }
            if (videoTrack < 0) return PriorChunkCopyResult(0)
            extractor.selectTrack(videoTrack)
            var buf = ByteBuffer.allocate(maxBufBytes.coerceAtMost(16 * 1024 * 1024))
            var count = 0
            while (true) {
                val size = try {
                    extractor.readSampleData(buf, 0)
                } catch (e: IllegalArgumentException) {
                    val nextCap = (buf.capacity() * 2).coerceAtMost(16 * 1024 * 1024)
                    if (nextCap > buf.capacity()) {
                        buf = ByteBuffer.allocate(nextCap)
                        extractor.readSampleData(buf, 0)
                    } else {
                        throw e
                    }
                }
                if (size < 0) break
                val bytes = ByteArray(size)
                buf.position(0)
                buf.get(bytes)
                val info = MediaCodec.BufferInfo().apply {
                    set(0, size, extractor.sampleTime.coerceAtLeast(0L), extractor.sampleFlags)
                }
                onSample(bytes, info)
                count++
                extractor.advance()
            }
            PriorChunkCopyResult(count)
        } catch (_: Throwable) {
            PriorChunkCopyResult(0)
        } finally {
            runCatching { extractor.release() }
        }
    }

    fun saveToDeviceMovies(context: Context, sourceFile: File, title: String): Result<Uri> {
        return try {
            val safeName = buildSafeVideoBaseName(title)
            val displayName = "${safeName}_${System.currentTimeMillis()}.mp4"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SonicForge3D")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return Result.failure(IllegalStateException("MediaStore insert failed"))

                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { inp -> inp.copyTo(out) }
                    } ?: throw IllegalStateException("Cannot open MediaStore output stream")
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    Result.success(uri)
                } catch (copyErr: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw copyErr
                }
            } else {
                val hasLegacyWrite = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasLegacyWrite) {
                    return Result.failure(
                        SecurityException("Legacy external storage permission not granted; use document picker")
                    )
                }
                @Suppress("DEPRECATION")
                val moviesDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                    "SonicForge3D"
                ).apply { mkdirs() }
                val destFile = File(moviesDir, displayName)
                sourceFile.inputStream().use { inp ->
                    destFile.outputStream().use { out -> inp.copyTo(out) }
                }
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.TITLE, safeName)
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    @Suppress("DEPRECATION")
                    put(MediaStore.Video.Media.DATA, destFile.absolutePath)
                }
                val inserted = runCatching {
                    context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                }.getOrNull()
                MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), arrayOf("video/mp4"), null)
                Result.success(inserted ?: Uri.fromFile(destFile))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun saveToUri(context: Context, sourceFile: File, targetUri: Uri): Result<Uri> {
        return try {
            context.contentResolver.openOutputStream(targetUri)?.use { out ->
                sourceFile.inputStream().use { inp -> inp.copyTo(out) }
            } ?: return Result.failure(IllegalStateException("Cannot open destination URI"))
            Result.success(targetUri)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun buildSuggestedFileName(title: String): String =
        "${buildSafeVideoBaseName(title)}_${System.currentTimeMillis()}.mp4"

    private fun buildSafeVideoBaseName(title: String): String =
        title.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "SonicForge" }

    /**
     * Bridge for swapping in an external native AI SDK (e.g., RealCUGAN ncnn/Vulkan):
     * reads framebuffer -> invokes processFrameWithAI -> uploads result back to active EGL surface.
     */
    private suspend fun applyNativeAiHookToCurrentSurface(
        width: Int,
        height: Int,
        hook: AiUpscalerHook
    ) {
        val pixelBuf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBuf)
        pixelBuf.rewind()
        val rawBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var enhancedBmp: Bitmap? = null
        val texIds = IntArray(1)
        val fboIds = IntArray(1)
        try {
            rawBmp.copyPixelsFromBuffer(pixelBuf)
            enhancedBmp = hook.processFrameWithAI(rawBmp)
            GLES30.glGenTextures(1, texIds, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, enhancedBmp, 0)
            GLES30.glGenFramebuffers(1, fboIds, 0)
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fboIds[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_READ_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                texIds[0],
                0
            )
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
            GLES30.glBlitFramebuffer(
                0, 0, enhancedBmp.width, enhancedBmp.height,
                0, 0, width, height,
                GLES30.GL_COLOR_BUFFER_BIT,
                GLES30.GL_LINEAR
            )
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            if (fboIds[0] != 0) GLES30.glDeleteFramebuffers(1, fboIds, 0)
            if (texIds[0] != 0) GLES30.glDeleteTextures(1, texIds, 0)
            if (!rawBmp.isRecycled) rawBmp.recycle()
            if (enhancedBmp != null && enhancedBmp !== rawBmp && !enhancedBmp.isRecycled) {
                enhancedBmp.recycle()
            }
        }
    }

    fun getShareUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}
