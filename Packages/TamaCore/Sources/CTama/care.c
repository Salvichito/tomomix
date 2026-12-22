/* Fill Hearts: hunger and happiness to full, in one go. Where each firmware
 * keeps them and how far its happiness bar may go come from Paramix Studio's
 * FULL CARE table (see CREDITS.md). Firmwares are told apart by their
 * power-up jump address, because the same model exists in several builds. */
#include "care.h"

typedef struct {
    uint32_t reset;           /* power-up jump address */
    uint8_t  in_dstram;       /* else in a0ram */
    uint16_t hunger;          /* offset of the hunger byte in that memory */
    uint8_t  happy, growth;   /* from hunger: happiness, medals or stage */
    uint8_t  hunger_full;
    /* Happiness is full at per_medal * medals (bits of medal_mask) + base.
     * No mask (4U): 100 once the stage is above 2, else 30. */
    uint8_t  per_medal, base, medal_mask;
} CareSpot;

static const CareSpot SPOTS[] = {
    { 0x00C2F0ECu, 1, 0x0125, 0x07, 0x39, 4, 10, 10, 0x7F },  /* Plus Color */
    { 0x00C4215Eu, 1, 0x0129, 0x07, 0x39, 4, 10, 10, 0x7F },  /* Hexagontchi */
    { 0x00C907FAu, 1, 0x01A5, 0x07, 0x4A, 4, 20, 19, 0x0F },  /* iD */
    { 0x00C939EAu, 1, 0x01A5, 0x07, 0x4A, 4, 20, 19, 0x0F },  /* iD Lovely Melody */
    { 0x024CA8FEu, 1, 0x0221, 0x07, 0x4B, 4, 20, 19, 0x0F },  /* iD L v050 */
    { 0x024CA942u, 1, 0x0225, 0x07, 0x4B, 4, 20, 19, 0x0F },  /* iD L v050, 2011-02-24 */
    { 0x024CAA72u, 1, 0x0225, 0x07, 0x4B, 4, 20, 19, 0x0F },  /* iD L v053, English */
    { 0x024BD18Au, 1, 0x0201, 0x07, 0x4F, 4, 20, 19, 0x0F },  /* iD L v054, 15th Anniversary */
    { 0x024C14F6u, 1, 0x0201, 0x07, 0x4F, 4, 20, 19, 0x0F },  /* iD L v055, Princess Spacey */
    { 0x024FDFE6u, 0, 0x12AC, 0x08, 0x4E, 4,  4,  4, 0x0F },  /* P's */
    { 0x024FE1FEu, 0, 0x12B0, 0x08, 0x4E, 4,  4,  4, 0x0F },  /* P's, 2013 */
    { 0x024F6256u, 0, 0x11A1, 0x07, 0x41, 6,  0,  0, 0    },  /* 4U+ */
    { 0x024C680Au, 0, 0x12A9, 0x07, 0x41, 6,  0,  0, 0    },  /* 4U */
};

bool care_fill_hearts(Emu *e) {
    uint32_t reset = mem_read32(e, e->dev.ttbr_reset);
    for (unsigned i = 0; i < sizeof SPOTS / sizeof *SPOTS; i++) {
        const CareSpot *s = &SPOTS[i];
        if (s->reset != reset) continue;
        uint8_t *hunger = (s->in_dstram ? e->dstram : e->a0ram) + s->hunger;
        uint8_t *happy = hunger + s->happy;
        unsigned growth = hunger[s->growth], full;
        if (s->medal_mask) {
            full = s->base;
            for (growth &= s->medal_mask; growth; growth &= growth - 1) full += s->per_medal;
        } else {
            full = growth > 2 ? 100 : 30;
        }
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
    return false;
}
