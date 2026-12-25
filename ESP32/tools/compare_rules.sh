#!/bin/sh
# Plays the same random lives with the app's rules (Kotlin) and the board's (core/brain.cpp), and
# compares every number after every step. Needs g++, java and kotlinc.
#     tools/compare_rules.sh [app source folder]
set -e
here=$(cd "$(dirname "$0")" && pwd)
app=${1:-$here/../..}
src=$app/Android/app/src/main/java/com/fluorescente/tomomix/tomomix
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
sed -e '/^import/d' -e '/@Serializable/d' "$src/TomomixRules.kt" > "$work/Rules.kt"
sed -e '/^import \(com\|kotlinx\)/d' -e '/@Serializable/d' -e 's/com\.fluorescente\.tomomix\.data\.GlobalClock/GlobalClock/g' \
    -e '/^object TomoCareSettings/,/^}/d' "$src/TomomixBrain.kt" > "$work/Brain.kt"
sed -i 's/^import com.*//' "$work/Rules.kt"
cp "$here/compare_rules.kt" "$work/Main.kt"
kotlinc "$work"/*.kt -nowarn -include-runtime -d "$work/app.jar"
g++ -std=c++20 -O2 -Wall -Wextra -I"$here/../core" "$here/compare_rules.cpp" "$here/../core/brain.cpp" -o "$work/board"
java -jar "$work/app.jar" > "$work/app.txt"
"$work/board" > "$work/board.txt"
cmp "$work/app.txt" "$work/board.txt"
echo "Same: $(wc -l < "$work/app.txt") steps; lives ended: $(grep -c END "$work/app.txt"); forms seen: $(cut -d' ' -f4 "$work/app.txt" | sort -un | wc -l)"
