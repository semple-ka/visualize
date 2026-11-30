package com.example.data.local

import com.example.core.engine.ParticleState
import com.example.core.model.BackdropEffectsConfig
import com.example.core.model.BackdropMode
import com.example.core.model.CanvasLoopMode
import com.example.core.model.CanvasSegmentConfig
import com.example.core.model.CoverFitMode
import com.example.core.model.FeatureTimelineV2
import com.example.core.model.ForegroundBlendMode
import com.example.core.model.FormatPreset
import com.example.core.model.KeyframeItem
import com.example.core.model.LicenseRecord
import com.example.core.model.LimiterConfig
import com.example.core.model.MappingCurve
import com.example.core.model.MappingItem
import com.example.core.model.MappingSource
import com.example.core.model.MappingTarget
import com.example.core.model.ProjectState
import com.example.core.model.SceneCatalog
import com.example.core.model.SceneRenderSnapshot
import com.example.core.model.SyncStatus
import com.example.core.model.TemplateKind
import com.example.core.model.TemplateVariant
import com.example.core.model.TimelineFrame
import com.example.core.model.TwoDTemplateConfig
import com.example.core.model.VisualMode
import org.json.JSONArray
import org.json.JSONObject

object JsonCodec {

    fun mappingsToJson(list: List<MappingItem>): String {
        val arr = JSONArray()
        for (m in list) {
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("source", m.source.name)
                put("target", m.target.name)
                put("min", m.min.toDouble())
                put("max", m.max.toDouble())
                put("curve", m.curve.name)
                put("threshold", m.threshold.toDouble())
                put("enabled", m.enabled)
            })
        }
        return arr.toString()
    }

    fun mappingsFromJson(raw: String): List<MappingItem> {
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        val out = ArrayList<MappingItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                MappingItem(
                    id = o.optString("id", "m_$i"),
                    source = MappingSource.entries.firstOrNull { it.name == o.optString("source") } ?: MappingSource.BASS,
                    target = MappingTarget.entries.firstOrNull { it.name == o.optString("target") } ?: MappingTarget.SCALE,
                    min = o.optDouble("min", 0.0).toFloat(),
                    max = o.optDouble("max", 1.0).toFloat(),
                    curve = MappingCurve.entries.firstOrNull { it.name == o.optString("curve") } ?: MappingCurve.EASE_OUT,
                    threshold = o.optDouble("threshold", 0.05).toFloat(),
                    enabled = o.optBoolean("enabled", true)
                )
            )
        }
        return out
    }

    fun keyframesToJson(list: List<KeyframeItem>): String {
        val arr = JSONArray()
        for (k in list) {
            arr.put(JSONObject().apply {
                put("id", k.id)
                put("timestampMs", k.timestampMs)
                put("sceneId", k.sceneId)
                put("intensity", k.intensity.toDouble())
            })
        }
        return arr.toString()
    }

    fun keyframesFromJson(raw: String): List<KeyframeItem> {
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        val out = ArrayList<KeyframeItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                KeyframeItem(
                    id = o.optString("id", "kf_$i"),
                    timestampMs = o.optLong("timestampMs", 0L),
                    sceneId = o.optString("sceneId", "neon_tunnel"),
                    intensity = o.optDouble("intensity", 1.0).toFloat()
                )
            )
        }
        return out
    }

    fun licensesToJson(list: List<LicenseRecord>): String {
        val arr = JSONArray()
        for (l in list) {
            arr.put(JSONObject().apply {
                put("assetId", l.assetId)
                put("license", l.license)
                put("source", l.source)
            })
        }
        return arr.toString()
    }

    fun licensesFromJson(raw: String): List<LicenseRecord> {
        if (raw.isBlank()) return ProjectState.defaultLicenses()
        val arr = JSONArray(raw)
        val out = ArrayList<LicenseRecord>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                LicenseRecord(
                    assetId = o.optString("assetId"),
                    license = o.optString("license"),
                    source = o.optString("source")
                )
            )
        }
        return out
    }

    fun sceneSnapshotToJson(snapshot: SceneRenderSnapshot): String = JSONObject().apply {
        put("sceneId", snapshot.sceneId)
        put("visualMode", snapshot.visualMode.name)
        put("backdropMode", snapshot.backdropMode.name)
        put("customBackdropUri", snapshot.customBackdropUri)
        put("customBackdropLocalPath", snapshot.customBackdropLocalPath)
        put("customBackdropHash", snapshot.customBackdropHash)
        put("backdropOpacity", snapshot.backdropOpacity.toDouble())
        put("foregroundBlendMode", snapshot.foregroundBlendMode.name)
        put("dropShadowStrength", snapshot.dropShadowStrength.toDouble())
        put("fogDensity", snapshot.fogDensity.toDouble())
        put("bloomIntensity", snapshot.bloomIntensity.toDouble())
        put("vignetteIntensity", snapshot.vignetteIntensity.toDouble())
        val tc = snapshot.templateConfig
        put("templateConfig", JSONObject().apply {
            put("templateKind", tc.templateKind.name)
            put("variant", tc.variant.name)
            put("sizeScale", tc.sizeScale.toDouble())
            put("sensitivity", tc.sensitivity.toDouble())
            put("intensity", tc.intensity.toDouble())
            put("offsetX", tc.offsetX.toDouble())
            put("offsetY", tc.offsetY.toDouble())
            put("rotationDeg", tc.rotationDeg.toDouble())
            put("coverFit", tc.coverFit.name)
            put("plateEnabled", tc.plateEnabled)
            put("coverImageUri", tc.coverImageUri)
            put("coverImageLocalPath", tc.coverImageLocalPath)
            put("coverImageHash", tc.coverImageHash)
            put("accentHex", tc.accentHex)
        })
        val fx = snapshot.backdropEffects
        put("backdropEffects", JSONObject().apply {
            put("dimFraction", fx.dimFraction.toDouble())
            put("blackAndWhite", fx.blackAndWhite)
            put("negative", fx.negative)
            put("brightness", fx.brightness.toDouble())
            put("contrast", fx.contrast.toDouble())
            put("saturation", fx.saturation.toDouble())
            put("blurPx", fx.blurPx.toDouble())
            put("solidColorHex", fx.solidColorHex)
            put("gradientTopHex", fx.gradientTopHex)
            put("gradientBottomHex", fx.gradientBottomHex)
            put("customMediaFit", fx.customMediaFit.name)
            put("backdropVideoMuted", fx.backdropVideoMuted)
        })
        put("sourceVideoBackdropUri", snapshot.sourceVideoBackdropUri)
        put("sourceVideoBackdropLocalPath", snapshot.sourceVideoBackdropLocalPath)
        put("sourceVideoBackdropHash", snapshot.sourceVideoBackdropHash)
    }.toString()

    fun sceneSnapshotFromJson(raw: String, fallbackSceneId: String = SceneCatalog.DEFAULT_SCENE_ID): SceneRenderSnapshot {
        val inferredMode = SceneCatalog.find(fallbackSceneId).mode
        if (raw.isBlank() || raw == "{}") return SceneRenderSnapshot(sceneId = fallbackSceneId, visualMode = inferredMode)
        return runCatching {
            val o = JSONObject(raw)
            val resolvedSceneId = SceneCatalog.migrateRetiredSceneId(
                o.optString("sceneId", fallbackSceneId).ifBlank { fallbackSceneId }
            ).first
            val resolvedMode = VisualMode.entries.firstOrNull { it.name == o.optString("visualMode") }
                ?: SceneCatalog.find(resolvedSceneId).mode
            val tObj = o.optJSONObject("templateConfig")
            val defaultKind = TemplateKind.fromSceneId(resolvedSceneId) ?: TemplateKind.BLOB
            val templateConfig = if (tObj != null) {
                TwoDTemplateConfig(
                    templateKind = TemplateKind.entries.firstOrNull { it.name == tObj.optString("templateKind") }
                        ?: defaultKind,
                    variant = TemplateVariant.entries.firstOrNull { it.name == tObj.optString("variant") }
                        ?: TemplateVariant.V1_FRINGE,
                    sizeScale = tObj.optDouble("sizeScale", 1.0).toFloat().coerceIn(0.5f, 2.0f),
                    sensitivity = tObj.optDouble("sensitivity", 1.0).toFloat().coerceIn(0.5f, 2.0f),
                    intensity = tObj.optDouble("intensity", 1.0).toFloat().coerceIn(0.5f, 1.5f),
                    offsetX = tObj.optDouble("offsetX", 0.0).toFloat().coerceIn(-0.6f, 0.6f),
                    offsetY = tObj.optDouble("offsetY", 0.0).toFloat().coerceIn(-0.75f, 0.75f),
                    rotationDeg = tObj.optDouble("rotationDeg", 0.0).toFloat().coerceIn(-180f, 180f),
                    coverFit = CoverFitMode.entries.firstOrNull { it.name == tObj.optString("coverFit") }
                        ?: CoverFitMode.CONTAIN,
                    plateEnabled = tObj.optBoolean("plateEnabled", true),
                    coverImageUri = tObj.optString("coverImageUri", ""),
                    coverImageLocalPath = tObj.optString("coverImageLocalPath", ""),
                    coverImageHash = tObj.optString("coverImageHash", ""),
                    accentHex = tObj.optLong("accentHex", 0xFF00E5FF)
                )
            } else {
                TwoDTemplateConfig(templateKind = defaultKind)
            }
            val fxObj = o.optJSONObject("backdropEffects")
            val backdropEffects = if (fxObj != null) {
                BackdropEffectsConfig(
                    dimFraction = fxObj.optDouble("dimFraction", 0.25).toFloat().coerceIn(0f, 0.80f),
                    blackAndWhite = fxObj.optBoolean("blackAndWhite", false),
                    negative = fxObj.optBoolean("negative", false),
                    brightness = fxObj.optDouble("brightness", 0.0).toFloat().coerceIn(-0.4f, 0.4f),
                    contrast = fxObj.optDouble("contrast", 1.0).toFloat().coerceIn(0.5f, 1.8f),
                    saturation = fxObj.optDouble("saturation", 1.0).toFloat().coerceIn(0.0f, 2.0f),
                    blurPx = fxObj.optDouble("blurPx", 0.0).toFloat().coerceIn(0f, 8f),
                    solidColorHex = fxObj.optLong("solidColorHex", 0xFF0B1426),
                    gradientTopHex = fxObj.optLong("gradientTopHex", 0xFF042A4A),
                    gradientBottomHex = fxObj.optLong("gradientBottomHex", 0xFF07101F),
                    customMediaFit = CoverFitMode.entries.firstOrNull { it.name == fxObj.optString("customMediaFit") }
                        ?: CoverFitMode.CROP,
                    backdropVideoMuted = fxObj.optBoolean("backdropVideoMuted", true)
                )
            } else {
                BackdropEffectsConfig()
            }
            SceneRenderSnapshot(
                sceneId = resolvedSceneId,
                visualMode = resolvedMode,
                backdropMode = BackdropMode.entries.firstOrNull { it.name == o.optString("backdropMode") }
                    ?: BackdropMode.PROCEDURAL_GUNUNGAN,
                customBackdropUri = o.optString("customBackdropUri", ""),
                customBackdropLocalPath = o.optString("customBackdropLocalPath", ""),
                customBackdropHash = o.optString("customBackdropHash", ""),
                backdropOpacity = o.optDouble("backdropOpacity", 0.88).toFloat().coerceIn(0f, 1f),
                foregroundBlendMode = ForegroundBlendMode.entries.firstOrNull { it.name == o.optString("foregroundBlendMode") }
                    ?: ForegroundBlendMode.GROUNDED_SHADOW,
                dropShadowStrength = o.optDouble("dropShadowStrength", 0.65).toFloat().coerceIn(0f, 1f),
                fogDensity = o.optDouble("fogDensity", 0.55).toFloat().coerceIn(0f, 1f),
                bloomIntensity = o.optDouble("bloomIntensity", 0.65).toFloat().coerceIn(0f, 1f),
                vignetteIntensity = o.optDouble("vignetteIntensity", 0.42).toFloat().coerceIn(0f, 1f),
                templateConfig = templateConfig,
                backdropEffects = backdropEffects,
                sourceVideoBackdropUri = o.optString("sourceVideoBackdropUri", ""),
                sourceVideoBackdropLocalPath = o.optString("sourceVideoBackdropLocalPath", ""),
                sourceVideoBackdropHash = o.optString("sourceVideoBackdropHash", "")
            )
        }.getOrElse { SceneRenderSnapshot(sceneId = fallbackSceneId, visualMode = inferredMode) }
    }

    fun timelineToJson(t: FeatureTimelineV2): String {
        val sb = StringBuilder(256 + t.beatGrid.size * 10 + t.frames.size * 84)
        sb.append("{\"schemaVersion\":").append(t.schemaVersion)
        sb.append(",\"analysisVersion\":").append(t.analysisVersion)
        sb.append(",\"audioHash\":").append(JSONObject.quote(t.audioHash))
        sb.append(",\"sampleRate\":").append(t.sampleRate)
        sb.append(",\"hopSize\":").append(t.hopSize)
        sb.append(",\"hopSeconds\":").append(t.hopSeconds)
        sb.append(",\"durationSeconds\":").append(t.durationSeconds)
        sb.append(",\"bpmEstimate\":").append(t.bpmEstimate)
        sb.append(",\"peakClipCount\":").append(t.peakClipCount)

        sb.append(",\"beatGrid\":[")
        for (i in t.beatGrid.indices) {
            if (i > 0) sb.append(',')
            sb.append(t.beatGrid[i])
        }
        sb.append("],\"frames\":[")
        for (i in t.frames.indices) {
            if (i > 0) sb.append(',')
            val f = t.frames[i]
            sb.append('[')
                .append(f.t).append(',')
                .append(f.bass).append(',')
                .append(f.lowMid).append(',')
                .append(f.mid).append(',')
                .append(f.highMid).append(',')
                .append(f.treble).append(',')
                .append(f.energy).append(',')
                .append(f.flux).append(',')
                .append(if (f.beat) 1 else 0).append(',')
                .append(if (f.kick) 1 else 0).append(',')
                .append(if (f.snare) 1 else 0).append(',')
                .append(f.rms).append(',')
                .append(f.bpm).append(',')
                .append(if (f.inBeatGrid) 1 else 0)
                .append(']')
        }
        sb.append("]}")
        return sb.toString()
    }

    fun timelineFromJson(raw: String): FeatureTimelineV2 {
        val root = JSONObject(raw)
        val gridArr = root.getJSONArray("beatGrid")
        val beatGrid = ArrayList<Float>(gridArr.length())
        for (i in 0 until gridArr.length()) beatGrid.add(gridArr.getDouble(i).toFloat())

        val framesArr = root.getJSONArray("frames")
        val frames = ArrayList<TimelineFrame>(framesArr.length())
        for (i in 0 until framesArr.length()) {
            val a = framesArr.getJSONArray(i)
            frames.add(
                TimelineFrame(
                    t = a.getDouble(0).toFloat(),
                    bass = a.getDouble(1).toFloat(),
                    lowMid = a.getDouble(2).toFloat(),
                    mid = a.getDouble(3).toFloat(),
                    highMid = a.getDouble(4).toFloat(),
                    treble = a.getDouble(5).toFloat(),
                    energy = a.getDouble(6).toFloat(),
                    flux = a.getDouble(7).toFloat(),
                    beat = a.getInt(8) == 1,
                    kick = a.getInt(9) == 1,
                    snare = a.getInt(10) == 1,
                    rms = a.getDouble(11).toFloat(),
                    bpm = a.getDouble(12).toFloat(),
                    inBeatGrid = a.getInt(13) == 1
                )
            )
        }
        return FeatureTimelineV2(
            schemaVersion = root.optInt("schemaVersion", 2),
            analysisVersion = root.optInt("analysisVersion", 1),
            audioHash = root.getString("audioHash"),
            sampleRate = root.optInt("sampleRate", 48000),
            hopSize = root.optInt("hopSize", 1024),
            hopSeconds = root.optDouble("hopSeconds", 1024.0 / 48000.0).toFloat(),
            durationSeconds = root.optDouble("durationSeconds", 0.0).toFloat(),
            bpmEstimate = root.optDouble("bpmEstimate", 120.0).toFloat(),
            peakClipCount = root.optInt("peakClipCount", 0),
            beatGrid = beatGrid,
            frames = frames
        )
    }

    fun floatListToJson(list: List<Float>): String {
        val arr = JSONArray()
        list.forEach { arr.put(it.toDouble()) }
        return arr.toString()
    }

    fun floatListFromJson(raw: String): List<Float> {
        val arr = JSONArray(raw)
        return List(arr.length()) { i -> arr.getDouble(i).toFloat() }
    }

    fun particlesToJson(list: List<ParticleState>): String {
        val arr = JSONArray()
        for (p in list) {
            if (p.life <= 0f) continue
            arr.put(JSONArray().apply {
                put(p.x.toDouble()); put(p.y.toDouble()); put(p.z.toDouble())
                put(p.vx.toDouble()); put(p.vy.toDouble()); put(p.vz.toDouble())
                put(p.life.toDouble()); put(p.maxLife.toDouble()); put(p.size.toDouble())
            })
        }
        return arr.toString()
    }

    fun particlesFromJson(raw: String): List<ParticleState> {
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        return List(arr.length()) { i ->
            val a = arr.getJSONArray(i)
            ParticleState(
                x = a.getDouble(0).toFloat(),
                y = a.getDouble(1).toFloat(),
                z = a.getDouble(2).toFloat(),
                vx = a.getDouble(3).toFloat(),
                vy = a.getDouble(4).toFloat(),
                vz = a.getDouble(5).toFloat(),
                life = a.getDouble(6).toFloat(),
                maxLife = a.getDouble(7).toFloat(),
                size = a.getDouble(8).toFloat()
            )
        }
    }

    fun ProjectEntity.toDomain(): ProjectState = ProjectState(
        schemaVersion = 2,
        id = id,
        ownerId = ownerId,
        title = title,
        audioHash = audioHash,
        audioUri = audioUri,
        durationMs = durationMs,
        formatPreset = FormatPreset.entries.firstOrNull { it.name == formatPreset } ?: FormatPreset.CANVAS,
        seed = seed,
        resolutionWidth = resolutionWidth,
        resolutionHeight = resolutionHeight,
        fps = fps,
        activeSceneId = SceneCatalog.migrateRetiredSceneId(activeSceneId).first,
        renderSnapshot = sceneSnapshotFromJson(
            sceneSnapshotJson,
            fallbackSceneId = SceneCatalog.migrateRetiredSceneId(activeSceneId).first
        ).let { snap ->
            val migrated = SceneCatalog.migrateRetiredSceneId(activeSceneId).first
            snap.copy(sceneId = migrated, visualMode = SceneCatalog.find(migrated).mode)
        },
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        canvasSegment = CanvasSegmentConfig(
            startMs = canvasStartMs,
            durationMs = canvasDurationMs,
            loopMode = CanvasLoopMode.entries.firstOrNull { it.name == canvasLoopMode } ?: CanvasLoopMode.CONTINUOUS_LOOP,
            includeAudio = canvasIncludeAudio
        ),
        limiterConfig = LimiterConfig(
            enabled = limiterEnabled,
            maxFlashesPerSecond = 2,
            reducedMotionAutoEnabled = reducedMotionAutoEnabled
        ),
        latencyOffsetMs = latencyOffsetMs,
        rightsDeclared = rightsDeclared,
        mappings = mappingsFromJson(mappingsJson),
        keyframes = keyframesFromJson(keyframesJson),
        licenses = licensesFromJson(licensesJson),
        version = version,
        syncStatus = SyncStatus.entries.firstOrNull { it.name == syncStatus } ?: SyncStatus.SYNCED,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs
    )

    fun ProjectState.toEntity(dirty: Boolean): ProjectEntity = ProjectEntity(
        id = id,
        ownerId = ownerId,
        title = title,
        audioHash = audioHash,
        audioUri = audioUri,
        durationMs = durationMs,
        formatPreset = formatPreset.name,
        seed = seed,
        resolutionWidth = resolutionWidth,
        resolutionHeight = resolutionHeight,
        fps = fps,
        activeSceneId = activeSceneId,
        sceneSnapshotJson = sceneSnapshotToJson(renderSnapshot.copy(sceneId = activeSceneId)),
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        canvasStartMs = canvasSegment.startMs,
        canvasDurationMs = canvasSegment.durationMs,
        canvasLoopMode = canvasSegment.loopMode.name,
        canvasIncludeAudio = canvasSegment.includeAudio,
        limiterEnabled = limiterConfig.enabled,
        reducedMotionAutoEnabled = limiterConfig.reducedMotionAutoEnabled,
        latencyOffsetMs = latencyOffsetMs,
        rightsDeclared = rightsDeclared,
        mappingsJson = mappingsToJson(mappings),
        keyframesJson = keyframesToJson(keyframes),
        licensesJson = licensesToJson(licenses),
        version = version,
        syncStatus = syncStatus.name,
        dirty = dirty,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
        deleted = false
    )
}
