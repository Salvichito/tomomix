/* iOS port: not TamaLib. The dot-filling loop of the app's PixelGridBitmap
 * (P1ScreenView.swift), shared by the first-gen and Tama-Go/Friends
 * screens. It lives in C because a per-pixel loop in Swift runs unoptimized
 * in the Debug builds Xcode installs: ~21-26 ms per redraw there, measured
 * 2026-11-28, against well under 1 ms here. See CREDITS.md. */
#ifndef PIXEL_GRID_H
#define PIXEL_GRID_H

#include <stdint.h>

/* out: w*h RGBA bytes, zeroed by the caller (transparent).
 * xs: cols+1 and ys: rows+1 cell edges in device pixels.
 * cells: cols*rows palette indexes, row-major; 0 = leave transparent,
 * n = palette entry n-1 (4 bytes, RGBA, premultiplied).
 * Each cell is filled from its left/top edge up to the next edge minus the
 * gap, so a see-through line stays between neighbours. */
void pixel_grid_fill(uint8_t *out, int w, int h, int cols, int rows,
                     const int32_t *xs, const int32_t *ys, int gap_x, int gap_y,
                     const uint8_t *cells, const uint8_t *palette);

#endif
