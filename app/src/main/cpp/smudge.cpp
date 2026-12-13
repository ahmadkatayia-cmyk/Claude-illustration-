#include "smudge.h"
#include <vector>

namespace creatiq {

static inline int clampi(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

void premultiply(uint32_t* px, size_t n) {
    for (size_t i = 0; i < n; i++) {
        uint32_t c = px[i];
        uint32_t a = c >> 24;
        if (a == 255) continue;
        if (a == 0) { px[i] = 0; continue; }
        uint32_t r = (((c >> 16) & 255) * a + 127) / 255;
        uint32_t g = (((c >> 8) & 255) * a + 127) / 255;
        uint32_t b = ((c & 255) * a + 127) / 255;
        px[i] = (a << 24) | (r << 16) | (g << 8) | b;
    }
}

void unpremultiply(uint32_t* px, size_t n) {
    for (size_t i = 0; i < n; i++) {
        uint32_t c = px[i];
        uint32_t a = c >> 24;
        if (a == 255) continue;
        if (a == 0) { px[i] = 0; continue; }
        uint32_t r = (((c >> 16) & 255) * 255 + a / 2) / a; if (r > 255) r = 255;
        uint32_t g = (((c >> 8) & 255) * 255 + a / 2) / a; if (g > 255) g = 255;
        uint32_t b = ((c & 255) * 255 + a / 2) / a; if (b > 255) b = 255;
        px[i] = (a << 24) | (r << 16) | (g << 8) | b;
    }
}

namespace {

class Smudger {
public:
    Smudger(float radius, const float* cover, int side) : radius_(radius) {
        int s = (int)(radius * 2);
        size_ = (s < 2 ? 2 : s) + 1;
        carry_.assign((size_t)size_ * size_ * 4, 0.f);
        weight_.assign((size_t)size_ * size_, 0.f);
        for (int j = 0; j < size_; j++) for (int i = 0; i < size_; i++) {
            float dx = i + .5f - size_ / 2.f;
            float dy = j + .5f - size_ / 2.f;
            float d2 = (dx * dx + dy * dy) / (radius * radius);
            float wt;
            if (d2 >= 1.f) wt = 0.f;
            else if (cover) {
                float u = (i + .5f) / size_, v = (j + .5f) / size_;
                int x = clampi((int)(u * side), 0, side - 1);
                int y = clampi((int)(v * side), 0, side - 1);
                wt = cover[y * side + x];
            } else { float q = 1.f - d2; wt = q * q; }
            weight_[(size_t)j * size_ + i] = wt;
        }
    }

    void pickUp(const uint32_t* px, int w, int h, float cx, float cy) {
        int ox = (int)(cx - radius_), oy = (int)(cy - radius_);
        for (int j = 0; j < size_; j++) for (int i = 0; i < size_; i++) {
            int x = clampi(ox + i, 0, w - 1), y = clampi(oy + j, 0, h - 1);
            uint32_t c = px[(size_t)y * w + x];
            float* k = &carry_[((size_t)j * size_ + i) * 4];
            k[0] = (float)(c >> 24); k[1] = (float)((c >> 16) & 255);
            k[2] = (float)((c >> 8) & 255); k[3] = (float)(c & 255);
        }
        started_ = true;
    }

    void dab(uint32_t* px, int w, int h, float cx, float cy, float strength) {
        if (!started_) { pickUp(px, w, h, cx, cy); return; }
        int ox = (int)(cx - radius_), oy = (int)(cy - radius_);
        int x0 = ox < 0 ? 0 : ox, y0 = oy < 0 ? 0 : oy;
        int x1 = ox + size_ > w ? w : ox + size_, y1 = oy + size_ > h ? h : oy + size_;
        if (x0 >= x1 || y0 >= y1) return;
        float s = strength < 0.f ? 0.f : (strength > 1.f ? 1.f : strength);
        float pickup = .12f + .55f * (1.f - s);
        for (int y = y0; y < y1; y++) {
            int j = y - oy;
            for (int x = x0; x < x1; x++) {
                int i = x - ox;
                float t = weight_[(size_t)j * size_ + i];
                if (t <= 0.f) continue;
                float f = t * s;
                float* k = &carry_[((size_t)j * size_ + i) * 4];
                size_t idx = (size_t)y * w + x;
                uint32_t c = px[idx];
                float a = (float)(c >> 24), r = (float)((c >> 16) & 255);
                float g = (float)((c >> 8) & 255), b = (float)(c & 255);
                float na = a + (k[0] - a) * f;
                float nr = r + (k[1] - r) * f;
                float ng = g + (k[2] - g) * f;
                float nb = b + (k[3] - b) * f;
                px[idx] = ((uint32_t)clampi((int)na, 0, 255) << 24) | ((uint32_t)clampi((int)nr, 0, 255) << 16) |
                          ((uint32_t)clampi((int)ng, 0, 255) << 8) | (uint32_t)clampi((int)nb, 0, 255);
                float p = pickup * t;
                k[0] += (na - k[0]) * p;
                k[1] += (nr - k[1]) * p;
                k[2] += (ng - k[2]) * p;
                k[3] += (nb - k[3]) * p;
            }
        }
    }

private:
    float radius_;
    int size_;
    bool started_ = false;
    std::vector<float> carry_, weight_;
};

}  // namespace

void replaySmudge(uint32_t* px, int w, int h, float radius, const float* dabs, int dabCount,
                  const float* cover, int side, bool alphaLock) {
    if (dabCount <= 0) return;
    // The area the dabs can read or change (same bounds as smudgeArea in Smudge.kt).
    float minX = dabs[0], maxX = dabs[0], minY = dabs[1], maxY = dabs[1];
    for (int d = 1; d < dabCount; d++) {
        float x = dabs[3 * d], y = dabs[3 * d + 1];
        if (x < minX) minX = x; if (x > maxX) maxX = x;
        if (y < minY) minY = y; if (y > maxY) maxY = y;
    }
    float reach = radius + 3.f;
    int x0 = clampi((int)(minX - reach), 0, w), y0 = clampi((int)(minY - reach), 0, h);
    int x1 = clampi((int)(maxX + reach + 1.f), 0, w), y1 = clampi((int)(maxY + reach + 1.f), 0, h);
    if (x1 <= x0 || y1 <= y0) return;
    int rw = x1 - x0;
    std::vector<uint8_t> keep;
    if (alphaLock) {
        keep.resize((size_t)rw * (y1 - y0));
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++)
            keep[(size_t)(y - y0) * rw + (x - x0)] = (uint8_t)(px[(size_t)y * w + x] >> 24);
    }
    for (int y = y0; y < y1; y++) premultiply(px + (size_t)y * w + x0, (size_t)rw);
    Smudger smudger(radius, cover, side);
    for (int d = 0; d < dabCount; d++) smudger.dab(px, w, h, dabs[3 * d], dabs[3 * d + 1], dabs[3 * d + 2]);
    for (int y = y0; y < y1; y++) unpremultiply(px + (size_t)y * w + x0, (size_t)rw);
    if (alphaLock) for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
        uint32_t a = keep[(size_t)(y - y0) * rw + (x - x0)];
        size_t i = (size_t)y * w + x;
        px[i] = a == 0 ? 0 : ((px[i] & 0xffffffu) | (a << 24));
    }
}

}  // namespace creatiq
