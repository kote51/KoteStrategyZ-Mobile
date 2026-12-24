#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include "_cgo_export.h"

JNIEXPORT jstring JNICALL
Java_com_kotestrategyz_android_PrizrakCoreNative_start(
        JNIEnv *env, jobject self, jbyteArray config) {
    (void) self;
    if (config == NULL) {
        return (*env)->NewStringUTF(env, "configuration is null");
    }
    jsize length = (*env)->GetArrayLength(env, config);
    if (length <= 0 || length > (1 << 20)) {
        return (*env)->NewStringUTF(env, "configuration size is invalid");
    }
    char *bytes = (char *) malloc((size_t) length);
    if (bytes == NULL) {
        return (*env)->NewStringUTF(env, "out of memory");
    }
    (*env)->GetByteArrayRegion(env, config, 0, length, (jbyte *) bytes);
    if ((*env)->ExceptionCheck(env)) {
        free(bytes);
        return NULL;
    }
    char *error = KSZPrizrakCoreStart(bytes, (int) length);
    free(bytes);
    if (error == NULL) return NULL;
    jstring result = (*env)->NewStringUTF(env, error);
    KSZPrizrakCoreFreeString(error);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_kotestrategyz_android_PrizrakCoreNative_stop(
        JNIEnv *env, jobject self) {
    (void) self;
    char *error = KSZPrizrakCoreStop();
    if (error == NULL) return NULL;
    jstring result = (*env)->NewStringUTF(env, error);
    KSZPrizrakCoreFreeString(error);
    return result;
}
