#include <jni.h>
#include <stdint.h>
#include <opus.h>

#define FN(name) Java_dev_sona_recorder_Lecture_##name
#define FRAMES 1920
#define BYTES 240

JNIEXPORT jlong JNICALL FN(create)(JNIEnv *env, jobject self, jboolean encode) {
    int error;
    if (!encode) return (intptr_t)opus_decoder_create(48000, 1, &error);
    OpusEncoder *enc = opus_encoder_create(48000, 1, OPUS_APPLICATION_AUDIO, &error);
    if (!enc) return 0;
    int delay = 0;
    if (opus_encoder_ctl(enc, OPUS_SET_BITRATE(48000)) ||
        opus_encoder_ctl(enc, OPUS_SET_VBR(0)) ||
        opus_encoder_ctl(enc, OPUS_SET_COMPLEXITY(6)) ||
        opus_encoder_ctl(enc, OPUS_GET_LOOKAHEAD(&delay)) || delay != 312) {
        opus_encoder_destroy(enc);
        return 0;
    }
    return (intptr_t)enc;
}

JNIEXPORT void JNICALL FN(destroy)(JNIEnv *env, jobject self, jlong id, jboolean encode) {
    if (encode) opus_encoder_destroy((OpusEncoder *)(intptr_t)id);
    else opus_decoder_destroy((OpusDecoder *)(intptr_t)id);
}

JNIEXPORT jboolean JNICALL FN(packet)(JNIEnv *env, jobject self, jlong id, jboolean encode,
                                      jfloatArray pcm, jbyteArray page) {
    if (!id || (*env)->GetArrayLength(env, pcm) != FRAMES ||
        (*env)->GetArrayLength(env, page) != BYTES+28) return JNI_FALSE;
    float samples[FRAMES];
    unsigned char data[BYTES];
    if (encode) {
        (*env)->GetFloatArrayRegion(env, pcm, 0, FRAMES, samples);
        if (opus_encode_float((OpusEncoder *)(intptr_t)id, samples, FRAMES, data, BYTES) != BYTES)
            return JNI_FALSE;
        (*env)->SetByteArrayRegion(env, page, 28, BYTES, (jbyte *)data);
    } else {
        (*env)->GetByteArrayRegion(env, page, 28, BYTES, (jbyte *)data);
        if (opus_decode_float((OpusDecoder *)(intptr_t)id, data, BYTES, samples, FRAMES, 0) != FRAMES)
            return JNI_FALSE;
        (*env)->SetFloatArrayRegion(env, pcm, 0, FRAMES, samples);
    }
    return JNI_TRUE;
}
