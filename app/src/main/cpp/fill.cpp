#include "fill.h"
#include <cstdlib>
#include <thread>
#include <algorithm>

namespace creatiq {

static inline int channel(uint32_t c, int shift, int a) { return ((int)((c >> shift) & 255) * a + 128) * 257 >> 16; }

DropMap::DropMap(int w, int h, int start, uint32_t seed) : w_(w), h_(h) {
    sa_ = (int)(seed >> 24);
    sr_ = channel(seed, 16, sa_); sg_ = channel(seed, 8, sa_); sb_ = channel(seed, 0, sa_);
    buckets_[0].reserve(4096);
    buckets_[0].push_back(start);
}

void DropMap::prepareRows(const uint32_t* rows, int y0, int y1) {
    size_t n = (size_t)(y1 - y0) * w_;
    if (diff_.empty()) diff_.resize((size_t)w_ * h_);
    uint8_t* out = diff_.data() + (size_t)y0 * w_;
    const uint32_t* px = rows;
    unsigned cores = std::max(1u, std::min(8u, std::thread::hardware_concurrency()));
    auto part = [&](size_t from, size_t to) {
        for (size_t q = from; q < to; q++) {
            uint32_t c0 = px[q];
            int a = (int)(c0 >> 24);
            int d = std::abs(a - sa_);
            int e = std::abs(channel(c0, 16, a) - sr_); if (e > d) d = e;
            e = std::abs(channel(c0, 8, a) - sg_); if (e > d) d = e;
            e = std::abs(channel(c0, 0, a) - sb_); if (e > d) d = e;
            out[q] = (uint8_t)d;
        }
    };
    if (cores == 1 || n < 65536) { part(0, n); return; }
    std::vector<std::thread> threads;
    for (unsigned t = 1; t < cores; t++) threads.emplace_back(part, n * t / cores, n * (t + 1) / cores);
    part(0, n / cores);
    for (auto& t : threads) t.join();
}

int DropMap::run(int8_t* cost, int level, long budget) {
    if (diff_.empty()) return -3;
    const uint8_t* diff = diff_.data();
    int last = level < 0 ? 0 : (level > 254 ? 254 : level);
    long work = 0;
    int bucket = done_ + 1;
    // A pixel's cost is the largest difference met on the easiest path. In level b the area of pixels
    // within b of the seed spreads as runs along rows (scanline); a neighbour above b gets its own
    // difference as its final cost and waits in that level. Same costs as the pixel-by-pixel queue.
    auto reach = [&](int q, int b, std::vector<int>& here) {
        int d = diff[q];
        if (d <= b) { cost[q] = (int8_t)b; here.push_back(q); }
        else { int c = d > 254 ? 254 : d; cost[q] = (int8_t)c; buckets_[c].push_back(q); }
    };
    while (bucket <= last) {
        std::vector<int>& list = buckets_[bucket];
        while (!list.empty()) {
            int p = list.back();
            list.pop_back();
            int y = p / w_, x = p - y * w_;
            size_t row = (size_t)y * w_;
            // Grow the run left and right over pixels within this level.
            int l = x, r = x;
            while (l > 0 && cost[row + l - 1] == -1 && diff[row + l - 1] <= bucket) { cost[row + l - 1] = (int8_t)bucket; l--; }
            while (r < w_ - 1 && cost[row + r + 1] == -1 && diff[row + r + 1] <= bucket) { cost[row + r + 1] = (int8_t)bucket; r++; }
            if (l > 0 && cost[row + l - 1] == -1) reach((int)(row + l - 1), bucket, list);
            if (r < w_ - 1 && cost[row + r + 1] == -1) reach((int)(row + r + 1), bucket, list);
            for (int ny = y - 1; ny <= y + 1; ny += 2) {
                if (ny < 0 || ny >= h_) continue;
                size_t nrow = (size_t)ny * w_;
                for (int nx = l; nx <= r; nx++) {
                    if (cost[nrow + nx] != -1) continue;
                    if (diff[nrow + nx] <= bucket) {
                        // One seed per stretch: the run grown from it covers the rest of the stretch.
                        cost[nrow + nx] = (int8_t)bucket;
                        list.push_back((int)(nrow + nx));
                        while (nx < r && cost[nrow + nx + 1] == -1 && diff[nrow + nx + 1] <= bucket) nx++;
                    } else reach((int)(nrow + nx), bucket, list);
                }
            }
            work += r - l + 1;
            if (budget > 0 && work >= budget) return -100 - done_;
        }
        std::vector<int>().swap(list);
        done_ = bucket;
        bucket++;
    }
    return done_;
}

static uint32_t srcOver(uint32_t src, uint32_t dst) {
    int sa = (int)(src >> 24);
    if (sa == 255) return src;
    if (sa == 0) return dst;
    int da = (int)(dst >> 24);
    int outA = sa + da * (255 - sa) / 255;
    if (outA == 0) return 0;
    auto ch = [&](int shift) {
        int s = (int)((src >> shift) & 255), d = (int)((dst >> shift) & 255);
        int v = (s * sa + d * da * (255 - sa) / 255) / outA;
        return (uint32_t)(v < 0 ? 0 : (v > 255 ? 255 : v));
    };
    return ((uint32_t)outA << 24) | (ch(16) << 16) | (ch(8) << 8) | ch(0);
}

void applyColorDrop(uint32_t* px, const int8_t* cost, int w, int h, int level, uint32_t color, bool alphaLock) {
    auto inside = [&](size_t i) { return (int)(uint8_t)cost[i] <= level; };
    int minX = w, minY = h, maxX = -1, maxY = -1;
    for (int y = 0; y < h; y++) {
        size_t row = (size_t)y * w;
        for (int x = 0; x < w; x++) if (inside(row + x)) {
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            maxY = y;
        }
    }
    if (maxX < 0) return;
    int ya = minY - 1 < 0 ? 0 : minY - 1, yb = maxY + 1 > h - 1 ? h - 1 : maxY + 1;
    int xa = minX - 1 < 0 ? 0 : minX - 1, xb = maxX + 1 > w - 1 ? w - 1 : maxX + 1;
    for (int y = ya; y <= yb; y++) {
        size_t row = (size_t)y * w;
        for (int x = xa; x <= xb; x++) {
            size_t i = row + x;
            uint32_t old = px[i];
            if (inside(i)) {
                if (alphaLock) {
                    uint32_t a = old >> 24;
                    px[i] = a == 0 ? old : ((srcOver(color, old) & 0xffffffu) | (a << 24));
                } else px[i] = srcOver(color, old);
            } else if (!alphaLock) {
                bool edge = false;
                for (int dy = -1; dy <= 1 && !edge; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w || (dx == 0 && dy == 0)) continue;
                        if (inside((size_t)yy * w + xx)) { edge = true; break; }
                    }
                }
                if (edge) px[i] = srcOver(old, color);
            }
        }
    }
}

