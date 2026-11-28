/* iOS port: not TamaLib. See include/pixel_grid.h. */
#include "pixel_grid.h"
#include <string.h>

void pixel_grid_fill(uint8_t *out, int w, int h, int cols, int rows,
                     const int32_t *xs, const int32_t *ys, int gap_x, int gap_y,
                     const uint8_t *cells, const uint8_t *palette)
{
	for (int py = 0; py < rows; py++) {
		int y0 = ys[py], y1 = ys[py + 1] - gap_y;
		if (y1 > h) y1 = h;
		if (y1 <= y0) continue;
		for (int px = 0; px < cols; px++) {
			uint8_t c = cells[py * cols + px];
			if (!c) continue;
			int x0 = xs[px], x1 = xs[px + 1] - gap_x;
			if (x1 > w) x1 = w;
			if (x1 <= x0) continue;
			const uint8_t *rgba = palette + (c - 1) * 4;
			uint8_t *row = out + ((size_t)y0 * w + x0) * 4;
			/* fill the cell's first line, then copy it down */
			for (int x = 0; x < x1 - x0; x++) memcpy(row + x * 4, rgba, 4);
			for (int y = y0 + 1; y < y1; y++)
				memcpy(out + ((size_t)y * w + x0) * 4, row, (size_t)(x1 - x0) * 4);
		}
	}
}
