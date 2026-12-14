#pragma once
#include <cstdint>

namespace creatiq {
// Library-brush dabs of one stroke segment, accumulated (source-over) as coverage into an 8-bit
// buffer of w x h whose pixel (0,0) is device pixel (ox, oy). Each dab: cx, cy, cos, sin, sx, sy,
// alpha (0..255): the 128 x 128 stamp centered at (cx, cy), scaled by sx, sy and turned. Stamp and
// grain are read nearest-neighbour, as the drawing path does (no bitmap filtering); the grain repeats
// in stamp space, one grain texel per grainStep stamp units. grain may be null.
void libraryDabs(uint8_t* out, int stride, int w, int h, int ox, int oy, const uint8_t* stamp,
                 const uint8_t* grain, float grainInv, const float* dabs, int count);
}
