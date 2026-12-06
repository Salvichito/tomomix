/* Downloads (DLC) for the colour Tamas. Port of the iOS DownloadStore +
 * PlayViewModel download path: everything goes straight into a booted,
 * stopped core's flash (as the firmware itself would write it), so the
 * Tama carries on where it was instead of restarting. Kotlin boots the
 * core off-screen, calls these, saves if anything changed, releases. */
#include <jni.h>
#include <stdio.h>
#include <string.h>
#include "host.h"
#include "emu.h"
#include "dlc_ios.h"
#include "ios_t18.h"
#include <stdlib.h>

Emu *fc_emu_of(Eng *e);

#define H(h) ((Eng *)(intptr_t)(h))
#define FN(name) Java_com_fluorescente_tomomix_core_NativeEngine_##name

/* Fields are separated by 0x1F, records by 0x1E. */
static void put(char *buf, size_t cap, size_t *at, const char *s) {
    size_t n = strlen(s);
    if (*at + n + 1 >= cap) return;
    memcpy(buf + *at, s, n);
    *at += n;
}

JNIEXPORT jboolean JNICALL FN(nDlcSupported)(JNIEnv *env, jclass cls, jstring id) {
    const char *d = (*env)->GetStringUTFChars(env, id, NULL);
    int ok = dlc_ios_supported(d);
    (*env)->ReleaseStringUTFChars(env, id, d);
    return ok ? JNI_TRUE : JNI_FALSE;
}

/* ---- Meets / On: MyMeets item records into the game's save (ios_t18_dl_*, the iOS T18PlayViewModel downloads).
 * The core is global: a booted, stopped T18 engine is the one these reach. ---- */
static const struct { int kind; const char *label; } T18K[] = {
    { IOS_T18_DL_FOOD, "Meals & Snacks" }, { IOS_T18_DL_ITEM, "Items" }, { IOS_T18_DL_ACCESSORY, "Accessories" },
    { IOS_T18_DL_ROOM, "Room" }, { IOS_T18_DL_TRAVEL, "Games & Places" },
};
static const char *t18_label(int kind) { for (int i = 0; i < 5; i++) if (T18K[i].kind == kind) return T18K[i].label; return ""; }
static jstring t18_list(JNIEnv *env) {
    static char buf[64 * 1024];
    size_t at = 0;
    for (int i = 0; i < 5; i++) {
        for (int n = 0; n < ios_t18_dl_slot_count(T18K[i].kind); n++) {
            char name[64], file[32], num[48];
            int st = ios_t18_dl_slot(T18K[i].kind, n, name, sizeof name, file, sizeof file);
            if (st == 2) continue;   /* the start items every toy has */
            snprintf(num, sizeof num, "%d\x1f", T18K[i].kind); put(buf, sizeof buf, &at, num);
            put(buf, sizeof buf, &at, T18K[i].label); put(buf, sizeof buf, &at, "\x1f");
            snprintf(num, sizeof num, "%d\x1f%d\x1f", n, st == 1 ? 1 : 0); put(buf, sizeof buf, &at, num);
            put(buf, sizeof buf, &at, file); put(buf, sizeof buf, &at, "\x1f");
            put(buf, sizeof buf, &at, name); put(buf, sizeof buf, &at, "\x1f\x1e");
        }
    }
    buf[at] = 0;
    return (*env)->NewStringUTF(env, buf);
}
/* every record in one file; the result line describes the first (or the first failure) */
static jstring t18_install(JNIEnv *env, const char *path) {
    char out[512];
    uint32_t n = 0;
    uint8_t *b = read_file(path, &n);
    if (!b) return (*env)->NewStringUTF(env, "0\x1f\x1f\x1f\x1f\x1f" "cannot open");
    uint32_t at = 0, st, len; int kind, added = 0, firstKind = 0, firstErr = 0;
    char firstName[32] = "";
    while ((at = ios_t18_dl_scan(b, n, at, &st, &len, &kind)) != 0) {
        int r = ios_t18_dl_add(b + st, len, 1);
        if (!firstName[0]) { int k = 0; for (int i = 0; i < 20 && k < 31; i++) { uint8_t c = b[st + 52 + i]; if (!c) break; if (c >= 32 && c < 127) firstName[k++] = (char)c; } firstName[k] = 0; }
        if (r > 0) { added++; if (!firstKind) firstKind = r; } else if (!firstErr) { firstErr = r; if (!firstKind) firstKind = kind; }
    }
    free(b);
    const char *err = added ? "" : firstErr == IOS_T18_DL_ERR_FULL ? "store full" : firstErr == IOS_T18_DL_ERR_NO_SAVE ? "set up first"
                    : firstName[0] ? "cannot read" : "no TAMAGO payload";
    snprintf(out, sizeof out, "%d\x1f%s\x1f%s\x1f\x1f%s\x1f%s", added ? 1 : 0, firstName, firstName, t18_label(firstKind), err);
    return (*env)->NewStringUTF(env, out);
}

