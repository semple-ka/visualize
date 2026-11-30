package com.example.platform.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.GLES30
import android.opengl.GLUtils
import com.example.core.model.BackdropMode
import com.example.core.model.SceneRenderSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

enum class BackdropMediaKind {
    IMAGE,
    GIF,
    VIDEO
}

data class ImportedBackdrop(
    val sourceUri: String,
    val localPath: String,
    val sha256Hash: String,
    val width: Int,
    val height: Int,
    val mediaKind: BackdropMediaKind = BackdropMediaKind.IMAGE,
    val durationMs: Long = 0L
)

data class BoundGlTexture(
    val textureId: Int,
    val aspectRatio: Float
)

/**
 * Handles safe off-thread local media decoding/caching (Image, Animated GIF, Video, and Cover Artwork)
 * plus deterministic OpenGL ES 3.0 GL_TEXTURE_2D & mipmap upload/lifecycle for Preview and MP4 Export.
 */
class GlTextureLoader {

    private var activeBackdropTexId: Int = 0
    private var activeBackdropKey: String = ""
    private var activeBackdropAspect: Float = 1f
    private var activeBackdropAllocW: Int = 0
    private var activeBackdropAllocH: Int = 0
    private var lastBackdropBucketMs: Long = Long.MIN_VALUE
    private var lastFailedBackdropKey: String = ""

    private var gifDecoder: GifBackdropDecoder? = null
    private var videoDecoder: VideoBackdropDecoder? = null

    private var activeCoverTexId: Int = 0
    private var activeCoverKey: String = ""
    private var activeCoverAspect: Float = 1f
    private var lastFailedCoverKey: String = ""

    fun ensureBackdropTexture(
        snapshot: SceneRenderSnapshot,
        context: Context?,
        tracker: GlResourceTracker? = null,
        timeSec: Float = 0f,
        exactTimestampSync: Boolean = false
    ): BoundGlTexture? {
        val localPath = snapshot.customBackdropLocalPath
        if (localPath.isBlank()) {
            releaseBackdropTextureIfNeeded(tracker)
            return null
        }

        val mode = snapshot.backdropMode
        if (!mode.isCustomMedia) {
            releaseBackdropTextureIfNeeded(tracker)
            return null
        }

        val cacheKey = "${mode.name}|${localPath}|${snapshot.customBackdropHash}"
        if (lastFailedBackdropKey == cacheKey) {
            return null
        }

        val tMs = (timeSec.coerceAtLeast(0f) * 1000f).toLong()

        return when (mode) {
            BackdropMode.CUSTOM_GIF -> ensureGifBackdrop(cacheKey, localPath, tMs, tracker)
            BackdropMode.CUSTOM_VIDEO -> ensureVideoBackdrop(cacheKey, localPath, tMs, exactTimestampSync, tracker)
            BackdropMode.CUSTOM_IMAGE -> ensureStaticBackdrop(cacheKey, localPath, snapshot.customBackdropUri, context, tracker)
            else -> null
        }
    }

