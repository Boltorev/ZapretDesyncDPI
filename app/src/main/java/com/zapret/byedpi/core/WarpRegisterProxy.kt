package com.zapret.byedpi.core

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/**
 * Локальный HTTP CONNECT-прокси только для регистрации WARP.
 *
 * На части сетей TLS-рукопожатие к api.cloudflareclient.com режется DPI.
 * Прокси принимает CONNECT от HttpsURLConnection, соединяется с Cloudflare
 * и отправляет первый ClientHello одним из способов обхода (как в основном
 * движке): OOB, разбиение TLS-записи (tlsrec) или split.
 */
class WarpRegisterProxy private constructor(
    private val server: ServerSocket,
    private val mode: Mode
) : Closeable {
    enum class Mode(val label: String) {
        OOB3("oob3"),
        TLSREC3("tlsrec3"),
        DISOOB3("disoob3"),
        SPLIT1("split1")
    }

    val port: Int get() = server.localPort

    @Volatile
    private var running = true

    private val acceptThread = thread(name = "warp-reg-proxy", isDaemon = true) {
        acceptLoop()
    }

    private fun acceptLoop() {
        while (running) {
            val client = try {
                server.accept()
            } catch (_: Throwable) {
                break
            }
            thread(name = "warp-reg-relay", isDaemon = true) {
                handle(client)
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { downstream ->
            try {
                downstream.soTimeout = 30_000
                val downIn = BufferedInputStream(downstream.getInputStream(), 16 * 1024)
                val downOut = downstream.getOutputStream()
                val header = readHeader(downIn) ?: return
                val requestLine = header.lineSequence().firstOrNull() ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2 || !parts[0].equals("CONNECT", ignoreCase = true)) {
                    downOut.write("HTTP/1.1 405 Method Not Allowed\r\n\r\n".toByteArray())
                    downOut.flush()
                    return
                }
                val hostPort = parts[1]
                val host = hostPort.substringBeforeLast(':').trim('[', ']')
                val port = hostPort.substringAfterLast(':').toIntOrNull() ?: 443

                val upstream = Socket()
                try {
                    upstream.tcpNoDelay = true
                    val addresses = InetAddress.getAllByName(host)
                    val chosen = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
                    if (chosen == null) {
                        downOut.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                        downOut.flush()
                        return
                    }
                    upstream.connect(InetSocketAddress(chosen, port), 10_000)
                } catch (_: Throwable) {
                    try { upstream.close() } catch (_: Throwable) {}
                    downOut.write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                    downOut.flush()
                    return
                }
                upstream.use { up ->
                    downOut.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
                    downOut.flush()
                    downstream.soTimeout = 0
                    up.soTimeout = 0
                    val upOut = up.getOutputStream()
                    val upIn = BufferedInputStream(up.getInputStream(), 16 * 1024)
                    val toUp = thread(name = "warp-reg-up", isDaemon = true) {
                        pump(downIn, upOut, up, splitFirst = true)
                    }
                    val toDown = thread(name = "warp-reg-down", isDaemon = true) {
                        pump(upIn, downOut, null, splitFirst = false)
                    }
                    toUp.join()
                    try { up.shutdownOutput() } catch (_: Throwable) {}
                    toDown.join()
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun pump(input: InputStream, output: OutputStream, upstream: Socket?, splitFirst: Boolean) {
        try {
            val buf = ByteArray(16 * 1024)
            var first = splitFirst
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                if (first) {
                    first = false
                    sendFirstFlight(output, upstream, buf, n)
                } else {
                    output.write(buf, 0, n)
                }
                output.flush()
            }
        } catch (_: SocketTimeoutException) {
        } catch (_: Throwable) {
        }
    }

    private fun sendFirstFlight(output: OutputStream, upstream: Socket?, buf: ByteArray, n: Int) {
        when (mode) {
            Mode.SPLIT1 -> {
                if (n > 1) {
                    output.write(buf, 0, 1)
                    output.flush()
                    sleep(3)
                    output.write(buf, 1, n - 1)
                } else {
                    output.write(buf, 0, n)
                }
            }
            Mode.OOB3 -> {
                val pos = 3.coerceAtMost(n)
                output.write(buf, 0, pos)
                output.flush()
                sleep(1)
                upstream?.sendUrgentData(0xff)
                sleep(1)
                if (pos < n) output.write(buf, pos, n - pos)
            }
            Mode.DISOOB3 -> {
                val pos = 3.coerceAtMost(n)
                if (pos < n) {
                    output.write(buf, pos, n - pos)
                    output.flush()
                }
                sleep(1)
                upstream?.sendUrgentData(0xff)
                output.write(buf, 0, pos)
            }
            Mode.TLSREC3 -> {
                // Разбиваем первую TLS-запись на две: [5+3 байта] и [остальное].
                val bodyLen = if (n >= 5) ((buf[3].toInt() and 0xff) shl 8) or (buf[4].toInt() and 0xff) else -1
                if (n >= 5 && buf[0] == 0x16.toByte() && bodyLen in 4 until (n - 4)) {
                    val version = byteArrayOf(buf[1], buf[2])
                    val bodyStart = 5
                    val body = buf.copyOfRange(bodyStart, bodyStart + bodyLen)
                    val firstLen = 3
                    val first = ByteArray(5 + firstLen)
                    first[0] = 0x16
                    first[1] = version[0]
                    first[2] = version[1]
                    val len1 = firstLen
                    first[3] = (len1 shr 8).toByte()
                    first[4] = (len1 and 0xff).toByte()
                    System.arraycopy(body, 0, first, 5, firstLen)
                    val restLen = bodyLen - firstLen
                    val second = ByteArray(5 + restLen + (n - bodyStart - bodyLen))
                    second[0] = 0x16
                    second[1] = version[0]
                    second[2] = version[1]
                    second[3] = (restLen shr 8).toByte()
                    second[4] = (restLen and 0xff).toByte()
                    System.arraycopy(body, firstLen, second, 5, restLen)
                    val trailing = n - bodyStart - bodyLen
                    if (trailing > 0) {
                        System.arraycopy(buf, bodyStart + bodyLen, second, 5 + restLen, trailing)
                    }
                    output.write(first)
                    output.flush()
                    sleep(2)
                    output.write(second)
                } else {
                    output.write(buf, 0, n)
                }
            }
        }
    }

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    private fun readHeader(input: InputStream): String? {
        val out = StringBuilder()
        var state = 0
        while (out.length < 16 * 1024) {
            val b = input.read()
            if (b < 0) return null
            out.append(b.toChar())
            state = when {
                b == '\r'.code && (state == 0 || state == 2) -> state + 1
                b == '\n'.code && (state == 1 || state == 3) -> state + 1
                else -> 0
            }
            if (state == 4) return out.toString()
        }
        return null
    }

    override fun close() {
        running = false
        try { server.close() } catch (_: Throwable) {}
        try { acceptThread.join(500) } catch (_: Throwable) {}
    }

    companion object {
        fun start(mode: Mode): WarpRegisterProxy {
            val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
            return WarpRegisterProxy(server, mode)
        }

        fun proxyFor(proxy: WarpRegisterProxy): Proxy =
            Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxy.port))
    }
}
