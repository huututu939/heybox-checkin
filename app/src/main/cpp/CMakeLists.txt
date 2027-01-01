cmake_minimum_required(VERSION 3.22.1)
project(heybox_script C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_C_EXTENSIONS ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_VISIBILITY_PRESET hidden)

# quickjs-ng v0.19.0（MIT，见 quickjs/LICENSE 与 quickjs/UPSTREAM.md）。
# 只编核心引擎 quickjs / libregexp / libunicode / dtoa，不编 quickjs-libc（不暴露 std/os/文件模块）。
set(QUICKJS_DIR ${CMAKE_CURRENT_SOURCE_DIR}/quickjs)
add_library(quickjs STATIC
    ${QUICKJS_DIR}/quickjs.c
    ${QUICKJS_DIR}/libregexp.c
    ${QUICKJS_DIR}/libunicode.c
    ${QUICKJS_DIR}/dtoa.c
)
target_include_directories(quickjs PUBLIC ${QUICKJS_DIR})
target_compile_definitions(quickjs PRIVATE _GNU_SOURCE QUICKJS_NG_BUILD $<$<CONFIG:Release>:NDEBUG>)
target_compile_options(quickjs PRIVATE
    -Oz
    -flto
    -ffunction-sections
    -fdata-sections
    -funsigned-char
    -fno-omit-frame-pointer
    -fvisibility=hidden
    -Wno-implicit-fallthrough
    -Wno-sign-compare
    -Wno-missing-field-initializers
    -Wno-unused-parameter
    -Wno-unused-but-set-variable
    -Wno-unused-result
    -Wno-array-bounds
)
target_link_libraries(quickjs PUBLIC m)
target_link_options(quickjs INTERFACE -flto -Wl,--gc-sections)

add_library(heybox_script SHARED
    quickjs_jni.cpp
)
target_link_libraries(heybox_script PRIVATE quickjs log)
target_compile_options(heybox_script PRIVATE
    -Oz
    -fno-exceptions
    -fno-rtti
    -flto
    -ffunction-sections
    -fdata-sections
    -Wall
    -Wextra
    -fno-omit-frame-pointer
)
target_link_options(heybox_script PRIVATE -flto -Wl,--gc-sections)
