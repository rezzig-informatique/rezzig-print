cmake_minimum_required(VERSION 3.22.1)
project(freeprint_native C CXX)

# Reproducible builds: no build folder ends up in the debug info, wherever the project is built (set before any target is created)
add_compile_options(-ffile-prefix-map=${CMAKE_SOURCE_DIR}=. -ffile-prefix-map=${CMAKE_BINARY_DIR}=.)

set(LIBUSB_DIR ${CMAKE_CURRENT_SOURCE_DIR}/third_party/libusb)

add_library(usb STATIC
    ${LIBUSB_DIR}/libusb/core.c
    ${LIBUSB_DIR}/libusb/descriptor.c
    ${LIBUSB_DIR}/libusb/hotplug.c
    ${LIBUSB_DIR}/libusb/io.c
    ${LIBUSB_DIR}/libusb/strerror.c
    ${LIBUSB_DIR}/libusb/sync.c
    ${LIBUSB_DIR}/libusb/os/events_posix.c
    ${LIBUSB_DIR}/libusb/os/linux_netlink.c
    ${LIBUSB_DIR}/libusb/os/linux_usbfs.c
    ${LIBUSB_DIR}/libusb/os/threads_posix.c)
target_include_directories(usb PUBLIC ${LIBUSB_DIR}/libusb PRIVATE ${LIBUSB_DIR}/android)
target_compile_options(usb PRIVATE -fvisibility=hidden -pthread -Wno-deprecated-declarations)

add_library(freeprint_native SHARED ippusb.cpp print_session.cpp http_session.cpp)
target_link_libraries(freeprint_native usb log)

# The GNU build ID is a hash computed over the debug info before the library is stripped, so it differed with the build folder;
# leave it out (Android does not need it) and the same source gives the same library anywhere.
target_link_options(freeprint_native PRIVATE -Wl,--build-id=none)

# Printer filters for models that do not speak IPP. Each is its own program (as under CUPS), packaged as lib*.so so that
# Android installs it into the native library folder, from where the app is allowed to run it.
set(D ${CMAKE_CURRENT_SOURCE_DIR}/drivers)
function(rz_filter name)
    add_executable(${name} ${ARGN})
    set_target_properties(${name} PROPERTIES PREFIX "lib" SUFFIX ".so" RUNTIME_OUTPUT_DIRECTORY ${CMAKE_LIBRARY_OUTPUT_DIRECTORY})
    target_compile_options(${name} PRIVATE -w -fsigned-char -Werror=implicit-function-declaration -fcommon "SHELL:-include unistd.h" "SHELL:-include stdlib.h" "SHELL:-include string.h")
    target_link_libraries(${name} m)
endfunction()

rz_filter(rzkpsl ${D}/kpsl/main.c ${D}/kpsl/rastertokpsl.c ${D}/kpsl/halfton.c ${D}/kpsl/libjbig/jbig.c
    ${D}/kpsl/libjbig/jbig_ar.c ${D}/kpsl/unicode/ConvertUTF.c ${D}/shim/rzraster.c)
target_include_directories(rzkpsl PRIVATE ${D}/shim)

file(GLOB CAPT_SRC ${D}/capt/*.c)
rz_filter(rzcapt ${CAPT_SRC} ${D}/shim/rzraster.c)
target_include_directories(rzcapt PRIVATE ${D}/shim)
target_compile_definitions(rzcapt PRIVATE _GNU_SOURCE)

file(GLOB ESCPR_LIB ${D}/escpr/lib/*.c)
rz_filter(rzescpr ${ESCPR_LIB} ${D}/escpr/src/filter.c ${D}/escpr/src/err.c ${D}/escpr/src/mem.c ${D}/escpr/src/str.c
    ${D}/escpr/src/debug.c ${D}/escpr/src/linux_cmn.c ${D}/escpr/src/custompage.c ${D}/escpr/src/xfifo.c)
target_include_directories(rzescpr PRIVATE ${D}/escpr/lib ${D}/escpr/src)
# filter.c calls a few int-returning library functions without prototypes, as upstream builds it.
target_compile_options(rzescpr PRIVATE -Wno-error=implicit-function-declaration -Wno-implicit-function-declaration -Wint-conversion -Werror=int-conversion)
target_compile_definitions(rzescpr PRIVATE _GNU_SOURCE PACKAGE_STRING="rezzig" PACKAGE="rezzig" VERSION="1"
    GCOMSW_PRT_USE_USB GCOMSW_PRT_USE_LPR GCOMSW_PRT_USE_RAW GCOMSW_EL_CDLABEL GCOMSW_EF_MAINTE EPS_FILTER
    GCOMSW_ASYNCJOB_SUPPORT GCOMSW_RAWFILE_SUPPORT)
