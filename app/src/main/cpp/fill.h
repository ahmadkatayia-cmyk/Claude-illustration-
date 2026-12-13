// ColorDrop and Automatic selection in C++: the same integer math as ColorDrop.kt and AutoSelect.kt.
#pragma once
#include <cstdint>
#include <vector>

namespace creatiq {

// The ColorDrop threshold map, built level by level (see DropCosts in ColorDrop.kt).
class DropMap {
public:
    DropMap(int w, int h, int start, uint32_t seed);
    // Explore up to level. budget: pixels to visit before returning (<= 0: no limit).
    // Returns the level now final; when the budget ran out first, -100 minus that level.
    int run(const uint32_t* px, int8_t* cost, int level, long budget);
private:
    int w_, h_, sa_, sr_, sg_, sb_, done_ = -1;
    std::vector<int> buckets_[255];
    // Each pixel's color difference from the seed (0..255), worked out once on all cores.
    std::vector<uint8_t> diff_;
    void prepare(const uint32_t* px);
};

void applyColorDrop(uint32_t* px, const int8_t* cost, int w, int h, int level, uint32_t color, bool alphaLock);

// Automatic selection: 1 for the 4-connected area within threshold (0..255) of the seed, else 0.
void autoRegion(const uint32_t* px, int w, int h, int sx, int sy, int limit, uint8_t* mask);

}  // namespace creatiq
