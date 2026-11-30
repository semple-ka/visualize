package com.example.core.model

enum class PlanTier(val displayKey: String) {
    FREE_BETA("free_beta"),
    PRODUCER("producer"),
    STUDIO("studio")
}

data class PlanQuotaConfig(
    val tier: PlanTier,
    val maxProjects: Int,
    val maxExportsPerMonth: Int,
    val maxCanvasExportsPerMonth: Int,
    val maxStandardHeightPx: Int,
    val watermarkOnStandard: Boolean,
    val watermarkOnCanvas: Boolean,
    val maxStorageBytes: Long,
    val stemsEnabled: Boolean,
    val comingSoon: Boolean
)

object PlanConfigs {
    val freeBeta = PlanQuotaConfig(
        tier = PlanTier.FREE_BETA,
        maxProjects = Int.MAX_VALUE,
        maxExportsPerMonth = Int.MAX_VALUE,
        maxCanvasExportsPerMonth = Int.MAX_VALUE,
        maxStandardHeightPx = 2160,
        watermarkOnStandard = false,
        watermarkOnCanvas = false,
        maxStorageBytes = Long.MAX_VALUE,
        stemsEnabled = true,
        comingSoon = false
    )

    val producer = PlanQuotaConfig(
        tier = PlanTier.PRODUCER,
        maxProjects = Int.MAX_VALUE,
        maxExportsPerMonth = Int.MAX_VALUE,
        maxCanvasExportsPerMonth = Int.MAX_VALUE,
        maxStandardHeightPx = 2160,
        watermarkOnStandard = false,
        watermarkOnCanvas = false,
        maxStorageBytes = Long.MAX_VALUE,
        stemsEnabled = true,
        comingSoon = false
    )

    val studio = PlanQuotaConfig(
        tier = PlanTier.STUDIO,
        maxProjects = Int.MAX_VALUE,
        maxExportsPerMonth = Int.MAX_VALUE,
        maxCanvasExportsPerMonth = Int.MAX_VALUE,
        maxStandardHeightPx = 2160,
        watermarkOnStandard = false,
        watermarkOnCanvas = false,
        maxStorageBytes = Long.MAX_VALUE,
        stemsEnabled = true,
        comingSoon = false
    )

    fun forTier(tier: PlanTier): PlanQuotaConfig = when (tier) {
        PlanTier.FREE_BETA -> freeBeta
        PlanTier.PRODUCER -> producer
        PlanTier.STUDIO -> studio
    }
}

enum class FormatPreset(
    val fullWidth: Int,
    val fullHeight: Int,
    val betaWidth: Int,
    val betaHeight: Int,
    val aspectRatio: Float,
    val defaultFps: Int,
    val bitrateBps: Int,
    val isCanvasException: Boolean
) {
    CANVAS(1080, 1920, 1080, 1920, 9f / 16f, 30, 8_000_000, true),
    TIKTOK(1080, 1920, 720, 1280, 9f / 16f, 30, 6_000_000, false),
    REELS(1080, 1920, 720, 1280, 9f / 16f, 30, 6_000_000, false),
    SHORTS(1080, 1920, 720, 1280, 9f / 16f, 30, 6_000_000, false),
    YOUTUBE(1920, 1080, 1280, 720, 16f / 9f, 30, 8_000_000, false),
    SQUARE(1080, 1080, 720, 720, 1f, 30, 6_000_000, false);

    fun effectiveWidth(plan: PlanQuotaConfig, requestFullHd: Boolean = false): Int {
        if (isCanvasException) return ensureEven(fullWidth)
        val allowFull = !requestFullHd && plan.maxStandardHeightPx >= 1080 || (requestFullHd && plan.maxStandardHeightPx >= 1080)
        return ensureEven(if (allowFull) fullWidth else betaWidth)
    }

    fun effectiveHeight(plan: PlanQuotaConfig, requestFullHd: Boolean = false): Int {
        if (isCanvasException) return ensureEven(fullHeight)
        val allowFull = plan.maxStandardHeightPx >= 1080
        return ensureEven(if (allowFull) fullHeight else betaHeight)
    }

    companion object {
        fun ensureEven(value: Int): Int = if (value % 2 == 0) value else value + 1
    }
}

