#ifndef J2ME_PNG_H
#define J2ME_PNG_H
#include <stdint.h>
/* malloc'd ARGB pixels, or NULL. */
uint32_t *png_decode(const uint8_t *data, uint32_t len, int *w, int *h);
#endif
