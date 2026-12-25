#!/bin/sh
# Builds the computer version and plays a script. See main.cpp for the steps.
set -e
here=$(cd "$(dirname "$0")" && pwd)
out=${2:-/tmp/tomo-shots}
board=${3:-lcd154}
scale=1
[ "$board" = amoled216 ] && scale=2
mkdir -p "$out"
g++ -std=c++20 -O1 -g -Wall -Wextra -DTOMO_SCALE=$scale -fsanitize=address,undefined -fno-sanitize-recover=undefined -I"$here/../core" "$here"/main.cpp "$here"/../core/*.cpp -o "$out/play"
"$out/play" "$here/../firmware/$board/art.bin" "$1" "$out"
