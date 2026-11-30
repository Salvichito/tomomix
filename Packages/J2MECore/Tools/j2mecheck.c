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
    int W = 240, H = 320;
    if (argc < 4) { fprintf(stderr, "usage: %s game.jar seconds outdir [t:key,...]\n", argv[0]); return 2; }
    FILE *f = fopen(argv[1], "rb"); if (!f) { perror("jar"); return 1; }
    fseek(f, 0, SEEK_END); long n = ftell(f); fseek(f, 0, SEEK_SET);
    uint8_t *jar = malloc(n); fread(jar, 1, n, f); fclose(f);
    double secs = atof(argv[2]);
    int lay[6];
    if (j2me_tm_layout(jar, (uint32_t)n, lay)) { W = lay[0]; H = lay[1]; printf("Tamagotchi Monster layout %dx%d, LCD %d,%d %dx%d\n", W, H, lay[2], lay[3], lay[4], lay[5]); }
    int64_t t0 = 1764400000000LL;   /* a fixed date: reproducible runs */
    /* J2_SAVE_IN: a j2me_save() blob to start from; J2_SAVE_OUT: where to write one at the end. */
    uint8_t *sv = NULL; long svn = 0;
    if (getenv("J2_SAVE_IN")) { FILE *s = fopen(getenv("J2_SAVE_IN"), "rb"); if (s) { fseek(s, 0, SEEK_END); svn = ftell(s); fseek(s, 0, SEEK_SET); sv = malloc(svn); fread(sv, 1, svn, s); fclose(s); } }
    if (getenv("J2_T0")) t0 = atoll(getenv("J2_T0"));
    if (!j2me_start(jar, (uint32_t)n, W, H, sv, (uint32_t)svn, t0)) { fprintf(stderr, "start failed: %s\n", j2me_error()); return 1; }
    if (getenv("J2_SKIP")) {
        int64_t lim = t0 + 40000;
        bool ok = j2me_tm_skip_intro(lim, getenv("J2_LANG") ? atoi(getenv("J2_LANG")) : (W == 128 ? -1 : 0));
        printf("skip intro: %s at +%.2fs game time, %llu instructions\n", ok ? "reached the pet" : "FAILED",
               (j2me_now() - t0) / 1000.0, (unsigned long long)j2me_instructions());
        t0 = lim;
    }
    char script[1024] = ""; if (argc > 4) snprintf(script, sizeof script, "%s", argv[4]);
    uint32_t *px = malloc(W * H * 4);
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
            fprintf(o, "P6\n%d %d\n255\n", W, H);
            for (int k = 0; k < W * H; k++) { uint8_t rgb[3] = {px[k] >> 16, px[k] >> 8, px[k]}; fwrite(rgb, 1, 3, o); }
            fclose(o); dumped++;
        }
        if (j2me_exited()) { printf("game exited at %.1fs\n", now); break; }
    }
    if (getenv("J2_PAUSE")) j2me_pause();
    if (getenv("J2_DESTROY")) j2me_destroy();
    if (getenv("J2_SAVE_OUT")) {
        uint32_t sz = j2me_save(NULL, 0); uint8_t *b = malloc(sz); j2me_save(b, sz);
        FILE *o = fopen(getenv("J2_SAVE_OUT"), "wb"); fwrite(b, 1, sz, o); fclose(o);
        printf("saved %u bytes\n", sz);
    }
    printf("ran %.0fs, %llu instructions, %d frames dumped, last error: %s\n", secs,
           (unsigned long long)j2me_instructions(), dumped, j2me_error());
    return 0;
}
