cmake_minimum_required(VERSION 3.22.1)
project("luminapro_native" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(
    luminapro_native
    SHARED
    native_image_engine.cpp
)

find_library(log-lib log)
find_library(jnigraphics-lib jnigraphics)

target_link_libraries(
    luminapro_native
    ${log-lib}
    ${jnigraphics-lib}
)
