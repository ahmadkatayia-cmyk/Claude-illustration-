# Creatiq Gallery • 0.27.0

## Faster layer select, hide and show

Every visible layer group (a layer plus anything clipped to it) is now kept as a ready-made picture, cropped to where it has ink. Selecting another layer, hiding or showing a layer, or changing a layer's opacity now pastes these pictures together instead of redrawing every stroke of every layer. The first time a layer is drawn it is captured; the layer you just left is captured straight from the screen. A picture is only reused while that layer's strokes, photo, mask and clipped layers are unchanged, so edits and Undo/Redo always redraw correctly. The memory used grows with the phone's RAM (about 1/32, between 24 and 160 MiB), old pictures are dropped first, and everything is released when the system asks for memory. Artwork, saved files and PNG export are unchanged.

Phone check: open a drawing with many layers, select a few different layers, then hide and show some. After the first pass, Layer timing should show far lower Below/Above times and a non-zero cached count. Layers → Memory details shows the "Layer rasters" size. Also check that drawing, Undo/Redo, masks, clipping and opacity still look right.

## Layers panel

Tap an inactive row to select that layer; tap the active row again for its options. Swipe left or long-press a row to reveal Duplicate and Delete without selecting it first. Visibility and opacity have dedicated controls. Thumbnails are generated on a background worker and reused when the panel reopens. Only changed artwork or masks need a new preview. Small thumbnails are kept in memory until the current drawing closes. Alpha Lock is in the layer options; a separate full Layer Lock, grouping, and pixel selection by layer content are not included. The right-aligned panel floats over the canvas without resizing it, with a separate left-side options card. N opens the layer-opacity control. The white Background color row is read-only. Access render diagnostics by tapping the Layers title/caret.

## Color panel

Tap the color circle in the top strip or swatch on the left rail to open the compact floating panel. Its bottom tabs are Disc, Classic, Harmony, followed by Close. Basics supplies built-in quick swatches; tap the upper-right chip to recall the previous color. Disc has a hue ring plus an inner saturation/brightness disc. Classic exposes the same color through a rectangular field and three sliders. Harmony provides five schemes (Complementary, Split Complementary, Analogous, Triadic, and square Tetradic), a brightness slider, and selectable suggestions on the wheel or swatch row. The selected color stays the same when changing tabs; the current color, last tab, and scheme are remembered. Layer Mask uses its original black/gray/white selector instead. This change does not alter canvas or project files.

## Drawing workspace

Editor tools follow the supplied Creatiq artwork. The horizontal strip starts at Color and scrolls only when the tools do not fit. The left Size/Opacity rail is a separate overlay and does not resize the canvas when toggled. Brush and eraser size retain separate values. The selection and layer-opacity controls overlay the bottom edge; Save, Import, Photo, Export and Fit are in Actions. Smudge and Adjustments are reserved and inactive.

Device smoke test: open a saved drawing on a narrow phone and check that Color is at the right edge, then scroll to Gallery/Actions. Toggle the left rail twice while zoomed and check that the view and values are unchanged. Change the brush and eraser sizes independently, then use Undo/Redo and a Selection/Transform. On a wide tablet the full strip should remain visible.

## Gallery refresh

The Gallery follows the supplied Creatiq layout: title and New Canvas at the top, adaptive artwork grid, and Select / Import / Photo below. Tap a thumbnail to open or a name to rename. Selection actions work on saved projects; multi-project export produces a ZIP of individual PNG or Creatiq files. New Canvas supports presets and custom dimensions. Photo creates an editable project at image resolution (up to 12 MP and 32 MiB total embedded PNG); photo-bearing projects need 0.23.0 or later. Existing sketch files remain readable and unchanged by gallery naming. This development build does not migrate data from the separately published Play Store app.

