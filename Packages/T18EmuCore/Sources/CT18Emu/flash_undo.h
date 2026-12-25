/* Tomomix: takes back what a toy wrote to its flash, for link_swap.h's going
 * back in time. The rest of a toy is small enough to copy before every frame;
 * its flash is 4 or 8 MB, so this keeps each 4 KB piece as it was before its
 * first change after a copy was made.
 * The same file in TamaCore and T18EmuCore; one toy per copy of it, on its
 * own thread. */
#ifndef FLASH_UNDO_H
#define FLASH_UNDO_H
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#define FU_PIECE 4096u
typedef struct { uint32_t frame, piece; uint8_t was[FU_PIECE]; } FuPiece;
static struct { const void *toy; uint32_t frame; FuPiece *p; int n, cap; } fu;

/* A copy of `toy` was made, to run `frame` from. */
static void fu_copied(const void *toy, uint32_t frame) {
    if (fu.toy != toy) fu.n = 0;
    fu.toy = toy; fu.frame = frame;
}
/* Before `size` bytes at `at` change. */
static void fu_before(const void *toy, const uint8_t *flash, uint32_t at, uint32_t size) {
    if (!fu.toy || fu.toy != toy || !size) return;
    for (uint32_t piece = at / FU_PIECE; piece <= (at + size - 1) / FU_PIECE; piece++) {
        bool kept = false;
        for (int i = fu.n - 1; i >= 0 && fu.p[i].frame == fu.frame && !kept; i--) kept = fu.p[i].piece == piece;
        if (kept) continue;
        if (fu.n == fu.cap) {
            int cap = fu.cap ? fu.cap * 2 : 32;
            FuPiece *p = realloc(fu.p, (size_t)cap * sizeof *p);
            if (!p) return;
            fu.p = p; fu.cap = cap;
        }
        fu.p[fu.n].frame = fu.frame; fu.p[fu.n].piece = piece;
        memcpy(fu.p[fu.n].was, flash + piece * FU_PIECE, FU_PIECE);
        fu.n++;
    }
}
/* Back to the copy made for `frame`. True if anything had changed. */
static bool fu_back(const void *toy, uint8_t *flash, uint32_t frame) {
    if (fu.toy != toy) return false;
    int n = fu.n;
    while (fu.n && fu.p[fu.n - 1].frame >= frame) {
        fu.n--;
        memcpy(flash + fu.p[fu.n].piece * FU_PIECE, fu.p[fu.n].was, FU_PIECE);
    }
    fu.frame = frame;
    return fu.n != n;
}
/* Nothing before `frame` will be gone back to. */
static void fu_settled(uint32_t frame) {
    int k = 0;
    while (k < fu.n && fu.p[k].frame < frame) k++;
    if (!k) return;
    memmove(fu.p, fu.p + k, (size_t)(fu.n - k) * sizeof *fu.p);
    fu.n -= k;
}
static void fu_end(void) { free(fu.p); memset(&fu, 0, sizeof fu); }
#endif
