cmake_minimum_required(VERSION 3.23)
project(merkle-service LANGUAGES CXX)

find_package(IntelSYCL REQUIRED)
include(CTest)

if(BUILD_TESTING)
    add_executable(sycl_smoke_test tests/sycl_smoke_test.cpp)
    target_compile_features(sycl_smoke_test PRIVATE cxx_std_17)
    add_sycl_to_target(TARGET sycl_smoke_test SOURCES tests/sycl_smoke_test.cpp)

    add_test(NAME sycl_gpu COMMAND sycl_smoke_test)
    set_tests_properties(sycl_gpu PROPERTIES TIMEOUT 30)
endif()