enum class CanvasLoopMode {
    CONTINUOUS_LOOP,
    HARD_CUT,
    REBOUND;

    fun isAllowed(@Suppress("UNUSED_PARAMETER") isAmbientScene: Boolean): Boolean = true
}

enum class MappingSource(val requiresStem: Boolean) {
    BASS(false),
    KICK(false),
    SNARE(false),
    BEAT(false),
    ENERGY(false),
    TREBLE(false),
    VOCAL(true),
    OTHER(true),
    GUITAR(true),
    PIANO(true)
}

enum class MappingTarget {
    SCALE,
    ROTATION,
    COLOR,
    OPACITY,
    BLOOM,
    CAMERA_PUNCH,
    PARTICLE_BURST,
    POSITION,
    HUE
}

enum class MappingCurve {
    LINEAR,
    EASE_IN,
    EASE_OUT,
    EXPONENTIAL
}

/**
 * Mapping v2 for MVP: intentionally omits tauMs because attack (80ms) and release (250ms)
 * smoothing are baked deterministically during offline audio pre-analysis.
 */
data class MappingItem(
    val id: String,
    val source: MappingSource,
    val target: MappingTarget,
    val min: Float = 0f,
    val max: Float = 1f,
    val curve: MappingCurve = MappingCurve.EASE_OUT,
    val threshold: Float = 0.05f,
    val enabled: Boolean = true
)

data class KeyframeItem(
    val id: String,
    val timestampMs: Long,
    val sceneId: String,
    val intensity: Float = 1f
)

enum class VisualMode {
    THREE_D,
    TWO_D
}

data class SceneDescriptor(
    val id: String,
    val index: Int,
    val isAmbientNonReactive: Boolean = false,
    val maxParticles: Int = 900,
    val accentHex: Long,
    val isFeatured: Boolean = false,
    val mode: VisualMode = VisualMode.THREE_D
)

enum class BackdropMode {
    PROCEDURAL_GUNUNGAN,
    DEFAULT_OCEAN,
    DEFAULT_GRADIENT,
    DEFAULT_SOLID,
    CUSTOM_IMAGE,
    CUSTOM_GIF,
    CUSTOM_VIDEO;

    val isCustomMedia: Boolean
        get() = this == CUSTOM_IMAGE || this == CUSTOM_GIF || this == CUSTOM_VIDEO
}

enum class ForegroundBlendMode {
    GROUNDED_SHADOW,
    ALPHA_BLEND,
    ADDITIVE_GLOW
}

enum class TemplateKind(val shaderId: Int, val sceneId: String) {
    BLOB(0, "two_d_template_blob"),
    HORNS(1, "two_d_template_horns"),
    LINE_DISCS(2, "two_d_template_line_discs"),
    SQUARE_SLIVERS(3, "two_d_template_square"),
    TRIANGLE(4, "two_d_template_triangle"),
    NONE(-1, "two_d_template_none");

    companion object {
        val fiveTemplates: List<TemplateKind> = listOf(BLOB, HORNS, LINE_DISCS, SQUARE_SLIVERS, TRIANGLE)

        fun fromSceneId(sceneId: String): TemplateKind? =
            entries.firstOrNull { it.sceneId == sceneId }
    }
}

enum class TemplateVariant(val shaderId: Int) {
    V1_FRINGE(0),
    V2_WHITE(1),
    V3_ACCENT(2),
    V4_WARM(3)
}

enum class CoverFitMode {
    CONTAIN,
    CROP
}

data class TwoDTemplateConfig(
    val templateKind: TemplateKind = TemplateKind.BLOB,
    val variant: TemplateVariant = TemplateVariant.V1_FRINGE,
    val sizeScale: Float = 1.0f,
    val sensitivity: Float = 1.0f,
    val intensity: Float = 1.0f,
    val offsetX: Float = 0.0f,
    val offsetY: Float = 0.0f,
    val rotationDeg: Float = 0.0f,
    val coverFit: CoverFitMode = CoverFitMode.CONTAIN,
    val plateEnabled: Boolean = true,
    val coverImageUri: String = "",
    val coverImageLocalPath: String = "",
    val coverImageHash: String = "",
    val accentHex: Long = 0xFF00E5FF
)

