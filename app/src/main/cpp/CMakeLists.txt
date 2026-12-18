cmake_minimum_required(VERSION 3.22.1)
project(katago_mobile LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)
option(KATAGO_MOBILE_GPU "Build the OpenCL backend" OFF)

if(NOT EXISTS "${KATAGO_DIR}/core/global.cpp" OR NOT EXISTS "${EIGEN_DIR}/Eigen/Core")
    message(FATAL_ERROR "Run tools/bootstrap.sh before configuring the native engine")
endif()

set(CORE
    core/global.cpp core/base64.cpp core/bsearch.cpp core/config_parser.cpp
    core/datetime.cpp core/fancymath.cpp core/fileutils.cpp core/hash.cpp
    core/logger.cpp core/makedir.cpp core/md5.cpp core/multithread.cpp
    core/parallel.cpp core/rand.cpp core/rand_helpers.cpp core/sha2.cpp
    core/test.cpp core/threadsafecounter.cpp core/threadsafequeue.cpp core/timer.cpp
    game/board.cpp game/rules.cpp game/boardhistory.cpp game/graphhash.cpp
    dataio/files.cpp dataio/homedata.cpp dataio/sgf.cpp
    neuralnet/nninputs.cpp neuralnet/sgfmetadata.cpp neuralnet/modelversion.cpp
    neuralnet/debugprint.cpp neuralnet/desc.cpp neuralnet/nneval.cpp
    program/setup.cpp program/playutils.cpp
    search/timecontrols.cpp search/searchparams.cpp search/mutexpool.cpp
    search/search.cpp search/searchnode.cpp search/searchresults.cpp
    search/searchhelpers.cpp search/searchexplorehelpers.cpp search/searchmirror.cpp
    search/searchmultithreadhelpers.cpp search/searchnnhelpers.cpp
    search/searchtimehelpers.cpp search/searchupdatehelpers.cpp
    search/distributiontable.cpp search/localpattern.cpp search/searchnodetable.cpp
    search/subtreevaluebiastable.cpp search/evalcache.cpp search/patternbonustable.cpp
    search/analysisdata.cpp search/reportedsearchvalues.cpp)
list(TRANSFORM CORE PREPEND "${KATAGO_DIR}/")

if(ANDROID)
    set_source_files_properties(
        "${KATAGO_DIR}/core/sha2.cpp" "${KATAGO_DIR}/neuralnet/desc.cpp"
        PROPERTIES COMPILE_OPTIONS "-include;endian.h")
endif()

