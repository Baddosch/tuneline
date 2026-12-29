package com.example.server

import android.content.Context
import com.example.audio.HostAudioController
import com.example.engine.GameEngine
import com.example.model.GameMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

data class ServerStatus(
    val isRunning: Boolean = false,
    val port: Int = 8080,
    val lanUrl: String = "",
    val localUrl: String = "http://127.0.0.1:8080",
    val connectedBrowsers: Int = 0,
    val errorMessage: String? = null
)

class LocalWebServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val gameEngine: GameEngine,
    private val audioController: HostAudioController,
    private val onStatusChanged: (ServerStatus) -> Unit
) {
    private data class SseClient(
        val socket: Socket,
        val output: OutputStream,
        val playerId: String?
    )

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val sseClients = CopyOnWriteArrayList<SseClient>()
    private var currentPort: Int = 8080
    private var currentStatus = ServerStatus()

    fun start(preferredPort: Int = 8080) {
        stop()
        acceptJob = scope.launch(Dispatchers.IO) {
            var boundSocket: ServerSocket? = null
            var chosenPort = preferredPort.coerceIn(1024, 65000)

            for (offset in 0..10) {
                val candidate = chosenPort + offset
                val attempt = runCatching { ServerSocket(candidate) }.getOrNull()
                if (attempt != null) {
                    boundSocket = attempt
                    chosenPort = candidate
                    break
                }
            }

            if (boundSocket == null) {
                emitStatus(
                    ServerStatus(
                        isRunning = false,
                        port = preferredPort,
                        errorMessage = "Konnte keinen freien Port ab $preferredPort öffnen."
                    )
                )
                return@launch
            }

            serverSocket = boundSocket
            currentPort = chosenPort
            val lanIp = detectBestLanIpAddress()
            val lanUrl = if (lanIp != null) "http://$lanIp:$chosenPort" else "http://127.0.0.1:$chosenPort"

            emitStatus(
                ServerStatus(
                    isRunning = true,
                    port = chosenPort,
                    lanUrl = lanUrl,
                    localUrl = "http://127.0.0.1:$chosenPort",
                    connectedBrowsers = sseClients.size
                )
            )

            while (isActive && !boundSocket.isClosed) {
                val clientSocket = runCatching { boundSocket.accept() }.getOrNull() ?: break
                scope.launch(Dispatchers.IO) {
                    handleClient(clientSocket)
                }
            }
        }
    }

    fun refreshLanAddress() {
        if (!currentStatus.isRunning) return
        scope.launch(Dispatchers.IO) {
            val lanIp = detectBestLanIpAddress()
            val lanUrl = if (lanIp != null) "http://$lanIp:$currentPort" else "http://127.0.0.1:$currentPort"
            emitStatus(currentStatus.copy(lanUrl = lanUrl, connectedBrowsers = sseClients.size))
        }
    }

    fun broadcastState() {
        if (sseClients.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val audioState = audioController.playbackState.value
            val dead = mutableListOf<SseClient>()
            for (client in sseClients) {
                val json = gameEngine.buildClientStateJson(client.playerId, audioState)
                val payload = "data: $json\n\n".toByteArray(StandardCharsets.UTF_8)
                val ok = runCatching {
                    synchronized(client.output) {
                        client.output.write(payload)
                        client.output.flush()
                    }
                }.isSuccess
                if (!ok) dead.add(client)
            }
            if (dead.isNotEmpty()) {
                dead.forEach { c ->
                    sseClients.remove(c)
                    runCatching { c.socket.close() }
                }
                emitStatus(currentStatus.copy(connectedBrowsers = sseClients.size))
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        sseClients.forEach { runCatching { it.socket.close() } }
        sseClients.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        emitStatus(
            ServerStatus(
                isRunning = false,
                port = currentPort,
                lanUrl = "",
                localUrl = "http://127.0.0.1:$currentPort",
                connectedBrowsers = 0
            )
        )
    }

    private fun handleClient(socket: Socket) {
        var keepOpenForSse = false
        try {
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val headerBytes = readHeaders(input) ?: return
            val headerText = String(headerBytes, StandardCharsets.UTF_8)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) return

            val requestParts = lines[0].split(" ")
            if (requestParts.size < 2) return
            val method = requestParts[0].uppercase()
            val fullTarget = requestParts[1]
            val path = fullTarget.substringBefore("?")
            val queryParams = parseQueryParams(fullTarget.substringAfter("?", ""))

            var contentLength = 0
            for (i in 1 until lines.size) {
                val line = lines[i]
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            val bodyString = if (contentLength > 0 && contentLength < 512_000) {
                val buf = ByteArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val r = input.read(buf, readTotal, contentLength - readTotal)
                    if (r <= 0) break
                    readTotal += r
                }
                String(buf, 0, readTotal, StandardCharsets.UTF_8)
            } else ""

            if (method == "OPTIONS") {
                sendResponse(output, 204, "text/plain", ByteArray(0))
                return
            }

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    serveAsset(output, "index.html", "text/html; charset=utf-8")
                }
                method == "GET" && path == "/styles.css" -> {
                    serveAsset(output, "styles.css", "text/css; charset=utf-8")
                }
                method == "GET" && path == "/app.js" -> {
                    serveAsset(output, "app.js", "application/javascript; charset=utf-8")
                }
                method == "GET" && path == "/tuneline-env.js" -> {
                    sendResponse(
                        output,
                        200,
                        "application/javascript; charset=utf-8",
                        "window.TUNELINE_RUNTIME = \"android-lan\";\n".toByteArray(StandardCharsets.UTF_8)
                    )
                }
                method == "GET" && path == "/api/state" -> {
                    val playerId = queryParams["playerId"]
                    val json = gameEngine.buildClientStateJson(playerId, audioController.playbackState.value)
                    sendJson(output, 200, json)
                }
                method == "GET" && path == "/api/events" -> {
                    keepOpenForSse = true
                    socket.soTimeout = 0
                    val playerId = queryParams["playerId"]
                    val headers = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: text/event-stream; charset=utf-8\r\n")
                        append("Cache-Control: no-cache\r\n")
                        append("Connection: keep-alive\r\n")
                        append("Access-Control-Allow-Origin: *\r\n\r\n")
                    }
                    output.write(headers.toByteArray(StandardCharsets.UTF_8))
                    val initialJson = gameEngine.buildClientStateJson(playerId, audioController.playbackState.value)
                    output.write("data: $initialJson\n\n".toByteArray(StandardCharsets.UTF_8))
                    output.flush()

                    val sseClient = SseClient(socket, output, playerId)
                    sseClients.add(sseClient)
                    emitStatus(currentStatus.copy(connectedBrowsers = sseClients.size))

                    // Keep stream alive until socket closes
                    try {
                        while (!socket.isClosed && currentStatus.isRunning) {
                            Thread.sleep(15_000)
                            synchronized(output) {
                                output.write(": keepalive\n\n".toByteArray(StandardCharsets.UTF_8))
                                output.flush()
                            }
                        }
                    } catch (_: Exception) {
                        // Client disconnected
                    } finally {
                        sseClients.remove(sseClient)
                        runCatching { socket.close() }
                        emitStatus(currentStatus.copy(connectedBrowsers = sseClients.size))
                    }
                }
                method == "POST" && path == "/api/join" -> {
                    val reqJson = runCatching { JSONObject(bodyString) }.getOrElse { JSONObject() }
                    val player = gameEngine.joinPlayer(
                        rawName = reqJson.optString("name"),
                        avatarColor = reqJson.optString("avatarColor").ifBlank { null },
                        avatarEmoji = reqJson.optString("avatarEmoji").ifBlank { null },
                        existingPlayerId = reqJson.optString("playerId").ifBlank { null }
                    )
                    val resp = JSONObject().apply {
                        put("ok", true)
                        put("playerId", player.id)
                        put("name", player.name)
                        put("state", JSONObject(gameEngine.buildClientStateJson(player.id, audioController.playbackState.value)))
                    }
                    sendJson(output, 200, resp.toString())
                }
                method == "POST" && path == "/api/start" -> {
                    val res = gameEngine.startGame()
                    if (res.isSuccess) {
                        sendJson(output, 200, JSONObject().put("ok", true).toString())
                    } else {
                        sendJson(output, 400, JSONObject().put("ok", false).put("error", res.exceptionOrNull()?.message ?: "Start fehlgeschlagen").toString())
                    }
                }
                method == "POST" && path == "/api/preview" -> {
                    val reqJson = runCatching { JSONObject(bodyString) }.getOrElse { JSONObject() }
                    val playerId = reqJson.optString("playerId")
                    val slotIndex: Int? = if (reqJson.isNull("slotIndex")) {
                        null
                    } else {
                        val raw = reqJson.optInt("slotIndex", -1)
                        if (raw >= 0) raw else null
                    }
                    if (playerId.isNotBlank()) {
                        gameEngine.previewSlot(playerId, slotIndex)
                    }
                    sendJson(output, 200, JSONObject().put("ok", true).toString())
                }
                method == "POST" && path == "/api/place" -> {
                    val reqJson = runCatching { JSONObject(bodyString) }.getOrElse { JSONObject() }
                    val playerId = reqJson.optString("playerId")
                    val slotIndex = reqJson.optInt("slotIndex", -1)
                    val res = gameEngine.placeCard(playerId, slotIndex)
                    if (res.isSuccess) {
                        sendJson(output, 200, JSONObject().put("ok", true).toString())
                    } else {
                        sendJson(output, 400, JSONObject().put("ok", false).put("error", res.exceptionOrNull()?.message ?: "Fehler").toString())
                    }
                }
                method == "POST" && path == "/api/bonus" -> {
                    val reqJson = runCatching { JSONObject(bodyString) }.getOrElse { JSONObject() }
                    val playerId = reqJson.optString("playerId").ifBlank { null }
                    val titleGuessed = reqJson.optBoolean("titleGuessed", false)
                    val artistGuessed = reqJson.optBoolean("artistGuessed", false)
                    val res = gameEngine.setBonusConfirmation(playerId, titleGuessed, artistGuessed)
                    if (res.isSuccess) {
                        sendJson(output, 200, JSONObject().put("ok", true).toString())
                    } else {
                        sendJson(output, 403, JSONObject().put("ok", false).put("error", res.exceptionOrNull()?.message ?: "Nicht erlaubt").toString())
                    }
                }
                method == "POST" && path == "/api/next" -> {
                    val reqJson = runCatching { JSONObject(bodyString) }.getOrElse { JSONObject() }
                    val playerId = reqJson.optString("playerId").ifBlank { null }
                    val res = gameEngine.nextTurn(playerId)
                    if (res.isSuccess) {
                        sendJson(output, 200, JSONObject().put("ok", true).toString())
                    } else {
                        sendJson(output, 400, JSONObject().put("ok", false).put("error", res.exceptionOrNull()?.message ?: "Fehler").toString())
                    }
                }
                method == "POST" && path == "/api/mode" -> {
                    val reqJson = runCatching { JSONObject(bodyString) }.getOrElse { JSONObject() }
                    val modeStr = reqJson.optString("mode").uppercase()
                    val playerId = reqJson.optString("playerId").ifBlank { null }
                    val parsedMode = runCatching { GameMode.valueOf(modeStr) }.getOrNull()
                    if (parsedMode == null) {
                        sendJson(output, 400, JSONObject().put("ok", false).put("error", "Ungültiger Spielmodus").toString())
                    } else {
                        val res = gameEngine.setGameMode(parsedMode, playerId)
                        if (res.isSuccess) {
                            sendJson(output, 200, JSONObject().put("ok", true).toString())
                        } else {
                            sendJson(output, 400, JSONObject().put("ok", false).put("error", res.exceptionOrNull()?.message ?: "Moduswechsel fehlgeschlagen").toString())
                        }
                    }
                }
                method == "POST" && path == "/api/play-again" -> {
                    val res = gameEngine.restartGame()
                    if (res.isSuccess) {
                        sendJson(output, 200, JSONObject().put("ok", true).toString())
                    } else {
                        sendJson(output, 400, JSONObject().put("ok", false).put("error", res.exceptionOrNull()?.message ?: "Neustart fehlgeschlagen").toString())
                    }
                }
                method == "POST" && path == "/api/restart" -> {
                    gameEngine.returnToLobby()
                    sendJson(output, 200, JSONObject().put("ok", true).toString())
                }
                method == "POST" && path == "/api/audio/toggle" -> {
                    audioController.togglePlayPause()
                    sendJson(output, 200, JSONObject().put("ok", true).toString())
                }
                method == "POST" && path == "/api/audio/replay" -> {
                    audioController.replay()
                    sendJson(output, 200, JSONObject().put("ok", true).toString())
                }
                else -> {
                    sendResponse(output, 404, "text/plain; charset=utf-8", "Not Found".toByteArray())
                }
            }
        } catch (_: Exception) {
            // Ignore abrupt socket closures from mobile browsers
        } finally {
            if (!keepOpenForSse) {
                runCatching { socket.close() }
            }
        }
    }

    private fun readHeaders(input: BufferedInputStream): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        var count = 0
        while (count < 16_384) {
            val b = input.read()
            if (b == -1) return if (out.size() > 0) out.toByteArray() else null
            out.write(b)
            count++
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                return out.toByteArray()
            }
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        return null
    }

    private fun serveAsset(output: OutputStream, assetPath: String, contentType: String) {
        val bytes = runCatching { context.assets.open(assetPath).use { it.readBytes() } }.getOrNull()
        if (bytes != null) {
            sendResponse(output, 200, contentType, bytes)
        } else {
            sendResponse(output, 404, "text/plain", "Asset missing".toByteArray())
        }
    }

    private fun sendJson(output: OutputStream, status: Int, json: String) {
        sendResponse(output, status, "application/json; charset=utf-8", json.toByteArray(StandardCharsets.UTF_8))
    }

    private fun sendResponse(output: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val statusText = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "OK"
        }
        val header = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.UTF_8))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else {
                val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                key to value
            }
        }.toMap()
    }

    private fun detectBestLanIpAddress(): String? {
        val candidates = mutableListOf<Pair<Int, String>>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.lowercase()
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val priority = when {
                            name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan") -> 100
                            ip.startsWith("192.168.") -> 90
                            ip.startsWith("10.") -> 70
                            ip.startsWith("172.") -> 60
                            else -> 20
                        }
                        candidates.add(priority to ip)
                    }
                }
            }
        }
        return candidates.maxByOrNull { it.first }?.second
    }

    private fun emitStatus(status: ServerStatus) {
        currentStatus = status
        onStatusChanged(status)
    }
}
