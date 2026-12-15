# Creatiq roadmap

Goal: a professional illustration app on Android (reference apps: Procreate, ibisPaint X, Clip Studio Paint, Krita).
Reference device: Samsung Galaxy Note 9 (SM-N960F, Android 10, 6 GB). Measure with **Actions → Stress benchmark**.

Status: ✅ done · 🟡 in progress · ⬜ not started

| Phase | Goal | Status |
|---|---|---|
| 0 | Targets and measurement: stress project, in-app benchmark | ✅ 0.27 |
| 1 | Separate the engine from the UI | 🟡 engine split out of `MainActivity` (0.27); UI still one large file |
| 2 | Pixel-based layers, new undo and file format, no fixed limits | 🟡 steps 1, 3 and 4 done (0.32–0.34) |
| 3 | GPU compositing: blend modes, masks, clipping, layer groups | ✅ blend modes, masks, clipping (0.29–0.31); cached GPU chunks and GPU rasters (0.35); folders (0.42), drag and drop (0.43), folder opacity/blend with Pass Through (0.44), multi-select group/delete/drag (0.45); Merge Down and Merge selected (0.59–0.59.3): 2 layers 500–600 ms at 4K on the Note 9; 10 dense stress layers 3.5 s → 2.2 s (layers drawn in parallel, ~0.7 s PNG); plain stroke layers merge instantly (strokes kept); real 8-layer artwork felt fast |
| 4 | GPU brush engine and low-latency S Pen drawing | 🟡 pen prediction and unbuffered input (0.36), StreamLine (0.37), eyedropper (0.38); brush library with 62 procedural brushes in 12 Procreate-style sets (0.55–0.58), Smudge (0.56). Brush Studio (0.60): every library brush setting editable with a live test pad, saved to My Brushes; strokes carry their brush definition; Symmetry (vertical, horizontal, quadrant, radial ×8) and QuickShape (line, circle, ellipse, polygon, polyline) (0.61); QuickShape drag to resize/turn, second finger for perfect forms and 15° steps, arcs, hold time setting (0.62); later: Edit Shape nodes |
| 5 | Filters and adjustments (blur, hue/saturation, curves…) | ✅ all 15 of Procreate's tools + Pencil mode (0.46–0.52); Apply ~1–1.6 s at 4K on the Note 9 (Clone 1.3 s) |
| 6 | Memory at scale: compression, disk swap, huge canvases | 🟡 step 1 ✅ cropped layer rasters + budget by real size (0.54.2): 96 layers at 4K on the Note 9 — select 1.2–1.9 ms median, pan 15.5 ms/frame, rasters 59 of 468 MB (cropping saved 636 MB), app PSS 98 MB, layer limit 128. Before (0.54.1): GPU stack off, selects 6–14 s. Next if needed: compressed off-screen rasters for dense layers |
| 7 | PSD export, Arabic translation, Google Play requirements | 🟡 PSD export with layers, folders, masks, blend modes ✅ (0.53.1); Arabic UI postponed (artists use English UIs); Google Play later |

## Phase 2 steps

1. ✅ Long stroke histories are baked into layer pixels in the background (0.32). Stroke and point limits stop blocking work.
2. ⬜ Undo stored as changed pixels (tiles) instead of whole-layer states.
3. ✅ Open projects in the background: layers render in parallel off the UI thread, the canvas shows as they arrive (0.33).
4. ✅ The layer limit follows device memory and canvas size, up to 128 (0.34). About 61 layers for a 4K canvas on Note 9.
5. ⬜ Tiles: layers split into blocks so empty areas cost nothing.

## Phase 4 steps (pen feel)

1. ✅ Lower S Pen latency: pen samples delivered unbuffered, a short predicted segment drawn ahead of the pen, event → draw latency in Diagnostics (0.36).
2. ✅ Stroke stabilization (StreamLine), one setting for all brushes for now (0.37). Pen event → draw measured at 2 ms median in 0.36.
3. ✅ Eyedropper: touch and hold (or hold the S Pen button) picks the color on screen, with a ring showing new and current color (0.38).
4. ✅ ColorDrop fill (0.39): drag the color onto the canvas, hold and slide for the threshold (live GPU preview, map built in steps), Continue filling, 1 px edge under lines. Note 9, 4K/48 layers: fill 1200 → 231 ms after the fast PNG writer and raster seeding (0.39.1). Reference layer (0.40) ✅.
5. ✅ Pen pressure curve (0.41, Reset in 0.41.1): four draggable points, monotone curve, Soft/Linear/Firm presets, live test pad with a pen pressure marker.