## Reuse a lower checkpoint after restarting
On the first open of an eligible saved project, the existing six-group lower checkpoint is written asynchronously to one disposable private cache file (up to 8 MiB of pixels). The app still reads the project on every open and uses the checkpoint only if its SHA-256 digest, cache revision, checksum and backing dimensions match. It uses raw pixels to avoid compression/color conversion and keeps no extra long-lived bitmap. Missing, stale or corrupt cache data falls back to normal compositing. Open timing shows disk checkpoint when used. Prime by opening once and waiting briefly, then restart and open the same unchanged project.

## Save and return to Gallery
Tap Gallery in the editor to save and close in one step. New or edited documents are written atomically, and unchanged saved documents are closed without rewriting them. The editor releases its open project, render buffers, and undo history after success. A failed write leaves the existing file and editor open; no “Back to canvas” button is needed. The existing disk checkpoint can still speed up eligible reopens. Save in Actions still saves without closing.

Device smoke test: make a mark on a new canvas, tap Gallery without using Save, then open the new card and verify the mark. Add another mark to that project, tap Gallery again, and check that only the original card was updated. Reopening and closing it unchanged should not create a copy.

## Open timing
Open the same saved 16-layer project from Gallery, then open Layers → Open timing. The report separates reading and decoding from preparing and composing the canvas, and shows the elapsed time from the accepted open request to the first canvas frame submitted (or draw start on the fallback path). It excludes time spent deciding whether to discard unsaved work and does not measure physical display latency. Background warmup still runs separately after open. The measured stages include both fresh builds and eligible reopens.

## Optional lower-layer warmup
After opening an eligible project, the app waits 750 ms and prepares the same six-group checkpoint on a low-priority worker. This does not move any extra rendering into project open. Interaction or memory trim cancels warmup; no incomplete result can appear, and ordinary replay remains available. The retained checkpoint is still capped at 8 MiB. Warmup uses temporary compositor scratch and never holds a second checkpoint bitmap. In Layers → Memory details, Background warmup reports whether preparation completed. Compare an immediate first layer selection against a fresh reopen with warmup ready. Check pen response and project opening as well.

## Fast show for the selected layer
Hide leaves the selected layer's raw artwork in the existing display buffer; Show reuses it if its strokes have not changed. It does not allocate another bitmap or store extra project data. Visibility, opacity, masks, and clipping still apply independently. Hidden edits, switching to another layer, and project reloads use normal replay when the bitmap no longer matches. For a phone comparison, select Stress 11, hide and show it twice without changing selection, and compare Layer timing with 219 ms to the canvas frame on 0.22.0.

## Lower layer composite reuse
The editor can extend its existing lower composite or copy a checkpoint of the first six visible lower clipping groups, then replay only the rest. The checkpoint is one optional display-resolution bitmap, capped at 8 MiB; it is dropped on document changes, resize or memory pressure. Reuse requires the same visible groups, drawing data, masks and opacity in the same order. Full-resolution export and editable projects are unchanged. Layer timing shows the number of lower groups reused; Memory details shows the bitmap size.

## Independent raster groups

Layer selection can additionally capture up to two expensive, already isolated clipping or single-layer groups in display-resolution rasters, within a shared 16 MiB cap. Different active layers can reuse a group above or below the active boundary. Opacity is applied at the final draw; the cache never substitutes a standalone plain-stroke layer that normally draws directly onto a band. Entries match artwork, masks, opacity, visibility and visible clipping children, not names or row indices. Cheaper misses use ordinary replay. New capture only occurs on layer selection. The memory is optional and released on project close, resize or memory pressure. This is separate from the upper and lower composite checkpoints, each capped at 8 MiB. No project/export or UI format changes.

For a cold/warm comparison on the Note 9, open the 16-layer project and switch Stress 10 → Stress 3 twice. Compare tap-to-frame time and Independent group hits in Layer timing. Check that drawing, undo and clipping still look correct.

## Reuse stable upper layers

The editor retains one software-only upper-band checkpoint (up to 8 MiB) covering an unchanged suffix of whole clipping groups. When switching toward a lower layer, the old upper raster can be reused intact if it is still the top of the new band. A visibility change can reuse or extend the saved suffix; a new combination can still require a first replay. Cache keys include content identity, masks, opacity, and the visible clip children in order. The cached pixels are for the display-scale editor only; project files and PNG export still use the authoritative artwork. The checkpoint is discarded on project close, buffer resize, or memory pressure. Layers → Memory details shows the checkpoint bytes and group count.

