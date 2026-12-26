/* random_tap.c: "Random Tap" (iOS/Android port, not upstream).
 *
 * On its main screen a 4U or 4U+ plays a scene of its own when it touches
 * anything with NFC: a phone, a train card, a shop's reader. This holds the
 * store point of pn512.c against its back for four seconds. The firmware picks
 * the scene and counts the touch, which improves its garden.
 *
 * Time is counted in frames, not cycles: the toy's clock slows down 600 times
 * when it sleeps. The state lives with the app, because Emu is saved whole.
 */
#include "emu.h"
#include <string.h>

#define TOUCH_FRAMES 240
#define WAKE_PRESS     9
#define WAKE_LIMIT   120

static bool panel_on(const Emu *e) { return e->lcd.sleep_out && e->lcd.disp_on; }

void random_tap_stop(Emu *e, RandomTap *t)
{
    if (t->frame > 0) pn512_probe_set(e, 0);
    memset(t, 0, sizeof *t);
}

void random_tap_start(Emu *e, RandomTap *t)
{
    if (!e->dev.nfc_pn512 || t->frame || t->wake) return;
    memset(t, 0, sizeof *t);
    t->wake = 1;
}

/* 0 = nothing to tell, RANDOM_TAP_NOTICED or RANDOM_TAP_MISSED once at the end. */
int random_tap_frame(Emu *e, RandomTap *t, uint8_t *mask)
{
    if (t->wake) {
        /* With the panel off, C only wakes it. */
        if (!panel_on(e)) {
            if (t->wake > WAKE_LIMIT) { memset(t, 0, sizeof *t); return RANDOM_TAP_MISSED; }
            if (t->wake <= WAKE_PRESS) *mask |= 4;
            t->wake++;
            return 0;
        }
        /* The press that woke it has to end, and the picture settle, first. */
        if (t->wake > 1 && t->wake <= WAKE_PRESS + 30) { t->wake++; return 0; }
        t->wake = 0;
        t->frame = 1;
        t->cmds = e->nfc.cmds;
        pn512_probe_set(e, 0);
        pn512_probe_set(e, 1);
        /* Taken away by the core itself if the app is closed halfway. */
        e->nfc_probe_until = e->cycles + (uint64_t)(e->dev.osc3_hz * 10.0);
        return 0;
    }
    if (!t->frame) return 0;
    if (e->nfc.cmds != t->cmds) {
        t->cmds = e->nfc.cmds;
        t->heard = true;
        t->grew = t->frame;
    }
    if (++t->frame <= TOUCH_FRAMES) return 0;
    /* In a menu the chip is off and never spoken to. Asleep or as an egg, the
     * toy asks again and again without end. Once it plays a scene it stops. */
    bool noticed = t->heard && t->frame - t->grew > 45;
    random_tap_stop(e, t);
    return noticed ? RANDOM_TAP_NOTICED : RANDOM_TAP_MISSED;
}
