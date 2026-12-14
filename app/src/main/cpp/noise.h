#pragma once
#include <cstdint>

namespace creatiq {
// Noise filter (Adjustments.kt applyNoise) on rows [y0, y1) of unpremultiplied ARGB, same math:
// value noise with octaves, overlaid on the colors with strength mix. inv = 1 / (pixels per feature).
void noiseRows(int32_t* px, int w, int y0, int y1, float inv, int type, int octaves, float mix, int seed);
}
