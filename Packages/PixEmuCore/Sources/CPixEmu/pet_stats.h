/* Tomomix (Dec 2026), "Pet Stats": hunger, happiness and care mistakes in one
 * number, for the line under the device's name. The same file is in every
 * core that has a pet: keep them equal. */
#ifndef TOMOMIX_PET_STATS_H
#define TOMOMIX_PET_STATS_H

#define PET_STATS_UNREADABLE (-1) /* not now: the toy is off, or still waking up */
#define PET_STATS_NO_PET 0        /* an egg, or it's gone */

static inline int pet_percent(int value, int full) {
    return value <= 0 || full <= 0 ? 0 : value >= full ? 100 : (value * 100 + full / 2) / full;
}

/* Hunger and happiness 0-100; mistakes -1 where the toy's count isn't known.
 * Bits 0-7 hunger, 8-15 happiness, 16-23 mistakes + 1, 24 always. */
static inline int pet_stats(int hunger, int hunger_full, int happy, int happy_full, int mistakes) {
    if (mistakes > 254) mistakes = 254;
    return 1 << 24 | (mistakes + 1) << 16 | pet_percent(happy, happy_full) << 8 | pet_percent(hunger, hunger_full);
}
#endif
