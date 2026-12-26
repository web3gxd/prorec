#include <jni.h>
#include <stdio.h>

#define DR_FLAC_NO_OGG
#define DR_FLAC_IMPLEMENTATION
#include "dr_flac.h"

JNIEXPORT jboolean JNICALL
Java_dev_sona_recorder_AudioFiles_decodeFlac(JNIEnv *env, jobject self, jstring input, jstring output) {
    (void)self;
    const char *path = (*env)->GetStringUTFChars(env, input, NULL);
    if (!path) return JNI_FALSE;
    drflac *flac = drflac_open_file(path, NULL);
    (*env)->ReleaseStringUTFChars(env, input, path);
    if (!flac) return JNI_FALSE;
    if (flac->channels < 1 || flac->channels > 2 || !flac->totalPCMFrameCount) {
        drflac_close(flac);
        return JNI_FALSE;
    }

    path = (*env)->GetStringUTFChars(env, output, NULL);
    FILE *raw = path ? fopen(path, "wb") : NULL;
    if (path) (*env)->ReleaseStringUTFChars(env, output, path);
    if (!raw) {
        drflac_close(flac);
        return JNI_FALSE;
    }

    // Keep the same interleaved little-endian floats as AudioRecord on all Android ABIs.
    float block[4096 * 2];
    drflac_uint64 total = 0;
    const size_t frameSize = flac->channels * sizeof(float);
    for (;;) {
        size_t n = (size_t)drflac_read_pcm_frames_f32(flac, 4096, block);
        if (n == 0) break;
        if (fwrite(block, frameSize, n, raw) != n) break;
        total += n;
    }
    int ok = fclose(raw) == 0 && total == flac->totalPCMFrameCount;
    drflac_close(flac);
    return ok ? JNI_TRUE : JNI_FALSE;
}
