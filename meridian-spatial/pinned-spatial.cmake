# CMake honors the first FetchContent declaration. Do not edit the imported DSP.
include_guard(GLOBAL)
include(FetchContent)
FetchContent_Declare(openal_soft
    URL https://codeload.github.com/kcat/openal-soft/tar.gz/refs/tags/1.23.1
    URL_HASH SHA256=dfddf3a1f61059853c625b7bb03de8433b455f2f79f89548cbcbd5edca3d4a4a
    TLS_VERIFY ON)
FetchContent_Declare(oboe
    URL https://codeload.github.com/google/oboe/tar.gz/b15f5e39c01a7ada306d959e5129620b145fb8b4
    URL_HASH SHA256=bc605cc0cee75126ab22443a4b4eb3d2b69d0bdc3caf07450659a11798fcb4a1
    TLS_VERIFY ON)
