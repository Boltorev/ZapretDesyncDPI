package com.zapret.byedpi.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zapret.byedpi.core.AppLog
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

class DebugTcpProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        thread(name = "tcp-probe") {
            val tag = "TcpProbe"
            try {
                AppLog.i(tag, "probe start")
                val addr = java.net.InetAddress.getByName("1.1.1.1")
                AppLog.i(tag, "direct ip ${addr.hostAddress}")
                Socket().use { s ->
                    s.connect(InetSocketAddress(addr, 443), 8000)
                    AppLog.i(tag, "tcp connect ok local=${s.localSocketAddress} remote=${s.remoteSocketAddress}")
                    val hello = byteArrayOf(
                        0x16, 0x03, 0x01, 0x00, 0x2f,
                        0x01, 0x00, 0x00, 0x2b, 0x03, 0x03,
                        0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,
                        0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,
                        0x00, 0x00, 0x02, 0x00, 0x2f, 0x01, 0x00, 0x00, 0x00,
                        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
                    )
                    s.getOutputStream().write(hello)
                    s.getOutputStream().flush()
                    AppLog.i(tag, "ClientHello sent=${hello.size}")
                    s.soTimeout = 8000
                    val buf = ByteArray(1024)
                    val n = s.getInputStream().read(buf)
                    AppLog.i(tag, "recv n=$n")
                }
            } catch (t: Throwable) {
                AppLog.e(tag, "probe failed: ${t.message}", t)
            }
        }
    }
}
