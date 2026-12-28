# This is the Android side of the Hexagon backend, compiled with the same NDK
# as PocketOSC. DSP binaries and QAIC-generated sources are separate build inputs.
set(htp_source "${upstream}/ggml/src/ggml-hexagon")
set(htp_inputs "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.local/translation/hexagon")
if(NOT EXISTS "${htp_inputs}/interface/htp_iface_stub.c")
    message(FATAL_ERROR "Prepare Hexagon inputs with tools/build-hexagon.sh")
endif()
add_library(pocketosc_hexagon STATIC
    "${htp_source}/ggml-hexagon.cpp"
    "${htp_source}/htp-drv.cpp"
    "${htp_source}/htp-fusion.cpp"
    "${htp_source}/htp-kparams.cpp"
    "${htp_source}/htp-lower.cpp"
    "${htp_source}/htp-opnode.cpp"
    "${htp_source}/htp-repack.cpp"
    "${htp_inputs}/interface/htp_iface_stub.c")
target_compile_features(pocketosc_hexagon PRIVATE cxx_std_17)
target_include_directories(pocketosc_hexagon PRIVATE
    "${upstream}/ggml/src" "${htp_source}/htp" "${htp_inputs}/interface")
target_include_directories(pocketosc_hexagon SYSTEM PRIVATE
    "${htp_inputs}/include" "${htp_inputs}/include/stddef")
target_link_libraries(pocketosc_hexagon PRIVATE ggml-base dl log)
target_compile_definitions(pocketosc_mt PRIVATE POCKETOSC_HEXAGON=1)
target_link_libraries(pocketosc_mt PRIVATE pocketosc_hexagon)
