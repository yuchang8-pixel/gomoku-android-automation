cmake_minimum_required(VERSION 3.22.1)
project(misty_gomoku_android LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(USE_NEON ON CACHE BOOL "Use ARM NEON for Rapfi" FORCE)
set(USE_NEON_DOTPROD ON CACHE BOOL "Use ARM dot-product instructions for NNUE" FORCE)

add_subdirectory(Rapfi)

add_library(gomoku_bridge SHARED jni_bridge.cpp)
target_include_directories(gomoku_bridge PRIVATE Rapfi)
target_link_libraries(gomoku_bridge PRIVATE rapfi log)
target_compile_options(gomoku_bridge PRIVATE -Wall -Wextra -Werror=return-type)
