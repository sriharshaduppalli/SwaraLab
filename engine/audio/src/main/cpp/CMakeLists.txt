cmake_minimum_required(VERSION 3.22.1)
project(swaralab_oboe)

find_package(oboe REQUIRED CONFIG)

add_library(swaralab_oboe SHARED OboeBridge.cpp)
target_compile_features(swaralab_oboe PRIVATE cxx_std_17)
target_compile_options(
    swaralab_oboe
    PRIVATE
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:RelWithDebInfo>:-O3>
    -ffast-math
    -fno-finite-math-only
    -fvisibility=hidden
)
target_link_libraries(swaralab_oboe oboe::oboe android log)
