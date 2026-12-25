#!/bin/sh
# Starts the firmware in QEMU's ESP32-S3 (no screen or buttons: it presses B by itself and logs).
#     tools/emulate.sh board [seconds]        needs ESP-IDF's shell and its qemu-xtensa tool
set -e
cd "$(dirname "$0")/.."
board=$1
build=${TMPDIR:-/tmp}/tomomix-emulator-$board
extra=main/$board/sdkconfig.defaults
[ -f "$extra" ] && extra="$extra;" || extra=""
idf.py -B "$build" -DSDKCONFIG="$build/sdkconfig" -DSDKCONFIG_DEFAULTS="sdkconfig.defaults;${extra}tools/emulator.defaults" -DTOMO_BOARD="$board" -DTOMO_EMULATOR=1 build > "$build.log" 2>&1 || { tail -30 "$build.log"; exit 1; }
esptool --chip esp32s3 merge-bin --pad-to-size 16MB -o "$build/flash.bin" --flash-mode dio --flash-freq 80m --flash-size 16MB \
  0x0 "$build/bootloader/bootloader.bin" 0x8000 "$build/partition_table/partition-table.bin" 0x10000 "$build/tomomix.bin" 0x310000 "firmware/$board/art.bin" > /dev/null
timeout "${2:-40}" qemu-system-xtensa -nographic -machine esp32s3 -m 8M -drive file="$build/flash.bin",if=mtd,format=raw || true
