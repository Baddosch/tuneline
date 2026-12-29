package com.example

import android.content.Context
import android.content.res.AssetManager
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight embedded HTTP/1.1 static file server serving the shared `web/` assets
 * directly over the local Wi-Fi / Hotspot network so friends can join without GitHub Pages.
 * Multiplayer state and room signaling continue to work identically via WebRTC.
 */
class LocalStaticWebServer(
    context: Context,
    private val preferredPorts: List<Int> = (8080..8090).toList()
) {
    private val assets: AssetManager = context.applicationContext.assets
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null

    @Volatile
    var port: Int = 8080
        private set

    fun start(): Int {
        if (running.get()) return port
        val socket = bindAvailableSocket()
        serverSocket = socket
        port = socket.localPort
        running.set(true)
        workerPool = Executors.newCachedThreadPool()

        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = socket.accept()
                    workerPool?.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }, "TuneLine-LocalWebServer").apply {
            isDaemon = true
            start()
        }
        return port
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        workerPool?.shutdownNow()
        workerPool = null
        acceptThread = null
    }

    fun getLocalhostUrl(): String = "http://127.0.0.1:$port/index.html"

    fun getLanBaseUrl(): String? {
        val ip = detectLocalIpv4Addresses().firstOrNull() ?: return null
        return "http://$ip:$port"
    }

    private fun bindAvailableSocket(): ServerSocket {
        val wildcard = InetAddress.getByName("0.0.0.0")
        for (candidate in preferredPorts) {
            try {
                return ServerSocket(candidate, 50, wildcard).apply {
                    reuseAddress = true
                }
            } catch (_: Exception) {
                // Try next port
            }
        }
        return ServerSocket(0, 50, wildcard).apply {
            reuseAddress = true
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            try {
                client.soTimeout = 10_000
                val reader = BufferedReader(
                    InputStreamReader(BufferedInputStream(client.getInputStream()), StandardCharsets.UTF_8)
                )
                val requestLine = reader.readLine() ?: return
                // Drain HTTP headers
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }

                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    writeTextResponse(client, 400, "Bad Request", "text/plain", "Bad Request")
                    return
                }
                val method = parts[0].uppercase()
                if (method != "GET" && method != "HEAD") {
                    writeTextResponse(client, 405, "Method Not Allowed", "text/plain", "Method Not Allowed")
                    return
                }

                val rawTarget = parts[1].substringBefore("?")
                val decoded = try {
                    URLDecoder.decode(rawTarget, "UTF-8")
                } catch (_: Exception) {
                    rawTarget
                }
                val cleanPath = sanitizeAssetPath(decoded)
                if (cleanPath == null) {
                    writeTextResponse(client, 403, "Forbidden", "text/plain", "Forbidden")
                    return
                }

                if (cleanPath == "__tuneline_lan.json") {
                    val ips = detectLocalIpv4Addresses()
                    val lanBase = ips.firstOrNull()?.let { "http://$it:$port" }
                    val ipsJson = ips.joinToString(",") { "\"${escapeJson(it)}\"" }
                    val lanBaseJson = if (lanBase != null) "\"${escapeJson(lanBase)}\"" else "null"
                    val payload = """{"isLocalHostServer":true,"port":$port,"lanBaseUrl":$lanBaseJson,"ips":[$ipsJson]}"""
                    writeBytesResponse(
                        client = client,
                        statusCode = 200,
                        statusText = "OK",
                        contentType = "application/json; charset=utf-8",
                        body = payload.toByteArray(StandardCharsets.UTF_8),
                        cacheControl = "no-store",
                        headOnly = method == "HEAD"
                    )
                    return
                }

                val bodyBytes = try {
                    assets.open(cleanPath).use { it.readBytes() }
                } catch (_: Exception) {
                    writeTextResponse(client, 404, "Not Found", "text/plain", "Not Found")
                    return
                }

                val cacheControl = if (cleanPath.startsWith("decks/")) {
                    "public, max-age=3600"
                } else {
                    "no-cache"
                }
                writeBytesResponse(
                    client = client,
                    statusCode = 200,
                    statusText = "OK",
                    contentType = mimeTypeForPath(cleanPath),
                    body = bodyBytes,
                    cacheControl = cacheControl,
                    headOnly = method == "HEAD"
                )
            } catch (_: Exception) {
                // Ignore transient client disconnects
            }
        }
    }

    private fun writeTextResponse(
        socket: Socket,
        statusCode: Int,
        statusText: String,
        contentType: String,
        text: String
    ) {
        writeBytesResponse(
            client = socket,
            statusCode = statusCode,
            statusText = statusText,
            contentType = "$contentType; charset=utf-8",
            body = text.toByteArray(StandardCharsets.UTF_8),
            cacheControl = "no-store",
            headOnly = false
        )
    }

    private fun writeBytesResponse(
        client: Socket,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: ByteArray,
        cacheControl: String,
        headOnly: Boolean
    ) {
        val out = BufferedOutputStream(client.getOutputStream())
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: ").append(cacheControl).append("\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (!headOnly && body.isNotEmpty()) {
            out.write(body)
        }
        out.flush()
    }

    companion object {
        fun sanitizeAssetPath(rawPath: String): String? {
            val normalized = rawPath.replace('\\', '/').trimStart('/')
            if (normalized.isEmpty() || normalized == "/") return "index.html"
            val segments = normalized.split("/")
            if (segments.any { it == ".." || it == "." || it.isEmpty() }) return null
            return segments.joinToString("/")
        }

        fun detectLocalIpv4Addresses(): List<String> {
            val preferred = mutableListOf<Pair<Int, String>>()
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
                while (interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                    val name = (nif.name ?: "").lowercase()
                    val priority = when {
                        name.startsWith("wlan") || name.startsWith("wifi") -> 0
                        name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") -> 1
                        name.startsWith("eth") || name.startsWith("en") -> 2
                        name.contains("tun") || name.contains("vpn") || name.contains("rmnet") || name.contains("ccmni") -> 10
                        else -> 5
                    }
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            val host = addr.hostAddress ?: continue
                            preferred.add(priority to host)
                        }
                    }
                }
            } catch (_: Exception) {
                return emptyList()
            }
            return preferred
                .sortedBy { it.first }
                .map { it.second }
                .distinct()
        }

        fun mimeTypeForPath(path: String): String = when {
            path.endsWith(".html", ignoreCase = true) -> "text/html; charset=utf-8"
            path.endsWith(".js", ignoreCase = true) -> "application/javascript; charset=utf-8"
            path.endsWith(".css", ignoreCase = true) -> "text/css; charset=utf-8"
            path.endsWith(".json", ignoreCase = true) -> "application/json; charset=utf-8"
            path.endsWith(".svg", ignoreCase = true) -> "image/svg+xml"
            path.endsWith(".png", ignoreCase = true) -> "image/png"
            path.endsWith(".jpg", ignoreCase = true) || path.endsWith(".jpeg", ignoreCase = true) -> "image/jpeg"
            else -> "application/octet-stream"
        }

        private fun escapeJson(value: String): String =
            value.replace("\\", "\\\\").replace("\"", "\\\"")
    }
}
