cmake_minimum_required(VERSION 3.22)
project(controllerimproves_fakeinput)

add_library(fakeinput SHARED fakeinput.cpp ff_mix.cpp)
target_compile_options(fakeinput PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_libraries(fakeinput log dl m)
