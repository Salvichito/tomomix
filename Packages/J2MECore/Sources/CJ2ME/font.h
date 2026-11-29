#ifndef J2ME_FONT_H
#define J2ME_FONT_H
#include <stdint.h>
typedef struct { int16_t adv, w, h, x, y; uint32_t off; } Glyph;
typedef struct { int height, ascent; const Glyph *g; const uint8_t *px; } BitmapFont;
extern const BitmapFont j2me_fonts[3];   /* small, medium, large */
#endif