data class BackdropEffectsConfig(
    val dimFraction: Float = 0.25f,
    val blackAndWhite: Boolean = false,
    val negative: Boolean = false,
    val brightness: Float = 0.0f,
    val contrast: Float = 1.0f,
    val saturation: Float = 1.0f,
    val blurPx: Float = 0.0f,
    val solidColorHex: Long = 0xFF0B1426,
    val gradientTopHex: Long = 0xFF042A4A,
    val gradientBottomHex: Long = 0xFF07101F,
    val customMediaFit: CoverFitMode = CoverFitMode.CROP,
    val backdropVideoMuted: Boolean = true
)

/**
 * Single source of truth for visual mode, environment skybox, custom 2D backdrop media (image/GIF/video),
 * 2D template configuration, 3D-to-2D blending, and post-processing shader parameters.
 * Stored on ProjectState and carried inside RenderFrameInput so Preview and MP4 Export
 * produce identical pixels.
 */
data class SceneRenderSnapshot(
    val sceneId: String = SceneCatalog.DEFAULT_SCENE_ID,
    val visualMode: VisualMode = VisualMode.THREE_D,
    val backdropMode: BackdropMode = BackdropMode.PROCEDURAL_GUNUNGAN,
    val customBackdropUri: String = "",
    val customBackdropLocalPath: String = "",
    val customBackdropHash: String = "",
    val backdropOpacity: Float = 0.88f,
    val foregroundBlendMode: ForegroundBlendMode = ForegroundBlendMode.GROUNDED_SHADOW,
    val dropShadowStrength: Float = 0.65f,
    val fogDensity: Float = 0.55f,
    val bloomIntensity: Float = 0.65f,
    val vignetteIntensity: Float = 0.42f,
    val templateConfig: TwoDTemplateConfig = TwoDTemplateConfig(),
    val backdropEffects: BackdropEffectsConfig = BackdropEffectsConfig(),
    val sourceVideoBackdropUri: String = "",
    val sourceVideoBackdropLocalPath: String = "",
    val sourceVideoBackdropHash: String = ""
) {
    val hasInputVideoBackdrop: Boolean
        get() = sourceVideoBackdropLocalPath.isNotBlank()

    val isUsingInputVideoBackdrop: Boolean
        get() = hasInputVideoBackdrop &&
            backdropMode == BackdropMode.CUSTOM_VIDEO &&
            customBackdropLocalPath == sourceVideoBackdropLocalPath
}

object SceneCatalog {
    const val DEFAULT_SCENE_ID = "gunungan_horizon"
    const val DEFAULT_2D_LOOK_ID = "two_d_template_blob"
    const val RETIRED_MOIRE_ID = "two_d_moire"