/* Every slot: "kind,label,slot,occupied,id,name,english" per record. */
JNIEXPORT jstring JNICALL FN(nDlcList)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    if (e->family == FAM_T18) return e->running ? NULL : t18_list(env);
    Emu *m = fc_emu_of(e);
    if (!m || e->running) return NULL;
    static char buf[256 * 1024];
    size_t at = 0;
    DlcSlot slots[64];
    for (int i = 0; i < dlc_ios_kind_count(e->model); i++) {
        const DlcKind *k = dlc_ios_kind_at(e->model, i);
        if (!k) continue;
        int cap = k->nslots < 64 ? k->nslots : 64;
        int n = dlc_ios_slots(e->model, m->rom, m->dev.rom_size, k->kind, slots, cap);
        for (int s = 0; s < n; s++) {
            char num[48];
            snprintf(num, sizeof num, "%d\x1f", k->kind); put(buf, sizeof buf, &at, num);
            put(buf, sizeof buf, &at, k->label ? k->label : ""); put(buf, sizeof buf, &at, "\x1f");
            snprintf(num, sizeof num, "%d\x1f%d\x1f", slots[s].slot, slots[s].occupied ? 1 : 0); put(buf, sizeof buf, &at, num);
            put(buf, sizeof buf, &at, slots[s].id); put(buf, sizeof buf, &at, "\x1f");
            put(buf, sizeof buf, &at, slots[s].name); put(buf, sizeof buf, &at, "\x1f");
            const char *en = slots[s].id[0] ? dlc_4u_name_en(slots[s].id) : NULL;
            put(buf, sizeof buf, &at, en ? en : ""); put(buf, sizeof buf, &at, "\x1e");
        }
    }
    buf[at] = 0;
    return (*env)->NewStringUTF(env, buf);
}

/* Installs one file: "ok(0/1),itemId,itemName,english,categoryLabel,error". */
JNIEXPORT jstring JNICALL FN(nDlcInstall)(JNIEnv *env, jobject self, jlong h, jstring path) {
    Eng *e = H(h);
    if (e->family == FAM_T18) {
        if (e->running) return NULL;
        const char *p = (*env)->GetStringUTFChars(env, path, NULL);
        jstring r = t18_install(env, p);
        (*env)->ReleaseStringUTFChars(env, path, p);
        return r;
    }
    Emu *m = fc_emu_of(e);
    if (!m || e->running) return NULL;
    char out[1024];
    const char *other = dlc_ios_mismatch_title(e->model, m->rom, m->dev.rom_size);
    if (other) {
        snprintf(out, sizeof out, "0\x1f\x1f\x1f\x1f\x1fmismatch:%s", other);
        return (*env)->NewStringUTF(env, out);
    }
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    DlcResult r;
    memset(&r, 0, sizeof r);
    int rc = dlc_ios_install(e->model, m->rom, m->dev.rom_size, p, &r);
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (rc == 0) m->flash_dirty = true;
    const DlcKind *k = r.kind >= 0 ? dlc_ios_kind(e->model, r.kind) : NULL;
    const char *en = r.id[0] ? dlc_4u_name_en(r.id) : NULL;
    snprintf(out, sizeof out, "%d\x1f%s\x1f%s\x1f%s\x1f%s\x1f%s", rc == 0 ? 1 : 0, r.id, r.name,
             en ? en : "", k && k->label ? k->label : "", r.error);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jboolean JNICALL FN(nDlcFree)(JNIEnv *env, jobject self, jlong h, jint kind, jint slot) {
    Eng *e = H(h);
    if (e->family == FAM_T18) return !e->running && ios_t18_dl_remove(kind, slot) ? JNI_TRUE : JNI_FALSE;
    Emu *m = fc_emu_of(e);
    if (!m || e->running) return JNI_FALSE;
    if (dlc_ios_free(e->model, m->rom, m->dev.rom_size, kind, slot) != 0) return JNI_FALSE;
    m->flash_dirty = true;
    return JNI_TRUE;
}
