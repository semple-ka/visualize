package com.example.platform.render

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.core.engine.DeterministicSimulator
import com.example.core.engine.RenderFrameInput
import com.example.core.model.FeatureTimelineV2
import com.example.core.model.ProjectState
import com.example.core.model.SceneCatalog
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import com.example.R
import com.example.core.model.BackdropMode
import com.example.core.model.TemplateKind
import com.example.core.model.TemplateVariant
import com.example.core.model.VisualMode
import androidx.compose.ui.res.stringResource
import kotlin.math.min

class PreviewRenderBridge {
    @Volatile var appContext: Context? = null
    @Volatile var project: ProjectState? = null
    @Volatile var timeline: FeatureTimelineV2? = null
    @Volatile var currentTimeSec: Float = 0f
    @Volatile var isPlaying: Boolean = false
    @Volatile var showWatermark: Boolean = false
    @Volatile var adaptiveParticleCap: Int? = null
    @Volatile var pickerActive: Boolean = false
    @Volatile var pickerFrozen: Boolean = false
    @Volatile var pickerSelectedCellIndex: Int = 0
    @Volatile var pickerScrollRows: Float = 0f
    @Volatile var onFpsSample: ((Int) -> Unit)? = null
    @Volatile var onTelemetrySample: ((RenderTelemetrySnapshot) -> Unit)? = null
}

/**
 * Aspect-locked OpenGL ES 3.0 Preview Viewport using the single RenderFrameEngine.
 * Features:
 * - Strict single active VisualUnit isolation via VisualModeRegistry
 * - Async Dispatchers.Default geometry preparation on preset change (zero UI thread blocking)
 * - Fixed 1/60s accumulator with zero-allocation warmup and persistent particle pool
 * - Optional Toggleable Render Diagnostics HUD (FPS, Unit, Draw Calls, VBO/VAO/Prog/Tex/FBO, glGetError)
 */
