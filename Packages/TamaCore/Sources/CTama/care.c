/* Fill Hearts: hunger and happiness to full, in one go. Where each firmware
 * keeps them and how far its happiness bar may go come from Paramix Studio's
 * FULL CARE table (see CREDITS.md). Firmwares are told apart by their
 * power-up jump address, because the same model exists in several builds. */
#include "care.h"
#include "pet_stats.h"
#include <stddef.h>

typedef struct {
    uint32_t reset;           /* power-up jump address */
    uint8_t  in_dstram;       /* else in a0ram */
    uint16_t hunger;          /* offset of the hunger byte in that memory */
    uint8_t  happy, growth;   /* from hunger: happiness, medals or stage */
    uint8_t  hunger_full;
    uint8_t  stage;           /* from hunger: 1 baby, 2 child, 3 teen, 4 adult */
    /* Happiness is full at per_medal * medals (bits of medal_mask) + base.
     * No mask (4U): 100 once the stage is above 2, else 30. */
    uint8_t  per_medal, base, medal_mask;
} CareSpot;

static const CareSpot SPOTS[] = {
    { 0x00C2F0ECu, 1, 0x0125, 0x07, 0x39, 4, 0x2D, 10, 10, 0x7F },  /* Plus Color */
    { 0x00C4215Eu, 1, 0x0129, 0x07, 0x39, 4, 0x2D, 10, 10, 0x7F },  /* Hexagontchi */
    { 0x00C907FAu, 1, 0x01A5, 0x07, 0x4A, 4, 0x2D, 20, 19, 0x0F },  /* iD */
    { 0x00C939EAu, 1, 0x01A5, 0x07, 0x4A, 4, 0x2D, 20, 19, 0x0F },  /* iD Lovely Melody */
    { 0x024CA8FEu, 1, 0x0221, 0x07, 0x4B, 4, 0x2D, 20, 19, 0x0F },  /* iD L v050 */
    { 0x024CA942u, 1, 0x0225, 0x07, 0x4B, 4, 0x2D, 20, 19, 0x0F },  /* iD L v050, 2011-02-24 */
    { 0x024CAA72u, 1, 0x0225, 0x07, 0x4B, 4, 0x2D, 20, 19, 0x0F },  /* iD L v053, English */
    { 0x024BD18Au, 1, 0x0201, 0x07, 0x4F, 4, 0x31, 20, 19, 0x0F },  /* iD L v054, 15th Anniversary */
    { 0x024C14F6u, 1, 0x0201, 0x07, 0x4F, 4, 0x31, 20, 19, 0x0F },  /* iD L v055, Princess Spacey */
    { 0x024FDFE6u, 0, 0x12AC, 0x08, 0x4E, 4, 0x32,  4,  4, 0x0F },  /* P's */
    { 0x024FE1FEu, 0, 0x12B0, 0x08, 0x4E, 4, 0x32,  4,  4, 0x0F },  /* P's, 2013 */
    { 0x024F6256u, 0, 0x11A1, 0x07, 0x41, 6, 0x41,  0,  0, 0    },  /* 4U+ */
    { 0x024C680Au, 0, 0x12A9, 0x07, 0x41, 6, 0x41,  0,  0, 0    },  /* 4U */
};

static const CareSpot *care_spot(Emu *e) {
    uint32_t reset = mem_read32(e, e->dev.ttbr_reset);
    for (unsigned i = 0; i < sizeof SPOTS / sizeof *SPOTS; i++)
        if (SPOTS[i].reset == reset) return &SPOTS[i];
    return NULL;
}

/* Happiness is full here. */
static unsigned happy_full(const CareSpot *s, const uint8_t *hunger) {
    unsigned growth = hunger[s->growth], full = s->base;
    if (!s->medal_mask) return growth > 2 ? 100 : 30;
    for (growth &= s->medal_mask; growth; growth &= growth - 1) full += s->per_medal;
    return full;
}

bool care_fill_hearts(Emu *e) {
    const CareSpot *s = care_spot(e);
    if (!s) return false;
    uint8_t *hunger = (s->in_dstram ? e->dstram : e->a0ram) + s->hunger;
    uint8_t *happy = hunger + s->happy;
    unsigned full = happy_full(s, hunger);
    if (*hunger < s->hunger_full) *hunger = s->hunger_full;
    if (*happy < full) *happy = (uint8_t)full;
    /* A call for food or play still open would count as ignored once its
     * 15 minutes ran out, full hearts or not. End just those two, as
     * feeding and playing do: reasons (1 hungry, 2 unhappy), then each
     * one's minutes left. Measured headless on every model here but the iD. */
    uint8_t *call = happy - 3;
    if (call[1] & 1) { call[1] &= (uint8_t)~1u; call[0] = 0; }
    if (call[1] & 2) { call[1] &= (uint8_t)~2u; call[5] = 0; }
    return true;
}

/* Raised headless from baby to adult on the iD, iD L v053, P's and Plus Color,
 * to teen on the Hexagontchi, to child on the 4U+ and the iD L v054 and v055
 * (Dec 2026). The other builds: same layout, not tried. */
int care_stage(Emu *e) {
    const CareSpot *s = care_spot(e);
    int stage = s ? (s->in_dstram ? e->dstram : e->a0ram)[s->hunger + s->stage] : 0;
    return stage <= 8 ? stage : 0;
}

/* The reasons: 1 hungry, 2 unhappy, 8 another one it rings for. (4 comes
 * and goes without a sound.) It doesn't ring for being sick: that is bit 0
 * of the byte five after the happiness (Dec 2026, headless: on every model
 * here the skull comes and goes with it). A newborn is hungry and unhappy at once, on every model, so
 * hatching is a call by itself. */
int care_call_news(Emu *e, CallNews *c, bool rang) {
    const CareSpot *s = care_spot(e);
    int open = -1;
    if (s) {
        const uint8_t *happy = (s->in_dstram ? e->dstram : e->a0ram) + s->hunger + s->happy;
        open = (happy[-2] & 0x0B) | ((happy[5] & 1) ? CALL_SICK : 0);
    }
    return call_news(c, open, rang, e->emu_secs);
}

/* Care mistakes, back to 0 each time the pet grows, are three bytes after the
 * happiness (from TamaNest, see CREDITS.md). */
int care_stats(Emu *e) {
    const CareSpot *s = care_spot(e);
    if (!s || !care_stage(e)) return PET_STATS_NO_PET;
    const uint8_t *hunger = (s->in_dstram ? e->dstram : e->a0ram) + s->hunger, *happy = hunger + s->happy;
    return pet_stats(*hunger, s->hunger_full, *happy, (int)happy_full(s, hunger), happy[3]);
}
