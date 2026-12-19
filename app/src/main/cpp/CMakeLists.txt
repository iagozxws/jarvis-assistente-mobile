# app/src/main/cpp/CMakeLists.txt
#
# Versao 100% estavel para Redmi 15 (ARMv8-A puro, sem dependencias externas de OpenMP).
cmake_minimum_required(VERSION 3.22.1)
project("jarvis_llama" LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/CMakeLists.txt")
    message(FATAL_ERROR
        "llama.cpp nao encontrado em app/src/main/cpp/llama.cpp. "
        "Rode: git clone --depth 1 --branch b6013 "
        "https://github.com app/src/main/cpp/llama.cpp")
endif()

# ---- Opcoes do llama.cpp ----
set(BUILD_SHARED_LIBS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES  OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER    OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL            OFF CACHE BOOL "" FORCE)

# OBRIGATORIO OFF no Android: evita erro UnsatisfiedLinkError por falta de libomp.so
set(GGML_OPENMP           OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE        OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE           OFF CACHE BOOL "" FORCE)

# ARMv8-A puro: compativel com 100% dos processadores Snapdragon/MediaTek 64-bit
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_ARM_ARCH "armv8-a" CACHE STRING "" FORCE)
endif()

# Sempre Release: otimizacao maxima (-O3) para inferencia rapida.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
add_subdirectory(llama.cpp build-llama)

# ---- Biblioteca JNI carregada pelo Kotlin: System.loadLibrary("jarvis_llama") ----
add_library(jarvis_llama SHARED llama_jni.cpp)

target_include_directories(jarvis_llama PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/include
    ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/include)

target_link_libraries(jarvis_llama PRIVATE llama android log)
