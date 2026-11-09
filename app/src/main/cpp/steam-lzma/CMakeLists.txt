cmake_minimum_required(VERSION 3.22.1)

# These land in the shared CMake cache. The parent restores BUILD_SHARED_LIBS
# and the release flags afterwards so the rest of the native build is unchanged.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(XZ_NLS OFF CACHE BOOL "" FORCE)
set(XZ_DOC OFF CACHE BOOL "" FORCE)
set(XZ_DOXYGEN OFF CACHE BOOL "" FORCE)
set(XZ_TOOL_XZ OFF CACHE BOOL "" FORCE)
set(XZ_TOOL_XZDEC OFF CACHE BOOL "" FORCE)
set(XZ_TOOL_LZMADEC OFF CACHE BOOL "" FORCE)
set(XZ_TOOL_LZMAINFO OFF CACHE BOOL "" FORCE)
set(XZ_TOOL_SCRIPTS OFF CACHE BOOL "" FORCE)
set(XZ_MICROLZMA_ENCODER OFF CACHE BOOL "" FORCE)
set(XZ_MICROLZMA_DECODER OFF CACHE BOOL "" FORCE)
set(XZ_LZIP_DECODER OFF CACHE BOOL "" FORCE)
set(XZ_ENCODERS "" CACHE STRING "" FORCE)
set(XZ_DECODERS "lzma1" CACHE STRING "" FORCE)

set(XZ_TARBALL "${CMAKE_CURRENT_SOURCE_DIR}/xz-5.8.1.tar.gz")
set(XZ_SRC "${CMAKE_CURRENT_BINARY_DIR}/src/xz-5.8.1")
if(NOT EXISTS "${XZ_SRC}/CMakeLists.txt")
    file(ARCHIVE_EXTRACT INPUT "${XZ_TARBALL}" DESTINATION "${CMAKE_CURRENT_BINARY_DIR}/src")
endif()

# The static library is linked into libsteam_lzma.so, so it has to be PIC.
# Directory scope: the parent targets are not affected.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_subdirectory("${XZ_SRC}" "${CMAKE_CURRENT_BINARY_DIR}/xz" EXCLUDE_FROM_ALL)

add_library(steam_lzma SHARED steam_lzma.c)
target_include_directories(steam_lzma PRIVATE "${XZ_SRC}/src/liblzma/api")
target_link_libraries(steam_lzma PRIVATE liblzma)
target_link_options(steam_lzma PRIVATE "-Wl,--exclude-libs,liblzma.a")
