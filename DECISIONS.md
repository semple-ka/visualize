# Architectural & Visual Decisions — 2D Template & Multi-Media Background System

## 1. Visual Architecture & Layering
- **Single Canvas, Single Pass**: All rendering executes inside `RenderFrameEngine` (`BackgroundSource + Effects -> Dim -> Active Template / Picker Grid -> Safe Area / HUD`).
- **Strict No-Stacking**: `VisualModeRegistry` mounts strictly one active `VisualUnit` in GPU memory and disposes prior VBO/VAO/Shader/Texture resources via `clearGLResources()` before switching.
- **Unified Instanced Uber-Shader (`TemplateRendererVisualUnit`)**:
  - Normal editing & MP4 export draw `1` full-frame instance (`glDrawArraysInstanced`).
  - Open Live Template Picker draws up to `20` live audio-reactive instances (`5 templates × 4 variants`) in `1` instanced draw call on the same `GLSurfaceView` canvas (reusing a single `256×2` audio data texture and `<=1024px` mipmapped cover texture).
  - Unit `u = 0.5 * min(cellPx.x, cellPx.y)` so proportions remain invariant across aspect ratios and cell sizes.

## 2. Starting Parameters & Motion Safety
- **Cover & Plate**: Cover fitted (`CONTAIN` or `CROP`) inside `0.40u × 0.58u`; circular black plate (`#000000`, `alpha = 0.92`) uses `R = max(0.30u, 0.54 * diag(coverBox))`. Square plate: `0.60u` side (`0.04u` corner radius). Triangle plate: `0.78u` side (`0.05u` corner radius).
- **Audio Envelopes (`TemplateEnvelopeMath`)**:
  - Kick punch: `40ms` linear attack / `200ms` exponential decay across last 3 kick events (`±38°` ears, `σ = 16°`, `A = 0.28 * max(punch, 0.3 * bass)`).
  - Snare accent: `20ms` attack / `120ms` decay across last 3 snare events.
  - Side bumps `±90°` (`σ = 22°`, `A = 0.08 * lowMid`), bottom bump `180°` (`σ = 25°`, `A = 0.06 * mid`), breathing harmonics `k = 3..5`, total contour deviation clamped to `±0.35`.
- **Strobing & Luminance Guards**:
  - `two_d_moire_lens` and `two_d_string_art` phase velocity clamped via `MoireMotionMath.MAX_CYCLES_PER_SECOND = 0.45f`.
  - No `Math.random` / wall-clock timestamps inside simulation or shaders; deterministic SplitMix64 `TemplateEnvelopeMath.randHash` and `Mulberry32Rng` used throughout.
  - Tone mapping disabled for 2D template layer (`sRGB -> linear` math in shader, straight `linear -> sRGB` output).

## 3. Picker UX & Background Media Defaults
- **Grid Layout**: `4 × 5` visible cells in portrait (`aspect <= 1.15`), `6` columns in landscape; pixel-aligned between GL instanced rects and Compose clickable overlays (`picker_cell_*`).
- **FPS Guard**: If preview drops below `28 FPS` for 3 consecutive ~400ms samples while picker is open, `pickerFrozen` switches thumbnails to a frozen mid-energy pose while keeping the grid interactive.
- **Undo Semantics**: Live preview selection inside picker records `0` Undo steps; `Cancel (X)` / system Back restores baseline; `Apply` and `None` commit `1` Undo step.
- **Shared Multi-Media Background (2D & 3D)**:
  - Supports procedural Ocean, Ocean Gradient, Dark Solid, Gunungan Horizon, local Image, Animated GIF, and Video (`PickVisualMedia(ImageAndVideo)`).
  - User background video audio (`BackdropVideoAudioController`) starts **muted by default** (`backdropVideoMuted = true`) and exposes manual Mute/Unmute toggles on preview and Effects sheet.
  - Fused single-pass shader FX: `dimFraction` (`0..0.80`, forced `>= 0.45` during picker), `blurPx` (`0..8px`), `blackAndWhite`, `negative`, `brightness`, `contrast`, `saturation`, `customMediaFit` (`CROP`/`CONTAIN`).

## 4. Legacy Migration
- Retired `two_d_moire` automatically migrates to `two_d_template_blob` during `JsonCodec.sceneSnapshotFromJson`, `ProjectEntity.toDomain()`, and `StudioRepository.getProjectWithLegacyMigration()` with a dismissible notice banner (`LegacyMigrationBanner`).
