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

/* Every slot: "kind,label,slot,occupied,id,name,english" per record. */
JNIEXPORT jstring JNICALL FN(nDlcList)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    Emu *m = fc_emu_of(e);
    if (!m || e->running) return NULL;
    static char buf[256 * 1024];
    size_t at = 0;
    DlcSlot slots[64];
    for (int i = 0; i < dlc_ios_kind_count(e->id); i++) {
        const DlcKind *k = dlc_ios_kind_at(e->id, i);
        if (!k) continue;
        int cap = k->nslots < 64 ? k->nslots : 64;
        int n = dlc_ios_slots(e->id, m->rom, m->dev.rom_size, k->kind, slots, cap);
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
    Emu *m = fc_emu_of(e);
    if (!m || e->running) return NULL;
    char out[1024];
    const char *other = dlc_ios_mismatch_title(e->id, m->rom, m->dev.rom_size);
    if (other) {
        snprintf(out, sizeof out, "0\x1f\x1f\x1f\x1f\x1fmismatch:%s", other);
        return (*env)->NewStringUTF(env, out);
    }
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    DlcResult r;
    memset(&r, 0, sizeof r);
    int rc = dlc_ios_install(e->id, m->rom, m->dev.rom_size, p, &r);
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (rc == 0) m->flash_dirty = true;
    const DlcKind *k = r.kind >= 0 ? dlc_ios_kind(e->id, r.kind) : NULL;
    const char *en = r.id[0] ? dlc_4u_name_en(r.id) : NULL;
    snprintf(out, sizeof out, "%d\x1f%s\x1f%s\x1f%s\x1f%s\x1f%s", rc == 0 ? 1 : 0, r.id, r.name,
             en ? en : "", k && k->label ? k->label : "", r.error);
    return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jboolean JNICALL FN(nDlcFree)(JNIEnv *env, jobject self, jlong h, jint kind, jint slot) {
    Eng *e = H(h);
    Emu *m = fc_emu_of(e);
    if (!m || e->running) return JNI_FALSE;
    if (dlc_ios_free(e->id, m->rom, m->dev.rom_size, kind, slot) != 0) return JNI_FALSE;
    m->flash_dirty = true;
    return JNI_TRUE;
}
