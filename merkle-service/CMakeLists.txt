cmake_minimum_required(VERSION 3.23)
project(merkle-service LANGUAGES CXX)

find_package(IntelSYCL REQUIRED)
find_package(Boost 1.81 CONFIG REQUIRED)
find_package(Threads REQUIRED)
include(CTest)

add_library(merkle_sha256 STATIC src/sha256.cpp)
target_include_directories(merkle_sha256 PUBLIC include)
target_compile_features(merkle_sha256 PUBLIC cxx_std_17)
target_link_libraries(merkle_sha256 PUBLIC IntelSYCL::SYCL_CXX)

add_library(merkle_tree STATIC src/tree.cpp)
target_link_libraries(merkle_tree PUBLIC merkle_sha256)

add_executable(merkle-service src/main.cpp)
target_compile_features(merkle-service PRIVATE cxx_std_20)
target_link_libraries(merkle-service PRIVATE merkle_tree Boost::headers Threads::Threads)

if(BUILD_TESTING)
    set(MERKLE_VECTORS "${CMAKE_CURRENT_SOURCE_DIR}/../test-vectors/merkle.tsv")
    add_executable(sycl_smoke_test tests/sycl_smoke_test.cpp)
    target_compile_features(sycl_smoke_test PRIVATE cxx_std_17)
    add_sycl_to_target(TARGET sycl_smoke_test SOURCES tests/sycl_smoke_test.cpp)

    add_test(NAME sycl_gpu COMMAND sycl_smoke_test)
    set_tests_properties(sycl_gpu PROPERTIES TIMEOUT 30)

    add_executable(sha256_test tests/sha256_test.cpp)
    target_link_libraries(sha256_test PRIVATE merkle_sha256)
    add_test(NAME sha256_gpu COMMAND sha256_test "${MERKLE_VECTORS}")

    add_executable(tree_test tests/tree_test.cpp)
    target_link_libraries(tree_test PRIVATE merkle_tree)
    add_test(NAME merkle_tree_gpu COMMAND tree_test "${MERKLE_VECTORS}")

    find_package(Python3 REQUIRED COMPONENTS Interpreter)
    add_test(NAME merkle_http_gpu COMMAND Python3::Interpreter
             "${CMAKE_CURRENT_SOURCE_DIR}/tests/http_test.py" "$<TARGET_FILE:merkle-service>" "${MERKLE_VECTORS}")
    set_tests_properties(sha256_gpu merkle_tree_gpu merkle_http_gpu PROPERTIES TIMEOUT 30)
endif()