    private fun ensureStaticBackdrop(
        cacheKey: String,
        localPath: String,
        sourceUri: String,
        context: Context?,
        tracker: GlResourceTracker?
    ): BoundGlTexture? {
        if (activeBackdropTexId != 0 && activeBackdropKey == cacheKey) {
            return BoundGlTexture(activeBackdropTexId, activeBackdropAspect)
        }
        var bitmap: Bitmap? = null
        return try {
            bitmap = decodeLocalFileSafely(localPath, maxDim = MAX_RENDER_DIM_PX)
                ?: context?.let { ctx ->
                    if (sourceUri.startsWith("content://")) {
                        decodeUriSafely(ctx, Uri.parse(sourceUri), maxDim = MAX_RENDER_DIM_PX)
                    } else null
                }
            if (bitmap == null) {
                lastFailedBackdropKey = cacheKey
                return null
            }

            releaseBackdropTextureIfNeeded(tracker)
            val texId = allocateBackdropGlTexture(bitmap.width, bitmap.height, generateMipmaps = false, tracker = tracker)
            if (texId == 0) {
                bitmap.recycle()
                lastFailedBackdropKey = cacheKey
                return null
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            tracker?.checkGlError("GlTextureLoader", "uploadStaticBackdrop")

            activeBackdropAspect = bitmap.width.toFloat() / max(1, bitmap.height).toFloat()
            activeBackdropAllocW = bitmap.width
            activeBackdropAllocH = bitmap.height
            activeBackdropTexId = texId
            activeBackdropKey = cacheKey
            lastFailedBackdropKey = ""
            bitmap.recycle()
            BoundGlTexture(activeBackdropTexId, activeBackdropAspect)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            bitmap?.takeIf { !it.isRecycled }?.recycle()
            releaseBackdropTextureIfNeeded(tracker)
            lastFailedBackdropKey = cacheKey
            null
        }
    }

    private fun ensureGifBackdrop(
        cacheKey: String,
        localPath: String,
        timeMs: Long,
        tracker: GlResourceTracker?
    ): BoundGlTexture? {
        return try {
            if (activeBackdropKey != cacheKey || gifDecoder == null) {
                releaseBackdropTextureIfNeeded(tracker)
                val dec = GifBackdropDecoder.open(localPath)
                if (dec == null) {
                    lastFailedBackdropKey = cacheKey
                    return null
                }
                val texId = allocateBackdropGlTexture(dec.width, dec.height, generateMipmaps = false, tracker = tracker)
                if (texId == 0) {
                    dec.release()
                    lastFailedBackdropKey = cacheKey
                    return null
                }
                gifDecoder = dec
                activeBackdropTexId = texId
                activeBackdropKey = cacheKey
                activeBackdropAllocW = dec.width
                activeBackdropAllocH = dec.height
                activeBackdropAspect = dec.width.toFloat() / max(1, dec.height).toFloat()
                lastBackdropBucketMs = Long.MIN_VALUE
                lastFailedBackdropKey = ""
            }
            val dec = gifDecoder ?: return null
            val dur = max(100, dec.durationMs)
            val bucketMs = ((timeMs % dur) / 33L) * 33L
            if (bucketMs != lastBackdropBucketMs) {
                val frameBmp = dec.renderFrameAt(bucketMs.toInt())
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, activeBackdropTexId)
                if (lastBackdropBucketMs == Long.MIN_VALUE) {
                    GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, frameBmp, 0)
                } else {
                    GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, frameBmp)
                }
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                lastBackdropBucketMs = bucketMs
            }
            BoundGlTexture(activeBackdropTexId, activeBackdropAspect)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            releaseBackdropTextureIfNeeded(tracker)
            lastFailedBackdropKey = cacheKey
            null
        }
    }

    private fun ensureVideoBackdrop(
        cacheKey: String,
        localPath: String,
        timeMs: Long,
        exactTimestampSync: Boolean,
        tracker: GlResourceTracker?
    ): BoundGlTexture? {
        return try {
            if (activeBackdropKey != cacheKey || videoDecoder == null) {
                releaseBackdropTextureIfNeeded(tracker)
                val dec = VideoBackdropDecoder.open(localPath)
                if (dec == null) {
                    lastFailedBackdropKey = cacheKey
                    return null
                }
                val texId = allocateBackdropGlTexture(dec.decodeWidth, dec.decodeHeight, generateMipmaps = false, tracker = tracker)
                if (texId == 0) {
                    dec.release()
                    lastFailedBackdropKey = cacheKey
                    return null
                }
                videoDecoder = dec
                activeBackdropTexId = texId
                activeBackdropKey = cacheKey
                activeBackdropAllocW = dec.decodeWidth
                activeBackdropAllocH = dec.decodeHeight
                activeBackdropAspect = dec.displayAspectRatio
                lastBackdropBucketMs = Long.MIN_VALUE
                lastFailedBackdropKey = ""
            }
            val dec = videoDecoder ?: return null
            val dur = max(100L, dec.durationMs)
            val wrappedMs = ((timeMs % dur) + dur) % dur
            val bucketMs = (wrappedMs / VIDEO_FRAME_STEP_MS) * VIDEO_FRAME_STEP_MS

            if (bucketMs != lastBackdropBucketMs || lastBackdropBucketMs == Long.MIN_VALUE) {
                val bmp = dec.acquireFrameAt(bucketMs, exactSync = exactTimestampSync || lastBackdropBucketMs == Long.MIN_VALUE)
                if (bmp != null && !bmp.isRecycled) {
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, activeBackdropTexId)
                    if (lastBackdropBucketMs == Long.MIN_VALUE ||
                        bmp.width != activeBackdropAllocW ||
                        bmp.height != activeBackdropAllocH
                    ) {
                        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
                        activeBackdropAllocW = bmp.width
                        activeBackdropAllocH = bmp.height
                    } else {
                        GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
                    }
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                    lastBackdropBucketMs = bucketMs
                }
            }
            BoundGlTexture(activeBackdropTexId, activeBackdropAspect)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            releaseBackdropTextureIfNeeded(tracker)
            lastFailedBackdropKey = cacheKey
            null
        }
    }

    /**
     * Uploads cover artwork (<= 1024px, mipmapped) or generated initial-letter disc into caller's
     * pre-allocated [texId] so GPU texture footprint stays constant across visual unit lifecycle.
     * Returns the aspect ratio of the uploaded cover texture.
     */
    fun ensureCoverIntoPreallocatedTexture(
        texId: Int,
        snapshot: SceneRenderSnapshot,
        songTitle: String,
        context: Context?
    ): Float {
        if (texId == 0) return 1f
        val tpl = snapshot.templateConfig
        val firstChar = songTitle.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "M"
        val coverPath = tpl.coverImageLocalPath
        val cacheKey = if (coverPath.isNotBlank()) {
            "pre|$texId|img|$coverPath|${tpl.coverImageHash}"
        } else {
            "pre|$texId|letter|$firstChar|${tpl.accentHex}"
        }
        if (activeCoverKey == cacheKey) {
            return activeCoverAspect
        }

        var bmp: Bitmap? = null
        return try {
            bmp = if (coverPath.isNotBlank() && lastFailedCoverKey != cacheKey) {
                decodeLocalFileSafely(coverPath, maxDim = MAX_COVER_DIM_PX)
                    ?: context?.let { ctx ->
                        if (tpl.coverImageUri.startsWith("content://")) {
                            decodeUriSafely(ctx, Uri.parse(tpl.coverImageUri), maxDim = MAX_COVER_DIM_PX)
                        } else null
                    }
            } else null

            if (bmp == null) {
                if (coverPath.isNotBlank()) lastFailedCoverKey = cacheKey
                bmp = createLetterDiscBitmap(firstChar, tpl.accentHex)
            }

            val uploadBmp = scaleDownIfNeeded(bmp, MAX_COVER_DIM_PX)
            if (uploadBmp !== bmp) bmp.recycle()

            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, uploadBmp, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

            activeCoverAspect = uploadBmp.width.toFloat() / max(1, uploadBmp.height).toFloat()
            activeCoverKey = cacheKey
            uploadBmp.recycle()
            activeCoverAspect
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            bmp?.takeIf { !it.isRecycled }?.recycle()
            1f
        }
    }

    /**
     * Loads and caches user cover artwork (<= 1024px, mipmapped), or renders a crisp
     * initial-letter disc in the palette accent color when no cover image is set.
     */
    fun ensureCoverTexture(
        snapshot: SceneRenderSnapshot,
        songTitle: String,
        context: Context?,
        tracker: GlResourceTracker? = null
    ): BoundGlTexture? {
        val tpl = snapshot.templateConfig
        val firstChar = songTitle.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "M"
        val coverPath = tpl.coverImageLocalPath
        val cacheKey = if (coverPath.isNotBlank()) {
            "img|$coverPath|${tpl.coverImageHash}"
        } else {
            "letter|$firstChar|${tpl.accentHex}"
        }

        if (activeCoverTexId != 0 && activeCoverKey == cacheKey) {
            return BoundGlTexture(activeCoverTexId, activeCoverAspect)
        }
        if (lastFailedCoverKey == cacheKey && coverPath.isNotBlank()) {
            return ensureFallbackLetterCover(firstChar, tpl.accentHex, cacheKey, tracker)
        }

        var bmp: Bitmap? = null
        return try {
            bmp = if (coverPath.isNotBlank()) {
                decodeLocalFileSafely(coverPath, maxDim = MAX_COVER_DIM_PX)
                    ?: context?.let { ctx ->
                        if (tpl.coverImageUri.startsWith("content://")) {
                            decodeUriSafely(ctx, Uri.parse(tpl.coverImageUri), maxDim = MAX_COVER_DIM_PX)
                        } else null
                    }
            } else {
                createLetterDiscBitmap(firstChar, tpl.accentHex)
            }

            if (bmp == null) {
                lastFailedCoverKey = cacheKey
                return ensureFallbackLetterCover(firstChar, tpl.accentHex, "letter|$firstChar|${tpl.accentHex}", tracker)
            }

            val uploadBmp = scaleDownIfNeeded(bmp, MAX_COVER_DIM_PX)
            if (uploadBmp !== bmp) bmp.recycle()

            releaseCoverTextureIfNeeded(tracker)
            val texId = allocateBackdropGlTexture(uploadBmp.width, uploadBmp.height, generateMipmaps = true, tracker = tracker)
            if (texId == 0) {
                uploadBmp.recycle()
                return null
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, uploadBmp, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            tracker?.checkGlError("GlTextureLoader", "uploadCover")

            activeCoverAspect = uploadBmp.width.toFloat() / max(1, uploadBmp.height).toFloat()
            activeCoverTexId = texId
            activeCoverKey = cacheKey
            lastFailedCoverKey = ""
            uploadBmp.recycle()
            BoundGlTexture(activeCoverTexId, activeCoverAspect)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            bmp?.takeIf { !it.isRecycled }?.recycle()
            releaseCoverTextureIfNeeded(tracker)
            lastFailedCoverKey = cacheKey
            null
        }
    }

    private fun ensureFallbackLetterCover(
        firstChar: String,
        accentHex: Long,
        letterKey: String,
        tracker: GlResourceTracker?
    ): BoundGlTexture? {
        if (activeCoverTexId != 0 && activeCoverKey == letterKey) {
            return BoundGlTexture(activeCoverTexId, activeCoverAspect)
        }
        val bmp = createLetterDiscBitmap(firstChar, accentHex)
        releaseCoverTextureIfNeeded(tracker)
        val texId = allocateBackdropGlTexture(bmp.width, bmp.height, generateMipmaps = true, tracker = tracker)
        if (texId == 0) {
            bmp.recycle()
            return null
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        activeCoverTexId = texId
        activeCoverKey = letterKey
        activeCoverAspect = 1f
        bmp.recycle()
        return BoundGlTexture(activeCoverTexId, activeCoverAspect)
    }

    private fun allocateBackdropGlTexture(
        width: Int,
        height: Int,
        generateMipmaps: Boolean,
        tracker: GlResourceTracker?
    ): Int {
        val texId = if (tracker != null) {
            tracker.genTexture()
        } else {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            ids[0]
        }
        if (texId == 0) return 0
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MIN_FILTER,
            if (generateMipmaps) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (width > 0 && height > 0) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA8,
                width,
                height,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                null
            )
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return texId
    }

    fun releaseGl(tracker: GlResourceTracker? = null) {
        releaseBackdropTextureIfNeeded(tracker)
        releaseCoverTextureIfNeeded(tracker)
        lastFailedBackdropKey = ""
        lastFailedCoverKey = ""
    }

    private fun releaseBackdropTextureIfNeeded(tracker: GlResourceTracker? = null) {
        gifDecoder?.release()
        gifDecoder = null
        videoDecoder?.release()
        videoDecoder = null
        if (activeBackdropTexId != 0) {
            if (tracker != null) {
                tracker.deleteTexture(activeBackdropTexId)
            } else {
                GLES30.glDeleteTextures(1, intArrayOf(activeBackdropTexId), 0)
            }
            activeBackdropTexId = 0
        }
        activeBackdropKey = ""
        activeBackdropAspect = 1f
        activeBackdropAllocW = 0
        activeBackdropAllocH = 0
        lastBackdropBucketMs = Long.MIN_VALUE
    }

    fun releaseCoverTextureIfNeeded(tracker: GlResourceTracker? = null) {
        if (activeCoverTexId != 0) {
            if (tracker != null) {
                tracker.deleteTexture(activeCoverTexId)
            } else {
                GLES30.glDeleteTextures(1, intArrayOf(activeCoverTexId), 0)
            }
            activeCoverTexId = 0
        }
        activeCoverKey = ""
        activeCoverAspect = 1f
    }

    companion object {
        private const val MAX_RENDER_DIM_PX = 1920
        private const val MAX_COVER_DIM_PX = 1024
        private const val MAX_LOCAL_IMAGE_BYTES = 24 * 1024 * 1024
        private const val MAX_LOCAL_VIDEO_BYTES = 150L * 1024L * 1024L
        private const val VIDEO_FRAME_STEP_MS = 33L

        suspend fun importBackdrop(
            context: Context,
            projectId: String,
            sourceInput: String
        ): Result<ImportedBackdrop> = importBackdropMedia(context, projectId, sourceInput)

        suspend fun importBackdropMedia(
            context: Context,
            projectId: String,
            sourceInput: String
        ): Result<ImportedBackdrop> = withContext(Dispatchers.IO) {
            val trimmed = sourceInput.trim()
            if (trimmed.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Empty local media URI"))
            }

            try {
                val uri = when {
                    trimmed.startsWith("content://", true) || trimmed.startsWith("file://", true) -> Uri.parse(trimmed)
                    trimmed.startsWith("/") -> Uri.fromFile(File(trimmed))
                    else -> return@withContext Result.failure(IllegalArgumentException("Only local device media URIs are supported offline"))
                }

                val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
                val lowerPath = (uri.path ?: trimmed).lowercase()

                val backdropDir = File(context.filesDir, "backdrops").apply { mkdirs() }
                val safePrefix = projectId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")

                val isGifByHint = mime.contains("gif") || lowerPath.endsWith(".gif")
                val isVideoByHint = mime.startsWith("video/") ||
                    lowerPath.endsWith(".mp4") || lowerPath.endsWith(".webm") ||
                    lowerPath.endsWith(".mov") || lowerPath.endsWith(".mkv") ||
                    (mime.isBlank() && !isGifByHint && isVideoSourceFallback(context, uri, trimmed))

                if (isVideoByHint) {
                    val ext = when {
                        mime.contains("webm") || lowerPath.endsWith(".webm") -> "webm"
                        else -> "mp4"
                    }
                    val tempCopy = File(backdropDir, "${safePrefix}_tmp.$ext")
                    val hashHex = copyUriBoundedAndHash(context, uri, trimmed, tempCopy, MAX_LOCAL_VIDEO_BYTES)
                    val probe = probeVideoMetadata(tempCopy.absolutePath)
                    if (probe == null) {
                        runCatching { tempCopy.delete() }
                        return@withContext Result.failure(IllegalArgumentException("Selected video could not be decoded"))
                    }
                    cleanOldProjectFiles(backdropDir, safePrefix, exceptPrefix = "${safePrefix}_src_")
                    val outFile = File(backdropDir, "${safePrefix}_${hashHex.take(10)}.$ext")
                    if (outFile.exists()) outFile.delete()
                    if (!tempCopy.renameTo(outFile)) {
                        tempCopy.copyTo(outFile, overwrite = true)
                        tempCopy.delete()
                    }
                    return@withContext Result.success(
                        ImportedBackdrop(
                            sourceUri = trimmed,
                            localPath = outFile.absolutePath,
                            sha256Hash = hashHex.take(32),
                            width = probe.first,
                            height = probe.second,
                            mediaKind = BackdropMediaKind.VIDEO,
                            durationMs = probe.third
                        )
                    )
                }

                val rawBytes = readUriOrFileBytes(context, trimmed, MAX_LOCAL_IMAGE_BYTES)
                val isGifMagic = rawBytes.size >= 6 &&
                    rawBytes[0] == 'G'.code.toByte() &&
                    rawBytes[1] == 'I'.code.toByte() &&
                    rawBytes[2] == 'F'.code.toByte()
                val digest = MessageDigest.getInstance("SHA-256").digest(rawBytes)
                val hashHex = toHexStringFast(digest)

                if (isGifByHint || isGifMagic) {
                    val movie = runCatching {
                        @Suppress("DEPRECATION")
                        Movie.decodeByteArray(rawBytes, 0, rawBytes.size)
                    }.getOrNull()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
                    val w = (movie?.width() ?: bounds.outWidth).coerceAtLeast(1)
                    val h = (movie?.height() ?: bounds.outHeight).coerceAtLeast(1)
                    cleanOldProjectFiles(backdropDir, safePrefix, exceptPrefix = "${safePrefix}_src_")
                    val outFile = File(backdropDir, "${safePrefix}_${hashHex.take(10)}.gif")
                    FileOutputStream(outFile).use { it.write(rawBytes) }
                    return@withContext Result.success(
                        ImportedBackdrop(
                            sourceUri = trimmed,
                            localPath = outFile.absolutePath,
                            sha256Hash = hashHex.take(32),
                            width = w,
                            height = h,
                            mediaKind = BackdropMediaKind.GIF,
                            durationMs = (movie?.duration() ?: 1000).toLong().coerceAtLeast(100L)
                        )
                    )
                }

                // Static Image
                val decoded = decodeBytesSafely(rawBytes, MAX_RENDER_DIM_PX)
                    ?: return@withContext Result.failure(IllegalArgumentException("Could not decode image data"))
                val scaled = scaleDownIfNeeded(decoded, MAX_RENDER_DIM_PX)
                if (scaled !== decoded) decoded.recycle()

                cleanOldProjectFiles(backdropDir, safePrefix, exceptPrefix = "${safePrefix}_src_")
                val outFile = File(backdropDir, "${safePrefix}_${hashHex.take(10)}.jpg")
                FileOutputStream(outFile).use { fos ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                }
                val outW = scaled.width
                val outH = scaled.height
                scaled.recycle()

                Result.success(
                    ImportedBackdrop(
                        sourceUri = trimmed,
                        localPath = outFile.absolutePath,
                        sha256Hash = hashHex.take(32),
                        width = outW,
                        height = outH,
                        mediaKind = BackdropMediaKind.IMAGE,
                        durationMs = 0L
                    )
                )
            } catch (e: OutOfMemoryError) {
                Result.failure(IllegalStateException("Media resolution too high for device memory", e))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        suspend fun prepareBackdropFromLocalVideo(
            context: Context,
            projectId: String,
            sourceVideoPath: String,
            sourceUri: String,
            sha256Hash: String,
            extension: String = "mp4"
        ): Result<ImportedBackdrop> = withContext(Dispatchers.IO) {
            val sourceFile = File(sourceVideoPath)
            if (!sourceFile.exists() || !sourceFile.canRead() || sourceFile.length() <= 0L) {
                return@withContext Result.failure(IllegalArgumentException("Source video file unavailable"))
            }
            try {
                val probe = probeVideoMetadata(sourceFile.absolutePath)
                    ?: return@withContext Result.failure(IllegalArgumentException("Source file does not contain a readable video track"))
                val backdropDir = File(context.filesDir, "backdrops").apply { mkdirs() }
                val safePrefix = projectId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
                val safeExt = if (extension.equals("webm", ignoreCase = true)) "webm" else "mp4"
                val shortHash = sha256Hash.ifBlank { "src" }.take(10)
                val outFile = File(backdropDir, "${safePrefix}_src_${shortHash}.$safeExt")
                if (outFile.exists()) outFile.delete()
                val linked = runCatching {
                    android.system.Os.link(sourceFile.absolutePath, outFile.absolutePath)
                    true
                }.getOrDefault(false)
                if (!linked) {
                    sourceFile.copyTo(outFile, overwrite = true)
                }
                Result.success(
                    ImportedBackdrop(
                        sourceUri = sourceUri.ifBlank { Uri.fromFile(sourceFile).toString() },
                        localPath = outFile.absolutePath,
                        sha256Hash = sha256Hash.take(32),
                        width = probe.first,
                        height = probe.second,
                        mediaKind = BackdropMediaKind.VIDEO,
                        durationMs = probe.third
                    )
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        suspend fun importCoverImage(
            context: Context,
            projectId: String,
            sourceInput: String
        ): Result<ImportedBackdrop> = withContext(Dispatchers.IO) {
            val trimmed = sourceInput.trim()
            if (trimmed.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Empty cover image URI"))
            }
            try {
                val rawBytes = readUriOrFileBytes(context, trimmed, MAX_LOCAL_IMAGE_BYTES)
                val decoded = decodeBytesSafely(rawBytes, MAX_COVER_DIM_PX)
                    ?: return@withContext Result.failure(IllegalArgumentException("Could not decode cover image"))
                val scaled = scaleDownIfNeeded(decoded, MAX_COVER_DIM_PX)
                if (scaled !== decoded) decoded.recycle()

                val digest = MessageDigest.getInstance("SHA-256").digest(rawBytes)
                val hashHex = toHexStringFast(digest)
                val coverDir = File(context.filesDir, "covers").apply { mkdirs() }
                val safePrefix = projectId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
                cleanOldProjectFiles(coverDir, safePrefix)

                val hasAlpha = scaled.hasAlpha()
                val ext = if (hasAlpha) "png" else "jpg"
                val outFile = File(coverDir, "${safePrefix}_${hashHex.take(10)}.$ext")
                FileOutputStream(outFile).use { fos ->
                    if (hasAlpha) {
                        scaled.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    } else {
                        scaled.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                    }
                }
                val outW = scaled.width
                val outH = scaled.height
                scaled.recycle()

                Result.success(
                    ImportedBackdrop(
                        sourceUri = trimmed,
                        localPath = outFile.absolutePath,
                        sha256Hash = hashHex.take(32),
                        width = outW,
                        height = outH,
                        mediaKind = BackdropMediaKind.IMAGE
                    )
                )
            } catch (e: OutOfMemoryError) {
                Result.failure(IllegalStateException("Cover image resolution too high for device memory", e))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        private fun createLetterDiscBitmap(letter: String, accentHex: Long): Bitmap {
            val size = 512
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val cx = size * 0.5f
            val cy = size * 0.5f
            val radius = size * 0.46f

            canvas.drawColor(Color.TRANSPARENT)

            val rgb = (accentHex and 0xFFFFFFL).toInt()
            val bgColor = Color.rgb((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = bgColor
                style = Paint.Style.FILL
            }
            canvas.drawCircle(cx, cy, radius, bgPaint)

            // Subtle darker inner shade ring for depth
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(65, 0, 0, 0)
                style = Paint.Style.STROKE
                strokeWidth = size * 0.03f
            }
            canvas.drawCircle(cx, cy, radius * 0.90f, ringPaint)

            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = size * 0.48f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val fm = textPaint.fontMetrics
            val textY = cy - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(letter.take(1), cx, textY, textPaint)
            return bmp
        }

        private fun cleanOldProjectFiles(
            dir: File,
            safePrefix: String,
            exceptName: String? = null,
            exceptPrefix: String? = null
        ) {
            dir.listFiles()?.forEach { existing ->
                val matchesProject = existing.name.startsWith("${safePrefix}_")
                val isExcludedByName = existing.name == exceptName
                val isExcludedByPrefix = exceptPrefix != null && existing.name.startsWith(exceptPrefix)
                if (matchesProject && !isExcludedByName && !isExcludedByPrefix) {
                    runCatching { existing.delete() }
                }
            }
        }

        private fun isVideoSourceFallback(context: Context, uri: Uri, rawPath: String): Boolean {
            val retriever = MediaMetadataRetriever()
            return try {
                if (rawPath.startsWith("/")) {
                    retriever.setDataSource(rawPath)
                } else {
                    retriever.setDataSource(context, uri)
                }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                    .equals("yes", ignoreCase = true)
            } catch (_: Throwable) {
                false
            } finally {
                runCatching { retriever.release() }
            }
        }

        private fun probeVideoMetadata(path: String): Triple<Int, Int, Long>? {
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(path)
                val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                if (hasVideo == null || hasVideo.equals("no", ignoreCase = true)) return null
                val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 720
                val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1280
                val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
                Triple(w.coerceAtLeast(1), h.coerceAtLeast(1), dur.coerceAtLeast(100L))
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }

        private fun copyUriBoundedAndHash(
            context: Context,
            uri: Uri,
            rawPath: String,
            destFile: File,
            maxBytes: Long
        ): String {
            val md = MessageDigest.getInstance("SHA-256")
            val input: InputStream = when {
                rawPath.startsWith("/") -> FileInputStream(File(rawPath))
                else -> context.contentResolver.openInputStream(uri)
                    ?: throw IllegalArgumentException("Cannot open selected video URI")
            }
            input.use { stream ->
                FileOutputStream(destFile).use { fos ->
                    val buf = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        val r = stream.read(buf)
                        if (r < 0) break
                        total += r
                        if (total > maxBytes) {
                            throw IllegalArgumentException("Media exceeds ${maxBytes / (1024 * 1024)} MB safety limit")
                        }
                        md.update(buf, 0, r)
                        fos.write(buf, 0, r)
                    }
                }
            }
            return toHexStringFast(md.digest())
        }

        private fun readUriOrFileBytes(context: Context, trimmed: String, maxBytes: Int): ByteArray = when {
            trimmed.startsWith("content://", ignoreCase = true) ||
                trimmed.startsWith("file://", ignoreCase = true) -> readUriBytes(context, Uri.parse(trimmed), maxBytes)
            trimmed.startsWith("/") -> {
                val f = File(trimmed)
                if (!f.exists() || f.length() > maxBytes) {
                    throw IllegalArgumentException("Local image file unavailable or too large")
                }
                f.readBytes()
            }
            else -> throw IllegalArgumentException("Only local Photo Picker or device media URIs are supported offline")
        }

        private fun readUriBytes(context: Context, uri: Uri, maxBytes: Int): ByteArray {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("Cannot open selected media URI")
            return stream.use { readBoundedBytes(it, maxBytes) }
        }

        private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
            val buffer = ByteArray(16 * 1024)
            val out = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("Media exceeds ${maxBytes / (1024 * 1024)} MB safety limit")
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }

        private fun toHexStringFast(bytes: ByteArray): String {
            val hexChars = CharArray(bytes.size * 2)
            val digits = "0123456789abcdef"
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                hexChars[i * 2] = digits[v ushr 4]
                hexChars[i * 2 + 1] = digits[v and 0x0F]
            }
            return String(hexChars)
        }

        private fun decodeBytesSafely(bytes: ByteArray, maxDim: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }

        private fun decodeLocalFileSafely(path: String, maxDim: Int): Bitmap? {
            val file = File(path)
            if (!file.exists()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeFile(path, opts)
        }

        private fun decodeUriSafely(context: Context, uri: Uri, maxDim: Int): Bitmap? {
            return runCatching {
                val bytes = readUriBytes(context, uri, MAX_LOCAL_IMAGE_BYTES)
                decodeBytesSafely(bytes, maxDim)
            }.getOrNull()
        }

        private fun computeInSampleSize(w: Int, h: Int, maxDim: Int): Int {
            var sample = 1
            while ((w / sample) > maxDim * 2 || (h / sample) > maxDim * 2) {
                sample *= 2
            }
            return sample
        }

        private fun scaleDownIfNeeded(bmp: Bitmap, maxDim: Int): Bitmap {
            val maxSide = max(bmp.width, bmp.height)
            if (maxSide <= maxDim) return bmp
            val scale = maxDim.toFloat() / maxSide.toFloat()
            val nw = (bmp.width * scale).toInt().coerceAtLeast(1)
            val nh = (bmp.height * scale).toInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(bmp, nw, nh, true)
        }
    }
}

@Suppress("DEPRECATION")
private class GifBackdropDecoder private constructor(
    private val movie: Movie,
    val width: Int,
    val height: Int,
    val durationMs: Int
) {
    private val frameBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(frameBitmap)

    fun renderFrameAt(timeMs: Int): Bitmap {
        frameBitmap.eraseColor(Color.BLACK)
        movie.setTime(timeMs.coerceIn(0, max(1, durationMs)))
        val scaleX = width.toFloat() / max(1, movie.width()).toFloat()
        val scaleY = height.toFloat() / max(1, movie.height()).toFloat()
        canvas.save()
        canvas.scale(scaleX, scaleY)
        movie.draw(canvas, 0f, 0f)
        canvas.restore()
        return frameBitmap
    }

    fun release() {
        if (!frameBitmap.isRecycled) frameBitmap.recycle()
    }

    companion object {
        fun open(path: String): GifBackdropDecoder? {
            val file = File(path)
            if (!file.exists()) return null
            val movie = FileInputStream(file).use { Movie.decodeStream(it) } ?: return null
            val rawW = movie.width().coerceAtLeast(1)
            val rawH = movie.height().coerceAtLeast(1)
            val maxSide = max(rawW, rawH)
            val scale = if (maxSide > 1280) 1280f / maxSide.toFloat() else 1f
            val w = (rawW * scale).toInt().coerceAtLeast(2)
            val h = (rawH * scale).toInt().coerceAtLeast(2)
            return GifBackdropDecoder(
                movie = movie,
                width = w,
                height = h,
                durationMs = movie.duration().coerceAtLeast(100)
            )
        }
    }
}

private class VideoBackdropDecoder private constructor(
    private val path: String,
    val decodeWidth: Int,
    val decodeHeight: Int,
    val displayAspectRatio: Float,
    val durationMs: Long
) {
    private val retriever = MediaMetadataRetriever().apply { setDataSource(path) }
    private val prefetchExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SonicForge-VideoBackdrop").apply { isDaemon = true }
    }
    private val lock = Any()
    private val maxCachedFrames = 8
    private val cache = Collections.synchronizedMap(
        object : LinkedHashMap<Long, Bitmap>(maxCachedFrames + 2, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bitmap>?): Boolean {
                if (size > maxCachedFrames) {
                    val bmp = eldest?.value
                    if (bmp != null && !bmp.isRecycled) {
                        bmp.recycle()
                    }
                    return true
                }
                return false
            }
        }
    )

    @Volatile
    private var released = false
    @Volatile
    private var pendingPrefetchBucket = Long.MIN_VALUE

    fun acquireFrameAt(bucketMs: Long, exactSync: Boolean): Bitmap? {
        if (released) return null
        val cached = synchronized(cache) { cache[bucketMs] }
        if (cached != null && !cached.isRecycled) {
            if (!exactSync) {
                schedulePrefetch(bucketMs + 33L)
            }
            return cached
        }

        if (exactSync) {
            val decoded = decodeFrameSync(bucketMs)
            if (decoded != null) {
                synchronized(cache) { cache[bucketMs] = decoded }
            }
            return decoded
        }

        // Async prefetch for non-blocking 60 FPS Preview; return closest cached frame immediately
        schedulePrefetch(bucketMs)
        synchronized(cache) {
            var nearest: Bitmap? = null
            var bestDist = Long.MAX_VALUE
            for ((k, bmp) in cache) {
                if (!bmp.isRecycled) {
                    val d = kotlin.math.abs(k - bucketMs)
                    if (d < bestDist) {
                        bestDist = d
                        nearest = bmp
                    }
                }
            }
            return nearest
        }
    }

    private fun schedulePrefetch(bucketMs: Long) {
        if (released || pendingPrefetchBucket == bucketMs) return
        val wrapped = ((bucketMs % max(100L, durationMs)) + max(100L, durationMs)) % max(100L, durationMs)
        synchronized(cache) {
            if (cache.containsKey(wrapped)) return
        }
        pendingPrefetchBucket = wrapped
        runCatching {
            prefetchExecutor.execute {
                if (released) return@execute
                val bmp = decodeFrameSync(wrapped)
                if (bmp != null) {
                    synchronized(cache) {
                        cache[wrapped] = bmp
                    }
                }
                if (pendingPrefetchBucket == wrapped) {
                    pendingPrefetchBucket = Long.MIN_VALUE
                }
            }
        }
    }

    private fun decodeFrameSync(bucketMs: Long): Bitmap? = synchronized(lock) {
        if (released) return null
        val timeUs = (bucketMs.coerceAtLeast(0L)) * 1000L
        val raw = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    decodeWidth,
                    decodeHeight
                )
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        }.getOrNull() ?: return null

        val converted = if (raw.config != Bitmap.Config.ARGB_8888 ||
            raw.width != decodeWidth ||
            raw.height != decodeHeight
        ) {
            val scaled = Bitmap.createScaledBitmap(raw, decodeWidth, decodeHeight, true)
            val argb = if (scaled.config == Bitmap.Config.ARGB_8888) {
                scaled
            } else {
                val cpy = scaled.copy(Bitmap.Config.ARGB_8888, false)
                if (scaled !== raw) scaled.recycle()
                cpy
            }
            if (raw !== argb) raw.recycle()
            argb
        } else {
            raw
        }
        return converted
    }

    fun release() {
        released = true
        runCatching { prefetchExecutor.shutdownNow() }
        synchronized(lock) {
            runCatching { retriever.release() }
        }
        synchronized(cache) {
            cache.values.forEach { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            cache.clear()
        }
    }

    companion object {
        fun open(path: String): VideoBackdropDecoder? {
            val file = File(path)
            if (!file.exists()) return null
            val probe = MediaMetadataRetriever()
            return try {
                probe.setDataSource(path)
                val w = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 720
                val h = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1280
                val rot = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val dur = probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
                val dispW = if (rot == 90 || rot == 270) h else w
                val dispH = if (rot == 90 || rot == 270) w else h
                val aspect = dispW.toFloat() / max(1, dispH).toFloat()
                val scale = min(1f, 1080f / max(1, max(dispW, dispH)).toFloat())
                val decW = ((dispW * scale).toInt().coerceAtLeast(64) / 2) * 2
                val decH = ((dispH * scale).toInt().coerceAtLeast(64) / 2) * 2
                VideoBackdropDecoder(
                    path = path,
                    decodeWidth = decW,
                    decodeHeight = decH,
                    displayAspectRatio = aspect,
                    durationMs = dur.coerceAtLeast(100L)
                )
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { probe.release() }
            }
        }
    }
}
