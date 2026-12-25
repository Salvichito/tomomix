#!/bin/bash
# Puts Tomomix on a Waveshare ESP32-S3-Touch-LCD-1.54 or ESP32-S3-Touch-AMOLED-2.16 plugged into this
# computer. Say which one, or it asks:
#     ./install.sh 1.54            copies everything on the board to this computer first, then installs
#     ./install.sh 1.54 backup     only makes that copy
#     ./install.sh 1.54 restore    puts the newest copy back (or: 1.54 restore path/to/copy.bin)
set -e
here=$(cd "$(dirname "$0")" && pwd)
copies="$HOME/Documents/Tomomix board copies"
tools="$HOME/.tomomix/esptool"

stop() { echo; echo "$1"; exit 1; }
size=
case $1 in 1.54 | 2.16) size=$1; shift ;; esac
task=${1:-install}
case $task in install | backup | restore) ;; *) stop "Use: ./install.sh 1.54 (or 2.16), then nothing, backup or restore" ;; esac
while [ -z "$size" ]; do
  read -r -p "Which board is it, 1.54 or 2.16? " size || stop "Nothing was changed."
  case $size in 1.54 | 2.16) ;; *) size= ;; esac
done
case $size in 1.54) firmware=lcd154 ;; 2.16) firmware=amoled216 ;; esac

# Each board has its own copies. The ones without a size in the name are from when there was only the 1.54".
newest() {
  local file
  ls -t "$copies"/*.bin 2>/dev/null | while read -r file; do
    case "$size ${file##*/}" in "$size board $size "* | "1.54 board 20"*) echo "$file"; break ;; esac
  done
}

if [ "$task" = restore ]; then
  copy=${2:-$(newest)}
  [ -f "$copy" ] || stop "There is no copy of a $size board to put back in \"$copies\"."
  [ "$(wc -c < "$copy" | tr -d ' ')" = 16777216 ] || stop "\"$copy\" is not a whole copy of the board."
fi

if ! "$tools/bin/python" -c "import esptool" 2>/dev/null; then
  echo "Getting Espressif's install tool (only this once)..."
  # 4.8.1 is chosen because it still runs on the Python 3.9 that Macs come with
  python3 -m venv "$tools"
  "$tools/bin/python" -m pip install --quiet --disable-pip-version-check "esptool==4.8.1"
fi

ports=${PORT:-$(ls /dev/cu.usbmodem* /dev/ttyACM* 2>/dev/null || true)}
[ -n "$ports" ] || stop "No board found. Plug it in with a USB data cable and press a button to wake it. If it still isn't found: unplug it, hold the right button (BOOT), plug it in, let go, and run this again."
[ "$(echo "$ports" | wc -l | tr -d ' ')" = 1 ] || stop "More than one device is plugged in:
$ports
Unplug the others, or say which one: PORT=/dev/... ./install.sh $size"
board() { "$tools/bin/python" -m esptool --chip esp32s3 --port "$ports" --baud 921600 "$@"; }

about=$(board flash_id) || stop "The board didn't answer. Unplug it, hold the right button (BOOT), plug it in, let go, and run this again. Nothing was changed."
echo "$about" | grep -q "flash size: 16MB" || stop "This doesn't look like the board: it should be an ESP32-S3 with 16 MB. Nothing was changed."

# Tomomix has the 1.54" hold its own battery power on. This lets go of it (pin 2, until Tomomix starts again), so that a
# board that gets stuck in the middle of the work goes off when it is unplugged, instead of staying on in the dark.
let_go_of_power() { board --after no_reset write_mem 0x600080d8 0 0x4 >/dev/null || true; }

backup() {
  mkdir -p "$copies"
  local file
  file="$copies/board $size $(date +%Y-%m-%d\ %H.%M.%S).bin"
  echo; echo "Copying everything on the board to this computer. It takes a few minutes..."
  let_go_of_power
  board read_flash 0 0x1000000 "$file.part"
  [ "$(wc -c < "$file.part" | tr -d ' ')" = 16777216 ] || stop "The copy isn't complete, so nothing was changed."
  mv "$file.part" "$file"
  echo "Copy saved: $file"
}

case $task in
  backup) backup ;;
  restore)
    echo; echo "Putting back: $copy"
    let_go_of_power
    board write_flash 0 "$copy"
    echo; echo "Done. The board is as it was when that copy was made."
    ;;
  install)
    # Once there is a copy from before, updates don't need another
    copy=$(newest)
    if [ -n "$copy" ]; then echo "There is already a copy from before: $copy"; else backup; fi
    echo; echo "Installing Tomomix for the $size\" board..."
    cd "$here/firmware/$firmware"
    let_go_of_power
    board write_flash --flash_mode dio --flash_freq 80m --flash_size 16MB \
      0x0 bootloader.bin 0x8000 partition-table.bin 0x10000 tomomix.bin 0x310000 art.bin
    echo; echo "Done. The board starts Tomomix by itself (if it stays dark, unplug it and plug it in again). To go back: ./install.sh $size restore"
    ;;
esac