## Tablet findings (Redmi Pad 2 Pro, 2550×3300, 23 layers) — 0.87.0
- Gaussian Blur Apply 8241 ms: layer render 8015, effect 102, png 107. The wait is the full-size stroke replay, not the filter.
- Merge 10 layers 12114 ms: layers 11902 (waiting 11723), 4 at once.
- The close was an ANR (input timed out 5 s), not low memory (509 MB).
- 0.87.0: full-size layer render in row bands on all cores (adjust Apply, merge); merge keeps 2 layers in flight instead of 5;
  UI freeze watchdog + ANR main-thread stack in Last crash report; Actions → Layer render check (whole vs bands, pixels + ms).
- ANR cause (from the trace): two-finger Undo → rebuild → layer rasters replayed on the UI thread (also a 3.1 s freeze in toGpuRaster).
  0.88.0: missing rasters after Undo/Redo load off the UI thread like project open.
- Bands: 2235 → 864 ms on one layer. Differences came from library-brush grain moving with the strip offset (stamp matrix
  also moves the shader); 0.88.1 keeps grain out of the offset → tablet check: Same pixels.
- 0.88.1 on tablet: Undo after merge brings layers back gradually, no freeze. Merge still ~12.7 s (full-size replay of library dabs).
- 0.89.0: bake by replay cost (painted area ≥ 6× canvas, library stamps ×2; active layer stays vector).
  Tablet merge 10 layers: 12114 (0.86) → 8631 (bands) → 1076 ms (layers 879, png 167).
- Next: if bands are identical and fast, use them for baking and export too.

## GL: library dabs in C++ (0.95) — tried, turned off
- Note 9, 3840×2160 layer, 7 library strokes, bands: Android 276 ms · C++ 179 ms; 934k pixels differ (max 225/255);
  C++ also differed between whole and bands (26k px). Too little gain for the difference: off by default (0.95.2).
- QuickShape with the S Pen was slow: unbuffered pen events redrew the shape per event; now once per frame (0.95.1).

## Pan/zoom on the tablet (120 Hz, 49 layers) — 0.97.0
- Frame meter (GL build): before, frame avg 15.8 ms, worst 86.7, GPU avg 10.1 ms, 46% of frames slow.
- 0.97.0 flattens the whole stack into one GPU texture while two fingers move the canvas:
  frame avg 9.0–9.9 ms, worst 14.4–14.7, GPU avg 5.5–6.3 ms, 9–18% slow. Phone (60 Hz, 36 layers): 0 slow.

## GL: Noise in C++ (0.98) — tablet, 4K
- Engine check: Clouds (5) Kotlin 600 → C++ 39 ms, Ridges (7) 749 → 54 ms, identical pixels.
- Noise Apply 1290 ms = layer 914 + effect 194 + png 164: the wait is drawing the active layer at full size.
  0.98.1 draws it in the background as soon as an adjustment opens, so Apply finds it ready.
- Phone 4K after 0.98.1: Noise Apply 640 ms = layer 0 · effect 279 · png 337. PNG tiles already use BEST_SPEED on
  all cores; encoding later would block the UI thread at the Undo memory checks (image.bytes in ~10 places): not done.
  The user finds filters fast (compares them favourably with ibisPaint X).

## Finger chords on Xiaomi (0.98.2)
- HyperOS cancels close-together 3/4-finger touches (ACTION_CANCEL). CanvasLab (Compose) treats a cancel as fingers
  lifting, so its redo always worked. Creatiq now counts a still, short 3/4-finger chord even when cancelled;
  600 ms, 350 ms landing. Tablet: redo and full screen work every time, fingers together.

## Target API 36 (0.99.0)
- AGP 8.9.1, Gradle 8.11.1 (CI), compileSdk/targetSdk 36, build-tools 35.0.0.
- Back: on Android 16 an app targeting 36 gets no onBackPressed; back now goes through OnBackInvokedCallback
  (Android 13+), onBackPressed kept for older. At the gallery the task moves to the background.
