cmake_minimum_required(VERSION 3.18)
project(donglao_teacher_jni CXX C)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

get_filename_component(MERIDIAN_CHECKOUT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
if(CMAKE_C_COMPILER_ID MATCHES "Clang" AND CMAKE_CXX_COMPILER_ID MATCHES "Clang")
    add_compile_options("-ffile-prefix-map=${MERIDIAN_CHECKOUT_ROOT}=."
                        "-ffile-prefix-map=${CMAKE_BINARY_DIR}=./native-build"
                        "-fdebug-compilation-dir=.")
endif()

set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE ON CACHE BOOL "" FORCE)
set(GGML_CPU ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
set(GGML_SYCL OFF CACHE BOOL "" FORCE)
set(GGML_HIP OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_RPC OFF CACHE BOOL "" FORCE)
set(GGML_MUSA OFF CACHE BOOL "" FORCE)
set(GGML_CANN OFF CACHE BOOL "" FORCE)

add_subdirectory(third_party/ggml)

add_library(donglao_teacher_jni SHARED
    src/weights.cpp
    src/decoder.cpp
    src/donglao_teacher_jni.cpp
)

if(ANDROID AND CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    target_include_directories(ggml-cpu PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/src")
    target_compile_definitions(ggml-cpu PRIVATE DONG_LAO_ARM_Q8=1)
    target_compile_definitions(donglao_teacher_jni PRIVATE DONG_LAO_ARM_Q8=1)
endif()

target_include_directories(donglao_teacher_jni PRIVATE src)
target_link_libraries(donglao_teacher_jni PRIVATE ggml ${CMAKE_DL_LIBS})
foreach(engine_target IN ITEMS ggml-base ggml-cpu ggml donglao_teacher_jni)
    target_compile_options(${engine_target} PRIVATE -O3)
    target_compile_definitions(${engine_target} PRIVATE NDEBUG)
endforeach()
target_link_options(donglao_teacher_jni PRIVATE -Wl,-z,max-page-size=16384)
set_target_properties(donglao_teacher_jni PROPERTIES
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN ON
)

add_library(vieneu_turbo_jni SHARED
    ../vieneu/src/vieneu_turbo_jni.cpp
    ../vieneu/src/vieneu_sr_engine.cpp
    ../vieneu/src/vieneu_head_bank.cpp
    ../vieneu/src/vieneu_acoustic_engine.cpp
    ../vieneu/src/vieneu_backbone_engine.cpp
    ../vieneu/src/vieneu_codec_engine.cpp
)
target_include_directories(vieneu_turbo_jni PRIVATE ../vieneu/src)
target_link_libraries(vieneu_turbo_jni PRIVATE ggml ${CMAKE_DL_LIBS})
target_compile_options(vieneu_turbo_jni PRIVATE -O3)
target_compile_definitions(vieneu_turbo_jni PRIVATE NDEBUG)
target_link_options(vieneu_turbo_jni PRIVATE -Wl,-z,max-page-size=16384)
set_target_properties(vieneu_turbo_jni PROPERTIES
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN ON
)
