#include "noise.h"
#include <cmath>
#include <climits>
#include <cstdint>
#include <vector>

namespace creatiq {
static inline float hash01(int x, int y, int seed) {
    uint32_t h = (uint32_t)x * 374761393u + (uint32_t)y * 668265263u + (uint32_t)seed * 1442695040u;
    h = (h ^ (h >> 13)) * 1274126177u;
    h = h ^ (h >> 16);
    return (float)(h & 0xffffu) / 65535.f;
}

static inline float valueNoise(float x, float y, int seed) {
    const int xi = (int)std::floor(x);
    const int yi = (int)std::floor(y);
    const float xf = x - (float)xi;
    const float yf = y - (float)yi;
    const float u = xf * xf * (3.f - 2.f * xf);
    const float v = yf * yf * (3.f - 2.f * yf);
    const float a = hash01(xi, yi, seed), b = hash01(xi + 1, yi, seed);
    const float c = hash01(xi, yi + 1, seed), d = hash01(xi + 1, yi + 1, seed);
    return (a + (b - a) * u) + ((c + (d - c) * u) - (a + (b - a) * u)) * v;
}

static inline float noiseAt(float x, float y, int type, int octaves, int seed) {
    float sum = 0.f, amp = 1.f, freq = 1.f, total = 0.f;
    for (int o = 0; o < octaves; ++o) {
        float n = valueNoise(x * freq, y * freq, seed + o * 31);
        if (type == 1) n = std::fabs(n * 2.f - 1.f);
        else if (type == 2) { n = 1.f - std::fabs(n * 2.f - 1.f); n = n * n; }
        sum += n * amp; total += amp;
        amp *= .5f; freq *= 2.f;
    }
    return sum / total;
}

// Kotlin's Float.roundToInt (Java Math.round): floor(x + 1/2), exact.
static inline int roundJava(float x) { return (int)std::floor((double)x + 0.5); }

void noiseRows(int32_t* px, int w, int y0, int y1, float inv, int type, int octaves, float mix, int seed) {
    if (octaves < 1 || w <= 0) return;
    const float k = mix;
    // Along a row only x changes, so each octave's lattice column and smooth weight are worked out
    // once per column (the same float steps as noiseAt), and a pixel in the same lattice cell as its
    // left neighbour reuses that cell's four corner values.
    std::vector<int> cols((size_t)octaves * w);
    std::vector<float> us((size_t)octaves * w);
    for (int x = 0; x < w; ++x) {
        const float xs = (float)x * inv;
        float freq = 1.f;
        for (int o = 0; o < octaves; ++o) {
            const float fx = xs * freq;
            const int xi = (int)std::floor(fx);
            const float xf = fx - (float)xi;
            cols[(size_t)o * w + x] = xi;
            us[(size_t)o * w + x] = xf * xf * (3.f - 2.f * xf);
            freq *= 2.f;
        }
    }
    std::vector<int> rowY(octaves);
    std::vector<float> rowV(octaves);
    std::vector<int> lastX(octaves);
    std::vector<float> ca(octaves), cb(octaves), cc(octaves), cd(octaves);
    for (int y = y0; y < y1; ++y) {
        const float ys = (float)y * inv;
        float freq = 1.f;
        for (int o = 0; o < octaves; ++o) {
            const float fy = ys * freq;
            const int yi = (int)std::floor(fy);
            const float yf = fy - (float)yi;
            rowY[o] = yi;
            rowV[o] = yf * yf * (3.f - 2.f * yf);
            lastX[o] = INT32_MIN;
            freq *= 2.f;
        }
        for (int x = 0; x < w; ++x) {
            const int i = y * w + x;
            const uint32_t c = (uint32_t)px[i];
            if ((c >> 24) == 0) continue;
            float sum = 0.f, amp = 1.f, total = 0.f;
            for (int o = 0; o < octaves; ++o) {
                const int xi = cols[(size_t)o * w + x];
                const int yi = rowY[o];
                const int s = seed + o * 31;
                if (xi != lastX[o]) {
                    lastX[o] = xi;
                    ca[o] = hash01(xi, yi, s); cb[o] = hash01(xi + 1, yi, s);
                    cc[o] = hash01(xi, yi + 1, s); cd[o] = hash01(xi + 1, yi + 1, s);
                }
                const float u = us[(size_t)o * w + x], v = rowV[o];
                const float a = ca[o], b = cb[o], cq = cc[o], d = cd[o];
                float n = (a + (b - a) * u) + ((cq + (d - cq) * u) - (a + (b - a) * u)) * v;
                if (type == 1) n = std::fabs(n * 2.f - 1.f);
                else if (type == 2) { n = 1.f - std::fabs(n * 2.f - 1.f); n = n * n; }
                sum += n * amp; total += amp;
                amp *= .5f;
            }
            const float n = sum / total;
            auto ch = [&](int shift) {
                const float b = (float)((c >> shift) & 255u) / 255.f;
                const float o = b < .5f ? 2.f * b * n : 1.f - 2.f * (1.f - b) * (1.f - n);
                int v = roundJava((b + (o - b) * k) * 255.f);
                return v < 0 ? 0 : (v > 255 ? 255 : v);
            };
            px[i] = (int32_t)((c & 0xff000000u) | ((uint32_t)ch(16) << 16) | ((uint32_t)ch(8) << 8) | (uint32_t)ch(0));
        }
    }
}
}
