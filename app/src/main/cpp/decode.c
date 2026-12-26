#include <jni.h>
#include <stdint.h>
#include <stdio.h>

#define DR_FLAC_NO_OGG
#define DR_FLAC_IMPLEMENTATION
#include "dr_flac.h"

static drflac *open_stream(JNIEnv *env, jstring input) {
    const char *path = (*env)->GetStringUTFChars(env, input, NULL);
    if (!path) return NULL;
    drflac *flac = drflac_open_file(path, NULL);
    (*env)->ReleaseStringUTFChars(env, input, path);
    if (!flac) return NULL;
    if (flac->channels < 1 || flac->channels > 2 || flac->bitsPerSample != 24 || !flac->totalPCMFrameCount) {
        drflac_close(flac);
        return NULL;
    }
    return flac;
}

JNIEXPORT jlong JNICALL
Java_dev_sona_recorder_AudioFiles_openFlac(JNIEnv *env, jobject self, jstring input,
                                           jint rate, jint channels, jlong frames) {
    (void)self;
    drflac *flac = open_stream(env, input);
    if (!flac) return 0;
    if (flac->sampleRate != (drflac_uint32)rate || flac->channels != channels ||
        flac->totalPCMFrameCount != (drflac_uint64)frames) {
        drflac_close(flac);
        return 0;
    }
    return (jlong)(uintptr_t)flac;
}

JNIEXPORT jboolean JNICALL
Java_dev_sona_recorder_AudioFiles_seekFlac(JNIEnv *env, jobject self, jlong handle, jlong frame) {
    (void)env;
    (void)self;
    drflac *flac = (drflac *)(uintptr_t)handle;
    return flac && frame >= 0 && (drflac_uint64)frame < flac->totalPCMFrameCount &&
           drflac_seek_to_pcm_frame(flac, (drflac_uint64)frame);
}

JNIEXPORT jboolean JNICALL
Java_dev_sona_recorder_AudioFiles_readFlac(JNIEnv *env, jobject self, jlong handle,
                                           jfloatArray out, jint samples) {
    (void)self;
    drflac *flac = (drflac *)(uintptr_t)handle;
    if (!flac || samples <= 0 || samples > (*env)->GetArrayLength(env, out) ||
        samples % flac->channels != 0) return JNI_FALSE;
    float block[4096 * 2];
    for (jint at = 0; at < samples;) {
        jint n = (samples - at) / flac->channels;
        if (n > 4096) n = 4096;
        if (drflac_read_pcm_frames_f32(flac, n, block) != (drflac_uint64)n) return JNI_FALSE;

        // dr_flac normally skips a corrupt frame. Reject a gap instead of moving a marker in time.
        drflac_uint64 last;
        drflac__get_pcm_frame_range_of_current_flac_frame(flac, NULL, &last);
        if (last + 1 - flac->currentFLACFrame.pcmFramesRemaining != flac->currentPCMFrame) return JNI_FALSE;
        (*env)->SetFloatArrayRegion(env, out, at, n * flac->channels, block);
        if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
        at += n * flac->channels;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_dev_sona_recorder_AudioFiles_closeFlac(JNIEnv *env, jobject self, jlong handle) {
    (void)env;
    (void)self;
    if (handle) drflac_close((drflac *)(uintptr_t)handle);
}

JNIEXPORT jboolean JNICALL
Java_dev_sona_recorder_AudioFiles_decodeFlac(JNIEnv *env, jobject self, jstring input, jstring output,
                                             jobject progress) {
    (void)self;
    jmethodID report = NULL;
    if (progress) {
        jclass consumer = (*env)->GetObjectClass(env, progress);
        if (!consumer) return JNI_FALSE;
        report = (*env)->GetMethodID(env, consumer, "accept", "(J)V");
        (*env)->DeleteLocalRef(env, consumer);
        if (!report) return JNI_FALSE;
    }
    drflac *flac = open_stream(env, input);
    if (!flac) return JNI_FALSE;

    FILE *raw = NULL;
    if (output) {
        const char *path = (*env)->GetStringUTFChars(env, output, NULL);
        if (path) {
            raw = fopen(path, "wb");
            (*env)->ReleaseStringUTFChars(env, output, path);
        }
        if (!raw) {
            drflac_close(flac);
            return JNI_FALSE;
        }
    }

    // Keep the same interleaved little-endian floats as AudioRecord on all Android ABIs.
    float block[4096 * 2];
    drflac_uint64 total = 0;
    const size_t frameSize = flac->channels * sizeof(float);
    for (;;) {
        size_t n = (size_t)drflac_read_pcm_frames_f32(flac, 4096, block);
        if (n == 0) break;
        total += n;
        if (total > flac->totalPCMFrameCount) break;
        if (progress && (total % 65536 == 0 || total == flac->totalPCMFrameCount)) {
            (*env)->CallVoidMethod(env, progress, report, (jlong)total);
            // Return to the caller with its cancellation exception after closing native resources.
            if ((*env)->ExceptionCheck(env)) break;
        }
        if (raw && fwrite(block, frameSize, n, raw) != n) {
            total = 0;
            break;
        }
    }
    int ok = (!raw || fclose(raw) == 0) && total == flac->totalPCMFrameCount;
    drflac_close(flac);
    return ok ? JNI_TRUE : JNI_FALSE;
}
