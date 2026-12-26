package com.zapret.byedpi.core

import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/**
 * Проверка домена через локальный SOCKS5 нативного RustRoute.
 *
 * Хост передаётся в SOCKS5 как имя (atyp=3), поэтому движок сам резолвит
 * его, применяет per-host правило и делает первый flight с выбранной
 * стратегией. Это тот же путь, которым идёт реальный трафик из TUN.
 */
object NativeProbe {
    private const val TAG = "NativeProbe"

    fun probeHttps(
        host: String,
        port: Int = 443,
        timeoutMs: Int = 3_000,
        path: String = "/"
    ): ProbeResult {
        var raw: Socket? = null
        var ssl: SSLSocket? = null
        try {
            raw = Socket()
            raw.connect(
                InetSocketAddress(EngineConfig.SOCKS_HOST, EngineConfig.SOCKS_PORT),
                timeoutMs.coerceAtMost(2_500)
            )
            raw.soTimeout = timeoutMs
            val out = raw.getOutputStream()
            val input = raw.getInputStream()

            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val greeting = readFully(input, 2)
                ?: return fail(ProbeFailure.IO, "SOCKS: нет приветствия")
            if (greeting[0].toInt() != 5 || greeting[1].toInt() != 0) {
                return fail(
                    ProbeFailure.IO,
                    "SOCKS: выбран метод ${greeting[1].toInt() and 0xff}"
                )
            }

            val hostBytes = host.toByteArray(Charsets.US_ASCII)
            if (hostBytes.isEmpty() || hostBytes.size > 255) {
                return fail(ProbeFailure.STRATEGY_INVALID, "bad probe host")
            }
            val request = ByteArray(4 + hostBytes.size + 3)
            request[0] = 0x05
            request[1] = 0x01
            request[2] = 0x00
            request[3] = 0x03
            request[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, request, 5, hostBytes.size)
            request[5 + hostBytes.size] = ((port shr 8) and 0xff).toByte()
            request[6 + hostBytes.size] = (port and 0xff).toByte()
            out.write(request)
            out.flush()

            val head = readFully(input, 4)
                ?: return fail(ProbeFailure.IO, "SOCKS: нет ответа CONNECT")
            if (head[1].toInt() != 0) {
                return fail(
                    ProbeFailure.IO,
                    "SOCKS: CONNECT код ${head[1].toInt() and 0xff}"
                )
            }
            val atyp = head[3].toInt() and 0xff
            val addrLen = when (atyp) {
                1 -> 4
                4 -> 16
                3 -> {
                    val length = readFully(input, 1)
                        ?: return fail(ProbeFailure.IO, "SOCKS: нет длины адреса")
                    length[0].toInt() and 0xff
                }
                else -> return fail(ProbeFailure.IO, "SOCKS: неизвестный тип адреса $atyp")
            }
            if (addrLen > 0 && readFully(input, addrLen) == null) {
                return fail(ProbeFailure.IO, "SOCKS: нет адреса")
            }
            if (readFully(input, 2) == null) {
                return fail(ProbeFailure.IO, "SOCKS: нет порта")
            }

            val factory = SSLContext.getDefault().socketFactory
            ssl = factory.createSocket(raw, host, port, true) as SSLSocket
            ssl.soTimeout = timeoutMs
            ssl.sslParameters = ssl.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.startHandshake()

            val requestText = buildString {
                append("GET ").append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append("\r\n")
                append("User-Agent: ZapretDesyncDPI-probe\r\n")
                append("Accept: */*\r\n")
                append("Connection: close\r\n\r\n")
            }
            ssl.outputStream.write(requestText.toByteArray(Charsets.ISO_8859_1))
            ssl.outputStream.flush()
            val first = ssl.inputStream.read()
            if (first < 0) {
                return fail(ProbeFailure.NO_DATA, "TLS ok, пустой HTTP-ответ")
            }
            return ProbeResult.ok(parseStatusCode(ssl, first))
        } catch (t: Throwable) {
            return classify(t)
        } finally {
            try {
                ssl?.close()
            } catch (_: IOException) {
            }
            try {
                raw?.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun parseStatusCode(ssl: SSLSocket, firstByte: Int): Int? =
        try {
            val buf = ByteArray(96)
            buf[0] = firstByte.toByte()
            var len = 1
            while (len < buf.size) {
                val n = ssl.inputStream.read(buf, len, buf.size - len)
                if (n <= 0) break
                len += n
                if (String(buf, 0, len, Charsets.ISO_8859_1).contains("\r\n")) break
            }
            val line = String(buf, 0, len, Charsets.ISO_8859_1).lineSequence().firstOrNull()
            Regex("^HTTP/\\d\\.\\d\\s+(\\d{3})").find(line ?: "")?.groupValues?.get(1)?.toIntOrNull()
        } catch (_: Throwable) {
            null
        }

    private fun readFully(input: InputStream, count: Int): ByteArray? {
        val out = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = try {
                input.read(out, read, count - read)
            } catch (_: Throwable) {
                return null
            }
            if (n <= 0) return null
            read += n
        }
        return out
    }

    private fun fail(failure: ProbeFailure, detail: String): ProbeResult =
        ProbeResult.fail(failure, detail).also {
            AppLog.d(TAG, "probe fail: ${it.failure} ${it.detail}")
        }

    private fun classify(t: Throwable): ProbeResult {
        val message = t.message.orEmpty()
        val lower = message.lowercase()
        val failure = when {
            t is UnknownHostException -> ProbeFailure.DNS
            lower.contains("connection refused") || lower.contains("econnrefused") ->
                ProbeFailure.LOCAL_PROXY_REFUSED
            t is SocketTimeoutException -> ProbeFailure.TIMEOUT
            lower.contains("unreachable") || lower.contains("no route") ||
                lower.contains("network is down") -> ProbeFailure.ROUTE
            lower.contains("reset") || lower.contains("broken pipe") ||
                lower.contains("connection closed") -> ProbeFailure.RESET
            t is SSLException -> ProbeFailure.TLS
            t is ConnectException || t is SocketException -> ProbeFailure.IO
            else -> ProbeFailure.IO
        }
        val detail = "${t.javaClass.simpleName}: $message"
        AppLog.d(TAG, "probe exception: $failure $detail")
        return ProbeResult.fail(failure, detail)
    }
}