Phone check: in the same 16-layer stress project, select Stress 10 then Stress 3, hide and show Layer 1, and repeat. Compare Above and Above groups reused in Layer timing. Verify the canvas on both visibility states and the unaffected mask/clipping behavior.

## Layer timing
On the Note 9, open a drawing where Layers feels slow. In Layers, select a different layer and use Hide and Show. Tap Layer timing for the latest six samples, newest first. Canvas update measures synchronous work in the drawing view and model; Layer controls measures synchronous row and button updates. Total measures synchronous work only. Tap to canvas frame and Tap to layer list frame are separate wall-clock times from touch release to the first frame submitted for their respective windows, or draw start when frame submission is not supported. This does not directly measure physical display latency. A superseded or missing frame is reported as not captured. Select, Hide and Show samples separate below, above, active replay and mask/clipping setup, and report groups reused above and below. Selection restyles its two affected rows without recreating thumbnails or the list. The upper composite can reuse its exact rendered prefix when groups are appended on top. An insertion, removal or edit within that prefix still requires the original rebuild path. Hide and Show only update the affected row and relevant controls. Samples reset when opening or creating a drawing. Artwork compositing and project encoding are unchanged.

## Copy to New Layer
Finish a rectangle, lasso, or combined selection and tap Copy to Layer before moving or transforming it. The selected portion of the active layer appears in place on a new layer. The original stays intact. The app reports the new layer name and count, and Layers opens at the selected layer. If Copy cannot add a layer, the app shows why. Opacity and the saved layer mask are copied; a clipped source produces a layer clipped to the same base. New paint on the copy is not constrained by the old selection. Undo removes the copy in one step. Saved copies require 0.21.0 or later; files without copies retain their prior encoding.

Phone check: choose two separate regions, subtract a hole, then copy a stroke with a soft edge. Hide the original (or disable its visibility temporarily on an unclipped sample) to check the edge and hole without double opacity. For an original base with clipped artwork above, hide the new copy and verify the original clipping is unchanged. Test Undo/Redo, save/reopen and PNG export.

## Add and Subtract selections
Open Select and start a rectangle or lasso. The shape button changes the next outline; the mode button offers New, Add, Subtract, or Move. Add supports intersecting or separate areas, Subtract cuts out any overlap. Choose Move to drag or use the transform handles. Apply commits the whole move/transform in one Undo step. Pending transformations must be applied or cancelled before changing the selection geometry. A compound selection supports up to 16 outlines and 4,096 lasso points in total.

For a test, start with a rectangle, add a separate lasso, and cut a hole from the rectangle. Move/rotate and apply. Undo, redo, save/reopen and export PNG. Saved compound edits need 0.20.0 or newer; files without those edits keep their existing encoding.


## Alpha Lock
Enable Alpha Lock on the current layer in Layers and paint as usual. New brush strokes recolor existing pixels at their original opacity, including their soft edges. No new opaque pixels are added. Turn Alpha Lock off to erase, clear, or transform the artwork. Layer Mask can still be edited independently. Unlocking does not change previous locked strokes. Undo/Redo and PNG export include the result. Editable projects with Alpha Lock enabled or locked strokes require 0.19.0; files not using it retain their previous format.

On the phone, paint a broad translucent line with a soft-looking edge. Turn on Alpha Lock and pass a wider, contrasting stroke across it, including empty space. Try Undo/Redo, save/reopen, switch layers, and compare PNG. Unlock and check that the original painted recolor stays inside the old edge while a new stroke can leave it.


