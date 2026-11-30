package com.example.platform.export

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import com.example.core.model.ExportSettings
import com.example.core.model.HardwareFpsSupport
import com.example.core.model.ResolutionTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Abstraction for hardware video capability probing so Compose/ViewModel tests
 * can verify disabled high-FPS chips deterministically without hardware codecs.
 */
interface HardwareVideoCapabilityProbe {
    suspend fun queryH264Support(
        width: Int,
        height: Int,
        fpsCandidates: List<Int> = ExportSettings.SUPPORTED_FPS_OPTIONS
    ): HardwareFpsSupport
}

/**
 * Queries Android's MediaCodecList + MediaCodecInfo.VideoCapabilities off the main thread
 * to verify exact hardware support for (width, height, fps) before allowing 60/90/120/144 FPS.
 */
object AndroidMediaCodecCapabilityProbe : HardwareVideoCapabilityProbe {

    private val cache = ConcurrentHashMap<String, HardwareFpsSupport>()

    override suspend fun queryH264Support(
        width: Int,
        height: Int,
        fpsCandidates: List<Int>
    ): HardwareFpsSupport = withContext(Dispatchers.IO) {
        val evenW = ResolutionTier.ensureEven(width)
        val evenH = ResolutionTier.ensureEven(height)
        val cacheKey = "${evenW}x${evenH}:${fpsCandidates.joinToString(",")}"
        cache[cacheKey]?.let { return@withContext it }

        val computed = runCatching {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val avcEncoders = codecList.codecInfos
                .filter { info ->
                    info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
                }
                .sortedBy { info ->
                    if (isHardwareEncoderCompat(info)) 0 else 1
                }

            var bestName = ""
            var bestCaps: MediaCodecInfo.VideoCapabilities? = null
            var bestScore = -1

            for (encoder in avcEncoders) {
                val videoCaps = runCatching {
                    encoder.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)?.videoCapabilities
                }.getOrNull() ?: continue

                val sizeSupported = runCatching {
                    videoCaps.isSizeSupported(evenW, evenH) || videoCaps.isSizeSupported(evenH, evenW)
                }.getOrDefault(false)
                val maxRateAtSize = if (sizeSupported) {
                    maxFrameRateForEitherOrientation(videoCaps, evenW, evenH) ?: 30
                } else 0
                val isHw = isHardwareEncoderCompat(encoder)
                val score = (if (isHw) 1000 else 0) + (if (sizeSupported) 500 else 0) + maxRateAtSize
                if (score > bestScore) {
                    bestScore = score
                    bestCaps = videoCaps
                    bestName = encoder.name
                }
            }

            if (bestCaps == null) {
                return@runCatching HardwareFpsSupport.baselineFallback(evenW, evenH, probing = false)
            }

            val caps = bestCaps
            val supportMap = LinkedHashMap<Int, Boolean>(fpsCandidates.size)
            for (fps in fpsCandidates) {
                val ok = runCatching {
                    caps.areSizeAndRateSupported(evenW, evenH, fps.toDouble()) ||
                        caps.areSizeAndRateSupported(evenH, evenW, fps.toDouble())
                }.getOrDefault(fps <= 30)
                supportMap[fps] = ok
            }
            val maxFps = maxFrameRateForEitherOrientation(caps, evenW, evenH)
                ?: supportMap.entries.filter { it.value }.maxOfOrNull { it.key }
                ?: 30

            HardwareFpsSupport(
                width = evenW,
                height = evenH,
                fpsSupport = supportMap,
                maxSupportedFps = maxFps.coerceAtLeast(30),
                encoderName = bestName,
                isProbing = false
            )
        }.getOrElse {
            HardwareFpsSupport.baselineFallback(evenW, evenH, probing = false)
        }

        cache[cacheKey] = computed
        computed
    }

    internal fun isHardwareEncoderCompat(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return !info.isSoftwareOnly
        }
        val lower = info.name.lowercase()
        return !lower.startsWith("omx.google.") &&
            !lower.startsWith("c2.android.") &&
            !lower.contains(".sw.")
    }

    private fun maxFrameRateForEitherOrientation(
        caps: MediaCodecInfo.VideoCapabilities,
        width: Int,
        height: Int
    ): Int? {
        val portrait = runCatching { caps.getSupportedFrameRatesFor(width, height).upper.roundToInt() }.getOrNull()
        val landscape = runCatching { caps.getSupportedFrameRatesFor(height, width).upper.roundToInt() }.getOrNull()
        return listOfNotNull(portrait, landscape).maxOrNull()
    }
}
