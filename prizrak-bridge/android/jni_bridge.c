#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include "_cgo_export.h"

static JavaVM *g_vm;
static jobject g_vpn_service;
static jclass g_binder_class;
static jmethodID g_protect_bind_method;
static jmethodID g_verify_source_method;
static jint g_network_id = -1;
static jlong g_generation = 0;
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

static JNIEnv *ksz_get_env(int *attached) {
    JNIEnv *env = NULL;
    *attached = 0;
    if (g_vm == NULL) return NULL;
    jint state = (*g_vm)->GetEnv(g_vm, (void **) &env, JNI_VERSION_1_6);
    if (state == JNI_OK) return env;
    if (state != JNI_EDETACHED) return NULL;
    if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != JNI_OK) return NULL;
    *attached = 1;
    return env;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) reserved;
    g_vm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jstring JNICALL
Java_com_kotestrategyz_android_PrizrakCoreNative_start(
        JNIEnv *env, jobject self, jbyteArray config, jint tun_fd) {
    (void) self;
    if (config == NULL) return (*env)->NewStringUTF(env, "missing profile bytes");
    jsize length = (*env)->GetArrayLength(env, config);
    if (length <= 0 || length > (2 * 1024 * 1024)) {
        return (*env)->NewStringUTF(env, "profile is empty or exceeds 2 MiB");
    }
    char *bytes = (char *) malloc((size_t) length);
    if (bytes == NULL) return (*env)->NewStringUTF(env, "out of memory");
    (*env)->GetByteArrayRegion(env, config, 0, length, (jbyte *) bytes);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        free(bytes);
        return (*env)->NewStringUTF(env, "could not read profile bytes");
    }
    char *error = KSZPrizrakCoreStart(bytes, (int) length, (int) tun_fd);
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

JNIEXPORT jint JNICALL
Java_com_kotestrategyz_android_PrizrakCoreNative_registerUnderlay(
        JNIEnv *env, jobject self, jobject vpn_service, jint network_id, jlong generation) {
    (void) self;
    jclass local_class = (*env)->FindClass(env,
        "com/kotestrategyz/android/KszPhysicalNetworkSocketBinder");
    if (local_class == NULL) return -120;
    jmethodID protect_method = (*env)->GetStaticMethodID(env, local_class,
        "protectAndBindSocketFd", "(Landroid/net/VpnService;IIJ)I");
    jmethodID verify_method = (*env)->GetStaticMethodID(env, local_class,
        "verifySocketSourceFd", "(IIJ)I");
    if (protect_method == NULL || verify_method == NULL) {
        (*env)->DeleteLocalRef(env, local_class);
        return -121;
    }
    jobject service_ref = (*env)->NewGlobalRef(env, vpn_service);
    jclass class_ref = (jclass) (*env)->NewGlobalRef(env, local_class);
    (*env)->DeleteLocalRef(env, local_class);
    if (service_ref == NULL || class_ref == NULL) {
        if (service_ref != NULL) (*env)->DeleteGlobalRef(env, service_ref);
        if (class_ref != NULL) (*env)->DeleteGlobalRef(env, class_ref);
        return -122;
    }
    pthread_mutex_lock(&g_lock);
    if (generation <= g_generation) {
        pthread_mutex_unlock(&g_lock);
        (*env)->DeleteGlobalRef(env, service_ref);
        (*env)->DeleteGlobalRef(env, class_ref);
        return -123;
    }
    if (g_vpn_service != NULL) (*env)->DeleteGlobalRef(env, g_vpn_service);
    if (g_binder_class != NULL) (*env)->DeleteGlobalRef(env, g_binder_class);
    g_vpn_service = service_ref;
    g_binder_class = class_ref;
    g_protect_bind_method = protect_method;
    g_verify_source_method = verify_method;
    g_network_id = network_id;
    g_generation = generation;
    pthread_mutex_unlock(&g_lock);
    return 0;
}