@Composable
fun VisualizerPreviewSurface(
    project: ProjectState,
    timeline: FeatureTimelineV2?,
    currentTimeSec: Float,
    isPlaying: Boolean,
    showSafeAreaOverlay: Boolean,
    contentDescriptionText: String,
    safeAreaLabel: String,
    onFpsSample: (Int) -> Unit,
    modifier: Modifier = Modifier,
    adaptiveReducedQuality: Boolean = false,
    showDiagnosticsHud: Boolean = false,
    telemetryOverride: RenderTelemetrySnapshot? = null,
    onTelemetrySample: (RenderTelemetrySnapshot) -> Unit = {},
    pickerActive: Boolean = false,
    pickerSelectedCellIndex: Int = 0,
    pickerFrozen: Boolean = false,
    pickerScrollRows: Float = 0f,
    onPickerCellSelected: (TemplateKind, TemplateVariant) -> Unit = { _, _ -> },
    onTemplateGesture: ((dxNorm: Float, dyNorm: Float, zoomFactor: Float) -> Unit)? = null,
    onToggleVideoMute: (() -> Unit)? = null,
    onToggleVideoBackdrop: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val bridge = remember { PreviewRenderBridge() }
    val renderer = remember { PreviewGlRenderer(bridge) }
    var glSurfaceView by remember { mutableStateOf<GLSurfaceView?>(null) }
    var localTelemetry by remember {
        mutableStateOf(
            RenderTelemetrySnapshot(
                activeUnitId = "${if (SceneCatalog.find(project.activeSceneId).mode.name == "TWO_D") "two-d" else "three-d"}/${project.activeSceneId}",
                visualMode = SceneCatalog.find(project.activeSceneId).mode
            )
        )
    }
    var lastFps by remember { mutableIntStateOf(60) }

    val currentOnFps by rememberUpdatedState(onFpsSample)
    val currentOnTelemetry by rememberUpdatedState(onTelemetrySample)
    val currentOnPickerCellSelected by rememberUpdatedState(onPickerCellSelected)
    val currentOnTemplateGesture by rememberUpdatedState(onTemplateGesture)

    bridge.appContext = context.applicationContext
    bridge.project = project
    bridge.timeline = timeline
    bridge.currentTimeSec = currentTimeSec
    bridge.isPlaying = isPlaying
    bridge.showWatermark = false
    bridge.adaptiveParticleCap = if (adaptiveReducedQuality) 600 else null
    bridge.pickerActive = pickerActive
    bridge.pickerFrozen = pickerFrozen
    bridge.pickerSelectedCellIndex = pickerSelectedCellIndex
    bridge.pickerScrollRows = pickerScrollRows
    bridge.onFpsSample = { fps ->
        lastFps = fps
        currentOnFps(fps)
    }
    bridge.onTelemetrySample = { snap ->
        localTelemetry = snap
        currentOnTelemetry(snap)
    }

    // Off-UI-thread geometry precomputation whenever scene selection changes
    LaunchedEffect(
        project.activeSceneId,
        pickerActive,
        pickerSelectedCellIndex,
        pickerFrozen,
        pickerScrollRows,
        project.renderSnapshot
    ) {
        AsyncGeometryPrep.preloadForSceneAsync(project.activeSceneId)
        glSurfaceView?.requestRender()
    }

    DisposableEffect(lifecycleOwner, glSurfaceView) {
        val view = glSurfaceView
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    renderer.setActive(true)
                    view?.onResume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    renderer.setActive(false)
                    SharedEglContextBridge.invalidateCapturedContext()
                    view?.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            renderer.setActive(false)
            SharedEglContextBridge.invalidateCapturedContext()
            view?.queueEvent { renderer.release() }
            view?.onPause()
        }
    }

    val aspectRatio = project.formatPreset.aspectRatio

    BoxWithConstraints(
        modifier = modifier
            .background(Color.Black)
            .semantics { contentDescription = contentDescriptionText },
        contentAlignment = Alignment.Center
    ) {
        val safeAspect = aspectRatio.coerceAtLeast(0.1f)
        val innerBoxModifier = if (maxWidth.value.isFinite() && maxHeight.value.isFinite() &&
            maxWidth.value > 0f && maxHeight.value > 0f
        ) {
            val containerAspect = maxWidth.value / maxHeight.value
            val (fitW, fitH) = if (containerAspect > safeAspect) {
                (maxHeight * safeAspect) to maxHeight
            } else {
                maxWidth to (maxWidth / safeAspect)
            }
            Modifier.size(width = fitW, height = fitH)
        } else if (maxHeight.value.isFinite()) {
            Modifier
                .fillMaxHeight()
                .aspectRatio(safeAspect, matchHeightConstraintsFirst = true)
        } else {
            Modifier
                .fillMaxWidth()
                .aspectRatio(safeAspect, matchHeightConstraintsFirst = false)
        }

        val activeDescriptor = SceneCatalog.find(project.activeSceneId)
        val allowTemplateGestures = !pickerActive &&
            activeDescriptor.mode == VisualMode.TWO_D &&
            SceneCatalog.isTemplateScene(project.activeSceneId) &&
            onTemplateGesture != null

        Box(
            modifier = innerBoxModifier.then(
                if (allowTemplateGestures) {
                    Modifier.pointerInput(project.activeSceneId) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val uPx = 0.5f * min(size.width, size.height).toFloat().coerceAtLeast(1f)
                            val dx = pan.x / uPx
                            val dy = -pan.y / uPx
                            currentOnTemplateGesture?.invoke(dx, dy, zoom)
                        }
                    }
                } else {
                    Modifier
                }
            )
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        setEGLContextClientVersion(3)
                        preserveEGLContextOnPause = true
                        setRenderer(renderer)
                        renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                        glSurfaceView = this
                    }
                },
                update = { view ->
                    glSurfaceView = view
                    view.renderMode = if (isPlaying) {
                        GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    } else {
                        GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    }
                    view.requestRender()
                }
            )

            // Live 2D Template Picker interactive tap overlay aligned to GL instanced rects
            if (pickerActive && SceneCatalog.isTemplateScene(project.activeSceneId)) {
                val density = LocalDensity.current
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val wPx = constraints.maxWidth.coerceAtLeast(1)
                    val hPx = constraints.maxHeight.coerceAtLeast(1)
                    val cells = remember(wPx, hPx, pickerScrollRows) {
                        TemplatePickerGridLayout.computeCells(wPx, hPx, pickerScrollRows)
                    }
                    cells.forEach { cell ->
                        val leftDp = with(density) { (cell.leftFrac * wPx).toDp() }
                        val topDp = with(density) { (cell.topFrac * hPx).toDp() }
                        val cellWDp = with(density) { ((cell.rightFrac - cell.leftFrac) * wPx).toDp() }
                        val cellHDp = with(density) { ((cell.bottomFrac - cell.topFrac) * hPx).toDp() }
                        val isSelected = cell.cellIndex == pickerSelectedCellIndex
                        Box(
                            modifier = Modifier
                                .offset(x = leftDp, y = topDp)
                                .size(width = cellWDp.coerceAtLeast(48.dp), height = cellHDp.coerceAtLeast(48.dp))
                                .then(
                                    if (isSelected) {
                                        Modifier.border(2.dp, Color(0xFF8B7BFF), RoundedCornerShape(6.dp))
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable {
                                    currentOnPickerCellSelected(cell.templateKind, cell.variant)
                                }
                                .testTag("picker_cell_${cell.cellIndex}")
                        )
                    }
                }
            }

            // Safe area conservative overlay (1080x1920 -> top 250, bottom 484, right 150, left 60)
            if (showSafeAreaOverlay && !pickerActive && (project.formatPreset.aspectRatio < 0.7f)) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val leftFrac = 60f / 1080f
                    val rightFrac = 150f / 1080f
                    val topFrac = 250f / 1920f
                    val bottomFrac = 484f / 1920f

                    val safeLeft = size.width * leftFrac
                    val safeTop = size.height * topFrac
                    val safeW = size.width * (1f - leftFrac - rightFrac)
                    val safeH = size.height * (1f - topFrac - bottomFrac)

                    drawRect(Color(0x44FF5C6C), Offset.Zero, Size(size.width, safeTop))
                    drawRect(Color(0x44FF5C6C), Offset(0f, safeTop + safeH), Size(size.width, size.height - (safeTop + safeH)))
                    drawRect(Color(0x44FF5C6C), Offset(0f, safeTop), Size(safeLeft, safeH))
                    drawRect(Color(0x44FF5C6C), Offset(safeLeft + safeW, safeTop), Size(size.width - (safeLeft + safeW), safeH))

                    drawRect(
                        color = Color(0xFF3DD68C),
                        topLeft = Offset(safeLeft, safeTop),
                        size = Size(safeW, safeH),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
                Text(
                    text = safeAreaLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                        .background(Color(0x99000000), MaterialTheme.shapes.small)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            if (showDiagnosticsHud) {
                val activeTelemetry = telemetryOverride ?: localTelemetry.copy(
                    fps = if (localTelemetry.fps > 0) localTelemetry.fps else lastFps
                )
                RenderDiagnosticsHudOverlay(
                    telemetry = activeTelemetry,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                )
            }

            // Floating Video Background & Mute/Unmute toggles when CUSTOM_VIDEO or input video exists
            val showVideoBackdropToggle = !pickerActive &&
                (project.renderSnapshot.backdropMode == BackdropMode.CUSTOM_VIDEO ||
                    project.renderSnapshot.hasInputVideoBackdrop) &&
                onToggleVideoBackdrop != null
            val showVideoMuteToggle = !pickerActive &&
                project.renderSnapshot.backdropMode == BackdropMode.CUSTOM_VIDEO &&
                onToggleVideoMute != null

            if (showVideoBackdropToggle || showVideoMuteToggle) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showVideoBackdropToggle) {
                        val isVideoBgActive = project.renderSnapshot.backdropMode == BackdropMode.CUSTOM_VIDEO
                        IconButton(
                            onClick = { onToggleVideoBackdrop() },
                            modifier = Modifier
                                .size(48.dp)
                                .background(Color(0x990D1018), CircleShape)
                                .testTag("preview_video_backdrop_toggle")
                        ) {
                            Icon(
                                imageVector = if (isVideoBgActive) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
                                contentDescription = stringResource(
                                    if (isVideoBgActive) R.string.preview_video_bg_turn_off else R.string.preview_video_bg_turn_on
                                ),
                                tint = Color.White
                            )
                        }
                    }
                    if (showVideoMuteToggle) {
                        val isMuted = project.renderSnapshot.backdropEffects.backdropVideoMuted
                        IconButton(
                            onClick = { onToggleVideoMute() },
                            modifier = Modifier
                                .size(48.dp)
                                .background(Color(0x990D1018), CircleShape)
                                .testTag("preview_video_mute_toggle")
                        ) {
                            Icon(
                                imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = stringResource(
                                    if (isMuted) R.string.fx_video_unmute_toggle else R.string.fx_video_mute_toggle
                                ),
                                tint = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RenderDiagnosticsHudOverlay(
    telemetry: RenderTelemetrySnapshot,
    modifier: Modifier = Modifier
) {
    val errColor = if (telemetry.lastGlError == 0 && telemetry.leakDelta == 0) {
        Color(0xFF3DD68C)
    } else {
        Color(0xFFFF5C6C)
    }
    Column(
        modifier = modifier
            .background(Color(0xCC0D1018), RoundedCornerShape(8.dp))
            .border(1.dp, Color(0x668B7BFF), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("render_diagnostics_hud"),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = "${telemetry.fps} FPS • ${telemetry.visualMode.name} • ${telemetry.activeUnitId}",
            color = Color(0xFFEDEDED),
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = "Draws:${telemetry.drawCalls} | VBO:${telemetry.activeVbos} VAO:${telemetry.activeVaos} Prog:${telemetry.activePrograms}",
            color = Color(0xFFA7B3C7),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = "Tex:${telemetry.activeTextures} FBO:${telemetry.activeFbos} | Sw:${telemetry.transitionCount} GL:${telemetry.lastGlErrorHex}",
            color = errColor,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

private class PreviewGlRenderer(
    private val bridge: PreviewRenderBridge
) : GLSurfaceView.Renderer {

    private val engine = RenderFrameEngine()
    private var simulator: DeterministicSimulator? = null
    private var lastSeed = Int.MIN_VALUE
    private var lastPoolCap = -1
    private var lastWarmupTime = -1f
    private var accumulator = 0f
    private var lastTickNs = 0L
    private var surfaceWidth = 720
    private var surfaceHeight = 1280

    private var cachedPausedFrame: RenderFrameInput? = null
    private var cachedPausedTimeSec = Float.NaN
    private var cachedPausedSimSignature = 0

    private var fpsFrameCounter = 0
    private var fpsWindowStartNs = 0L
    private var latestMeasuredFps = 60
    private var lastObservedTransitionCount = -1

    @Volatile
    private var activeForCapture: Boolean = true

    fun setActive(active: Boolean) {
        activeForCapture = active
        if (!active) {
            SharedEglContextBridge.invalidateCapturedContext()
        }
    }

    fun release() {
        activeForCapture = false
        SharedEglContextBridge.clearIfCurrent()
        engine.releaseGl()
        simulator = null
        cachedPausedFrame = null
        cachedPausedTimeSec = Float.NaN
        cachedPausedSimSignature = 0
        lastWarmupTime = -1f
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        activeForCapture = true
        SharedEglContextBridge.captureFromCurrentGlThread()
        engine.initGl()
        GLES30.glFinish()
        lastTickNs = System.nanoTime()
        fpsWindowStartNs = lastTickNs
        lastObservedTransitionCount = -1
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width
        surfaceHeight = height
    }

    override fun onDrawFrame(gl: GL10?) {
        val project = bridge.project ?: return
        val timeline = bridge.timeline ?: return

        val nowNs = System.nanoTime()
        val rawDt = ((nowNs - lastTickNs) / 1_000_000_000.0f).coerceIn(0f, 0.1f)
        lastTickNs = nowNs

        // Fixed max particle pool capacity (1600 or adaptive override) so changing scene presets
        // NEVER forces rebuilding DeterministicSimulator or re-running warmUpTo from t=0!
        val poolCap = bridge.adaptiveParticleCap ?: 1600
        if (simulator == null || lastSeed != project.seed || lastPoolCap != poolCap) {
            simulator = DeterministicSimulator(project.seed, maxParticles = poolCap)
            lastSeed = project.seed
            lastPoolCap = poolCap
            lastWarmupTime = -1f
            cachedPausedFrame = null
        }
        val sim = simulator!!

        val targetTime = bridge.currentTimeSec
        val simSig = simulationSignature(project, timeline.audioHash)
        if (lastWarmupTime < 0f || abs(targetTime - sim.simTime) > 0.25f) {
            sim.warmUpTo(targetTime, timeline, project)
            lastWarmupTime = targetTime
            accumulator = 0f
            cachedPausedFrame = null
        }

        var latestFrame = if (sim.stepIndex == 0L) {
            sim.stepSingle(timeline, project)
        } else {
            null
        }

        if (bridge.isPlaying) {
            accumulator += rawDt
            var steps = 0
            while (accumulator >= DeterministicSimulator.FIXED_DT && steps < 4) {
                accumulator -= DeterministicSimulator.FIXED_DT
                steps++
                val isLastStep = accumulator < DeterministicSimulator.FIXED_DT || steps == 4
                if (isLastStep) {
                    latestFrame = sim.stepSingle(timeline, project)
                } else {
                    sim.stepAdvanceOnly(timeline, project)
                }
            }
        }

        val resolvedMode = SceneCatalog.find(project.activeSceneId).mode
        val resolvedSnapshot = project.renderSnapshot.copy(
            sceneId = project.activeSceneId,
            visualMode = resolvedMode
        )
        val rawFrame = if (latestFrame != null) {
            cachedPausedFrame = latestFrame
            cachedPausedTimeSec = targetTime
            cachedPausedSimSignature = simSig
            latestFrame
        } else {
            val existingCached = cachedPausedFrame
            if (existingCached != null &&
                cachedPausedSimSignature == simSig &&
                abs(cachedPausedTimeSec - targetTime) <= 0.002f
            ) {
                existingCached
            } else {
                sim.warmUpTo(targetTime, timeline, project)
                val evaluated = sim.stepSingle(timeline, project)
                cachedPausedFrame = evaluated
                cachedPausedTimeSec = targetTime
                cachedPausedSimSignature = simSig
                evaluated
            }
        }
        val toRender = rawFrame.copy(
            sceneId = project.activeSceneId,
            sceneSnapshot = resolvedSnapshot,
            songTitle = project.title,
            seed = project.seed,
            pickerActive = bridge.pickerActive,
            pickerFrozen = bridge.pickerFrozen,
            pickerSelectedCellIndex = bridge.pickerSelectedCellIndex,
            pickerScrollRows = bridge.pickerScrollRows
        )

        if (activeForCapture) {
            SharedEglContextBridge.captureFromCurrentGlThread()
        }
        engine.renderFrame(
            input = toRender,
            width = surfaceWidth,
            height = surfaceHeight,
            showWatermark = bridge.showWatermark,
            context = bridge.appContext
        )

        // Rolling FPS + GPU Resource Telemetry every ~400ms OR immediately on preset transition
        fpsFrameCounter++
        val elapsedWindowNs = nowNs - fpsWindowStartNs
        val currentTransitions = engine.resourceTracker.transitionCount
        if (elapsedWindowNs >= 400_000_000L || currentTransitions != lastObservedTransitionCount) {
            if (elapsedWindowNs >= 400_000_000L) {
                val secs = elapsedWindowNs / 1_000_000_000.0f
                latestMeasuredFps = (fpsFrameCounter / secs).toInt().coerceAtLeast(1)
                bridge.onFpsSample?.invoke(latestMeasuredFps)
                fpsFrameCounter = 0
                fpsWindowStartNs = nowNs
            }
            lastObservedTransitionCount = currentTransitions
            bridge.onTelemetrySample?.invoke(engine.currentTelemetry(latestMeasuredFps))
        }
    }

    private fun simulationSignature(project: ProjectState, audioHash: String): Int {
        var result = project.seed
        result = 31 * result + project.limiterConfig.enabled.hashCode()
        result = 31 * result + project.mappings.hashCode()
        result = 31 * result + project.keyframes.hashCode()
        result = 31 * result + audioHash.hashCode()
        return result
    }
}