## Layer Mask
In Layers, select a visible target and tap Add Mask or Edit Mask. Either action goes directly to the canvas in mask mode. An empty layer has no artwork to hide; the app calls that out. Black hides the artwork, white reveals it, and gray leaves it about half visible. Once editing a mask, the regular Color button becomes the Mask shade picker; Size controls the mask brush diameter and stylus pressure changes its width. The mask brush is solid. Tap Done Mask to return to normal painting. Mask options in Layers exposes Reset and Remove. Reset starts from a fully revealing mask; remove deletes the mask only. The original strokes remain editable. Undo/Redo includes mask strokes, creation, reset and removal. Layers can be duplicated with their masks.

Masks apply before layer opacity and clipping, to both the editor and full-resolution PNG. A mask is fixed in document coordinates when moving artwork selections. Editable projects with masks require 0.18.0 or later, while existing projects and unmasked exports remain compatible. On-device check: add a mask to a painted layer; paint black, gray and white on the same patch; undo/redo; check a clipped child, save/reopen and export PNG.


## PNG export progress
PNG export shows the actual phase: rendering the layers, preparing the PNG, or writing the file. The spinner is indeterminate; there is no estimated percentage. Progress is dismissed before the Android save dialog and after the save succeeds or fails. The same PNG and timing diagnostics remain available. No changes to image quality, compositing, or project encoding.

On a large canvas, export PNG, watch the preparation phases, and cancel the first file picker. Export again and save locally; check that the timing report appears and the PNG opens at its original resolution. The final write phase can be too brief to see for a local destination.


## PNG render details
After a successful PNG export, tap Render details in the timing dialog. The report splits full-resolution rendering into brush replay (including traversal and per-stroke opacity), saved selection moves/transforms, bitmap layer blending/clipping, and setup/other. The three slowest visible layers or clipping groups are inclusive timings, so they are not added to the phase totals. Only the full-resolution PNG path is timed; the edit canvas and gallery previews do not record metrics. Bitmap operations, PNG encoding settings, and the project file format stay the same.


## PNG export timing
A successful PNG export shows the time to render full-resolution layers, encode and stage the PNG in Creatiq's cache, then copy it to the chosen destination (including opening and closing that destination). The total adds these three phases, not the time spent in the Android file picker. No change to the renderer, PNG settings, or project format. Cancelled or failed exports do not produce a timing result.

Export the same 16-layer 4K fixture two or three times to local Downloads. Compare the three lines and confirm that the PNG opens at 3840×2160. Check that cancelling the picker and exporting an editable project still behave as before.


## 4K stress test
The experimental layer cap is now 16. Existing files and encoding are unchanged; Creatiq 0.16.x or earlier cannot open projects with more than eight layers. The 100,000-point and 1,500-action caps still apply. The two editable fixtures use 3840 × 2160 document pixels: the 16-layer file adds eight layers to the 8-layer control. Each includes variable-pressure strokes, blends, erasers, clipping masks and applied transforms. Editing uses the existing bounded preview; project data and PNG export retain full document dimensions.

Install the APK over 0.16.3. In Gallery → Import project, choose either .creatiq fixture, then open it. Compare first-open response, pinch zoom, a few pen strokes and Undo/Redo on each project. In Layers → Memory details, record Last project open. Use the fixtures to experiment without editing your own art. Device performance has not been measured.


Zoom and rotation now transform the same bounded editing surfaces; no vector replay runs on gesture start, frames, or release. At high magnification the editing preview may look softer, particularly with large imported canvases. PNG and editable projects retain their original data and export dimensions.
The Size button opens Brush & eraser controls: brush diameter (1–200 document pixels), brush opacity (1–100%), and separate eraser diameter (1–320 pixels). Size stays fixed in document space at different zoom levels. S Pen pressure still affects the stroke width. Settings are remembered across switching tools and restarting the app.

Opacity is applied once per stroke. Crossing the same line without lifting does not accumulate opacity, while two separate strokes blend at their overlap. Previously drawn strokes are unaffected by changes. Saved and exported editable projects retain both stroke widths and opacity; prior project versions remain readable. Classic-only projects stay readable by 0.9 and later. Projects containing new brush tips require 0.11 or later.

