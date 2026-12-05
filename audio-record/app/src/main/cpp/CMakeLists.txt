cmake_minimum_required(VERSION 3.22)
project(aaudio_rec CXX)

set(CMAKE_CXX_STANDARD 17)

add_library(aaudio_rec SHARED aaudio_rec.cpp)

target_link_libraries(aaudio_rec
    aaudio
    log
)