- Edge-to-edge insets were already applied on Android 15+. Large screens: no orientation lock, nothing to change.
- Android Studio on the laptop must support AGP 8.9 (Meerkat or newer).

## Ideas from the published app's engine (not started — testing first)
- 10 more blend modes (Linear Burn, Vivid/Linear/Pin Light, Hard Mix, Subtract, Divide, Darker/Lighter Color):
  Android's BlendMode lacks them; needs our own shader (RuntimeShader on Android 13+, another path below).
- LZ4 for in-memory undo tiles (PNG stays for files): faster Apply, but more memory; measure first.
- Decision (user): pause new engine work, use the app and watch how it behaves.

## Benchmarks on Note 9 (4K, 16 layers, median ms)

| Version | Select (jump) | Hide | Show | Open (UI blocked) |
|---|---|---|---|---|
| 0.27 (start) | 804 | 1908 | 787 | — |
| 0.28 layer cache | 40 | 37 | 17 | 3146 |
| 0.29 GPU bands | 2.9 | 1.3 | 1.0 | 3006 |
| 0.30.1 per-layer GPU stack | 2.7 | 7.3 | 7.4 | 3021 |
| 0.33 background open | 2.6 | 7.2 | 8.3 | 290 (screen free), layers ready 1060 |
| 0.34, 48 layers | 6.7 | 11.1 | 10.5 | 326, layers ready 4618; frames ~145 ms (GPU draws 48 textures) |
| 0.35, 48 layers | 3.9 | 6.3 | 9.1 | 199, layers ready 3743; frame after a change ~175 ms (two big GPU merges) |
| 0.35.1, 48 layers | 2.8 | 8.0 | 8.2 | 204, layers ready 3611; pan/zoom frame 120 ms (renderer re-uploads all layer bitmaps) |
| 0.35.2, 48 layers, GPU rasters | 36.6 | 7.8 | 8.5 | 260, layers ready 3975; **pan/zoom 16.1 ms, hide/show 1 frame, app memory 78 MB, no memory warnings** |
| 0.35.4, 48 layers | 63 (read-back waited for: benchmark selects every frame) | 1.3 | 1.1 | 308, layers ready 4406; pan/zoom 15.7 ms |
| 0.35.5, 48 layers | 64 (finishStroke still waited for the read-back) | 1.4 | 1.4 | 291, layers ready 4061; pan/zoom 16.1 ms, app memory 73 MB |
| **0.35.6, 48 layers** | **0.7** | **0.9** | **1.1** | 285, layers ready 4045; **pan/zoom 15.6 ms, app memory 72 MB, 0 memory warnings, layer limit 64** |

## Phase 5: adjustments and filters (Procreate's full set as the target)

UI: the Adjustments button opens a bottom dock of icon + name tiles (scrolls on phones, fits on tablets),
the user's design. Choosing one shows only its controls above the dock with Cancel/Apply; sliding a
finger across the canvas changes the main value; holding on the canvas shows the image before.
Only finished tools are listed. Each applies to the active layer or the selection, and respects alpha lock.