## Saved transform replay
Static isolated layers with a saved scale or rotation can replay into a smaller integer-aligned bitmap covering their strokes and every selection source and destination. Large regions still take the full-canvas route. Masks, active rendering, PNG export and the project format are not changed. Layers → Memory details names a “Bounded layer” and its dimensions when it qualifies. It reports the largest bounded workspace during the rebuild, not total process memory.

Test on the same saved eight-layer project: open it from Gallery, compare the image (particularly Layer 6), and check the Last project open line. Try a saved rotate and scale on a small selection, a canvas-wide selection, and clipped layer opacity. Confirm Undo/Redo and PNG still match.

## Diagnostic reporting
Open the same saved project as before and go to Layers → Memory details. Last project open is recorded separately from Latest rebuild, and shows which first operation requested each reusable strip or full-canvas temporary buffer. It excludes process, GPU and export memory. This reporting excludes allocation inside individual selection commands.

## Render memory
Inactive bands with no visible artwork no longer allocate a bitmap. Most temporary layer blending and clipping use reusable 256-row strips within one rebuild; operations that read across rows fall back to a full-resolution buffer when needed. Scratch bitmaps are released after compositing. The Layers dialog reports app-owned render bitmap bytes and scratch bytes allocated for the last rebuild; those are not total app RAM or GPU memory. Document format, backing resolution, and the separate PNG renderer are unchanged.

Open the same project as 0.16, select layers above and below clipped groups, and check seam appearance, zoom, eraser, Undo/Redo and PNG. Also compare the Layers readout with empty or hidden bands. Performance on the physical phone is not yet verified.

## Clipping masks
Put a shading layer above the base and choose Layers → Clip to below. Only pixels supported by the base alpha are visible. Multiple consecutive clipping layers use the same base, and hiding the base hides the group. Base opacity fades the group; clipped layer opacity controls the individual overlay. Unclip reveals the original strokes. Moving a base moves its group; deleting it detaches its children without deleting their artwork. Existing projects open normally and files with masks require 0.16 or newer. Export PNG preserves clipping; very large masked exports containing transformed child layers may exceed this build's memory limit.

Phone check: paint a filled shape, draw a stroke past it on the layer above, clip, hide/show the base, and compare Undo/Redo, Save/reopen and PNG. Compare pen/zoom responsiveness on an eight-layer drawing.

## Rename and duplicate layers
In Layers, select a layer, then choose Rename or Duplicate. The duplicate is inserted directly above the source, keeps its strokes, edits, visibility and opacity, and can be edited separately. Both actions support Undo/Redo. The layer limit still applies, and duplicates must fit the document's drawing budget. A project with custom layer names needs 0.15.1 or newer; earlier projects still open.

Test with fewer than eight layers. Rename and duplicate a semi-transparent layer, change or hide the copy, and confirm the original stays the same. Undo/Redo, then save and reopen.

## Layer opacity
Select a layer in Layers and tap Opacity. The slider previews 0–100% on the canvas; Apply commits one undo step and Cancel discards the preview. Opacity is applied to the whole layer after strokes, erasing and transformations, not to each individual stroke. The eye/visibility control remains separate. PNG export uses the layer opacity; projects with modified layer opacity need 0.15 or later.

Test on the eight-layer drawing with overlapping opaque strokes: use 25%, compare the overlap and solo areas, undo/redo, save and reopen, and compare PNG. A different layer's strokes should remain unchanged.

## Brush files
In Tips → Brush files, export the selected brush to a .creatiqbrush file or import one. Files contain the name, built-in base and recipe settings; both devices must support the format. On the same device an imported duplicate is renamed (2), rather than overwriting the existing brush. This is separate from PNG and editable project import/export. No project file format changes.

Test on the phone: export a named HB copy, re-import the file, compare the original and numbered copy in the preview, then draw and reopen the project. Try cancelling the picker and selecting a PNG; neither should change the brush library.

