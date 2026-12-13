// Smudge engine in C++: the same math as Smudge.kt (Smudger, replaySmudge), float for float,
// so both give identical pixels. Built with -ffp-contract=off to keep that true on ARM.
#pragma once
#include <cstdint>
#include <cstddef>

namespace creatiq {

// px: w*h ARGB, unpremultiplied, changed in place. dabs: x, y, strength for each dab.
// cover: optional brush stamp coverage (side*side, 0..1), or null for the soft round dab.
void replaySmudge(uint32_t* px, int w, int h, float radius, const float* dabs, int dabCount,
                  const float* cover, int side, bool alphaLock);

void premultiply(uint32_t* px, size_t n);
void unpremultiply(uint32_t* px, size_t n);

}  // namespace creatiq
