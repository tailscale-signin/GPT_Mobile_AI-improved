cmake_minimum_required(VERSION 3.22.1)
project(gptmobile_image LANGUAGES C CXX)

include(FetchContent)
# Revisions and archive hashes are pinned independently of upstream branch heads.
FetchContent_Declare(sd
    URL https://codeload.github.com/leejet/stable-diffusion.cpp/tar.gz/c97702e1057c2fe13a7074cd9069cb9dd6edc1bf
    URL_HASH SHA256=a8997930ad0bcdff58bdbea69dbeac851bdddc8f68a9b8679f32d9f7432ba861)
FetchContent_GetProperties(sd)
if(NOT sd_POPULATED)
    FetchContent_Populate(sd)
endif()
FetchContent_Declare(ggml
    SOURCE_DIR ${sd_SOURCE_DIR}/ggml
    URL https://codeload.github.com/ggml-org/ggml/tar.gz/404fcb9d7c96989569e68c9e7881ee3465a05c50
    URL_HASH SHA256=b6c8928df06a96bfa57a5ff570c755c21aace5c3396b123edef6481b3d44ccaa)
FetchContent_GetProperties(ggml)
if(NOT ggml_POPULATED)
    FetchContent_Populate(ggml)
endif()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(SD_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(SD_BUILD_SHARED_GGML_LIB OFF CACHE BOOL "" FORCE)
set(SD_WEBP OFF CACHE BOOL "" FORCE)
set(SD_WEBM OFF CACHE BOOL "" FORCE)
set(SD_VULKAN OFF CACHE BOOL "" FORCE)
set(SD_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_subdirectory(${sd_SOURCE_DIR} sd-build)
add_library(gptmobile_diffusion SHARED ImageDiffusion.cpp)
target_include_directories(gptmobile_diffusion PRIVATE ${sd_SOURCE_DIR}/include)
target_link_libraries(gptmobile_diffusion PRIVATE stable-diffusion)
target_compile_features(gptmobile_diffusion PRIVATE cxx_std_17)
target_link_options(gptmobile_diffusion PRIVATE -Wl,--exclude-libs,ALL)
