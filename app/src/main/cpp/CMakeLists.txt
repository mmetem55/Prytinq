cmake_minimum_required(VERSION 3.22.1)
project("prytinq_core")

# Reproducible builds (F-Droid): no build paths in debug info, no build-id that depends on them.
add_compile_options(-ffile-prefix-map=${CMAKE_SOURCE_DIR}=. -fdebug-prefix-map=${CMAKE_SOURCE_DIR}=.)
add_link_options(-Wl,--build-id=none)

# 1. HPLIP hpcups + vendored libjpeg-turbo (static engine library, no JNI)
set(HP_SRC ${CMAKE_CURRENT_SOURCE_DIR}/hpcups)
set(JPEG_DIR ${CMAKE_CURRENT_SOURCE_DIR}/jpeg)
set(JPEG_SRCS)
foreach(n jaricom jcapimin jcapistd jcarith jccoefct jcdctmgr jchuff jcicc jcinit jcmainct jcmarker jcmaster jcomapi jcparam
        jcphuff jcprepct jcsample jctrans jdapimin jdapistd jdarith jdatadst jdatasrc jdcoefct jdcolor jddctmgr jdhuff jdicc
        jdinput jdmainct jdmarker jdmaster jdmerge jdphuff jdpostct jdsample jdtrans jerror jfdctflt jfdctfst jfdctint
        jidctflt jidctfst jidctint jidctred jmemmgr jmemnobs jquant1 jquant2 jutils jsimd_none jpeg_nbits_table)
  list(APPEND JPEG_SRCS ${JPEG_DIR}/${n}.c)
endforeach()

