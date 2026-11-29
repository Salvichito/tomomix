#ifndef J2ME_ZIPREAD_H
#define J2ME_ZIPREAD_H
#include <stdint.h>
/* malloc'd copy of the named entry, or NULL. */
uint8_t *zip_read(const uint8_t *zip, uint32_t zlen, const char *name, uint32_t *len);
uint8_t *zip_inflate_raw(const uint8_t *src, uint32_t n, uint32_t out_len);
#endif
