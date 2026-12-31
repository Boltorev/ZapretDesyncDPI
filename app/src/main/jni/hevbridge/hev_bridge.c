/*
 * hev_bridge.c — JNI-мост между Kotlin и hev-socks5-tunnel.
 *
 * Зачем свой мост, а не встроенный hev-jni.c:
 *  - hev-jni.c рассчитан на класс hev.htproxy.TProxyService и сам создаёт
 *    поток; нам удобнее держать поток в Kotlin и контролировать запуск/стоп;
 *  - мы хотим сами логировать старт и ошибки через logcat;
 *  - hev 2.20 при внешнем tun_fd НЕ закрывает его (см. hev_socks5_tunnel_fini),
 *    поэтому fd остаётся во владении ParcelFileDescriptor в Kotlin.
 *
 * Методы совпадают с Kotlin-объектом:
 *   com.zapret.byedpi.nativebridge.HevBridge
 */

#include <jni.h>
#include <android/log.h>

#include "hev-main.h"
#include "hev-app-route.h"

#define TAG "ZapretHev"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static JavaVM *g_jvm;
static jobject g_bridge_ref;
static jmethodID g_is_warp_method;

/*
 * Called by hev for every new TCP/UDP session. It asks Kotlin to map the
 * original TUN 5-tuple to the Android app UID and check the WARP apps list.
 * Returns 1 only for selected apps; any failure treats the flow as normal so
 * other apps keep working through the regular bypass.
 */
static int
hev_bridge_is_warp_connection(int protocol, unsigned int local_ip,
                              unsigned short local_port, unsigned int remote_ip,
                              unsigned short remote_port) {
    JNIEnv *env = NULL;
    jboolean result = JNI_FALSE;

    if (!g_jvm || !g_bridge_ref || !g_is_warp_method)
        return 0;

    if ((*g_jvm)->GetEnv(g_jvm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) {
        JavaVMAttachArgs args;
        args.version = JNI_VERSION_1_6;
        args.name = "hev-route";
        args.group = NULL;
        if ((*g_jvm)->AttachCurrentThread(g_jvm, &env, &args) != JNI_OK)
            return 0;
    }

    result = (*env)->CallBooleanMethod(env, g_bridge_ref, g_is_warp_method,
                                       (jint) protocol, (jint) local_ip,
                                       (jint) local_port, (jint) remote_ip,
                                       (jint) remote_port);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return 0;
    }
    return result == JNI_TRUE ? 1 : 0;
}

/*
 * Запускает tun2socks. Блокируется до hev_socks5_tunnel_quit() или ошибки.
 * Kotlin вызывает этот метод в отдельном потоке.
 *
 * fd — файловый дескриптор TUN из VpnService.Builder.establish().
 * Возвращает 0 при успехе, отрицательное число при ошибке.
 */
JNIEXPORT jint JNICALL
Java_com_zapret_byedpi_nativebridge_HevBridge_run(
        JNIEnv *env, jobject thiz, jstring config, jint fd) {
    (void) thiz;

    if (config == NULL || fd < 0) {
        LOGE("hev: invalid arguments (config=%p, fd=%d)", config, fd);
        return -1;
    }

    /*
     * hev 2.20 при внешнем tun_fd не закрывает его: fd остаётся
     * во владении ParcelFileDescriptor в Kotlin. Поэтому передаём
     * исходный fd без dup.
     */
    const char *cfg = (*env)->GetStringUTFChars(env, config, NULL);
    if (cfg == NULL) {
        LOGE("hev: GetStringUTFChars failed");
        return -3;
    }

    jsize cfg_len = (*env)->GetStringUTFLength(env, config);
    LOGI("hev: starting tun2socks (fd=%d, config=%d bytes)",
         fd, (int) cfg_len);

    jclass cls = (*env)->GetObjectClass(env, thiz);
    g_is_warp_method = cls ? (*env)->GetMethodID(
            env, cls, "isWarpConnection", "(IIIII)Z") : NULL;
    if (cls)
        (*env)->DeleteLocalRef(env, cls);
    (*env)->GetJavaVM(env, &g_jvm);
    if (g_bridge_ref)
        (*env)->DeleteGlobalRef(env, g_bridge_ref);
    g_bridge_ref = (*env)->NewGlobalRef(env, thiz);
    if (g_is_warp_method && g_bridge_ref)
        hev_app_route_set_classifier(hev_bridge_is_warp_connection);
    else
        LOGI("hev: app route callback unavailable");

    int result = hev_socks5_tunnel_main_from_str(
            (const unsigned char *) cfg, (unsigned int) cfg_len, fd);

    hev_app_route_set_classifier(NULL);
    if (g_bridge_ref) {
        (*env)->DeleteGlobalRef(env, g_bridge_ref);
        g_bridge_ref = NULL;
    }
    g_is_warp_method = NULL;
    g_jvm = NULL;

    (*env)->ReleaseStringUTFChars(env, config, cfg);

    if (result < 0) {
        LOGE("hev: tunnel exited with code %d", result);
    } else {
        LOGI("hev: tunnel stopped normally");
    }
    return result;
}

/* Просит hev завершить цикл. Можно вызывать из любого потока. */
JNIEXPORT void JNICALL
Java_com_zapret_byedpi_nativebridge_HevBridge_stop(
        JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    LOGI("hev: stop requested");
    hev_socks5_tunnel_quit();
}

/*
 * Статистика TUN: [tx_packets, tx_bytes, rx_packets, rx_bytes].
 * Нужна для строки «Трафик» в UI.
 */
JNIEXPORT jlongArray JNICALL
Java_com_zapret_byedpi_nativebridge_HevBridge_stats(
        JNIEnv *env, jobject thiz) {
    (void) thiz;

    size_t tx_packets = 0, tx_bytes = 0, rx_packets = 0, rx_bytes = 0;
    hev_socks5_tunnel_stats(&tx_packets, &tx_bytes, &rx_packets, &rx_bytes);

    jlong values[4];
    values[0] = (jlong) tx_packets;
    values[1] = (jlong) tx_bytes;
    values[2] = (jlong) rx_packets;
    values[3] = (jlong) rx_bytes;

    jlongArray result = (*env)->NewLongArray(env, 4);
    if (result != NULL) {
        (*env)->SetLongArrayRegion(env, result, 0, 4, values);
    }
    return result;
}
