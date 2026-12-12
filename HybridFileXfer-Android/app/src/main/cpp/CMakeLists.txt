cmake_minimum_required(VERSION 3.13)

project("hybridfilexfer")

add_library(native-memory SHARED native-memory.cpp)

find_library(log-lib log)

target_link_libraries(native-memory
        android
        log)

# 16KB 页对齐：把 LOAD 段按 16KB 边界对齐，满足 Android 15+ 的要求。
# 不设置时 clang 默认按 4KB 对齐，在 16KB 页设备上会被系统拒绝加载。
target_link_options(native-memory PRIVATE "-Wl,-z,max-page-size=16384")
