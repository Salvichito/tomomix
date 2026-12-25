#!/bin/sh
# Builds the firmware for a board, or for both, into firmware/<board>/. Needs ESP-IDF 5.5's shell.
#     tools/build.sh [lcd154 | amoled216]
set -e
cd "$(dirname "$0")/.."
for board in ${1:-lcd154 amoled216}; do
  build=build/$board
  extra=main/$board/sdkconfig.defaults
  [ -f "$extra" ] && extra=";$extra" || extra=""
  rm -f "$build/sdkconfig" # or changed defaults wouldn't count
  idf.py -B "$build" -DSDKCONFIG="$build/sdkconfig" -DSDKCONFIG_DEFAULTS="sdkconfig.defaults$extra" -DTOMO_BOARD="$board" build
  cp "$build/bootloader/bootloader.bin" "$build/partition_table/partition-table.bin" "$build/tomomix.bin" "firmware/$board/"
done
