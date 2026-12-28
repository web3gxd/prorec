#include <jni.h>
#include <android/asset_manager_jni.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"

typedef struct { tinyasr_models *model; tinyasr_file *file; tinyasr_session *session; } Decoder;
#define JNI(name) Java_dev_sona_recorder_Tiny_##name

JNIEXPORT jlong JNICALL JNI(open)(JNIEnv *e, jobject obj, jobject assets, jstring lang, jboolean live) {
    AAssetManager *am = AAssetManager_fromJava(e, assets);
    AAsset *asr = AAssetManager_open(am, "speech.tzf", AASSET_MODE_BUFFER);
    AAsset *vad = AAssetManager_open(am, "silero.onnx", AASSET_MODE_BUFFER);
    Decoder *d = calloc(1, sizeof(*d));
    if (d && asr && vad) {
        const void *a = AAsset_getBuffer(asr), *v = AAsset_getBuffer(vad);
        if (a && v) d->model = tinyasr_load(a, AAsset_getLength(asr), v, AAsset_getLength(vad), NULL, 0);
    }
    if (asr) AAsset_close(asr);
    if (vad) AAsset_close(vad);
    if (!d) return 0;
    if (d->model) {
        tinyasr_set_threads(d->model, 3);
        const char *code = (*e)->GetStringUTFChars(e, lang, NULL);
        if (code) {
            if (live) d->session = tinyasr_session_new(d->model, code, NULL, 4, 0, NULL, 0);
            else d->file = tinyasr_file_new(d->model, code, 4, NULL, 0);
            (*e)->ReleaseStringUTFChars(e, lang, code);
        }
    }
    if (d->file || d->session) return (jlong)d;
    if (d->model) tinyasr_free(d->model);
    free(d);
    return 0;
}

JNIEXPORT void JNICALL JNI(push)(JNIEnv *e, jobject obj, jlong handle, jfloatArray data, jint n) {
    Decoder *d = (Decoder*)handle;
    if (!data) { tinyasr_file_finish(d->file); return; }
    if (n <= 0 || n > (*e)->GetArrayLength(e, data)) return;
    jfloat *p = (*e)->GetFloatArrayElements(e, data, NULL);
    if (!p) return;
    tinyasr_file_push(d->file, p, n);
    (*e)->ReleaseFloatArrayElements(e, data, p, JNI_ABORT);
}

static jbyteArray utf8(JNIEnv *e, const char *p) {
    if (!p) return NULL;
    jsize n = (jsize)strlen(p);
    jbyteArray b = (*e)->NewByteArray(e, n);
    if (b) (*e)->SetByteArrayRegion(e, b, 0, n, (const jbyte*)p);
    return b;
}

JNIEXPORT jbyteArray JNICALL JNI(next)(JNIEnv *e, jobject obj, jlong handle) {
    return utf8(e, tinyasr_file_next(((Decoder*)handle)->file));
}
JNIEXPORT jbyteArray JNICALL JNI(events)(JNIEnv *e, jobject obj, jlong handle, jfloatArray data, jint n) {
    tinyasr_session *s = ((Decoder*)handle)->session;
    if (!data) return utf8(e, tinyasr_session_finish(s));
    if (n <= 0 || n > (*e)->GetArrayLength(e, data)) return NULL;
    jfloat *p = (*e)->GetFloatArrayElements(e, data, NULL);
    if (!p) return NULL;
    const char *events = tinyasr_session_push(s, p, n);
    (*e)->ReleaseFloatArrayElements(e, data, p, JNI_ABORT);
    return utf8(e, events);
}
JNIEXPORT void JNICALL JNI(close)(JNIEnv *e, jobject obj, jlong handle) {
    Decoder *d = (Decoder*)handle;
    if (d->session) tinyasr_session_free(d->session);
    if (d->file) tinyasr_file_free(d->file);
    tinyasr_free(d->model);
    free(d);
}
