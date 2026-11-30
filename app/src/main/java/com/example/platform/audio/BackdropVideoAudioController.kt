package com.example.platform.audio

import android.content.Context
import android.media.MediaPlayer
import com.example.core.model.BackdropMode
import com.example.core.model.ProjectState
import java.io.File
import kotlin.math.abs

/**
 * Synced looping audio playback controller for user-selected CUSTOM_VIDEO backgrounds.
 * Video background audio is muted by default (backdropVideoMuted = true) and supports
 * instant live Mute / Unmute toggling while staying synchronized with main timeline playback.
 */
class BackdropVideoAudioController(
    private val context: Context
) {
    private var mediaPlayer: MediaPlayer? = null
    private var loadedPath: String = ""
    private var prepared = false
    private var isMuted = true
    private var videoDurationMs = 0L
    private var shouldPlay = false
    private var pendingSeekMs = 0L

    fun syncState(
        project: ProjectState?,
        isPlaying: Boolean,
        playheadMs: Long
    ) {
        val snapshot = project?.renderSnapshot
        if (snapshot == null ||
            snapshot.backdropMode != BackdropMode.CUSTOM_VIDEO ||
            snapshot.customBackdropLocalPath.isBlank() ||
            !File(snapshot.customBackdropLocalPath).exists()
        ) {
            release()
            return
        }

        val targetMuted = snapshot.backdropEffects.backdropVideoMuted
        if (isMuted != targetMuted) {
            isMuted = targetMuted
            applyVolume()
        }

        val path = snapshot.customBackdropLocalPath
        if (path != loadedPath || mediaPlayer == null) {
            preparePlayer(path, isPlaying, playheadMs)
            return
        }

        shouldPlay = isPlaying
        if (!prepared) {
            pendingSeekMs = playheadMs
            return
        }

        val player = mediaPlayer ?: return
        val wrappedPosMs = wrapPositionMs(playheadMs)
        runCatching {
            val currentPos = player.currentPosition.toLong()
            if (abs(currentPos - wrappedPosMs) > 320L) {
                player.seekTo(wrappedPosMs.toInt())
            }
            if (shouldPlay && !player.isPlaying) {
                applyVolume()
                player.start()
            } else if (!shouldPlay && player.isPlaying) {
                player.pause()
            }
        }
    }

    fun seekToMs(playheadMs: Long) {
        val player = mediaPlayer ?: return
        pendingSeekMs = playheadMs
        if (!prepared) return
        val wrappedPosMs = wrapPositionMs(playheadMs)
        runCatching {
            player.seekTo(wrappedPosMs.toInt())
        }
    }

    fun pause() {
        shouldPlay = false
        val player = mediaPlayer ?: return
        if (!prepared) return
        runCatching {
            if (player.isPlaying) player.pause()
        }
    }

    fun release() {
        val player = mediaPlayer
        mediaPlayer = null
        loadedPath = ""
        prepared = false
        videoDurationMs = 0L
        shouldPlay = false
        if (player != null) {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
    }

    private fun preparePlayer(path: String, playWhenReady: Boolean, initialPlayheadMs: Long) {
        release()
        loadedPath = path
        shouldPlay = playWhenReady
        pendingSeekMs = initialPlayheadMs

        val mp = MediaPlayer()
        mediaPlayer = mp
        runCatching {
            mp.isLooping = true
            mp.setDataSource(path)
            mp.setOnPreparedListener { ready ->
                if (mediaPlayer !== ready) return@setOnPreparedListener
                prepared = true
                videoDurationMs = ready.duration.toLong().coerceAtLeast(100L)
                applyVolume()
                val startPos = wrapPositionMs(pendingSeekMs)
                runCatching { ready.seekTo(startPos.toInt()) }
                if (shouldPlay) {
                    runCatching { ready.start() }
                }
            }
            mp.setOnErrorListener { failed, _, _ ->
                if (mediaPlayer === failed) {
                    prepared = false
                }
                true
            }
            mp.prepareAsync()
        }.onFailure {
            release()
        }
    }

    private fun wrapPositionMs(playheadMs: Long): Long {
        val dur = videoDurationMs
        if (dur <= 0L) return 0L
        return ((playheadMs % dur) + dur) % dur
    }

    private fun applyVolume() {
        val player = mediaPlayer ?: return
        val vol = if (isMuted) 0f else 1f
        runCatching {
            player.setVolume(vol, vol)
        }
    }
}
