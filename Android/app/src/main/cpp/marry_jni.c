/* MyMeets-style marriages for the Meets/On (Android side of ios_t18_marry.c, which both apps share). The catalog and
 * the pictures are plain calls; starting and stopping a marriage is queued for the engine thread (fam_t18.c), as
 * points and names are. Port of the iOS MyMeetsParts / T18PlayViewModel marriage code. */
#include <jni.h>
#include <string.h>
#include "host.h"
#include "ios_t18.h"

#define H(h) eng_of(h)
#define FN(name) Java_com_fluorescente_tomomix_core_NativeEngine_##name

JNIEXPORT jint JNICALL FN(nMmLoad)(JNIEnv *env, jclass cls, jstring dir) {
    const char *d = (*env)->GetStringUTFChars(env, dir, NULL);
    /* Both copies (Eng.copy): any Meets/On may marry. The first is the one asked below. */
    ios_t18_use_copy(1);
    ios_t18_mm_load(d);
    ios_t18_use_copy(0);
    int n = ios_t18_mm_load(d);
    (*env)->ReleaseStringUTFChars(env, dir, d);
    return n;
}
JNIEXPORT jintArray JNICALL FN(nMmIds)(JNIEnv *env, jclass cls) {
    ios_t18_use_copy(0);
    int n = ios_t18_mm_count();
    jintArray a = (*env)->NewIntArray(env, n);
    for (int i = 0; i < n; i++) { jint v = ios_t18_mm_id(i); (*env)->SetIntArrayRegion(env, a, i, 1, &v); }
    return a;
}
JNIEXPORT jboolean JNICALL FN(nMmUsable)(JNIEnv *env, jclass cls, jint id, jchar part) { ios_t18_use_copy(0); return ios_t18_mm_usable(id, (char)part); }
JNIEXPORT jboolean JNICALL FN(nMmColorable)(JNIEnv *env, jclass cls, jint id, jchar part) { ios_t18_use_copy(0); return ios_t18_mm_colorable(id, (char)part); }
JNIEXPORT jint JNICALL FN(nMmPaletteCount)(JNIEnv *env, jclass cls) { ios_t18_use_copy(0); return ios_t18_mm_palette_count(); }
JNIEXPORT jint JNICALL FN(nMmSwatch)(JNIEnv *env, jclass cls, jint i) {
    ios_t18_use_copy(0);
    uint8_t c[3]; ios_t18_mm_palette_swatch(i, c);
    return (jint)(0xFF000000u | (uint32_t)c[0] << 16 | (uint32_t)c[1] << 8 | c[2]);
}
/* 64 x 64 pictures as ARGB ints (Bitmap.createBitmap), null if it can't be drawn */
static jintArray to_argb(JNIEnv *env, const uint8_t *rgba) {
    static jint px[64 * 64];
    for (int i = 0; i < 64 * 64; i++) px[i] = (jint)((uint32_t)rgba[i * 4 + 3] << 24 | (uint32_t)rgba[i * 4] << 16 | (uint32_t)rgba[i * 4 + 1] << 8 | rgba[i * 4 + 2]);
    jintArray a = (*env)->NewIntArray(env, 64 * 64);
    (*env)->SetIntArrayRegion(env, a, 0, 64 * 64, px);
    return a;
}
JNIEXPORT jintArray JNICALL FN(nMmPart)(JNIEnv *env, jclass cls, jint id, jchar part, jint pal) {
    uint8_t rgba[64 * 64 * 4];
    ios_t18_use_copy(0);
    return ios_t18_mm_render_part(id, (char)part, pal, rgba) ? to_argb(env, rgba) : NULL;
}
JNIEXPORT jintArray JNICALL FN(nMmPartner)(JNIEnv *env, jclass cls, jintArray ids, jintArray pals) {
    int i[4], p[4]; uint8_t rgba[64 * 64 * 4];
    (*env)->GetIntArrayRegion(env, ids, 0, 4, (jint *)i);
    (*env)->GetIntArrayRegion(env, pals, 0, 4, (jint *)p);
    ios_t18_use_copy(0);
    return ios_t18_mm_render(i, p, rgba) ? to_argb(env, rgba) : NULL;
}
/* queued for the engine thread; true when every part can be used */
JNIEXPORT jboolean JNICALL FN(nMmBegin)(JNIEnv *env, jobject self, jlong h, jintArray ids, jintArray pals, jint sex, jboolean english, jint dna, jint from, jint seed) {
    Eng *e = H(h);
    int i[4], p[4];
    (*env)->GetIntArrayRegion(env, ids, 0, 4, (jint *)i);
    (*env)->GetIntArrayRegion(env, pals, 0, 4, (jint *)p);
    for (int k = 0; k < 4; k++) if (!ios_t18_mm_usable(i[k], "BMAK"[k])) return JNI_FALSE;
    pthread_mutex_lock(&e->req_lock);
    memcpy(e->req_mm_ids, i, sizeof i); memcpy(e->req_mm_pal, p, sizeof p);
    e->req_mm_sex = sex; e->req_mm_english = english; e->req_mm_dna = dna; e->req_mm_seed = seed;
    e->req_mm = 1 + from;          /* 0 none, else from + 1 */
    pthread_mutex_unlock(&e->req_lock);
    return JNI_TRUE;
}
JNIEXPORT void JNICALL FN(nMmCancel)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    pthread_mutex_lock(&e->req_lock); e->req_mm = -1; pthread_mutex_unlock(&e->req_lock);
}
/* state, progress, error, the game's growth stage (4 = adult) */
JNIEXPORT jintArray JNICALL FN(nMmStatus)(JNIEnv *env, jobject self, jlong h) {
    jint v[4] = { ios_t18_mm_state(), ios_t18_mm_progress(), ios_t18_mm_error(), ios_t18_mm_tama_stage() };
    jintArray a = (*env)->NewIntArray(env, 4);
    (*env)->SetIntArrayRegion(env, a, 0, 4, v);
    return a;
}
