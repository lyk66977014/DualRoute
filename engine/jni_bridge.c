#ifdef __ANDROID__
#include "jni_bridge.h"
#include <android/log.h>
#include <android/multinetwork.h>
#include <errno.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define LOG_TAG "DualRouteNative"

// Exported Go functions (defined in engine_exports.go)
extern int goStartEngine(int tunFd, int mtu);
extern void goStopEngine(void);
extern void goUpdateNetworks(
    uint64_t wifiHandle, int wifiV4, int wifiV6, const char *wifiDnsJson,
    uint64_t cellHandle, int cellV4, int cellV6, const char *cellDnsJson,
    uint64_t otherHandle, int otherV4, int otherV6
);
extern void goUpdatePolicies(const char *policiesJson);
extern void goResetConnectionsForNetwork(uint64_t oldHandle);
extern void goResetConnectionsForUid(int uid);
extern void goResetFallbackForRecoveredKind(const char *kind);
extern void goProbeCatalog(const char *payload);
extern char *goGetStatsJson(void);
extern char *goDiagnostic(int);

static JavaVM *g_jvm = NULL;
static pthread_mutex_t g_cb_lock = PTHREAD_MUTEX_INITIALIZER;
static jobject g_callback_obj = NULL;
static jmethodID g_protect_mid = NULL;
static jmethodID g_resolve_uid_mid = NULL;

void dr_log_info(const char *msg) {
    __android_log_write(ANDROID_LOG_INFO, LOG_TAG, msg);
}

void dr_log_warn(const char *msg) {
    __android_log_write(ANDROID_LOG_WARN, LOG_TAG, msg);
}

int dr_bind_sock_to_network(uint64_t net_handle, int fd) {
    if (net_handle == 0) {
        return EINVAL;
    }
    if (android_setsocknetwork((net_handle_t)net_handle, fd) != 0) {
        return errno;
    }
    return 0;
}

static JNIEnv *attach_env(int *did_attach) {
    *did_attach = 0;
    if (g_jvm == NULL) return NULL;
    JNIEnv *env = NULL;
    jint res = (*g_jvm)->GetEnv(g_jvm, (void **)&env, JNI_VERSION_1_6);
    if (res == JNI_OK) {
        return env;
    }
    if (res == JNI_EDETACHED) {
        if ((*g_jvm)->AttachCurrentThread(g_jvm, &env, NULL) == JNI_OK) {
            *did_attach = 1;
            return env;
        }
    }
    return NULL;
}

static void detach_env(int did_attach) {
    if (did_attach && g_jvm != NULL) {
        (*g_jvm)->DetachCurrentThread(g_jvm);
    }
}

int dr_protect_fd(int fd) {
    int did_attach = 0;
    JNIEnv *env = attach_env(&did_attach);
    if (env == NULL) return 0;
    pthread_mutex_lock(&g_cb_lock);
    jobject cb = g_callback_obj ? (*env)->NewLocalRef(env, g_callback_obj) : NULL;
    jmethodID mid = g_protect_mid;
    pthread_mutex_unlock(&g_cb_lock);
    if (cb == NULL || mid == NULL) {
        if (cb) (*env)->DeleteLocalRef(env, cb);
        detach_env(did_attach);
        return 0;
    }

    jboolean ok = (*env)->CallBooleanMethod(env, cb, mid, (jint)fd);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        ok = JNI_FALSE;
    }
    (*env)->DeleteLocalRef(env, cb);
    detach_env(did_attach);
    return ok == JNI_TRUE ? 1 : 0;
}

int dr_resolve_owner_uid(int proto, const char *src_ip, int src_port, const char *dst_ip, int dst_port) {
    int did_attach = 0;
    JNIEnv *env = attach_env(&did_attach);
    if (env == NULL) return -1;
    pthread_mutex_lock(&g_cb_lock);
    jobject cb = g_callback_obj ? (*env)->NewLocalRef(env, g_callback_obj) : NULL;
    jmethodID mid = g_resolve_uid_mid;
    pthread_mutex_unlock(&g_cb_lock);
    if (cb == NULL || mid == NULL) {
        if (cb) (*env)->DeleteLocalRef(env, cb);
        detach_env(did_attach);
        return -1;
    }

    jstring j_src = (*env)->NewStringUTF(env, src_ip ? src_ip : "");
    jstring j_dst = (*env)->NewStringUTF(env, dst_ip ? dst_ip : "");
    jint uid = (*env)->CallIntMethod(env, cb, mid, (jint)proto, j_src, (jint)src_port, j_dst, (jint)dst_port);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        uid = -1;
    }
    if (j_src != NULL) (*env)->DeleteLocalRef(env, j_src);
    if (j_dst != NULL) (*env)->DeleteLocalRef(env, j_dst);
    (*env)->DeleteLocalRef(env, cb);
    detach_env(did_attach);
    return (int)uid;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    g_jvm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeAttachCallback(JNIEnv *env, jobject thiz, jobject callback) {
    (void)thiz;
    pthread_mutex_lock(&g_cb_lock);
    if (g_callback_obj != NULL) {
        (*env)->DeleteGlobalRef(env, g_callback_obj);
        g_callback_obj = NULL;
    }
    if (callback != NULL) {
        g_callback_obj = (*env)->NewGlobalRef(env, callback);
        jclass cls = (*env)->GetObjectClass(env, callback);
        g_protect_mid = (*env)->GetMethodID(env, cls, "protectFd", "(I)Z");
        g_resolve_uid_mid = (*env)->GetMethodID(env, cls, "resolveOwnerUid", "(ILjava/lang/String;ILjava/lang/String;I)I");
        (*env)->DeleteLocalRef(env, cls);
    }
    pthread_mutex_unlock(&g_cb_lock);
}

