/* Tomomix: the iD L Station and the P's Station, which stood in Japanese shops
 * and gave out items over infrared. The same chip as the iD L and the P's, so
 * everything else is shared. What's different, worked out from their own
 * programs (Dec 2026): more memory, a 220x176 screen whose chip takes 16-bit
 * registers (ILI9225 style), and the chip's copying unit, which moves each
 * finished picture from that memory to the screen. The P's Pocket Designer,
 * a toy, is built the same way: see the end. */
#include "emu.h"
#include <string.h>

void station_reset(Emu *e)
{
    memset(station_of(e), 0, sizeof(Station));
}

/* Where the next pixel goes, in the screen chip's own upright coordinates.
 * The panel lies on its side: its long edge is the picture's width. */
static void station_pixel(Station *s, uint16_t rgb565)
{
    uint8_t x0 = s->reg[0x37] & 0xFF, x1 = s->reg[0x36] & 0xFF;
    uint8_t y0 = s->reg[0x39] & 0xFF, y1 = s->reg[0x38] & 0xFF;
    bool right = s->reg[3] & 0x10, down = s->reg[3] & 0x20, y_first = s->reg[3] & 0x08;
    if (s->x < PANEL_MAX_H && s->y < PANEL_MAX_W)
        s->gram[(PANEL_MAX_H - 1 - s->x) * PANEL_MAX_W + s->y] = rgb565;
    for (int turn = 0; turn < 2; turn++) {
        if ((turn == 0) == y_first) {
            if (s->y != (down ? y1 : y0)) { s->y = (uint8_t)(down ? s->y + 1 : s->y - 1); return; }
            s->y = down ? y0 : y1;
        } else {
            if (s->x != (right ? x1 : x0)) { s->x = (uint8_t)(right ? s->x + 1 : s->x - 1); return; }
            s->x = right ? x0 : x1;
        }
    }
}

void station_lcd(Emu *e, bool data, uint8_t v)
{
    Station *s = station_of(e);
    /* Two bytes make a value; a switch between the two addresses starts over. */
    uint8_t half = data ? 2 : 1;
    if (s->half != half) { s->half = half; s->high = v; return; }
    s->half = 0;
    uint16_t value = (uint16_t)(s->high << 8 | v);
    if (!data) { s->cmd = v; return; }
    if (s->cmd == 0x22) { station_pixel(s, value); return; }
    s->reg[s->cmd] = value;
    if (s->cmd == 0x20) s->x = v;
    else if (s->cmd == 0x21) s->y = v;
    else if (s->cmd == 0x07) e->lcd.sleep_out = e->lcd.disp_on = (value & 3) != 0;
}

void station_render(const Emu *e, uint32_t *out)
{
    const Station *s = station_of(e);
    bool on = e->lcd.disp_on;
    for (int i = 0; i < PANEL_MAX_W * PANEL_MAX_H; i++) {
        uint32_t p = on ? s->gram[i] : 0;
        uint32_t r = p >> 11, g = p >> 5 & 0x3F, b = p & 0x1F;
        if (e->dev.designer) { uint32_t t = r; r = b; b = t; } /* wired the other way round */
        out[i] = 0xFF000000u | (r << 3 | r >> 2) << 16 | (g << 2 | g >> 4) << 8 | (b << 3 | b >> 2);
    }
}

/* The copying unit. The table at 0x301100 has four words per job: flags,
 * bytes left, from, to. The stations use job 0, bytes, to the screen, and
 * watch the start bit for the end; here it is over at once. */
void station_dma(Emu *e, uint8_t v)
{
    uint8_t *io = e->ioram - e->dev.io_base + 0x301100u;
    if (v & 0x80) {
        uint32_t job = (io[0] | io[1] << 8 | io[2] << 16 | (uint32_t)io[3] << 24) + (v & 0x7Fu) * 16;
        uint32_t n = mem_read32(e, job + 4), from = mem_read32(e, job + 8), to = mem_read32(e, job + 12);
        bool pixels = to == e->dev.lcd_data_addr || to == e->dev.lcd_cmd_addr;
        if (pixels && n <= 0x100000u) {
            for (uint32_t i = 0; i < n; i++) mem_write8(e, to, mem_read8(e, from + i));
            mem_write32(e, job + 4, 0);
        } else if (e->io_log) {
            fprintf(stderr, "[station] copy skipped: %u bytes %08x to %08x\n", n, from, to);
        }
        v &= 0x7F;
    }
    io[4] = v;
}

/* The Pocket Designer's pictures go through the chip's other copying unit,
 * channel 0: bytes left, the start bit, and from where. It ends at once, with
 * the "done" flag that the program waits for. */
void designer_copy(Emu *e)
{
    uint8_t *io = e->ioram - e->dev.io_base;
    if (!(io[0x30112Cu] & 1)) return;
    uint32_t n = io[0x301120u] | io[0x301121u] << 8 | (uint32_t)io[0x301122u] << 16;
    uint32_t from = io[0x301124u] | io[0x301125u] << 8 | (uint32_t)(io[0x301126u] | (io[0x301127u] & 0x0F) << 8) << 16;
    for (uint32_t i = 0; i < n; i++) lcd_data(e, mem_read8(e, from + i));
    io[0x30112Cu] &= 0xFE;
    io[0x300281u] |= 1;
}

/* The program lights up one row at a time and reads the four columns, where
 * a 0 is a finger. */
uint8_t designer_touch(const Emu *e)
{
    uint8_t row = e->ioram[0x300393u - e->dev.io_base] & 7;
    int area = e->touch_type - 1;
    if (area < 0 || area > 11 || row != 4 >> area / 4) return 0x0F;
    return (uint8_t)(0x0F & ~(1 << area % 4));
}

void designer_finger(DesignerTaps *t, int area)
{
    if (area < 0 || area > 12) area = 0;
    if (area == t->finger) return;
    t->finger = (uint8_t)area;
    t->stayed = 0;
    if (area && t->waiting < sizeof t->queue) t->queue[t->waiting++] = (uint8_t)area;
}

int designer_frame(DesignerTaps *t)
{
    enum { TAP = 2, GAP = 4, HOLD = 24 };
    if (t->frames < HOLD) t->frames++;
    if (t->stayed < HOLD) t->stayed++;
    if (t->felt) {
        if (t->held ? t->finger != t->last : t->frames >= TAP) { t->felt = 0; t->held = false; t->frames = 0; }
    } else if (t->waiting) {
        if (t->frames >= GAP) {
            t->felt = t->last = t->queue[0];
            memmove(t->queue, t->queue + 1, --t->waiting);
            t->frames = 0;
        }
    } else if (t->finger && t->finger == t->last && t->stayed >= HOLD) {
        t->felt = t->last;
        t->held = true;
        t->frames = 0;
    }
    return t->felt;
}
