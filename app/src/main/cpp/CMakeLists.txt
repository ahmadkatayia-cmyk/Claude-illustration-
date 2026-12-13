cmake_minimum_required(VERSION 3.22.1)
project(creatiq CXX)
set(CMAKE_CXX_STANDARD 17)
add_library(creatiq SHARED jni.cpp smudge.cpp fill.cpp)
# Same float results as the Kotlin engine: no fused multiply-add, no fast-math.
target_compile_options(creatiq PRIVATE -O3 -ffp-contract=off -fno-fast-math)
find_package(Threads REQUIRED)
target_link_libraries(creatiq PRIVATE Threads::Threads)
