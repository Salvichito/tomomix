#!/bin/sh
cd "$(dirname "$0")/.."
clang -O2 -g -DJ2ME_DEBUG -ISources/CJ2ME/include -ISources/CJ2ME Sources/CJ2ME/*.c Tools/j2mecheck.c -lz -lm -o Tools/j2mecheck
