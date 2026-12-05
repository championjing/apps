cmake_minimum_required(VERSION 3.22)
project(xiaomi15u_native CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(xiaomi15u_native SHARED
    jni_bridge.cpp
    aaudio_capture.cpp
    nal_parse.cpp
    mov_muxer.cpp
)

target_link_libraries(xiaomi15u_native aaudio log)
