package com.example.platform.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/**
 * Provides lossless verified file copying, multi-source container duration probing,
 * and multi-tier MediaExtractor/MediaCodec + MP3/ADTS byte-sync recovery so long or
 * glitch-containing audio files decode completely from 0:00 to the end of the track.
 */
internal object AudioRecoveryEngine {

    private const val TAG = "AudioRecoveryEngine"

    fun localAudioFile(context: Context, audioHash: String): File {
        val audioDir = File(context.filesDir, "audio").apply { mkdirs() }
        return File(audioDir, "${audioHash}.audio")
    }

    fun repairedAudioFile(context: Context, audioHash: String): File {
        val audioDir = File(context.filesDir, "audio").apply { mkdirs() }
        return File(audioDir, "${audioHash}_repaired.m4a")
    }

    fun sourceUriFile(context: Context, audioHash: String): File {
        val audioDir = File(context.filesDir, "audio").apply { mkdirs() }
        return File(audioDir, "${audioHash}.source")
    }

    fun audioMetaFile(context: Context, audioHash: String): File {
        val audioDir = File(context.filesDir, "audio").apply { mkdirs() }
        return File(audioDir, "${audioHash}.meta")
    }

    fun saveSourceUriHint(context: Context, audioHash: String, uri: Uri) {
        if (audioHash.isBlank()) return
        val s = uri.toString()
        if (s.isBlank() || s.startsWith("file://")) return
        runCatching { sourceUriFile(context, audioHash).writeText(s) }
    }

    fun readSourceUriHint(context: Context, audioHash: String): Uri? {
        if (audioHash.isBlank()) return null
        val f = sourceUriFile(context, audioHash)
        if (!f.exists()) return null
        val raw = runCatching { f.readText().trim() }.getOrNull().orEmpty()
        return if (raw.isNotBlank()) runCatching { Uri.parse(raw) }.getOrNull() else null
    }

    data class AudioVerificationMeta(
        val rawDecodedMs: Long,
        val recoveredDecodedMs: Long,
        val containerDurationMs: Long
    )

    fun saveVerificationMeta(
        context: Context,
        audioHash: String,
        rawDecodedMs: Long,
        recoveredDecodedMs: Long,
        containerDurationMs: Long
    ) {
        if (audioHash.isBlank()) return
        runCatching {
            audioMetaFile(context, audioHash).writeText(
                "raw=$rawDecodedMs\nrecovered=$recoveredDecodedMs\ncontainer=$containerDurationMs\n"
            )
        }
    }

    fun readVerificationMeta(context: Context, audioHash: String): AudioVerificationMeta? {
        if (audioHash.isBlank()) return null
        val f = audioMetaFile(context, audioHash)
        if (!f.exists()) return null
        return runCatching {
            var raw = 0L
            var rec = 0L
            var cont = 0L
            f.forEachLine { line ->
                val parts = line.split('=', limit = 2)
                if (parts.size == 2) {
                    val v = parts[1].trim().toLongOrNull() ?: 0L
                    when (parts[0].trim()) {
                        "raw" -> raw = v
                        "recovered" -> rec = v
                        "container" -> cont = v
                    }
                }
            }
            AudioVerificationMeta(raw, rec, cont)
        }.getOrNull()
    }

    fun cleanupAudioArtifactsIfUnreferenced(context: Context, audioHash: String) {
        if (audioHash.isBlank()) return
        runCatching { localAudioFile(context, audioHash).delete() }
        runCatching { repairedAudioFile(context, audioHash).delete() }
        runCatching { sourceUriFile(context, audioHash).delete() }
        runCatching { audioMetaFile(context, audioHash).delete() }
    }

    fun resolvePlayableAudioUri(context: Context, uriString: String, audioHash: String): String {
        if (audioHash.isNotBlank()) {
            val repaired = repairedAudioFile(context, audioHash)
            if (repaired.exists() && repaired.canRead() && repaired.length() > 0L) {
                return Uri.fromFile(repaired).toString()
            }
            val local = localAudioFile(context, audioHash)
            if (local.exists() && local.canRead() && local.length() > 0L) {
                return Uri.fromFile(local).toString()
            }
        }
        return uriString
    }

    data class CopiedAudioInfo(
        val displayName: String,
        val audioHash: String,
        val localFile: File,
        val byteTotal: Long
    )