static inline uint32_t premul(uint32_t c) {
    uint32_t a = c >> 24;
    auto ch = [&](uint32_t v) { return (v * a + 127) / 255; };
    return (a << 24) | (ch((c >> 16) & 255) << 16) | (ch((c >> 8) & 255) << 8) | ch(c & 255);
}

static inline int distance(uint32_t a, uint32_t b) {
    int d = std::abs((int)(a >> 24) - (int)(b >> 24));
    int e = std::abs((int)((a >> 16) & 255) - (int)((b >> 16) & 255)); if (e > d) d = e;
    e = std::abs((int)((a >> 8) & 255) - (int)((b >> 8) & 255)); if (e > d) d = e;
    e = std::abs((int)(a & 255) - (int)(b & 255)); if (e > d) d = e;
    return d;
}

void autoRegion(const uint32_t* px, int w, int h, int sx, int sy, int limit, uint8_t* mask) {
    size_t n = (size_t)w * h;
    for (size_t i = 0; i < n; i++) mask[i] = 0;
    if (sx < 0 || sx >= w || sy < 0 || sy >= h) return;
    uint32_t seed = premul(px[(size_t)sy * w + sx]);
    auto ok = [&](size_t i) { return mask[i] == 0 && distance(premul(px[i]), seed) <= limit; };
    std::vector<int> stack;
    stack.reserve(1024);
    stack.push_back(sy * w + sx);
    while (!stack.empty()) {
        int p = stack.back();
        stack.pop_back();
        if (!ok((size_t)p)) continue;
        int y = p / w, l = p % w, r = l;
        while (l > 0 && ok((size_t)y * w + l - 1)) l--;
        while (r < w - 1 && ok((size_t)y * w + r + 1)) r++;
        for (int x = l; x <= r; x++) mask[(size_t)y * w + x] = 1;
        for (int ny : {y - 1, y + 1}) {
            if (ny < 0 || ny >= h) continue;
            int x = l;
            while (x <= r) {
                if (ok((size_t)ny * w + x)) {
                    stack.push_back(ny * w + x);
                    while (x <= r && ok((size_t)ny * w + x)) x++;
                } else x++;
            }
        }
    }
}

}  // namespace creatiq
