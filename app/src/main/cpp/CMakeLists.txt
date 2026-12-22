cmake_minimum_required(VERSION 3.18)
project(engine CXX)

# The two slow steps of the photo engine in machine code. The Java versions in photo/ say what
# they do and are used wherever this library is missing; tools/native-test.sh compares the two.
set(CMAKE_CXX_STANDARD 17)
add_library(engine SHARED jni.cpp merge.cpp clean.cpp)
target_compile_options(engine PRIVATE -O3 -ffast-math -fno-finite-math-only -ffp-contract=fast
        -fno-exceptions -fno-rtti -fvisibility=hidden -Wall)
if(CMAKE_ANDROID_ARCH_ABI STREQUAL "x86_64" OR (NOT ANDROID AND CMAKE_SYSTEM_PROCESSOR STREQUAL "x86_64"))
    target_compile_options(engine PRIVATE -msse4.2)
endif()
if(ANDROID)
    target_link_options(engine PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections)
else()
    find_package(JNI REQUIRED)
    target_include_directories(engine PRIVATE ${JNI_INCLUDE_DIRS})
endif()
