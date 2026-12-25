cmake_minimum_required(VERSION 3.22.1)
project(tomomix C)

# The emulator cores are shared, unchanged, with the iOS app (Packages/*).
set(PKG ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../Packages)

set(CMAKE_C_STANDARD 11)
add_compile_options(-O3 -fno-strict-aliasing -w)

file(GLOB CTAMA_SRC CONFIGURE_DEPENDS ${PKG}/TamaCore/Sources/CTama/*.c)
add_library(ctama STATIC ${CTAMA_SRC})
target_include_directories(ctama PUBLIC ${PKG}/TamaCore/Sources/CTama/include)

file(GLOB TAMALIB_SRC CONFIGURE_DEPENDS ${PKG}/TamaLibCore/Sources/CTamaLib/*.c)
add_library(tamalib STATIC ${TAMALIB_SRC})
# os/lock.h stand-in (os_unfair_lock -> pthread mutex) comes first.
target_include_directories(tamalib PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/compat ${PKG}/TamaLibCore/Sources/CTamaLib/include)

file(GLOB T7_SRC CONFIGURE_DEPENDS ${PKG}/T7EmuCore/Sources/CT7Emu/*.c)
add_library(t7 STATIC ${T7_SRC})
target_include_directories(t7 PUBLIC ${PKG}/T7EmuCore/Sources/CT7Emu/include)
target_compile_definitions(t7 PRIVATE T7_VIDEO_CYCLES T7_FASTRUN T7_IDLE T7_LINK)

file(GLOB T18_SRC CONFIGURE_DEPENDS ${PKG}/T18EmuCore/Sources/CT18Emu/*.c)
add_library(t18 STATIC ${T18_SRC})
target_include_directories(t18 PUBLIC ${PKG}/T18EmuCore/Sources/CT18Emu/include)
target_compile_definitions(t18 PRIVATE T18_RADIO T18_LINK T18_LINK_IRSEQ T18_IDLE_MEMO T18_BL_STRICT T18_HLE_FILL T18_HLE_KEYFAST)

file(GLOB V3_SRC CONFIGURE_DEPENDS ${PKG}/V3EmuCore/Sources/CV3Emu/*.c)
add_library(v3 STATIC ${V3_SRC})
target_include_directories(v3 PUBLIC ${PKG}/V3EmuCore/Sources/CV3Emu/include)
target_compile_definitions(v3 PRIVATE V3_TMFAST)

# Tamagotchi m!x: TryTheSauceBoss's tamagotchi-libretro colour core (see its CREDITS.md).
file(GLOB MIX_SRC CONFIGURE_DEPENDS ${PKG}/MixEmuCore/Sources/CMixEmu/*.c)
add_library(mix STATIC ${MIX_SRC})
target_include_directories(mix PUBLIC ${PKG}/MixEmuCore/Sources/CMixEmu/include PRIVATE ${PKG}/MixEmuCore/Sources/CMixEmu)

# Tamagotchi Smart: TryTheSauceBoss's tamagotchi-libretro Smart core (see its CREDITS.md).
file(GLOB SMART_SRC CONFIGURE_DEPENDS ${PKG}/SmartEmuCore/Sources/CSmartEmu/*.c)
add_library(smart STATIC ${SMART_SRC})
target_include_directories(smart PUBLIC ${PKG}/SmartEmuCore/Sources/CSmartEmu/include PRIVATE ${PKG}/SmartEmuCore/Sources/CSmartEmu)

file(GLOB PIX_SRC CONFIGURE_DEPENDS ${PKG}/PixEmuCore/Sources/CPixEmu/*.c)
add_library(pix STATIC ${PIX_SRC})
target_include_directories(pix PUBLIC ${PKG}/PixEmuCore/Sources/CPixEmu/include PRIVATE ${PKG}/PixEmuCore/Sources/CPixEmu)

file(GLOB J2ME_SRC CONFIGURE_DEPENDS ${PKG}/J2MECore/Sources/CJ2ME/*.c)
add_library(j2me STATIC ${J2ME_SRC})
target_include_directories(j2me PUBLIC ${PKG}/J2MECore/Sources/CJ2ME/include PRIVATE ${PKG}/J2MECore/Sources/CJ2ME)

add_library(tomomix SHARED host.c input.c audio.c link_port.c link_quick.c fam_j2me.c fam_ctama.c fam_v1.c fam_t7.c fam_t18.c fam_v3.c fam_mix.c fam_smart.c fam_pix.c call_detect.c dlc_jni.c marry_jni.c web_ble.c)
target_link_libraries(tomomix ctama tamalib t7 t18 v3 mix smart pix j2me aaudio log m z)