JNIEXPORT jint JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeStart(
    JNIEnv *env, jobject thiz, jint tunFd, jint mtu, jobject callback
) {
    (void)thiz;
    Java_com_dualroute_app_core_NativeEngine_nativeAttachCallback(env, thiz, callback);
    return (jint)goStartEngine((int)tunFd, (int)mtu);
}

JNIEXPORT void JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeStop(JNIEnv *env, jobject thiz) {
    (void)thiz;
    goStopEngine();
    pthread_mutex_lock(&g_cb_lock);
    if (g_callback_obj != NULL) {
        (*env)->DeleteGlobalRef(env, g_callback_obj);
        g_callback_obj = NULL;
    }
    g_protect_mid = NULL;
    g_resolve_uid_mid = NULL;
    pthread_mutex_unlock(&g_cb_lock);
}

JNIEXPORT void JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeUpdateNetworks(
    JNIEnv *env, jobject thiz,
    jlong wifiHandle, jboolean wifiV4, jboolean wifiV6, jstring wifiDnsJson,
    jlong cellHandle, jboolean cellV4, jboolean cellV6, jstring cellDnsJson,
    jlong otherHandle, jboolean otherV4, jboolean otherV6
) {
    (void)thiz;
    const char *w_dns = wifiDnsJson ? (*env)->GetStringUTFChars(env, wifiDnsJson, NULL) : "[]";
    const char *c_dns = cellDnsJson ? (*env)->GetStringUTFChars(env, cellDnsJson, NULL) : "[]";

    goUpdateNetworks(
        (uint64_t)wifiHandle, wifiV4 == JNI_TRUE ? 1 : 0, wifiV6 == JNI_TRUE ? 1 : 0, w_dns,
        (uint64_t)cellHandle, cellV4 == JNI_TRUE ? 1 : 0, cellV6 == JNI_TRUE ? 1 : 0, c_dns,
        (uint64_t)otherHandle, otherV4 == JNI_TRUE ? 1 : 0, otherV6 == JNI_TRUE ? 1 : 0
    );

    if (wifiDnsJson) (*env)->ReleaseStringUTFChars(env, wifiDnsJson, w_dns);
    if (cellDnsJson) (*env)->ReleaseStringUTFChars(env, cellDnsJson, c_dns);
}

JNIEXPORT void JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeUpdatePolicies(
    JNIEnv *env, jobject thiz, jstring policiesJson
) {
    (void)thiz;
    const char *json = policiesJson ? (*env)->GetStringUTFChars(env, policiesJson, NULL) : "{}";
    goUpdatePolicies(json);
    if (policiesJson) (*env)->ReleaseStringUTFChars(env, policiesJson, json);
}

JNIEXPORT void JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeResetConnectionsForNetwork(
    JNIEnv *env, jobject thiz, jlong oldHandle
) {
    (void)env;
    (void)thiz;
    goResetConnectionsForNetwork((uint64_t)oldHandle);
}

JNIEXPORT void JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeResetConnectionsForUid(
    JNIEnv *env, jobject thiz, jint uid
) {
    (void)env;
    (void)thiz;
    goResetConnectionsForUid((int)uid);
}

JNIEXPORT void JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeResetFallbackForKind(
    JNIEnv *env, jobject thiz, jstring kind
) {
    (void)thiz;
    const char *k = kind ? (*env)->GetStringUTFChars(env, kind, NULL) : "";
    goResetFallbackForRecoveredKind(k);
    if (kind) (*env)->ReleaseStringUTFChars(env, kind, k);
}

JNIEXPORT void JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeProbeCatalog(
    JNIEnv *env, jobject thiz, jstring payload
) {
    (void)thiz;
    if (!payload) return;
    const char *json = (*env)->GetStringUTFChars(env, payload, NULL);
    if (!json) return;
    goProbeCatalog(json);
    (*env)->ReleaseStringUTFChars(env, payload, json);
}

JNIEXPORT jstring JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeGetStatsJson(JNIEnv *env, jobject thiz) {
    (void)thiz;
    char *s = goGetStatsJson();
    jstring out = (*env)->NewStringUTF(env, s ? s : "{}");
    if (s != NULL) {
        free(s);
    }
    return out;
}
JNIEXPORT jstring JNICALL
Java_com_dualroute_app_core_NativeEngine_nativeDiagnostic(JNIEnv *env, jobject thiz, jint cmd) {
    (void)thiz;
    char *s = goDiagnostic(cmd);
    jstring out = (*env)->NewStringUTF(env, s ? s : "{}");
    if (s != NULL) {
        free(s);
    }
    return out;
}
#endif
