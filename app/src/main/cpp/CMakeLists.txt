cmake_minimum_required(VERSION 3.22.1)
project("hpcups_bridge")

# Reproducible builds (F-Droid): no build paths in debug info, no build-id that depends on them.
add_compile_options(-ffile-prefix-map=${CMAKE_SOURCE_DIR}=. -fdebug-prefix-map=${CMAKE_SOURCE_DIR}=.)
add_link_options(-Wl,--build-id=none)

# Real HPLIP source, vendored under hpcups/ (see docs/THIRD-PARTY.md for per-file license — mostly HP's BSD-3-clause-style license, ErnieFilter is
# GPLv2), plus this project's own JNI orchestration layer.

set(HP_SRC ${CMAKE_CURRENT_SOURCE_DIR}/hpcups)
# Every hpcups class that works without HP's closed-source plugins (lj.so).
set(JPEG_DIR ${CMAKE_CURRENT_SOURCE_DIR}/jpeg)
set(JPEG_SRCS)
foreach(n jaricom jcapimin jcapistd jcarith jccoefct jcdctmgr jchuff jcicc jcinit jcmainct jcmarker jcmaster jcomapi jcparam
        jcphuff jcprepct jcsample jctrans jdapimin jdapistd jdarith jdatadst jdatasrc jdcoefct jdcolor jddctmgr jdhuff jdicc
        jdinput jdmainct jdmarker jdmaster jdmerge jdphuff jdpostct jdsample jdtrans jerror jfdctflt jfdctfst jfdctint
        jidctflt jidctfst jidctint jidctred jmemmgr jmemnobs jquant1 jquant2 jutils jsimd_none jpeg_nbits_table)
  list(APPEND JPEG_SRCS ${JPEG_DIR}/${n}.c)
endforeach()
add_library(hpcups_bridge SHARED
    hpcups_bridge/hpcups_jni.cpp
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
    # Hbpl1 (PCLm), QuickConnect, LJJetReady: open code; JPEG comes from the vendored libjpeg-turbo (jpeg/), HP's own jccolor.c/jdatadbf.c
    ${HP_SRC}/Hbpl1.cpp ${HP_SRC}/Hbpl1_Wrapper.cpp ${HP_SRC}/genPCLm.cpp ${HP_SRC}/genJPEGStrips.cpp ${HP_SRC}/RunLenEncoding.cpp
    ${HP_SRC}/ModeJpeg.cpp ${HP_SRC}/QuickConnect.cpp ${HP_SRC}/LJJetReady.cpp ${HP_SRC}/jccolor.c ${HP_SRC}/jdatadbf.c
    ${JPEG_SRCS}
)

