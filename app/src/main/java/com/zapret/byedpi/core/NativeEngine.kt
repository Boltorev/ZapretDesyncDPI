package com.zapret.byedpi.core

import android.net.VpnService

/**
 * Stage-2 JNI surface. The arm64 cdylib is built from `dpi-engine/crates/dpi-jni`.
 * First-flight writing and VpnService.protect callback are wired by the
 * service in the next Stage-2 slice; these declarations are the boundary.
 */
object NativeEngine {
    init {
        System.loadLibrary("dpi_jni")
    }

    external fun nativeSetService(service: VpnService): Int
    external fun nativeStart(config: String): Int
    external fun nativeStartTun(fd: Int): Int
    external fun nativeStop(): Int
    external fun nativeUpdateConfig(config: String): Int
    external fun nativeSetMssClamp(mss: Int): Int
    external fun nativeProtectFd(fd: Int): Int
    external fun nativeIsRunning(): Int
    external fun nativeProtectCalls(): Int
    external fun nativeProtectLastOk(): Int
    external fun nativeSendTrace(): String
    external fun nativeLastRule(): String
    external fun nativeConfigHosts(): String
    external fun nativeConnectionTrace(): String
    external fun nativeHedgeStats(): String
    external fun nativeUdpProtect(): String
    external fun nativeUdpProbe(): String
    external fun nativeAutoTrace(): String
    external fun nativeWarpGenerateIdentity(): String
    external fun nativeWarpStats(): String
    external fun nativeWarpResetTransport()
}






