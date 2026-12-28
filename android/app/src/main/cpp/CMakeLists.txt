cmake_minimum_required(VERSION 3.22.1)
project("cpu_affinity")

add_library(cpu_affinity SHARED cpu_affinity.c)
target_link_options(cpu_affinity PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(cpu_affinity log)