target_include_directories(hpcups_bridge PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${HP_SRC}
    ${JPEG_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/hpcups_bridge/cups_shim   # <cups/raster.h>, <cups/ppd.h>, hpmud.h: small stand-ins, see cups_shim.cpp
)

# C++14, not 17: Mode9.cpp (real, unmodified HPLIP source) uses the `register` storage-class specifier, which clang (what the NDK uses) hard-errors on
# under -std=c++17.
set_target_properties(hpcups_bridge PROPERTIES CXX_STANDARD 14 CXX_STANDARD_REQUIRED ON CXX_EXTENSIONS ON)

# APDK_LITTLE_ENDIAN is REQUIRED (HPLIP's own build passes it on little-endian CPUs): without it ErnieFilter misreads every pixel.
target_compile_definitions(hpcups_bridge PRIVATE APDK_LITTLE_ENDIAN=1 DISABLE_IMAGEPROCESSOR=1 PRYTINQ_BRIDGE=1 PRYTINQ_NO_JBIG=1 NO_GETENV=1)
target_compile_options(hpcups_bridge PRIVATE -O2 -fno-strict-aliasing -w -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(hpcups_bridge PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--icf=safe -Wl,--exclude-libs,ALL)

find_library(log-lib log)

target_link_libraries(hpcups_bridge ${log-lib} z)


# Epson ESC/P-R: the vendored epson-inkjet-printer-escpr library (GPL-2.0-or-later, see docs/THIRD-PARTY.md and escpr/COPYING) behind a re-entrant
# session API and a small JNI bridge. Plain C99/C++ without CUPS; the byte stream goes to a Kotlin sink.
set(ESCPR_DIR ${CMAKE_CURRENT_SOURCE_DIR}/escpr)
file(GLOB ESCPR_LIB_SOURCES ${ESCPR_DIR}/lib/*.c)
# ESC/Page (laser) support is not built: the library is used for the ESC/P-R inkjet language only.
list(FILTER ESCPR_LIB_SOURCES EXCLUDE REGEX ".*/epson-escpage.*\\.c$")

add_library(escprbridge SHARED
    ${ESCPR_LIB_SOURCES}
    ${ESCPR_DIR}/src/custompage.c
    ${ESCPR_DIR}/escpr_platform.c
    ${ESCPR_DIR}/escpr_session.c
    ${ESCPR_DIR}/escpr_jni.cpp
)
set_target_properties(escprbridge PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON C_EXTENSIONS ON CXX_STANDARD 14)
target_include_directories(escprbridge PRIVATE ${ESCPR_DIR} ${ESCPR_DIR}/lib ${ESCPR_DIR}/src)
# Same feature switches as the upstream lib/Makefile.am (USB, LPR and raw transports are compiled in but unused here; EPS_FILTER routes SendCommand() to
# the session sink). CMD_ESCPAGE is intentionally off.
target_compile_definitions(escprbridge PRIVATE
    GCOMSW_PRT_USE_USB GCOMSW_PRT_USE_LPR GCOMSW_PRT_USE_RAW
    GCOMSW_EL_CDLABEL GCOMSW_EF_MAINTE EPS_FILTER GCOMSW_ASYNCJOB_SUPPORT GCOMSW_RAWFILE_SUPPORT)
# -fvisibility=hidden: only the JNI entry points are exported. gc-sections drops the unused transport code. -fno-strict-aliasing: the library casts
# between buffer types freely. -Wno-pointer-sign: upstream declares text as EPS_INT8.
target_compile_options(escprbridge PRIVATE -O2 -fvisibility=hidden -ffunction-sections -fdata-sections -fno-strict-aliasing
    -Wno-pointer-sign -Wno-missing-field-initializers)
target_link_options(escprbridge PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--icf=safe -Wl,--strip-all -Wl,--exclude-libs,ALL)
target_compile_options(escprbridge PRIVATE $<$<COMPILE_LANGUAGE:CXX>:-fno-exceptions -fno-rtti>)
target_link_libraries(escprbridge ${log-lib})


# Gutenprint 5.3.5 (GPL-2.0-or-later, see docs/THIRD-PARTY.md and gutenprint/COPYING): the whole libgutenprint (core, dither, color, and
# every printer family module: canon, escp2/Epson, pcl, lexmark, dyesub, dpl, ps, raw.
set(GP_DIR ${CMAKE_CURRENT_SOURCE_DIR}/gutenprint)
file(GLOB GP_LIB_SOURCES ${GP_DIR}/lib/*.c)
add_library(gutenprintbridge SHARED
    ${GP_LIB_SOURCES}
    ${GP_DIR}/filter/gp_filter.c
    ${GP_DIR}/filter/gp_cups_shim.c
    ${GP_DIR}/filter/gp_defaults.c
    ${GP_DIR}/filter/gp_i18n.c
    ${GP_DIR}/bridge/gp_jni.cpp
)
set_target_properties(gutenprintbridge PROPERTIES C_STANDARD 11 C_EXTENSIONS ON CXX_STANDARD 14)
target_include_directories(gutenprintbridge PRIVATE ${GP_DIR} ${GP_DIR}/include ${GP_DIR}/filter ${GP_DIR}/lib)
# Paths are set at run time through STP_DATA_PATH, so the compiled-in ones are placeholders.
target_compile_definitions(gutenprintbridge PRIVATE
    HAVE_CONFIG_H
    PKGXMLDATADIR="/nonexistent" PKGMODULEDIR="/nonexistent" PACKAGE_LOCALE_DIR="/nonexistent"
    PACKAGE_DATA_DIR="/nonexistent" PACKAGE_LIB_DIR="/nonexistent" PACKAGE_BIN_DIR="/nonexistent" SBINDIR="/nonexistent")
target_compile_options(gutenprintbridge PRIVATE -O2 -w -fvisibility=hidden -ffunction-sections -fdata-sections -fno-strict-aliasing)
target_link_options(gutenprintbridge PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,--icf=safe -Wl,--exclude-libs,ALL)
target_link_libraries(gutenprintbridge ${log-lib} m)
