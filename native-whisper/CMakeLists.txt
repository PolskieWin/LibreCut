cmake_minimum_required(VERSION 3.22.1)
project(librecut_whisper C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(WHISPER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp")
if(NOT EXISTS "${WHISPER_DIR}/CMakeLists.txt")
    message(FATAL_ERROR "whisper.cpp not found at ${WHISPER_DIR}. Clone tag v1.9.6 before building.")
endif()

set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)

add_subdirectory("${WHISPER_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/whisper-build")

add_library(librecut_whisper SHARED whisper_jni.cpp)
target_include_directories(librecut_whisper PRIVATE
    "${WHISPER_DIR}/include"
    "${WHISPER_DIR}/ggml/include"
)
target_link_libraries(librecut_whisper PRIVATE whisper log)
target_compile_options(librecut_whisper PRIVATE -O3 -ffunction-sections -fdata-sections)
target_link_options(librecut_whisper PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,--gc-sections"
)
