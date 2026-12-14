#include "dabs.h"
#include <cmath>
#include <cstring>
#include <algorithm>

namespace creatiq {
static constexpr int N = 128;

void libraryDabs(uint8_t* out, int stride, int w, int h, int ox, int oy, const uint8_t* stamp,
                 const uint8_t* grain, float grainInv, const float* dabs, int count) {
    for (int y = 0; y < h; ++y) std::memset(out + (size_t)y * stride, 0, (size_t)w);
    for (int k = 0; k < count; ++k) {
        const float* d = dabs + k * 7;
        const float cx = d[0], cy = d[1], c = d[2], s = d[3], sx = d[4], sy = d[5];
        const int alpha = (int)d[6];
        if (sx <= 0.f || sy <= 0.f || alpha <= 0) continue;
        const float hx = 64.f * (std::fabs(c * sx) + std::fabs(s * sy));
        const float hy = 64.f * (std::fabs(s * sx) + std::fabs(c * sy));
        const int x0 = std::max(0, (int)std::floor(cx - hx) - ox - 1);
        const int x1 = std::min(w, (int)std::ceil(cx + hx) - ox + 1);
        const int y0 = std::max(0, (int)std::floor(cy - hy) - oy - 1);
        const int y1 = std::min(h, (int)std::ceil(cy + hy) - oy + 1);
        if (x0 >= x1 || y0 >= y1) continue;
        const float isx = 1.f / sx, isy = 1.f / sy;
        for (int y = y0; y < y1; ++y) {
            uint8_t* row = out + (size_t)y * stride;
            const float dy = (float)(y + oy) + .5f - cy;
            // Stamp coordinates move linearly along the row.
            const float dx0 = (float)(x0 + ox) + .5f - cx;
            float u = (c * dx0 + s * dy) * isx + 64.f;
            float v = (-s * dx0 + c * dy) * isy + 64.f;
            const float du = c * isx, dv = -s * isy;
            for (int x = x0; x < x1; ++x, u += du, v += dv) {
                if (u < 0.f || v < 0.f || u >= (float)N || v >= (float)N) continue;
                int a = stamp[(int)v * N + (int)u];
                if (a == 0) continue;
                if (grain) {
                    int gx = (int)std::floor(u * grainInv) % N; if (gx < 0) gx += N;
                    int gy = (int)std::floor(v * grainInv) % N; if (gy < 0) gy += N;
                    a = a * grain[gy * N + gx];
                    a = (a + 127) / 255;
                }
                a = (a * alpha + 127) / 255;
                if (a == 0) continue;
                const int o = row[x];
                row[x] = (uint8_t)(a + (o * (255 - a) + 127) / 255);
            }
        }
    }
}
}
