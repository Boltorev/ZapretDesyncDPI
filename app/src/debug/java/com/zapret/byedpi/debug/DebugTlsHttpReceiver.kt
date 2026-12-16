package com.zapret.byedpi.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zapret.byedpi.core.AppLog
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/**
 * Debug-only TLS+HTTP probe. VPN must be stopped for direct upstream tests.
 * Optional extras:
 *   --es socks5 host:port       SOCKS5 upstream, remote name resolution
 *   --es http_connect host:port HTTP CONNECT upstream
 *   --es ip 1.2.3.4             pin target IP (SNI remains `host`)
 */
class DebugTlsHttpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        thread(name = "tls-http-probe") {
            val tag = "TlsHttpProbe"
            var raw: Socket? = null
            try {
                val host = intent.getStringExtra("host") ?: "i.ytimg.com"
                val path = intent.getStringExtra("path") ?: "/vi/abc/0.jpg"
                val port = intent.getIntExtra("port", 443)
                val pinned = intent.getStringExtra("ip")?.trim()?.takeIf { it.isNotEmpty() }
                val socks = intent.getStringExtra("socks5")?.trim()?.takeIf { it.isNotEmpty() }
                val httpConnect = intent.getStringExtra("http_connect")?.trim()?.takeIf { it.isNotEmpty() }
                val targetIp = pinned ?: InetAddress.getAllByName(host).joinToString(",") { it.hostAddress ?: "?" }
                val proxy = socks ?: httpConnect
                AppLog.i(
                    tag,
                    "start host=$host target_ip=$targetIp upstream=${proxy ?: "direct"} " +
                        "mode=${if (socks != null) "socks5" else if (httpConnect != null) "http_connect" else "direct"}"
                )

                raw = Socket()
                raw.soTimeout = 15000
                if (proxy != null) {
                    val (proxyHost, proxyPort) = parseHostPort(proxy)
                    raw.connect(InetSocketAddress(proxyHost, proxyPort), 12000)
                    AppLog.i(tag, "connected upstream=${raw.remoteSocketAddress}")
                    if (socks != null) {
                        socks5Connect(raw, host, port, pinned)
                    } else {
                        httpConnect(raw, host, port)
                    }
                } else {
                    val connectIp = pinned ?: host
                    raw.connect(InetSocketAddress(connectIp, port), 12000)
                }
                AppLog.i(tag, "target_socket=${raw.remoteSocketAddress}")

                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val s = factory.createSocket(raw, host, port, true) as SSLSocket
                s.soTimeout = 15000
                s.sslParameters = s.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                }
                s.startHandshake()
                AppLog.i(
                    tag,
                    "TLS ok host=$host sni=verified protocol=${s.session.protocol} " +
                        "cipher=${s.session.cipherSuite}"
                )
                val req = "GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n" +
                    "User-Agent: Mozilla/5.0\r\n\r\n"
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
                AppLog.e(tag, "TLS/HTTP failed: ${t.message}", t)
            } finally {
                try { raw?.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun parseHostPort(value: String): Pair<String, Int> {
        val idx = value.lastIndexOf(':')
        require(idx > 0) { "upstream must be host:port" }
        return value.substring(0, idx) to value.substring(idx + 1).toInt()
    }

    private fun readN(input: InputStream, n: Int) {
        val b = ByteArray(n)
        DataInputStream(input).readFully(b)
    }

    private fun socks5Connect(raw: Socket, host: String, port: Int, pinned: String?) {
        val out = raw.getOutputStream()
        out.write(byteArrayOf(5, 1, 0))
        out.flush()
        val reply = ByteArray(2)
        DataInputStream(raw.getInputStream()).readFully(reply)
        require(reply[0].toInt() == 5 && reply[1].toInt() == 0) { "SOCKS5 auth failed: ${reply.joinToString()}" }
        val ipv4 = pinned?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
            ?.takeIf { it.address.size == 4 }
        val req = if (ipv4 != null) {
            byteArrayOf(5, 1, 0, 1) + ipv4.address +
                byteArrayOf((port shr 8).toByte(), port.toByte())
        } else {
            val name = host.toByteArray(Charsets.UTF_8)
            byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name +
                byteArrayOf((port shr 8).toByte(), port.toByte())
        }
        out.write(req)
        out.flush()
        val head = ByteArray(4)
        DataInputStream(raw.getInputStream()).readFully(head)
        require(head[0].toInt() == 5 && head[1].toInt() == 0) {
            "SOCKS5 connect failed: rep=${head[1]}"
        }
        val atyp = head[3].toInt() and 0xff
        val skip = when (atyp) {
            1 -> 4 + 2
            4 -> 16 + 2
            3 -> (raw.getInputStream().read().coerceAtLeast(0)) + 2
            else -> error("SOCKS5 bad atyp=$atyp")
        }
        readN(raw.getInputStream(), skip)
        AppLog.i("TlsHttpProbe", "socks5_connect_ok target=${pinned ?: host}:$port")
    }

    private fun httpConnect(raw: Socket, host: String, port: Int) {
        val req = "CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n\r\n"
        raw.getOutputStream().write(req.toByteArray())
        raw.getOutputStream().flush()
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n") && sb.length < 8192) {
            val c = raw.getInputStream().read()
            if (c < 0) break
            sb.append(c.toChar())
        }
        val first = sb.lineSequence().firstOrNull() ?: ""
        require(first.contains(" 200 ")) { "HTTP CONNECT failed: $first" }
        AppLog.i("TlsHttpProbe", "http_connect_ok target=$host:$port")
    }
}