| # | Tool | Kind | Controls | Status |
|---|---|---|---|---|
| 1 | Hue, Saturation, Brightness | color | three sliders | ✅ 0.46 |
| 2 | Gaussian Blur | filter | amount (drag on canvas) | ✅ 0.46 |
| 3 | Curves | color | Gamma (all) and R/G/B curves, histogram | ✅ 0.47 |
| 4 | Sharpen | filter | amount | ✅ 0.47 |
| 5 | Color Balance | color | cyan–red, magenta–green, yellow–blue for shadows / midtones / highlights | ✅ 0.48 |
| 6 | Gradient Map | color | gradient from dark to light, presets, editable stops | ✅ 0.48 |
| 7 | Motion Blur | filter | amount and direction (drag sets the angle) | ✅ 0.48 |
| 8 | Perspective Blur | filter | Positional (point) or Directional, focal point, amount | ✅ 0.48 |
| 9 | Noise | filter | Clouds / Billows / Ridges, scale, octaves, turbulence | ✅ 0.49 |
| 10 | Bloom | filter | amount, transition, size, burn | ✅ 0.49 |
| 11 | Glitch | filter | Artifact / Wave / Signal / Diverge, amount, block size, zoom | ✅ 0.49 |
| 12 | Halftone | filter | Full Color / Screen Print / Newspaper, dot size | ✅ 0.49 |
| 13 | Chromatic Aberration | filter | Perspective (focal point) or Displace, amount, transparency, falloff | ✅ 0.49 |
| 14 | Liquify | warp | Push, Twirl right/left, Pinch, Expand, Crystals, Edge, Reconstruct, Adjust, Reset; size, pressure, distortion, momentum | ✅ 0.50: Push, Twirl ↻/↺, Pinch, Expand, Reconstruct; Size, Pressure (Crystals, Edge, Adjust, Momentum later) |
| 15 | Clone | paint | source point, any brush | ✅ 0.52: aligned clone, source by tap/hold, soft brush with pressure |
| — | Pencil mode | all except Liquify and Clone | paint the adjustment on with the S Pen instead of the whole layer | ✅ 0.51 |

Apply timing, Note 9, 3840×2160 (0.49.3): Halftone 1586 ms (layer 597, effect 388 — was 1523 — png 462);
Noise 1049 ms with the layer pixels reused (effect 333, png 457). Effects run on all cores, PNG in parallel slices.

Brush benchmark (0.55, Note 9, 4K, 48 layers): every brush at 12/60/200 px, one pen move per frame —
work 0.1–0.3 ms median (max 1.4 ms), frame 15.0–15.9 ms median (60 fps). The brush engine is not a
bottleneck, so a GPU brush engine is not needed for speed; revisit only for new brush features.

### Undo memory (0.60.4)

Measured on the Note 9 (48-layer stress project, merges, clipping, blend modes, fills): 38 undo + 34 redo steps kept 38 pictures only for undo, 69.8 MB; Java heap 121 of 512 MB; layer rasters 347 of 468 MB (that is the 355 MiB "Render buffers"). Dense 4K pictures over 72 steps could reach the heap limit, so undo now keeps at most a quarter of the heap (128 MB here) in such pictures and drops the oldest steps beyond it. Tile-based undo stays in Phase 2.

### Tools added after the phases (0.62–0.65)

- Autosave every 15 s after a change, in the background; crash report and Android exit reasons in Diagnostics (0.63).
- Gradient Fill in the adjustments dock: linear/radial, over / on paint / behind, works on empty layers (0.64).
- Add text: nine system fonts, bold/italic, alignment, size; Arabic shaping; becomes a picture layer (0.65).
- Later: Edit Shape nodes for QuickShape; editable (re-openable) text.
- Phase 1 code split (0.65.1): MainActivity 4498 → 1019 lines; 76 functions moved unchanged into EditorTools, AdjustDock, Benchmarks, BrushPanels, LayerPanel, Export, Gallery and Saving (extension functions; a line-by-line comparison shows no code changed).
- Phase 2 tiled undo (0.66): pictures made by fills, filters, smudge, merges and text are 256-px PNG tiles with pixel hashes; unchanged tiles are shared with the previous picture, so undo keeps only changed tiles and saves compress only those. PNG encoding is now actually parallel (it ran on one thread).
- Export (0.66.1–0.66.2): 4K PNG of the 40–48-layer stress project went from 25.5 s (render 20.5, encode 5.0) to 12.2 s (render 11.7, encode 0.42), then to 5.45 s (render 4.78, encode 0.54) with bands drawn in parallel; strips decode only the tiles they touch; old single-PNG pictures are re-tiled in the background.


### UI pass (0.67–0.71)