JNIEXPORT void JNICALL
Java_com_kotestrategyz_android_PrizrakCoreNative_clearUnderlay(
        JNIEnv *env, jobject self, jlong generation) {
    (void) self;
    pthread_mutex_lock(&g_lock);
    if (generation > g_generation) {
        if (g_vpn_service != NULL) (*env)->DeleteGlobalRef(env, g_vpn_service);
        if (g_binder_class != NULL) (*env)->DeleteGlobalRef(env, g_binder_class);
        g_vpn_service = NULL;
        g_binder_class = NULL;
        g_protect_bind_method = NULL;
        g_verify_source_method = NULL;
        g_network_id = -1;
        g_generation = generation;
    }
    pthread_mutex_unlock(&g_lock);
}

JNIEXPORT jstring JNICALL
Java_com_kotestrategyz_android_PrizrakCoreNative_proxyGroups(
        JNIEnv *env, jobject self) {
    (void) self;
    char *json = KSZPrizrakCoreProxyGroups();
    if (json == NULL) return NULL;
    jstring result = (*env)->NewStringUTF(env, json);
    KSZPrizrakCoreFreeString(json);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_kotestrategyz_android_PrizrakCoreNative_selectProxy(
        JNIEnv *env, jobject self, jstring group, jstring node) {
    (void) self;
    if (group == NULL || node == NULL) return (*env)->NewStringUTF(env, "Missing proxy group or node");
    const char *group_utf = (*env)->GetStringUTFChars(env, group, NULL);
    if (group_utf == NULL) return (*env)->NewStringUTF(env, "Could not read proxy group");
    const char *node_utf = (*env)->GetStringUTFChars(env, node, NULL);
    if (node_utf == NULL) {
        (*env)->ReleaseStringUTFChars(env, group, group_utf);
        return (*env)->NewStringUTF(env, "Could not read proxy node");
    }
    char *error = KSZPrizrakCoreSelectProxy((char *) group_utf, (char *) node_utf);
    (*env)->ReleaseStringUTFChars(env, group, group_utf);
    (*env)->ReleaseStringUTFChars(env, node, node_utf);
    if (error == NULL) return NULL;
    jstring result = (*env)->NewStringUTF(env, error);
    KSZPrizrakCoreFreeString(error);
    return result;
}

int KSZAndroidProtectBindSocket(int fd) {
    int attached = 0;
    JNIEnv *env = ksz_get_env(&attached);
    if (env == NULL) return -100;
    pthread_mutex_lock(&g_lock);
    if (g_vpn_service == NULL || g_binder_class == NULL ||
        g_protect_bind_method == NULL || g_network_id < 0) {
        pthread_mutex_unlock(&g_lock);
        if (attached) (*g_vm)->DetachCurrentThread(g_vm);
        return -101;
    }
    jint result = (*env)->CallStaticIntMethod(env, g_binder_class,
        g_protect_bind_method, g_vpn_service, (jint) fd, g_network_id, g_generation);
    int exception = (*env)->ExceptionCheck(env);
    if (exception) (*env)->ExceptionClear(env);
    pthread_mutex_unlock(&g_lock);
    if (attached) (*g_vm)->DetachCurrentThread(g_vm);
    if (exception) return -102;
    return (int) result;
}

int KSZAndroidVerifySocketSource(int fd) {
    int attached = 0;
    JNIEnv *env = ksz_get_env(&attached);
    if (env == NULL) return -110;
    pthread_mutex_lock(&g_lock);
    if (g_binder_class == NULL || g_verify_source_method == NULL || g_network_id < 0) {
        pthread_mutex_unlock(&g_lock);
        if (attached) (*g_vm)->DetachCurrentThread(g_vm);
        return -111;
    }
    jint result = (*env)->CallStaticIntMethod(env, g_binder_class,
        g_verify_source_method, (jint) fd, g_network_id, g_generation);
    int exception = (*env)->ExceptionCheck(env);
    if (exception) (*env)->ExceptionClear(env);
    pthread_mutex_unlock(&g_lock);
    if (attached) (*g_vm)->DetachCurrentThread(g_vm);
    if (exception) return -112;
    return (int) result;
}
