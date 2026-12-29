# Which board: idf.py -DTOMO_BOARD=lcd154 (the 1.54" one) or amoled216 (the 2.16"); see tools/build.sh
idf_component_register(
  SRCS main.cpp diary.cpp crash.cpp input.cpp rest.cpp sound.cpp ${TOMO_BOARD}/screen.cpp ${TOMO_BOARD}/touch.cpp ${TOMO_BOARD}/power.cpp ${TOMO_BOARD}/wire.cpp
       ../core/brain.cpp ../core/game.cpp ../core/gfx.cpp ../core/scene.cpp ../core/panels.cpp
  INCLUDE_DIRS . ${TOMO_BOARD} ../core
  REQUIRES driver esp_lcd esp_adc esp_partition nvs_flash esp_app_format esp_timer esp_hw_support esp_driver_usb_serial_jtag)
target_link_options(${COMPONENT_LIB} INTERFACE "-Wl,--wrap=esp_panic_handler")  # crash.cpp
target_compile_options(${COMPONENT_LIB} PRIVATE -Wall -Wextra)
target_compile_definitions(${COMPONENT_LIB} PRIVATE TOMO_SCALE=${TOMO_SCALE})
# idf.py -DTOMO_EMULATOR=1: for the QEMU emulator, which has the chip but not the board around it
if(TOMO_EMULATOR)
  target_compile_definitions(${COMPONENT_LIB} PRIVATE TOMO_EMULATOR=1)
endif()