## Brush Studio
Choose a base in Tips, reopen Tips, and tap Brush Studio. Adjust grain coverage, stamp spacing and pressure response; draw on the preview pad with the S Pen before saving a local copy under a new name. Smooth Ink intentionally has no grain. A saved brush appears in Tips and survives app restart. To delete a custom copy, select it, open Brush Studio and choose Delete copy; older artwork remains unchanged because recipes are embedded per stroke. Projects containing changed recipes need 0.14 or later, while previous versions remain readable on 0.14.

Test a denser HB with low pressure response: draw in the preview and on the eight-layer document, save/reopen, then delete the custom preset and check that the saved drawing looks the same.

## On-canvas handles
After making a Rectangle or Lasso selection, drag a square corner to resize uniformly around the center. Drag the round handle to rotate, or drag inside the selection to move. Use Apply/Cancel as before. Transform remains available for numeric size and angle. The handles may move to the other side of the frame when they would be off-screen; numeric controls remain available if the view is cropped. The project format is unchanged.

Test on the same eight-layer drawing: resize and rotate with both selection shapes, drag the result, apply, undo/redo, and save/reopen. Also try a selection near a canvas edge or with the viewing angle rotated.

## Transform
With a Rectangle or Lasso selected, open Transform. Adjust uniform size (25–300%) and rotation, then Done and Apply. The adjustment is around the selection center and affects only the active layer. Cancel leaves the artwork unchanged. Parts outside the canvas are clipped when applied. Very large selections (more than 4,194,304 source pixels) can still move but cannot rotate or resize in this build.

Test 150% and 45° on a selection over two separate layers, then Undo/Redo, save/reopen, and export PNG. Files with saved scale/rotation require 0.13 or newer; previous formats remain readable.

## Freehand selection
Tap Select → Lasso, trace the outline, lift to close it, then drag from inside and apply or cancel. The editor moves only the freehand shape, leaving pixels outside the outline in place. Rectangle remains available. Projects that contain a saved lasso move need 0.12.1 or newer; existing rectangle and brush projects are still readable. Test a concave selection on an existing multi-layer drawing, overlap the old position, undo/redo, save/reopen, and export PNG.

## Rectangular selection
On a visible layer with artwork, tap Select, drag a box, then drag inside the box. Apply move commits one undoable edit; Cancel leaves the layer unchanged. The box is limited to the canvas; other layers are not moved. Zoom/rotate before entering selection mode. Only projects with applied moves require 0.12 or newer; older projects remain readable. PNG exports include the move.

On Galaxy Note 9, place a partly transparent stroke on a separate layer, move a box cutting across it, then Undo/Redo, Save/reopen and export PNG. Do the same with a destination overlapping the source, and check Cancel leaves no change.

## Test brush tips on Galaxy Note 9
1. Install over 0.10.3 without uninstalling.
2. Open Tips and draw strokes of the same color and size with HB Pencil, Smooth Ink and Dry Gouache. Try light then firm pressure on the pencil. Verify the eraser still affects the active layer only.
3. Save, reopen, and export PNG. Check older projects retain their original strokes, and repeat the zoom and undo/redo test with eight layers.

## Navigation checks
1. Install the new APK from the ZIP directly over 0.9.
2. Reopen the existing four-layer drawing and pinch in and out several times. The view can shrink below Fit, down to one quarter of fitted size.
3. Twist two fingers to rotate. Draw in the rotated view to check tip alignment; try erasing and using a translucent brush on separate layers.
4. Tap Fit to reset rotation and zoom. Check two-finger undo, three-finger redo, save/reopen and PNG export. Canvas navigation only changes what you see on screen.

A bounded document-space composite is reused while moving the canvas; detailed view buffers are redrawn at the final camera. File formats are unchanged. Host tests cover geometry and project regressions; physical-device rendering and performance still need a check.

Test the same five-layer drawing: start a pinch, release it and draw immediately; undo/redo a painted stroke and an eraser stroke. Check that other layers and exported PNG are unchanged. Typical last-stroke undo redraws only its affected region, and redo reapplies that stroke alone. Device speed has not been verified.
