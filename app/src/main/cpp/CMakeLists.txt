cmake_minimum_required(VERSION 3.22.1)
project(voidlytrace LANGUAGES C)

add_library(voidlytrace SHARED trace_engine.c)
find_library(android-lib android)
target_link_libraries(voidlytrace PRIVATE ${android-lib})
