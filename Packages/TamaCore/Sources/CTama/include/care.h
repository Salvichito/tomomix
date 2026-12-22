#ifndef CTAMA_CARE_H
#define CTAMA_CARE_H
#include "emu.h"

/* Fills the pet's hunger and happiness and ends a hungry or unhappy call.
 * False if this firmware's memory layout isn't known. Call only between
 * frames, like any other write into the Emu. */
bool care_fill_hearts(Emu *e);

#endif
