package com.zapret.byedpi.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zapret.byedpi.core.AppLog
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/** Debug-only direct TLS+HTTP probe; run with VPN stopped to test the raw path. */
class DebugTlsHttpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        thread(name = "tls-http-probe") {
            val tag = "TlsHttpProbe"
            try {
                val host = intent.getStringExtra("host") ?: "i.ytimg.com"
                val path = intent.getStringExtra("path") ?: "/vi/abc/0.jpg"
                val s = SSLSocketFactory.getDefault().createSocket() as SSLSocket
                s.soTimeout = 12000
                s.sslParameters = s.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                }
                s.connect(InetSocketAddress(host, 443), 10000)
                s.startHandshake()
                AppLog.i(tag, "TLS ok host=$host protocol=${s.session.protocol} cipher=${s.session.cipherSuite}")
                val req = "GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\nUser-Agent: Mozilla/5.0\r\n\r\n"
                s.outputStream.write(req.toByteArray())
                s.outputStream.flush()
                val buf = ByteArray(8192)
                val out = ByteArrayOutputStream()
                var total = 0
                while (true) {
                    val n = s.inputStream.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                    if (total > 2_000_000) break
                }
                val text = out.toString(Charsets.ISO_8859_1)
                val first = text.lineSequence().firstOrNull() ?: ""
                AppLog.i(tag, "HTTP response bytes=$total first=$first")
                s.close()
            } catch (t: Throwable) {
                AppLog.e(tag, "direct TLS/HTTP failed: ${t.message}", t)
            }
        }
    }
}