    val mvpScenes: List<SceneDescriptor> = listOf(
        // Bespoke 3D Mode Scenes (three-d)
        SceneDescriptor("gunungan_horizon", 8, isAmbientNonReactive = false, maxParticles = 1000, accentHex = 0xFFFFB84D, isFeatured = true, mode = VisualMode.THREE_D),
        SceneDescriptor("harmonic_sphere", 5, isAmbientNonReactive = false, maxParticles = 1100, accentHex = 0xFF7209B7, isFeatured = true, mode = VisualMode.THREE_D),
        SceneDescriptor("neon_stage", 9, isAmbientNonReactive = false, maxParticles = 1200, accentHex = 0xFF00E5FF, isFeatured = true, mode = VisualMode.THREE_D),
        SceneDescriptor("neon_tunnel", 0, isAmbientNonReactive = false, maxParticles = 1200, accentHex = 0xFF8B7BFF, mode = VisualMode.THREE_D),
        SceneDescriptor("geometric_core", 1, isAmbientNonReactive = false, maxParticles = 800, accentHex = 0xFF3DD68C, mode = VisualMode.THREE_D),
        SceneDescriptor("orbital_nebula", 2, isAmbientNonReactive = false, maxParticles = 1500, accentHex = 0xFF4CC9F0, mode = VisualMode.THREE_D),
        SceneDescriptor("terrain_grid", 3, isAmbientNonReactive = false, maxParticles = 600, accentHex = 0xFFF72585, mode = VisualMode.THREE_D),
        SceneDescriptor("cyber_prism", 4, isAmbientNonReactive = false, maxParticles = 900, accentHex = 0xFFFFB84D, mode = VisualMode.THREE_D),
        SceneDescriptor("starfield_warp", 6, isAmbientNonReactive = false, maxParticles = 1600, accentHex = 0xFF00F5D4, mode = VisualMode.THREE_D),
        SceneDescriptor("ambient_horizon", 7, isAmbientNonReactive = true, maxParticles = 450, accentHex = 0xFF9B8CFF, mode = VisualMode.THREE_D),
        // Recreated 2D Visual Templates (two-d)
        SceneDescriptor("two_d_template_blob", 10, isAmbientNonReactive = false, maxParticles = 0, accentHex = 0xFF00E5FF, isFeatured = true, mode = VisualMode.TWO_D),
        SceneDescriptor("two_d_template_horns", 11, isAmbientNonReactive = false, maxParticles = 0, accentHex = 0xFFFFFFFF, isFeatured = true, mode = VisualMode.TWO_D),
        SceneDescriptor("two_d_template_line_discs", 12, isAmbientNonReactive = false, maxParticles = 0, accentHex = 0xFFFF5FA2, isFeatured = true, mode = VisualMode.TWO_D),
        SceneDescriptor("two_d_template_square", 13, isAmbientNonReactive = false, maxParticles = 0, accentHex = 0xFF4DFFA6, isFeatured = true, mode = VisualMode.TWO_D),
        SceneDescriptor("two_d_template_triangle", 14, isAmbientNonReactive = false, maxParticles = 0, accentHex = 0xFFFFC145, isFeatured = true, mode = VisualMode.TWO_D),
        SceneDescriptor("two_d_template_none", 15, isAmbientNonReactive = false, maxParticles = 0, accentHex = 0xFF6B7280, isFeatured = false, mode = VisualMode.TWO_D),
        // 2D Art Category (two-d)
        SceneDescriptor("two_d_string_art", 16, isAmbientNonReactive = false, maxParticles = 0, accentHex = 0xFF5B6CFF, isFeatured = false, mode = VisualMode.TWO_D),
        SceneDescriptor("two_d_moire_lens", 17, isAmbientNonReactive = false, maxParticles = 0, accentHex = 0xFF27E1D1, isFeatured = false, mode = VisualMode.TWO_D)
    )

    val flagshipScenes: List<SceneDescriptor>
        get() = mvpScenes.filter { it.isFeatured && it.mode == VisualMode.THREE_D }

    val twoDLooks: List<SceneDescriptor>
        get() = mvpScenes.filter { it.mode == VisualMode.TWO_D }

    val twoDTemplates: List<SceneDescriptor>
        get() = mvpScenes.filter { it.mode == VisualMode.TWO_D && it.id.startsWith("two_d_template_") }

    val twoDArtLooks: List<SceneDescriptor>
        get() = mvpScenes.filter { it.id == "two_d_string_art" || it.id == "two_d_moire_lens" }

    fun scenesForMode(mode: VisualMode): List<SceneDescriptor> =
        mvpScenes.filter { it.mode == mode }

    fun isTemplateScene(sceneId: String): Boolean =
        sceneId.startsWith("two_d_template_")

    fun migrateRetiredSceneId(sceneId: String): Pair<String, Boolean> =
        if (sceneId == RETIRED_MOIRE_ID) DEFAULT_2D_LOOK_ID to true else sceneId to false

    fun find(sceneId: String): SceneDescriptor {
        val migrated = if (sceneId == RETIRED_MOIRE_ID) DEFAULT_2D_LOOK_ID else sceneId
        return mvpScenes.firstOrNull { it.id == migrated } ?: mvpScenes.first()
    }

    fun defaultBackdropModeFor(sceneId: String): BackdropMode =
        if (find(sceneId).mode == VisualMode.TWO_D) BackdropMode.DEFAULT_OCEAN
        else BackdropMode.PROCEDURAL_GUNUNGAN
}

enum class SyncStatus {
    SYNCED,
    SAVING,
    OFFLINE_PENDING,
    CONFLICT
}

data class TimelineFrame(
    val t: Float,
    val bass: Float,
    val lowMid: Float,
    val mid: Float,
    val highMid: Float,
    val treble: Float,
    val energy: Float,
    val flux: Float,
    val beat: Boolean,
    val kick: Boolean,
    val snare: Boolean,
    val rms: Float,
    val bpm: Float,
    val inBeatGrid: Boolean
)

