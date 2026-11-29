/* Headless runner: plays a .jar for some seconds of game time and dumps
 * frames, to check the core without an app.
 * usage: j2mecheck game.jar seconds outdir [keys]
 *   keys: comma list of time:key, e.g. "5:fire,6:down" (key = up down left
 *   right fire soft1 soft2 or a digit) */
#include "j2me.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int keycode(const char *k) {
    if (!strcmp(k, "up")) return J2ME_KEY_UP; if (!strcmp(k, "down")) return J2ME_KEY_DOWN;
    if (!strcmp(k, "left")) return J2ME_KEY_LEFT; if (!strcmp(k, "right")) return J2ME_KEY_RIGHT;
    if (!strcmp(k, "fire")) return J2ME_KEY_FIRE; if (!strcmp(k, "soft1")) return J2ME_KEY_SOFT_L;
    if (!strcmp(k, "soft2")) return J2ME_KEY_SOFT_R;
    return J2ME_KEY_NUM(atoi(k));
}

int main(int argc, char **argv) {
    if (argc < 4) { fprintf(stderr, "usage: %s game.jar seconds outdir [t:key,...]\n", argv[0]); return 2; }
    FILE *f = fopen(argv[1], "rb"); if (!f) { perror("jar"); return 1; }
    fseek(f, 0, SEEK_END); long n = ftell(f); fseek(f, 0, SEEK_SET);
    uint8_t *jar = malloc(n); fread(jar, 1, n, f); fclose(f);
    double secs = atof(argv[2]);
    int64_t t0 = 1764400000000LL;   /* a fixed date: reproducible runs */
    if (!j2me_start(jar, (uint32_t)n, 240, 320, NULL, 0, t0)) { fprintf(stderr, "start failed: %s\n", j2me_error()); return 1; }
    char script[1024] = ""; if (argc > 4) snprintf(script, sizeof script, "%s", argv[4]);
    uint32_t *px = malloc(240 * 320 * 4);
    int frames = (int)(secs * 60), dumped = 0;
    uint32_t last = 0;
    for (int i = 0; i < frames; i++) {
        double now = i / 60.0;
        /* keys due this frame: press, release 6 frames later */
        char tmp[1024]; snprintf(tmp, sizeof tmp, "%s", script);
        for (char *tok = strtok(tmp, ","); tok; tok = strtok(NULL, ",")) {
            double at = atof(tok); char *k = strchr(tok, ':'); if (!k) continue;
            int fr = (int)(at * 60);
            if (fr == i) j2me_key(keycode(k + 1), true);
            if (fr + 6 == i) j2me_key(keycode(k + 1), false);
        }
        j2me_run(t0 + (int64_t)(now * 1000));
        uint32_t seq = j2me_frame(NULL);
        int every = getenv("J2_EVERY") ? atoi(getenv("J2_EVERY")) : 30;
        if ((i % every == every - 1) && seq != last) {
            last = seq;
            j2me_frame(px);
            char path[512]; snprintf(path, sizeof path, "%s/f%05d.ppm", argv[3], i);
            FILE *o = fopen(path, "wb");
            fprintf(o, "P6\n240 320\n255\n");
            for (int k = 0; k < 240 * 320; k++) { uint8_t rgb[3] = {px[k] >> 16, px[k] >> 8, px[k]}; fwrite(rgb, 1, 3, o); }
            fclose(o); dumped++;
        }
        if (j2me_exited()) { printf("game exited at %.1fs\n", now); break; }
    }
    printf("ran %.0fs, %llu instructions, %d frames dumped, last error: %s\n", secs,
           (unsigned long long)j2me_instructions(), dumped, j2me_error());
    return 0;
}
