cmake_minimum_required(VERSION 3.18)
project(vieneu_turbo_jni CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

get_filename_component(MERIDIAN_CHECKOUT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
if(CMAKE_CXX_COMPILER_ID MATCHES "Clang")
    add_compile_options("-ffile-prefix-map=${MERIDIAN_CHECKOUT_ROOT}=."
                        "-ffile-prefix-map=${CMAKE_BINARY_DIR}=./native-build"
                        "-fdebug-compilation-dir=.")
endif()

add_library(vieneu_turbo_jni SHARED
    src/vieneu_turbo_jni.cpp
    src/vieneu_head_bank.cpp
    src/vieneu_acoustic_engine.cpp
    src/vieneu_backbone_engine.cpp
    src/vieneu_codec_engine.cpp
)

target_include_directories(vieneu_turbo_jni PRIVATE src)
target_link_libraries(vieneu_turbo_jni PRIVATE ${CMAKE_DL_LIBS})
target_compile_options(vieneu_turbo_jni PRIVATE -O3)
target_compile_definitions(vieneu_turbo_jni PRIVATE NDEBUG)
target_link_options(vieneu_turbo_jni PRIVATE -Wl,-z,max-page-size=16384)
set_target_properties(vieneu_turbo_jni PROPERTIES
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN ON
)