data class FeatureTimelineV2(
    val schemaVersion: Int = 2,
    val analysisVersion: Int = 1,
    val audioHash: String,
    val sampleRate: Int = 48000,
    val hopSize: Int = 1024,
    val hopSeconds: Float = 1024f / 48000f,
    val durationSeconds: Float,
    val bpmEstimate: Float,
    val peakClipCount: Int,
    val beatGrid: List<Float>,
    val frames: List<TimelineFrame>
)

data class CanvasSegmentConfig(
    val startMs: Long = 0L,
    val durationMs: Long = 8000L,
    val loopMode: CanvasLoopMode = CanvasLoopMode.CONTINUOUS_LOOP,
    val includeAudio: Boolean = false
)

data class LimiterConfig(
    val enabled: Boolean = true,
    val maxFlashesPerSecond: Int = 2,
    val reducedMotionAutoEnabled: Boolean = false
)

data class LicenseRecord(
    val assetId: String,
    val license: String,
    val source: String
)

data class ProjectState(
    val schemaVersion: Int = 2,
    val id: String,
    val ownerId: String,
    val title: String,
    val audioHash: String,
    val audioUri: String,
    val durationMs: Long,
    val formatPreset: FormatPreset = FormatPreset.CANVAS,
    val seed: Int = 133742,
    val resolutionWidth: Int = 1080,
    val resolutionHeight: Int = 1920,
    val fps: Int = 30,
    val activeSceneId: String = SceneCatalog.DEFAULT_SCENE_ID,
    val renderSnapshot: SceneRenderSnapshot = SceneRenderSnapshot(sceneId = activeSceneId),
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = durationMs,
    val canvasSegment: CanvasSegmentConfig = CanvasSegmentConfig(),
    val limiterConfig: LimiterConfig = LimiterConfig(),
    val latencyOffsetMs: Int = 0,
    val rightsDeclared: Boolean = true,
    val mappings: List<MappingItem> = defaultMappings(),
    val keyframes: List<KeyframeItem> = emptyList(),
    val licenses: List<LicenseRecord> = defaultLicenses(),
    val version: Long = 1L,
    val syncStatus: SyncStatus = SyncStatus.OFFLINE_PENDING,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
) {
    companion object {
        fun defaultMappings(): List<MappingItem> = listOf(
            MappingItem("m_bass_scale", MappingSource.BASS, MappingTarget.SCALE, 0.85f, 1.45f, MappingCurve.EASE_OUT, 0.08f, true),
            MappingItem("m_kick_punch", MappingSource.KICK, MappingTarget.CAMERA_PUNCH, 0.0f, 1.0f, MappingCurve.LINEAR, 0.1f, true),
            MappingItem("m_snare_burst", MappingSource.SNARE, MappingTarget.PARTICLE_BURST, 0.0f, 1.0f, MappingCurve.LINEAR, 0.1f, true),
            MappingItem("m_beat_flash", MappingSource.BEAT, MappingTarget.COLOR, 0.0f, 0.85f, MappingCurve.LINEAR, 0.15f, true),
            MappingItem("m_energy_bloom", MappingSource.ENERGY, MappingTarget.BLOOM, 0.15f, 0.95f, MappingCurve.EASE_IN, 0.05f, true),
            MappingItem("m_treble_hue", MappingSource.TREBLE, MappingTarget.HUE, 0.0f, 0.35f, MappingCurve.LINEAR, 0.12f, true)
        )

        fun defaultLicenses(): List<LicenseRecord> = listOf(
            LicenseRecord("font_space_grotesk", "SIL Open Font License 1.1", "Google Fonts (Bundled)"),
            LicenseRecord("font_inter", "SIL Open Font License 1.1", "Google Fonts (Bundled)"),
            LicenseRecord("font_jetbrains_mono", "SIL Open Font License 1.1", "Google Fonts (Bundled)")
        )
    }
}

data class UsageQuotaState(
    val periodKey: String,
    val projectsCount: Int,
    val exportsUsed: Int,
    val canvasExportsUsed: Int,
    val storageBytesUsed: Long
)