function(add_engine target backend)
    set(sources ${ARGN})
    list(TRANSFORM sources PREPEND "${KATAGO_DIR}/")
    if(ANDROID)
        add_library(${target} SHARED engine.cpp jni.cpp ${CORE} ${sources})
        target_link_libraries(${target} PRIVATE z dl log)
        target_link_options(${target} PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
    else()
        find_package(Threads REQUIRED)
        find_package(ZLIB REQUIRED)
        add_executable(${target} engine.cpp host.cpp ${CORE} ${sources})
        target_link_options(${target} PRIVATE -Wl,--gc-sections)
        target_link_libraries(${target} PRIVATE Threads::Threads ZLIB::ZLIB ${CMAKE_DL_LIBS})
    endif()
    target_include_directories(${target} PRIVATE "${KATAGO_DIR}" "${CMAKE_CURRENT_SOURCE_DIR}")
    target_include_directories(${target} SYSTEM PRIVATE
        "${KATAGO_DIR}/external/filesystem-1.5.8/include")
    target_compile_definitions(${target} PRIVATE USE_${backend}_BACKEND)
    target_compile_options(${target} PRIVATE -ffunction-sections -fdata-sections -fsigned-char)
endfunction()

add_engine(katago_cpu EIGEN neuralnet/eigenbackend.cpp)
target_include_directories(katago_cpu SYSTEM PRIVATE "${EIGEN_DIR}")

if(KATAGO_MOBILE_GPU)
    if(NOT EXISTS "${OPENCL_HEADERS_DIR}/CL/cl.h")
        message(FATAL_ERROR "OpenCL headers are missing. Run tools/bootstrap.sh.")
    endif()
    add_engine(katago_gpu OPENCL neuralnet/openclbackend.cpp neuralnet/openclkernels.cpp
        neuralnet/openclhelpers.cpp neuralnet/opencltuner.cpp)
    target_include_directories(katago_gpu PRIVATE "${OPENCL_HEADERS_DIR}")
    target_compile_definitions(katago_gpu PRIVATE CL_TARGET_OPENCL_VERSION=120)
    target_sources(katago_gpu PRIVATE opencl_loader.cpp)
    if(ANDROID)
        add_engine(katago_vulkan OPENCL neuralnet/openclbackend.cpp neuralnet/openclkernels.cpp
            neuralnet/openclhelpers.cpp neuralnet/opencltuner.cpp)
        target_include_directories(katago_vulkan PRIVATE "${OPENCL_HEADERS_DIR}")
        target_compile_definitions(katago_vulkan PRIVATE CL_TARGET_OPENCL_VERSION=120 KATAGO_CLVK)
        target_sources(katago_vulkan PRIVATE opencl_loader.cpp)
    endif()
endif()

option(KATAGO_MOBILE_ONNX "Build ONNX Runtime CPU and strict QNN HTP support" OFF)
if(KATAGO_MOBILE_ONNX)
    get_filename_component(vendor "${KATAGO_DIR}/../.." ABSOLUTE)
    if(NOT DEFINED ORT_ROOT)
        set(ORT_ROOT "${vendor}/ort-android")
    endif()
    if(NOT EXISTS "${vendor}/protobuf/CMakeLists.txt" OR NOT EXISTS "${vendor}/protoc/protoc")
        message(FATAL_ERROR "Run tools/bootstrap.sh --onnx before building ONNX")
    endif()
    if(NOT EXISTS "${ORT_ROOT}/headers/onnxruntime_c_api.h")
        message(FATAL_ERROR "ONNX Runtime development headers are missing")
    endif()
    set(protobuf_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(protobuf_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(protobuf_BUILD_PROTOC_BINARIES OFF CACHE BOOL "" FORCE)
    set(protobuf_BUILD_LIBPROTOC OFF CACHE BOOL "" FORCE)
    set(protobuf_WITH_ZLIB OFF CACHE BOOL "" FORCE)
    set(protobuf_INSTALL OFF CACHE BOOL "" FORCE)
    set(CMAKE_POSITION_INDEPENDENT_CODE ON)
    add_subdirectory("${vendor}/protobuf" protobuf EXCLUDE_FROM_ALL)
    set(proto_dir "${KATAGO_DIR}/external/onnx")
    set(proto_src "${CMAKE_CURRENT_BINARY_DIR}/onnx.pb.cc")
    set(proto_hdr "${CMAKE_CURRENT_BINARY_DIR}/onnx.pb.h")
    add_custom_command(OUTPUT "${proto_src}" "${proto_hdr}"
        COMMAND "${vendor}/protoc/protoc" "--proto_path=${proto_dir}"
            "--cpp_out=${CMAKE_CURRENT_BINARY_DIR}" "${proto_dir}/onnx.proto"
        DEPENDS "${proto_dir}/onnx.proto" VERBATIM)
    add_engine(katago_onnx ONNX neuralnet/onnxbackend.cpp neuralnet/onnxmodelbuilder.cpp)
    target_sources(katago_onnx PRIVATE "${proto_src}")
    target_include_directories(katago_onnx SYSTEM PRIVATE "${ORT_ROOT}/headers" "${CMAKE_CURRENT_BINARY_DIR}")
    if(ANDROID)
        set(ort_library "${ORT_ROOT}/jni/${ANDROID_ABI}/libonnxruntime.so")
    else()
        set(ort_library "${ORT_ROOT}/lib/libonnxruntime.so")
    endif()
    add_library(ort_mobile SHARED IMPORTED)
    set_target_properties(ort_mobile PROPERTIES IMPORTED_LOCATION "${ort_library}")
    target_link_libraries(katago_onnx PRIVATE protobuf::libprotobuf-lite ort_mobile)
endif()
