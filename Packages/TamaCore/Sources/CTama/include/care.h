#ifndef CTAMA_CARE_H
#define CTAMA_CARE_H
#include "emu.h"
#include "call_news.h"

/* Fills the pet's hunger and happiness and ends a hungry or unhappy call.
 * False if this firmware's memory layout isn't known. Call only between
 * frames, like any other write into the Emu. */
bool care_fill_hearts(Emu *e);

/* After every batch of a catch-up: is it calling for something new
 * (CALL_NEW), or still for what it called for when the catch-up began
 * (CALL_AGAIN)? `rang`: its melody was just heard. */
int care_call_news(Emu *e, CallNews *c, bool rang);
/* The pet's age group, 0 for an egg or when it can't be read. Only good for
 * telling that it grew up: the number goes up each time. */
int care_stage(Emu *e);
/* The pet's hunger, happiness and care mistakes (pet_stats.h). Between frames. */
int care_stats(Emu *e);

#endif