add_library(hpcups_engine STATIC
    hpcups_bridge/cups_shim/cups_shim.cpp
    ${HP_SRC}/HPCupsFilter.cpp ${HP_SRC}/Job.cpp ${HP_SRC}/Utils.cpp ${HP_SRC}/dbuscomm.cpp
    ${HP_SRC}/Processor.cpp ${HP_SRC}/Pipeline.cpp ${HP_SRC}/Compressor.cpp ${HP_SRC}/Encapsulator.cpp
    ${HP_SRC}/EncapsulatorFactory.cpp ${HP_SRC}/RasterSender.cpp ${HP_SRC}/SystemServices.cpp
    ${HP_SRC}/ErnieFilter.cpp ${HP_SRC}/Halftoner.cpp ${HP_SRC}/ColorMatcher.cpp ${HP_SRC}/BreakTables.cpp
    ${HP_SRC}/Mode2.cpp ${HP_SRC}/Mode3.cpp ${HP_SRC}/Mode9.cpp ${HP_SRC}/Mode10.cpp ${HP_SRC}/ModeDeltaPlus.cpp
    ${HP_SRC}/RunLenEncoding.cpp ${HP_SRC}/Scaler.cpp
    ${HP_SRC}/Pcl3.cpp ${HP_SRC}/Pcl3Gui.cpp ${HP_SRC}/Pcl3Gui2.cpp ${HP_SRC}/Lidil.cpp ${HP_SRC}/LidilCompress.cpp
    ${HP_SRC}/LJMono.cpp ${HP_SRC}/LJColor.cpp ${HP_SRC}/LJFastRaster.cpp
    ${HP_SRC}/dj3320ColorMaps.cpp ${HP_SRC}/dj3600ColorMaps.cpp ${HP_SRC}/dj400ColorMaps.cpp ${HP_SRC}/dj4100ColorMaps.cpp
    ${HP_SRC}/dj600ColorMaps.cpp ${HP_SRC}/dj8xxColorMaps.cpp ${HP_SRC}/dj970ColorMaps.cpp
    hpcups_bridge/android_utils_shim.cpp
    ${HP_SRC}/Hbpl1.cpp ${HP_SRC}/Hbpl1_Wrapper.cpp ${HP_SRC}/genPCLm.cpp ${HP_SRC}/genJPEGStrips.cpp
    ${HP_SRC}/ModeJpeg.cpp ${HP_SRC}/QuickConnect.cpp ${HP_SRC}/LJJetReady.cpp ${HP_SRC}/jccolor.c ${HP_SRC}/jdatadbf.c
    ${JPEG_SRCS}
)
target_include_directories(hpcups_engine PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${HP_SRC}
    ${JPEG_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/hpcups_bridge/cups_shim
)
# C++14, not 17: Mode9.cpp (upstream HPLIP) uses the `register` storage-class specifier.
set_target_properties(hpcups_engine PROPERTIES CXX_STANDARD 14 CXX_STANDARD_REQUIRED ON CXX_EXTENSIONS ON)
target_compile_definitions(hpcups_engine PRIVATE APDK_LITTLE_ENDIAN=1 DISABLE_IMAGEPROCESSOR=1 PRYTINQ_BRIDGE=1 PRYTINQ_NO_JBIG=1 NO_GETENV=1)
target_compile_options(hpcups_engine PRIVATE -O2 -fno-strict-aliasing -w -fvisibility=hidden -ffunction-sections -fdata-sections -fPIC)

# 2. Epson ESC/P-R (static engine library, no JNI)
set(ESCPR_DIR ${CMAKE_CURRENT_SOURCE_DIR}/escpr)
file(GLOB ESCPR_LIB_SOURCES ${ESCPR_DIR}/lib/*.c)
list(FILTER ESCPR_LIB_SOURCES EXCLUDE REGEX ".*/epson-escpage.*\\.c$")

add_library(escpr_engine STATIC
    ${ESCPR_LIB_SOURCES}
    ${ESCPR_DIR}/src/custompage.c
    ${ESCPR_DIR}/escpr_platform.c
    ${ESCPR_DIR}/escpr_session.c
)
set_target_properties(escpr_engine PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON C_EXTENSIONS ON)
target_include_directories(escpr_engine PRIVATE ${ESCPR_DIR} ${ESCPR_DIR}/lib ${ESCPR_DIR}/src)
target_compile_definitions(escpr_engine PRIVATE
    GCOMSW_PRT_USE_USB GCOMSW_PRT_USE_LPR GCOMSW_PRT_USE_RAW
    GCOMSW_EL_CDLABEL GCOMSW_EF_MAINTE EPS_FILTER GCOMSW_ASYNCJOB_SUPPORT GCOMSW_RAWFILE_SUPPORT)
target_compile_options(escpr_engine PRIVATE -O2 -fvisibility=hidden -ffunction-sections -fdata-sections -fno-strict-aliasing
    -Wno-pointer-sign -Wno-missing-field-initializers -fPIC)

# 3. Gutenprint 5.3.5 (static engine library, no JNI)
set(GP_DIR ${CMAKE_CURRENT_SOURCE_DIR}/gutenprint)
file(GLOB GP_LIB_SOURCES ${GP_DIR}/lib/*.c)

add_library(gutenprint_engine STATIC
    ${GP_LIB_SOURCES}
    ${GP_DIR}/filter/gp_filter.c
    ${GP_DIR}/filter/gp_cups_shim.c
    ${GP_DIR}/filter/gp_defaults.c
    ${GP_DIR}/filter/gp_i18n.c
    ${GP_DIR}/bridge/gp_header.c
)
set_target_properties(gutenprint_engine PROPERTIES C_STANDARD 11 C_EXTENSIONS ON)
target_include_directories(gutenprint_engine PRIVATE ${GP_DIR} ${GP_DIR}/include ${GP_DIR}/filter ${GP_DIR}/lib)
target_compile_definitions(gutenprint_engine PRIVATE
    HAVE_CONFIG_H
    PKGXMLDATADIR="/nonexistent" PKGMODULEDIR="/nonexistent" PACKAGE_LOCALE_DIR="/nonexistent"
    PACKAGE_DATA_DIR="/nonexistent" PACKAGE_LIB_DIR="/nonexistent" PACKAGE_BIN_DIR="/nonexistent" SBINDIR="/nonexistent"
    cupsRasterOpen=gp_cupsRasterOpen
    cupsRasterReadHeader2=gp_cupsRasterReadHeader2
    cupsRasterReadPixels=gp_cupsRasterReadPixels
    cupsRasterWriteHeader2=gp_cupsRasterWriteHeader2
    cupsRasterWritePixels=gp_cupsRasterWritePixels
    cupsRasterClose=gp_cupsRasterClose
    ppdOpenFile=gp_ppdOpenFile
    ppdClose=gp_ppdClose)
target_compile_options(gutenprint_engine PRIVATE -O2 -w -fvisibility=hidden -ffunction-sections -fdata-sections -fno-strict-aliasing -fPIC)

# 4. Unified Rust core (libprytinq_core.a) linked with all 3 static engines into one shared library.
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(RUST_TRIPLE "aarch64-linux-android")
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(RUST_TRIPLE "armv7-linux-androideabi")
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(RUST_TRIPLE "x86_64-linux-android")
else()
    message(FATAL_ERROR "Unsupported ANDROID_ABI: ${ANDROID_ABI}")
endif()

if(NOT DEFINED RUST_TARGET_DIR)
    set(RUST_TARGET_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../rust/target")
endif()

add_library(prytinq_core_rs STATIC IMPORTED)
set_target_properties(prytinq_core_rs PROPERTIES
    IMPORTED_LOCATION "${RUST_TARGET_DIR}/${RUST_TRIPLE}/release/libprytinq_core.a"
)

find_library(log-lib log)

add_library(prytinq_core SHARED
    prytinq_core_link.cpp
)
set_target_properties(prytinq_core PROPERTIES CXX_STANDARD 14 CXX_STANDARD_REQUIRED ON)
target_link_options(prytinq_core PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,--gc-sections
    -Wl,--icf=safe
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/prytinq_core.map
)
target_link_libraries(prytinq_core
    -Wl,--whole-archive prytinq_core_rs -Wl,--no-whole-archive
    hpcups_engine
    escpr_engine
    gutenprint_engine
    ${log-lib} z m
)
