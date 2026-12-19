package com.babycam

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** A tiny HTTP/1.1 server: one request per connection, supports long-running streams. */
class HttpServer(private val port: Int, private val handler: (HttpRequest, HttpResponse) -> Unit) {
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    @Volatile private var running = false

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        server = ss
        running = true
        thread(name = "http-accept") {
            while (running) {
                val s = try { ss.accept() } catch (e: IOException) { break }
                pool.execute { handle(s) }
            }
        }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: IOException) {}
        pool.shutdownNow()
    }

    private fun handle(s: Socket) {
        s.use { sock ->
            try {
                sock.tcpNoDelay = true
                sock.soTimeout = 30000
                val input = BufferedInputStream(sock.getInputStream())
                val out = BufferedOutputStream(sock.getOutputStream(), 64 * 1024)
                val reqLine = readLine(input) ?: return
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val headers = HashMap<String, String>()
                while (true) {
                    val l = readLine(input) ?: return
                    if (l.isEmpty()) break
                    val i = l.indexOf(':')
                    if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                }
                val target = parts[1]
                val qi = target.indexOf('?')
                val path = if (qi >= 0) target.substring(0, qi) else target
                val query = HashMap<String, String>()
                if (qi >= 0) {
                    for (kv in target.substring(qi + 1).split('&')) {
                        if (kv.isEmpty()) continue
                        val e = kv.indexOf('=')
                        val k = if (e >= 0) kv.substring(0, e) else kv
                        val v = if (e >= 0) kv.substring(e + 1) else ""
                        query[dec(k)] = dec(v)
                    }
                }
                val req = HttpRequest(parts[0].uppercase(), dec(path), query, headers, input,
                    sock.inetAddress?.hostAddress ?: "")
                val res = HttpResponse(out)
                handler(req, res)
                out.flush()
            } catch (_: Exception) {
                // client went away or sent garbage
            }
        }
    }

    private fun dec(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }
}

internal fun readLine(input: InputStream): String? {
    val sb = ByteArrayOutputStream()
    while (true) {
        val b = input.read()
        if (b < 0) return if (sb.size() == 0) null else sb.toString("ISO-8859-1")
        if (b == '\n'.code) break
        if (b != '\r'.code) sb.write(b)
        if (sb.size() > 16384) throw IOException("line too long")
    }
    return sb.toString("ISO-8859-1")
}

class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    private val input: InputStream,
    val remoteIp: String,
) {
    /** Streams the request body (Content-Length or chunked) to [sink]. */
    fun readBody(maxBytes: Long, sink: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(16 * 1024)
        var total = 0L
        fun pump(len: Long) {
            var rem = len
            while (rem > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (n < 0) throw EOFException()
                total += n
                if (total > maxBytes) throw IOException("body too large")
                sink(buf, n)
                rem -= n
            }
        }
        if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
            while (true) {
                val line = readLine(input) ?: return
                val size = line.substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("bad chunk")
                if (size == 0L) {
                    while (true) { val l = readLine(input) ?: break; if (l.isEmpty()) break }
                    return
                }
                pump(size)
                readLine(input)
            }
        } else {
            val len = headers["content-length"]?.toLongOrNull() ?: 0L
            if (len > maxBytes) throw IOException("body too large")
            pump(len)
        }
    }
}

class HttpResponse(val out: OutputStream) {
    fun head(code: Int, type: String, length: Long?, extra: Map<String, String> = emptyMap()) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n")
        sb.append("Content-Type: ").append(type).append("\r\n")
        if (length != null) sb.append("Content-Length: ").append(length).append("\r\n")
        sb.append("Connection: close\r\n")
        sb.append("Cache-Control: no-store, no-cache\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
        sb.append("Access-Control-Allow-Headers: *\r\n")
        sb.append("Access-Control-Allow-Private-Network: true\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        for ((k, v) in extra) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    fun send(code: Int, type: String, body: ByteArray) {
        head(code, type, body.size.toLong())
        out.write(body)
        out.flush()
    }

    fun json(obj: Any, code: Int = 200) =
        send(code, "application/json; charset=utf-8", obj.toString().toByteArray(Charsets.UTF_8))

    fun error(code: Int, msg: String) = json("{\"ok\":false,\"error\":${org.json.JSONObject.quote(msg)}}", code)

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"
        404 -> "Not Found"; 413 -> "Payload Too Large"; 429 -> "Too Many Requests"
        else -> "Error"
    }
}