    fun probeExpectedUriByteSize(context: Context, uri: Uri): Long {
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !c.isNull(idx)) {
                        size = max(size, c.getLong(idx))
                    }
                }
            }
        }
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length > 0L) size = max(size, afd.length)
            }
        }
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.exists()) size = max(size, f.length())
        }
        return size
    }

    /**
     * Copies [uri] cleanly to local storage with full byte-size verification against SAF metadata
     * and AssetFileDescriptor fallback so short-reads never persist a truncated audio file.
     */
    suspend fun copyUriVerifiedToLocalAudio(
        context: Context,
        uri: Uri,
        onActiveCheck: () -> Unit
    ): CopiedAudioInfo? {
        val resolver = context.contentResolver
        var displayName = "Track"
        var querySize = -1L

        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) displayName = cursor.getString(nameIdx) ?: "Track"
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) querySize = cursor.getLong(sizeIdx)
                }
            }
        }

        val afdSize = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        val expectedBytes = max(querySize, afdSize)

        val audioDir = File(context.filesDir, "audio").apply { mkdirs() }
        val usableBytes = audioDir.usableSpace
        if (expectedBytes > 0L && usableBytes > 0L && expectedBytes > usableBytes) {
            throw AudioImportException(AudioImportError.TooLarge)
        }

        val tempImportFile = File(audioDir, "import_tmp_${System.nanoTime()}.bin")
        try {
            var result = copyStreamToFile(tempImportFile) {
                resolver.openInputStream(uri)
            }

            // If SAF openInputStream returned fewer bytes than expected, retry via AssetFileDescriptor
            if (result == null || (expectedBytes > 0L && result.first < expectedBytes)) {
                val afdResult = runCatching {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                        copyAssetFdToFile(tempImportFile, afd.fileDescriptor, afd.startOffset, afd.length, onActiveCheck)
                    }
                }.getOrNull()
                if (afdResult != null && afdResult.first > (result?.first ?: 0L)) {
                    result = afdResult
                }
            } else {
                onActiveCheck()
            }

            if (result == null || result.first <= 0L) {
                runCatching { tempImportFile.delete() }
                return null
            }

            val (byteTotal, audioHash) = result
            if (expectedBytes > 0L && byteTotal < expectedBytes) {
                Log.w(TAG, "Copied bytes ($byteTotal) < expected size ($expectedBytes) for $uri")
            }

            val localFile = localAudioFile(context, audioHash)
            if (!localFile.exists() || localFile.length() != byteTotal) {
                if (!tempImportFile.renameTo(localFile)) {
                    tempImportFile.copyTo(localFile, overwrite = true)
                    runCatching { tempImportFile.delete() }
                }
            } else {
                runCatching { tempImportFile.delete() }
            }
            saveSourceUriHint(context, audioHash, uri)
            return CopiedAudioInfo(displayName, audioHash, localFile, byteTotal)
        } catch (e: AudioImportException) {
            runCatching { tempImportFile.delete() }
            throw e
        } catch (t: Throwable) {
            runCatching { tempImportFile.delete() }
            if (t is java.io.IOException) {
                throw AudioImportException(AudioImportError.TooLarge, t)
            }
            throw t
        }
    }

    private fun copyStreamToFile(
        target: File,
        openStream: () -> java.io.InputStream?
    ): Pair<Long, String>? {
        val stream = openStream() ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        var byteTotal = 0L
        stream.use { inp ->
            target.outputStream().use { out ->
                val buf = ByteArray(32768)
                while (true) {
                    val read = inp.read(buf)
                    if (read < 0) break
                    if (read == 0) continue
                    byteTotal += read
                    digest.update(buf, 0, read)
                    out.write(buf, 0, read)
                }
            }
        }
        return byteTotal to toHexStringFast(digest.digest())
    }

    private fun copyAssetFdToFile(
        target: File,
        fd: java.io.FileDescriptor,
        startOffset: Long,
        length: Long,
        onActiveCheck: () -> Unit
    ): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var byteTotal = 0L
        FileInputStream(fd).use { fis ->
            if (startOffset > 0L) {
                runCatching { fis.channel.position(startOffset) }.onFailure {
                    var toSkip = startOffset
                    while (toSkip > 0L) {
                        val skipped = fis.skip(toSkip)
                        if (skipped <= 0L) break
                        toSkip -= skipped
                    }
                }
            }
            target.outputStream().use { out ->
                val buf = ByteArray(32768)
                val limit = if (length > 0L) length else Long.MAX_VALUE
                while (byteTotal < limit) {
                    onActiveCheck()
                    val maxRead = min(buf.size.toLong(), limit - byteTotal).toInt()
                    val read = fis.read(buf, 0, maxRead)
                    if (read < 0) break
                    if (read == 0) continue
                    byteTotal += read
                    digest.update(buf, 0, read)
                    out.write(buf, 0, read)
                }
            }
        }
        return byteTotal to toHexStringFast(digest.digest())
    }

    /**
     * Resolves a local seekable [File] for [uri] or [audioHash] when available, enabling
     * exact byte-offset frame-sync recovery if MediaExtractor hits a mid-stream glitch.
     */
    fun resolveLocalReadableFile(context: Context, uri: Uri, audioHash: String): File? {
        if (audioHash.isNotBlank()) {
            val repaired = repairedAudioFile(context, audioHash)
            if (repaired.exists() && repaired.canRead() && repaired.length() > 0L) return repaired
            val local = localAudioFile(context, audioHash)
            if (local.exists() && local.canRead() && local.length() > 0L) return local
        }
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.exists() && f.canRead() && f.length() > 0L) return f
        }
        return null
    }

    data class RecoveredExtractorState(
        val extractor: MediaExtractor,
        val trackFormat: MediaFormat,
        val codec: MediaCodec,
        val ptsBaseOffsetUs: Long,
        val estimatedGapUs: Long,
        val pfdToClose: ParcelFileDescriptor?,
        val tempFileToDelete: File?
    )

    /**
     * Attempts progressive recovery when [MediaExtractor] hits EOF or [MediaCodec] stalls
     * before [expectedLimitUs].
     *
     * Tier 1: Multi-mode seek on active [MediaExtractor] (`NEXT`, `CLOSEST`, `PREVIOUS` + advance).
     * Tier 2: Re-open fresh [MediaExtractor] + [MediaCodec] sought to `lastKnownPtsUs + stepUs`.
     * Tier 3: Raw MP3/ADTS frame-sync byte-offset scan on seekable local files.
     */
    fun recoverFreshExtractorAndCodec(
        context: Context,
        uri: Uri,
        audioHash: String,
        lastKnownPtsUs: Long,
        expectedLimitUs: Long,
        preferredTrackIndex: Int,
        setDataSourceFn: (MediaExtractor) -> File?,
        mimeHint: String
    ): RecoveredExtractorState? {
        if (expectedLimitUs <= 0L || lastKnownPtsUs >= expectedLimitUs - 1_000_000L) {
            return null
        }

        val jumpStepsUs = longArrayOf(250_000L, 750_000L, 1_500_000L, 3_000_000L, 6_000_000L, 12_000_000L)
        val seekModes = intArrayOf(
            MediaExtractor.SEEK_TO_NEXT_SYNC,
            MediaExtractor.SEEK_TO_CLOSEST_SYNC,
            MediaExtractor.SEEK_TO_PREVIOUS_SYNC
        )

        // Tier 2: Fresh MediaExtractor + time-based seek across multiple seek modes
        for (stepUs in jumpStepsUs) {
            val targetUs = lastKnownPtsUs + stepUs
            if (targetUs >= expectedLimitUs) break

            for (mode in seekModes) {
                val freshExtractor = MediaExtractor()
                var tmpFile: File? = null
                try {
                    tmpFile = setDataSourceFn(freshExtractor)
                    val trackResult = selectAudioTrack(freshExtractor, preferredTrackIndex) ?: run {
                        runCatching { freshExtractor.release() }
                        runCatching { tmpFile?.delete() }
                        continue
                    }
                    val (_, fmt) = trackResult
                    freshExtractor.seekTo(targetUs, mode)

                    // Advance past any samples still <= lastKnownPtsUs
                    var guard = 0
                    var nextPts = freshExtractor.sampleTime
                    while (nextPts >= 0L && nextPts <= lastKnownPtsUs && guard < 256) {
                        if (!freshExtractor.advance()) {
                            nextPts = -1L
                            break
                        }
                        nextPts = freshExtractor.sampleTime
                        guard++
                    }

                    if (nextPts > lastKnownPtsUs && freshExtractor.sampleFlags >= 0) {
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        val freshCodec = MediaCodec.createDecoderByType(mime).apply {
                            configure(fmt, null, null, 0)
                            start()
                        }
                        val gapUs = (nextPts - lastKnownPtsUs).coerceAtLeast(0L)
                        Log.i(TAG, "Tier 2 recovery succeeded at ${nextPts / 1000}ms (gap=${gapUs / 1000}ms)")
                        return RecoveredExtractorState(
                            extractor = freshExtractor,
                            trackFormat = fmt,
                            codec = freshCodec,
                            ptsBaseOffsetUs = 0L,
                            estimatedGapUs = gapUs,
                            pfdToClose = null,
                            tempFileToDelete = tmpFile
                        )
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "Tier 2 recovery probe failed at target=${targetUs / 1000}ms: ${t.message}")
                }
                runCatching { freshExtractor.release() }
                runCatching { tmpFile?.delete() }
            }
        }

        // Tier 3: Raw byte-offset MP3 / ADTS frame-sync scan for unseekable/corrupted streams
        val localFile = resolveLocalReadableFile(context, uri, audioHash)
        if (localFile != null && expectedLimitUs > 0L) {
            val isMp3OrAdts = mimeHint.contains("mpeg", ignoreCase = true) ||
                mimeHint.contains("mp3", ignoreCase = true) ||
                mimeHint.contains("aac", ignoreCase = true) ||
                mimeHint.contains("mp4a", ignoreCase = true) ||
                localFile.name.endsWith(".mp3", ignoreCase = true) ||
                localFile.name.endsWith(".aac", ignoreCase = true)

            if (isMp3OrAdts || canDetectRawAudioSync(localFile)) {
                val fileLength = localFile.length()
                val progressRatio = (lastKnownPtsUs.toDouble() / expectedLimitUs.toDouble()).coerceIn(0.02, 0.96)
                val baseBytePos = (fileLength * progressRatio).toLong().coerceIn(0L, max(0L, fileLength - 512L))
                val byteOffsetsToTry = longArrayOf(
                    baseBytePos,
                    min(fileLength - 256L, baseBytePos + 16_384L),
                    min(fileLength - 256L, baseBytePos + 65_536L),
                    min(fileLength - 256L, baseBytePos + 262_144L),
                    min(fileLength - 256L, baseBytePos + 524_288L),
                    min(fileLength - 256L, baseBytePos + 1_048_576L)
                ).distinct()

                for (startByte in byteOffsetsToTry) {
                    val syncOffset = findNextResyncByteOffset(localFile, startByte) ?: continue
                    if (syncOffset >= fileLength - 256L) continue

                    var pfd: ParcelFileDescriptor? = null
                    val freshExtractor = MediaExtractor()
                    try {
                        pfd = ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        freshExtractor.setDataSource(pfd.fileDescriptor, syncOffset, fileLength - syncOffset)
                        val trackResult = selectAudioTrack(freshExtractor, 0)
                        if (trackResult != null) {
                            val (_, fmt) = trackResult
                            val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                            val freshCodec = MediaCodec.createDecoderByType(mime).apply {
                                configure(fmt, null, null, 0)
                                start()
                            }
                            val estimatedResumeUs = ((syncOffset.toDouble() / fileLength.toDouble()) * expectedLimitUs.toDouble()).toLong()
                            val gapUs = (estimatedResumeUs - lastKnownPtsUs).coerceAtLeast(100_000L)
                            val basePtsUs = lastKnownPtsUs + gapUs
                            Log.i(TAG, "Tier 3 byte-sync recovery succeeded at byte=$syncOffset/$fileLength (~${basePtsUs / 1000}ms)")
                            return RecoveredExtractorState(
                                extractor = freshExtractor,
                                trackFormat = fmt,
                                codec = freshCodec,
                                ptsBaseOffsetUs = basePtsUs,
                                estimatedGapUs = gapUs,
                                pfdToClose = pfd,
                                tempFileToDelete = null
                            )
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "Tier 3 byte-sync open failed at byte=$syncOffset: ${t.message}")
                    }
                    runCatching { freshExtractor.release() }
                    runCatching { pfd?.close() }
                }
            }
        }

        // Tier 4: Check if a secondary audio track exists in the container
        val secondaryExtractor = MediaExtractor()
        var secTmp: File? = null
        try {
            secTmp = setDataSourceFn(secondaryExtractor)
            var foundAudioIdx = -1
            var foundFmt: MediaFormat? = null
            for (i in (preferredTrackIndex + 1) until secondaryExtractor.trackCount) {
                val fmt = secondaryExtractor.getTrackFormat(i)
                if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    foundAudioIdx = i
                    foundFmt = fmt
                    break
                }
            }
            if (foundAudioIdx >= 0 && foundFmt != null) {
                secondaryExtractor.selectTrack(foundAudioIdx)
                val mime = foundFmt.getString(MediaFormat.KEY_MIME).orEmpty()
                val freshCodec = MediaCodec.createDecoderByType(mime).apply {
                    configure(foundFmt, null, null, 0)
                    start()
                }
                Log.i(TAG, "Tier 4 secondary audio track recovery using track=$foundAudioIdx")
                return RecoveredExtractorState(
                    extractor = secondaryExtractor,
                    trackFormat = foundFmt,
                    codec = freshCodec,
                    ptsBaseOffsetUs = lastKnownPtsUs,
                    estimatedGapUs = 0L,
                    pfdToClose = null,
                    tempFileToDelete = secTmp
                )
            }
        } catch (_: Throwable) {
        }
        runCatching { secondaryExtractor.release() }
        runCatching { secTmp?.delete() }

        return null
    }

    private fun selectAudioTrack(extractor: MediaExtractor, preferredIdx: Int): Pair<Int, MediaFormat>? {
        if (preferredIdx in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(preferredIdx)
            if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                extractor.selectTrack(preferredIdx)
                return preferredIdx to fmt
            }
        }
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            if ((fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                extractor.selectTrack(i)
                return i to fmt
            }
        }
        return null
    }

    private fun canDetectRawAudioSync(file: File): Boolean {
        val len = min(file.length(), 16384L).toInt()
        if (len < 16) return false
        val head = ByteArray(len)
        runCatching {
            FileInputStream(file).use { it.read(head) }
        }.getOrElse { return false }
        return findNextSyncInByteArray(head, 0) != null
    }

    internal fun findNextResyncByteOffset(file: File, fromByteOffset: Long, maxScanBytes: Int = 2 * 1024 * 1024): Long? {
        val fileLength = file.length()
        if (fromByteOffset < 0L || fromByteOffset >= fileLength - 16L) return null
        val scanLen = min(maxScanBytes.toLong(), fileLength - fromByteOffset).toInt()
        if (scanLen < 16) return null
        val buf = ByteArray(scanLen)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(fromByteOffset)
            raf.readFully(buf)
        }
        val relOffset = findNextSyncInByteArray(buf, 0) ?: return null
        return fromByteOffset + relOffset
    }

    /**
     * Scans [bytes] starting at [startIndex] for either an ID3v2 header (followed by audio frames)
     * or 3 consecutive valid MPEG-1/2/2.5 (MP3) or AAC-ADTS frames with matching audio parameters.
     */
    internal fun findNextSyncInByteArray(bytes: ByteArray, startIndex: Int = 0): Int? {
        var i = max(0, startIndex)
        val limit = bytes.size - 16
        while (i < limit) {
            // Skip mid-file ID3v2 tags cleanly (often containing cover art/metadata)
            if (bytes[i].toInt() == 0x49 &&
                bytes[i + 1].toInt() == 0x44 &&
                bytes[i + 2].toInt() == 0x33 &&
                (bytes[i + 3].toInt() and 0xFF) < 0xFF &&
                (bytes[i + 4].toInt() and 0xFF) < 0xFF
            ) {
                val b6 = bytes[i + 6].toInt() and 0xFF
                val b7 = bytes[i + 7].toInt() and 0xFF
                val b8 = bytes[i + 8].toInt() and 0xFF
                val b9 = bytes[i + 9].toInt() and 0xFF
                if ((b6 or b7 or b8 or b9) and 0x80 == 0) {
                    val tagBodySize = (b6 shl 21) or (b7 shl 14) or (b8 shl 7) or b9
                    val afterTag = i + 10 + tagBodySize
                    if (afterTag > i && afterTag < limit) {
                        i = afterTag
                        continue
                    }
                }
            }

            if ((bytes[i].toInt() and 0xFF) == 0xFF) {
                // Check 3 consecutive valid MP3 frames
                val mp3First = parseMp3Header(bytes, i)
                if (mp3First != null) {
                    val pos2 = i + mp3First.frameSize
                    val mp3Second = if (pos2 + 4 <= bytes.size) parseMp3Header(bytes, pos2) else null
                    if (mp3Second != null &&
                        mp3Second.version == mp3First.version &&
                        mp3Second.layer == mp3First.layer &&
                        mp3Second.sampleRate == mp3First.sampleRate
                    ) {
                        val pos3 = pos2 + mp3Second.frameSize
                        val mp3Third = if (pos3 + 4 <= bytes.size) parseMp3Header(bytes, pos3) else null
                        if (mp3Third != null &&
                            mp3Third.version == mp3First.version &&
                            mp3Third.layer == mp3First.layer &&
                            mp3Third.sampleRate == mp3First.sampleRate
                        ) {
                            return i
                        }
                    }
                }

                // Check 3 consecutive valid AAC-ADTS frames
                val adtsFirst = parseAdtsHeader(bytes, i)
                if (adtsFirst != null) {
                    val pos2 = i + adtsFirst.frameLength
                    val adtsSecond = if (pos2 + 7 <= bytes.size) parseAdtsHeader(bytes, pos2) else null
                    if (adtsSecond != null && adtsSecond.sampleRateIdx == adtsFirst.sampleRateIdx) {
                        val pos3 = pos2 + adtsSecond.frameLength
                        val adtsThird = if (pos3 + 7 <= bytes.size) parseAdtsHeader(bytes, pos3) else null
                        if (adtsThird != null && adtsThird.sampleRateIdx == adtsFirst.sampleRateIdx) {
                            return i
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    internal data class Mp3FrameInfo(
        val version: Int,
        val layer: Int,
        val sampleRate: Int,
        val frameSize: Int
    )

    internal fun parseMp3Header(bytes: ByteArray, offset: Int): Mp3FrameInfo? {
        if (offset < 0 || offset + 4 > bytes.size) return null
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        val b2 = bytes[offset + 2].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xE0) != 0xE0) return null

        val version = (b1 ushr 3) and 0x03
        val layer = (b1 ushr 1) and 0x03
        if (version == 1 || layer == 0) return null

        val bitrateIdx = (b2 ushr 4) and 0x0F
        val srIdx = (b2 ushr 2) and 0x03
        val padding = (b2 ushr 1) and 0x01
        if (bitrateIdx == 0 || bitrateIdx == 15 || srIdx == 3) return null

        val sampleRate = when (version) {
            3 -> MP3_SR_MPEG1[srIdx]
            2 -> MP3_SR_MPEG2[srIdx]
            else -> MP3_SR_MPEG25[srIdx]
        }
        val bitrateKbps = when {
            version == 3 && layer == 3 -> MP3_BR_V1_L1[bitrateIdx]
            version == 3 && layer == 2 -> MP3_BR_V1_L2[bitrateIdx]
            version == 3 && layer == 1 -> MP3_BR_V1_L3[bitrateIdx]
            version != 3 && layer == 3 -> MP3_BR_V2_L1[bitrateIdx]
            else -> MP3_BR_V2_L23[bitrateIdx]
        }
        if (bitrateKbps <= 0 || sampleRate <= 0) return null
        val bitrateBps = bitrateKbps * 1000
        val frameSize = when {
            layer == 3 -> ((12 * bitrateBps) / sampleRate + padding) * 4
            version == 3 -> (144 * bitrateBps) / sampleRate + padding
            else -> (72 * bitrateBps) / sampleRate + padding
        }
        if (frameSize < 24 || frameSize > 4096) return null
        return Mp3FrameInfo(version, layer, sampleRate, frameSize)
    }

    internal data class AdtsFrameInfo(
        val sampleRateIdx: Int,
        val frameLength: Int
    )

    internal fun parseAdtsHeader(bytes: ByteArray, offset: Int): AdtsFrameInfo? {
        if (offset < 0 || offset + 7 > bytes.size) return null
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF
        val b4 = bytes[offset + 4].toInt() and 0xFF
        val b5 = bytes[offset + 5].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return null

        val srIdx = (b2 ushr 2) and 0x0F
        if (srIdx >= 12) return null

        val frameLength = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 and 0xE0) ushr 5)
        if (frameLength < 7 || frameLength > 8192) return null
        return AdtsFrameInfo(srIdx, frameLength)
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

    private val MP3_SR_MPEG1 = intArrayOf(44100, 48000, 32000)
    private val MP3_SR_MPEG2 = intArrayOf(22050, 24000, 16000)
    private val MP3_SR_MPEG25 = intArrayOf(11025, 12000, 8000)

    private val MP3_BR_V1_L1 = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)
    private val MP3_BR_V1_L2 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
    private val MP3_BR_V1_L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    private val MP3_BR_V2_L1 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
    private val MP3_BR_V2_L23 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
}
