package com.example.platform.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * Audio playback controller for Import Preview and Studio Preview.
 * Uses hardware-accelerated [MediaPlayer] as primary engine, and transparently switches to
 * a resilient [AudioTrack] PCM streaming engine (backed by [AudioDecoderAnalyzer.streamSegmentTo48kStereoPcm])
 * if MediaPlayer fails or terminates prematurely before [expectedDurationMs].
 */
class PreviewAudioPlayer(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var player: MediaPlayer? = null
    private var preparedUri: String? = null
    private var activeSourceUri: String? = null
    private var activeAudioHash: String = ""
    private var expectedTotalMs: Long = 0L

    @Volatile private var isPrepared = false
    @Volatile private var pendingPlay = false
    @Volatile private var pendingSeekMs: Long? = null
    @Volatile private var lastObservedMpPosMs: Long = 0L

    // Resilient AudioTrack PCM fallback state
    @Volatile private var pcmFallbackActive = false
    @Volatile private var fallbackPlaying = false
    @Volatile private var fallbackAnchorMs: Long = 0L
    @Volatile private var fallbackFramesPlayed: Long = 0L
    @Volatile private var fallbackDurationMs: Long = 0L
    private var fallbackStreamJob: Job? = null
    private var audioTrack: AudioTrack? = null

    private var activeOnPrepared: () -> Unit = {}
    private var activeOnError: () -> Unit = {}
    private var activeOnCompleted: () -> Unit = {}

    fun load(
        uriString: String,
        expectedDurationMs: Long = 0L,
        audioHash: String = "",
        onPrepared: () -> Unit = {},
        onError: () -> Unit = {},
        onCompleted: () -> Unit = {}
    ) {
        if (uriString.isBlank()) return
        val resolvedUri = AudioRecoveryEngine.resolvePlayableAudioUri(context, uriString, audioHash)
        if (preparedUri == resolvedUri && (isPrepared || pcmFallbackActive)) {
            if (expectedDurationMs > expectedTotalMs) {
                expectedTotalMs = expectedDurationMs
                if (pcmFallbackActive) fallbackDurationMs = expectedDurationMs
            }
            onPrepared()
            return
        }
        release()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        preparedUri = resolvedUri
        activeSourceUri = uriString
        activeAudioHash = audioHash
        expectedTotalMs = expectedDurationMs
        activeOnPrepared = onPrepared
        activeOnError = onError
        activeOnCompleted = onCompleted

        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                setDataSource(context, Uri.parse(resolvedUri))
                setOnPreparedListener { readyPlayer ->
                    isPrepared = true
                    val mpDur = runCatching { readyPlayer.duration.toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                    if (mpDur > expectedTotalMs) expectedTotalMs = mpDur
                    pendingSeekMs?.let { targetMs ->
                        pendingSeekMs = null
                        runCatching { readyPlayer.seekTo(targetMs.toInt()) }
                    }
                    if (pendingPlay) {
                        pendingPlay = false
                        runCatching { readyPlayer.start() }
                    }
                    onPrepared()
                }
                setOnCompletionListener { completedPlayer ->
                    val rawPos = runCatching { completedPlayer.currentPosition.toLong() }.getOrDefault(0L)
                    val mpDur = runCatching { completedPlayer.duration.toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                    val targetDurMs = max(expectedTotalMs, mpDur)
                    val endedAtMs = maxOf(
                        rawPos,
                        lastObservedMpPosMs,
                        if (mpDur in 1000L until (targetDurMs - 2000L)) mpDur else 0L
                    )
                    // If MediaPlayer stopped well short of the track duration (e.g. 1:55 on a 6:09 file),
                    // transparently continue playing the remaining audio via resilient PCM streaming.
                    if (targetDurMs > 3000L && endedAtMs + 2000L < targetDurMs &&
                        (endedAtMs > 0L || rawPos == 0L)
                    ) {
                        val resumeMs = if (endedAtMs > 0L && endedAtMs < targetDurMs) endedAtMs else 0L
                        switchToPcmFallback(startAtMs = resumeMs, totalDurationMs = targetDurMs, autoPlay = true)
                    } else {
                        pendingPlay = false
                        onCompleted()
                    }
                }
                setOnErrorListener { _, _, _ ->
                    val targetDurMs = if (expectedTotalMs > 0L) {
                        expectedTotalMs
                    } else {
                        runCatching {
                            AudioDecoderAnalyzer.readContainerDurationMs(context, Uri.parse(resolvedUri), audioHash)
                        }.getOrDefault(0L)
                    }
                    if (targetDurMs > 0L) {
                        switchToPcmFallback(
                            startAtMs = pendingSeekMs ?: 0L,
                            totalDurationMs = targetDurMs,
                            autoPlay = pendingPlay
                        )
                        true
                    } else {
                        release()
                        onError()
                        true
                    }
                }
                prepareAsync()
            }
            player = mp
        } catch (_: Exception) {
            val fallbackDur = if (expectedTotalMs > 0L) {
                expectedTotalMs
            } else {
                runCatching {
                    AudioDecoderAnalyzer.readContainerDurationMs(context, Uri.parse(resolvedUri), audioHash)
                }.getOrDefault(0L)
            }
            if (fallbackDur > 0L) {
                switchToPcmFallback(
                    startAtMs = pendingSeekMs ?: 0L,
                    totalDurationMs = fallbackDur,
                    autoPlay = pendingPlay
                )
            } else {
                release()
                onError()
            }
        }
    }

    private fun switchToPcmFallback(
        startAtMs: Long,
        totalDurationMs: Long,
        autoPlay: Boolean
    ) {
        val activeMp = player
        player = null
        isPrepared = false
        if (activeMp != null) {
            runCatching { if (activeMp.isPlaying) activeMp.stop() }
            runCatching { activeMp.reset() }
            runCatching { activeMp.release() }
        }

        pcmFallbackActive = true
        fallbackDurationMs = max(totalDurationMs, expectedTotalMs)
        fallbackAnchorMs = startAtMs.coerceIn(0L, max(0L, fallbackDurationMs))
        fallbackFramesPlayed = 0L
        fallbackPlaying = autoPlay
        pendingPlay = false
        pendingSeekMs = null

        mainHandler.post { activeOnPrepared() }
        if (autoPlay) {
            startPcmStreamFrom(fallbackAnchorMs)
        }
    }

    private fun startPcmStreamFrom(startMs: Long) {
        stopPcmStreamJob()
        val uriStr = preparedUri ?: activeSourceUri ?: return
        val totalMs = max(fallbackDurationMs, expectedTotalMs)
        val remainingMs = (totalMs - startMs).coerceAtLeast(0L)
        if (remainingMs <= 0L) {
            fallbackPlaying = false
            mainHandler.post { activeOnCompleted() }
            return
        }

        fallbackAnchorMs = startMs
        fallbackFramesPlayed = 0L

        fallbackStreamJob = scope.launch {
            var track: AudioTrack? = null
            try {
                val sampleRate = AudioDecoderAnalyzer.TARGET_SAMPLE_RATE
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(16384)
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                audioTrack = track
                track.play()

                AudioDecoderAnalyzer.streamSegmentTo48kStereoPcm(
                    context = context,
                    uri = Uri.parse(uriStr),
                    startMs = startMs,
                    durationMs = remainingMs,
                    audioHash = activeAudioHash
                ) { chunkShorts, shortCount ->
                    var offset = 0
                    while (offset < shortCount && isActive && fallbackPlaying) {
                        val written = track.write(chunkShorts, offset, shortCount - offset)
                        if (written < 0) break
                        if (written > 0) {
                            offset += written
                            fallbackFramesPlayed += (written / 2).toLong()
                        }
                    }
                }

                if (isActive && fallbackPlaying) {
                    runCatching { track.stop() }
                    fallbackPlaying = false
                    mainHandler.post { activeOnCompleted() }
                }
            } catch (_: Throwable) {
                if (isActive) {
                    fallbackPlaying = false
                    mainHandler.post { activeOnError() }
                }
            } finally {
                if (audioTrack === track) audioTrack = null
                runCatching { track?.pause() }
                runCatching { track?.flush() }
                runCatching { track?.release() }
            }
        }
    }

    private fun stopPcmStreamJob() {
        fallbackStreamJob?.cancel()
        fallbackStreamJob = null
        val t = audioTrack
        audioTrack = null
        if (t != null) {
            runCatching { t.pause() }
            runCatching { t.flush() }
            runCatching { t.release() }
        }
    }

    fun play() {
        if (pcmFallbackActive) {
            if (!fallbackPlaying) {
                val resumeMs = currentPositionMs()
                fallbackPlaying = true
                startPcmStreamFrom(resumeMs)
            }
            return
        }
        if (isPrepared) {
            pendingPlay = false
            runCatching { player?.start() }
        } else if (player != null) {
            pendingPlay = true
        }
    }

    fun pause() {
        pendingPlay = false
        if (pcmFallbackActive) {
            val pausedPos = currentPositionMs()
            fallbackPlaying = false
            fallbackAnchorMs = pausedPos
            fallbackFramesPlayed = 0L
            stopPcmStreamJob()
            return
        }
        if (isPrepared) runCatching { if (player?.isPlaying == true) player?.pause() }
    }

    fun seekToMs(positionMs: Long) {
        val clamped = max(0L, positionMs)
        if (pcmFallbackActive) {
            val wasPlaying = fallbackPlaying
            stopPcmStreamJob()
            fallbackAnchorMs = clamped.coerceAtMost(max(0L, fallbackDurationMs))
            fallbackFramesPlayed = 0L
            if (wasPlaying) {
                fallbackPlaying = true
                startPcmStreamFrom(fallbackAnchorMs)
            }
            return
        }
        if (isPrepared) {
            pendingSeekMs = null
            lastObservedMpPosMs = clamped
            runCatching { player?.seekTo(clamped.toInt()) }
        } else if (player != null) {
            pendingSeekMs = clamped
            lastObservedMpPosMs = clamped
        }
    }

    fun currentPositionMs(): Long {
        if (pcmFallbackActive) {
            val playedMs = (fallbackFramesPlayed * 1000L) / AudioDecoderAnalyzer.TARGET_SAMPLE_RATE
            val maxDur = max(fallbackDurationMs, expectedTotalMs)
            val pos = fallbackAnchorMs + playedMs
            return if (maxDur > 0L) pos.coerceIn(0L, maxDur) else pos
        }
        return if (isPrepared) {
            val pos = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
            if (pos > 0L) lastObservedMpPosMs = pos
            pos
        } else {
            (pendingSeekMs ?: 0L)
        }
    }

    fun durationMs(): Long {
        if (pcmFallbackActive) return max(fallbackDurationMs, expectedTotalMs)
        return if (isPrepared) {
            max(
                expectedTotalMs,
                runCatching { player?.duration?.toLong()?.coerceAtLeast(0L) ?: 0L }.getOrDefault(0L)
            )
        } else {
            expectedTotalMs
        }
    }

    fun isPlaying(): Boolean {
        if (pcmFallbackActive) return fallbackPlaying
        return if (isPrepared) runCatching { player?.isPlaying == true }.getOrDefault(false) else pendingPlay
    }

    fun release() {
        isPrepared = false
        pendingPlay = false
        pendingSeekMs = null
        lastObservedMpPosMs = 0L
        preparedUri = null
        activeSourceUri = null
        activeAudioHash = ""
        expectedTotalMs = 0L
        pcmFallbackActive = false
        fallbackPlaying = false
        fallbackAnchorMs = 0L
        fallbackFramesPlayed = 0L
        fallbackDurationMs = 0L
        stopPcmStreamJob()
        runCatching { scope.cancel() }
        val active = player
        player = null
        if (active != null) {
            runCatching {
                if (active.isPlaying) active.stop()
            }
            runCatching { active.reset() }
            runCatching { active.release() }
        }
    }
}
