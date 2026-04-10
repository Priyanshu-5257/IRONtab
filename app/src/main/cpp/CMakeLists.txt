cmake_minimum_required(VERSION 3.22.1)

project("irontab-native")

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -std=c++17")

add_library(${PROJECT_NAME} SHARED
    native_engine.cpp
    proxy_helper.cpp
)

find_library(log-lib log)
find_library(android-lib android)

target_link_libraries(${PROJECT_NAME}
    ${log-lib}
    ${android-lib}
)