- Gallery (0.67): logo header, 4:3 cards with size and time, long-press multi-select bar, canvas presets (Screen, Square, HD, 4K, A4, Letter, 4×6, Comic, Social, Story) and Custom with a live maximum per side (0.69.4).
- Adjustments dock (0.68): title chip, labeled sliders with colored tracks, slim Reset · Before/After · Cancel · Apply bar.
- Transform (0.69): Freeform/Uniform, Flip, 45°, Fit, Snap, Reset; tap the canvas for Cancel · Apply, tap Transform again to apply; box fits the visible ink (0.69.2). New Smudge/Brush/Eraser/Layers icons (0.69.1). Test builds share one signing key so updates install in place (0.69.3).
- Selection stage 1 (0.70): panel with Freehand/Rectangle/Ellipse, Add, Remove, Invert, Transform, Copy, Fill, Clear, Done.
- Selection as painting area (0.71): Done, or picking Brush, Eraser, Smudge or Adjustments, keeps an unmoved selection; strokes, smudge, ColorDrop and every adjustment change only what is inside it, undo/redo stay available, a pill clears it. Strokes store their selection in the file (signature 43525151). Empty layers can be selected. While selecting, two fingers pinch/pan and two- or three-finger taps undo/redo; the Undo button keeps the panel open (0.71.1).
- Canvas moves freely (0.71.2): it was held centered when smaller than the screen and its edges could not pass the screen edge; now any edge or corner can be brought to the middle, a quarter stays visible.
- Actions menu (0.72): dark grouped panel (File, Canvas, Layer, Testing) with line icons and value chips; the two benchmarks explain what they do and ask before running.
- Text tool (0.73): written live on the canvas and dragged into place; top bar with Keyboard · Font · Style (B, I, U, Outline, All caps, alignment) · Design (size, letter spacing, line spacing, opacity); last choices are kept for the session.
- Toolbar (0.74): the color swatch is pinned at the end while the other tools scroll, so dragging it out for ColorDrop never scrolls the bar; the square under the size/opacity sliders is an eyedropper (tap, then touch the canvas).
- Shared brush library (0.75): Eraser and Smudge each pick their own brush from the same library (tap the tool again to open it), remembered across sessions; Smudge uses the brush stamp shape (round for Classic brushes).
- Automatic selection (0.76): tap an area, slide left/right to change the threshold live; the area (from the layer, or the reference layer) is traced into an outline with holes as subtracted parts, sampled at up to 2048 px, so every selection action works on it.
- Selecting draws shapes only (0.76.1): handles and dragging the selection appear only with Transform open.
- Selection panel (0.76.2): Done replaced by Deselect (panel stays open; the toolbar Selection button closes it); coming from Selection, Brush/Eraser/Smudge just become active instead of opening the library, and only the tool in use shows active.
- Save & Load selections (0.77): Save in the Selection panel, up to 12 per project as thumbnails (tap to load, hold to delete), stored in the file (signature 43525152).
- Feather stage 1 (0.78): Feather slider in the Selection panel (0–250 px, blue soft preview); Fill, Clear, adjustments, Smudge and ColorDrop use the soft edge; stored in the file (signature 43525153). Brush/eraser strokes still clip hard (stage 2); Transform and Copy cut hard.
- Feather stage 2 (0.79): brush and eraser strokes fade at a feathered edge, live (overlay masked by the soft edge) and in replay (layer SRC_IN over the blurred shape). The eraser now paints with its own library brush (it was always Classic).
- Fix (0.79.1): projects with an eraser stroke made with a library brush failed to open (the reader still required Classic for erasers); feathered strokes leaked because ALPHA_8 masks draw as coverage of an opaque color, so DST_IN kept everything: masks drawn with DST_IN are ARGB now.
- Transform Distort (0.80): third mode next to Freeform/Uniform; four corner handles move on their own (perspective via setPolyToPoly); Flip, 45°, Fit, Reset and drag-to-move work on the corners; stored in the file (signature 43525154).
- Transform Warp (0.81): fourth mode; a 4×4 Bézier grid over the selection (16 points, drag elsewhere moves it all), preview and result with drawBitmapMesh; Apply bakes the layer to pixels like Liquify (one undo step).
- Fix (0.81.1): the Warp preview was not drawn (the layer took the plain path unless the selection had moved); undo waits while warping.
- Native engine start (0.82): Creatiq GL build type (applicationId …gallery.gl, "Creatiq GL", installs next to the stable app) with a C++ library via CMake/NDK; Smudge replay runs in C++ there, pixel-identical to Kotlin (checked on the JVM and in Actions › Engine check). Both APKs are published with each release.
- Native engine 2 (0.83): Smudge converts only the area its dabs reach (both engines; untouched semi-transparent pixels no longer change); ColorDrop threshold map and fill, and the Automatic selection area, in C++ for Creatiq GL, pixel-identical (JVM test and Engine check). Phone result for Smudge in 0.82: 476→174 ms, identical.
- ColorDrop map in C++ (0.83.1): colour differences worked out first on all cores, then the levels spread as runs along rows (scanline), one seed per stretch; same costs as the queue (fuzzed on 60 random images with blocked pixels and random budgets). 4K on x86: 120 → ~50 ms. Phone in 0.83: Kotlin 715 ms, old C++ 491 ms.
- First OpenGL step (0.84): GpuFilters (EGL off-screen GLES 3 context on its own thread) with a separable Gaussian blur, measured against the CPU preview blur in Engine check before it is wired to the Adjust preview. HSL preview was already on the GPU (ColorMatrixColorFilter).
- Fix (0.84.1): the GPU blur shader used `step` (a GLSL built-in) as a uniform name and failed to compile on Mali; ColorDrop in C++ no longer pins the layer pixels: they are copied in 1 MP slices once, the walk pins only the cost map in short steps (pinning blocked the garbage collector, felt slow). Phone 0.84: map 698 → 98 ms.
- Fix (0.84.2): ColorDrop C++ felt slower because 0.83.1 worked out every pixel's difference before the first preview (Kotlin does only the explored area): differences are now cached as the fill reaches them, arrays pinned in short steps. 4K x86: first preview (30%) 3 ms, full map 75 ms. Engine check shows the first-preview time.
- ColorDrop map back on Kotlin while drawing (0.84.3): phone 0.84.2 first preview Kotlin 4 ms vs C++ 8 ms, and ColorDrop still felt slower in GL; the C++ fill (73 → 17 ms) stays. Lesson: measure what the artist waits for.
- GPU blur (0.84.4): shrinking averages each block (no skipped pixels); Engine check compares CPU preview and GPU against an exact full-size blur, premultiplied (0.84.1 showed avg diff ~25 with unpremultiplied near-transparent pixels counted).
- GPU blur result (0.84.4, phone): CPU and GPU about equal speed, GPU a little less exact: not wired; GL pays off only when the canvas itself is drawn with GL.
- Editable text (0.85): text layers keep their text and style (TextSpec, signature 43525155); "Edit text" in Actions and the layer menu reopens the text tool with the old text hidden; editable while the picture is still the one made from the text (drawing on it or transforming it makes it a picture). The layer list shows "Text".
- Edit Shape (0.86): after a QuickShape an "Edit Shape" pill; it takes the shape back (undo) and shows handles: line ends, polygon/polyline corners, arc start/middle/end (circle through three points), ellipse axis ends (opposite handle mirrors). Tap away or Done commits one stroke; Undo while editing removes it, Redo brings the original back. Brush shapes without symmetry only.
- Translation (decided): later, words only (layout unchanged), language chosen in Settings (default English), professional wording like Procreate.
- Edit Shape fix (0.86.1): the layer stores a copy of each stroke (alpha lock stamped), so the shape is remembered from the layer.
- Before publishing (required): ~~target API 36~~ (done 0.99.0, tested on all three devices); remove the Testing section from release builds; make the GitHub repo private (user's decision: at publishing time; then build only on main to stay within 2000 free Actions minutes/month, and APK downloads need a GitHub login); sign with the real key in Android Studio, never creatiq-test.keystore; Closed testing first, then staged rollout.
- Timelapse (0.102.0–0.102.1): each change records one 1080p frame drawn by HardwareRenderer straight into the hardware H.264 encoder (canvas only), 900-frame segments next to the artwork, joined without re-encoding at Actions › Export timelapse. Short recordings play slower (each frame 1/30–1/10 s, aim ≥15 s). Actions › Timelapse recording On/Off (default On). Phone result: last frame 1 ms on the screen thread, 109 frames joined in 221 ms, video plays correctly with layers, blend modes and opacity; on/off works. Later: 30 s version, hold on the final artwork, 4K; tablet test on a large canvas (>900 frames).
- Next: soft-edged Transform/Copy; notes from real drawing.
