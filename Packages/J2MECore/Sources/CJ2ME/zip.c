/* Reading entries out of a .jar (zip): stored or deflated. */
#include "zipread.h"
#include <stdlib.h>
#include <string.h>
#include <zlib.h>

static uint32_t u16(const uint8_t *p) { return p[0] | p[1] << 8; }
static uint32_t u32(const uint8_t *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }

uint8_t *zip_inflate_raw(const uint8_t *src, uint32_t n, uint32_t out_len) {
    uint8_t *out = malloc(out_len ? out_len : 1);
    z_stream z; memset(&z, 0, sizeof z);
    if (inflateInit2(&z, -15) != Z_OK) { free(out); return NULL; }
    z.next_in = (Bytef *)src; z.avail_in = n;
    z.next_out = out; z.avail_out = out_len;
    int r = inflate(&z, Z_FINISH);
    inflateEnd(&z);
    if (r != Z_STREAM_END && !(r == Z_BUF_ERROR && z.avail_out == 0)) { free(out); return NULL; }
    return out;
}

uint8_t *zip_read(const uint8_t *zip, uint32_t zlen, const char *name, uint32_t *len) {
    if (zlen < 22) return NULL;
    /* end of central directory */
    int64_t e = (int64_t)zlen - 22;
    while (e >= 0 && u32(zip + e) != 0x06054b50) e--;
    if (e < 0) return NULL;
    uint32_t count = u16(zip + e + 10), cd = u32(zip + e + 16);
    size_t nlen = strlen(name);
    uint32_t p = cd;
    for (uint32_t i = 0; i < count && p + 46 <= zlen; i++) {
        if (u32(zip + p) != 0x02014b50) break;
        uint32_t method = u16(zip + p + 10), csize = u32(zip + p + 20), usize = u32(zip + p + 24);
        uint32_t fn = u16(zip + p + 28), ex = u16(zip + p + 30), cm = u16(zip + p + 32), lh = u32(zip + p + 42);
        if (fn == nlen && memcmp(zip + p + 46, name, nlen) == 0) {
            if (lh + 30 > zlen) return NULL;
            uint32_t data = lh + 30 + u16(zip + lh + 26) + u16(zip + lh + 28);
            if (data + csize > zlen) return NULL;
            uint8_t *out;
            if (method == 0) { out = malloc(usize ? usize : 1); memcpy(out, zip + data, usize); }
            else if (method == 8) out = zip_inflate_raw(zip + data, csize, usize);
            else return NULL;
            if (out) *len = usize;
            return out;
        }
        p += 46 + fn + ex + cm;
    }
    return NULL;
}
