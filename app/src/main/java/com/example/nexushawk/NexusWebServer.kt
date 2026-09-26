package com.example.nexushawk

import android.content.Context
import android.util.Log
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import java.io.ByteArrayOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class NexusWebServer(
    private val context: Context,
    private val store: EventStore,
    private val maskStore: MotionMaskStore,
    private val activeFacing: () -> Int,
    private val pipelineStats: () -> String,
    private val onMasksChanged: (List<MotionMask>) -> Unit,
    private val createWebRtcAnswer: (String, String) -> String,
    private val videoConfigJson: () -> String,
    private val applyVideoConfig: (VideoConfig) -> String,
    private val motionSettingsJson: () -> String,
    private val applyMotionSettings: (MotionSettings) -> String,
    private val port: Int
) {
    private val running = AtomicBoolean(false)
    private val workers = Executors.newFixedThreadPool(4)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        acceptThread = Thread({
            try {
                serverSocket = ServerSocket(port).apply { reuseAddress = true }
                Log.i(TAG, "Web server listening on 0.0.0.0:$port")
                while (running.get()) {
                    val socket = serverSocket?.accept() ?: break
                    workers.execute { handle(socket) }
                }
            } catch (error: Throwable) {
                if (running.get()) Log.e(TAG, "Web server failed", error)
            }
        }, "NexusHawkWeb").apply { start() }
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
        workers.shutdownNow()
    }

    private fun handle(socket: Socket) {
        socket.use { client ->
        try {
            client.soTimeout = 10_000
            val input = BufferedInputStream(client.getInputStream())
            val output = BufferedOutputStream(client.getOutputStream())
            val requestLine = readLine(input) ?: return@use
            val parts = requestLine.split(' ')
            if (parts.size < 2) return@use
            val method = parts[0].uppercase(Locale.US)
            val rawTarget = parts[1]
            val target = URLDecoder.decode(rawTarget.substringBefore('?'), "UTF-8")
            val query = parseQuery(rawTarget.substringAfter('?', ""))
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val separator = line.indexOf(':')
                if (separator > 0) headers[line.substring(0, separator).lowercase(Locale.US)] = line.substring(separator + 1).trim()
            }
            val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY) ?: 0
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val count = input.read(body, read, length - read)
                if (count < 0) break
                read += count
            }
            route(method, target, query, headers, body.copyOf(read), client.inetAddress.hostAddress ?: "", output)
            output.flush()
        } catch (error: Throwable) {
            val message = error.message.orEmpty().lowercase(Locale.US)
            if (!message.contains("broken pipe") && !message.contains("connection reset")) {
                Log.w(TAG, "HTTP client failed: ${error.message}")
            }
        }
        }
    }

    private fun route(method: String, path: String, query: Map<String, String>, headers: Map<String, String>, body: ByteArray, remoteAddress: String, output: BufferedOutputStream) {
        when {
            method == "GET" && path == "/api/status" -> json(DeviceStatus.json(context, pipelineStats()), output)
            method == "GET" && path == "/api/events" -> json(store.eventsJson(query["from"]?.toLongOrNull(), query["to"]?.toLongOrNull(), query["limit"]?.toIntOrNull() ?: 48, query["offset"]?.toIntOrNull() ?: 0), output)
            method == "GET" && path == "/api/recordings" -> json(store.recordingsJson(query["from"]?.toLongOrNull(), query["to"]?.toLongOrNull(), query["limit"]?.toIntOrNull() ?: 48, query["offset"]?.toIntOrNull() ?: 0), output)
            method == "GET" && path == "/api/media-range" -> json(store.mediaRangeJson(), output)
            method == "GET" && path == "/api/masks" -> json(maskStore.toJson(maskStore.load(activeFacing())), output)
            method == "GET" && path == "/api/motion-settings" -> json(motionSettingsJson(), output)
            method == "POST" && path == "/api/motion-settings" -> {
                try { json(applyMotionSettings(parseMotionSettings(body.toString(Charsets.UTF_8))), output) }
                catch (error: Throwable) { response(400, "application/json", "{\"error\":\"${jsonEscape(error.message ?: "invalid motion settings")}\"}".toByteArray(), output) }
            }
            method == "GET" && path == "/api/video-config" -> json(videoConfigJson(), output)
            method == "POST" && path == "/api/video-config" -> {
                try { json(applyVideoConfig(parseVideoConfig(body.toString(Charsets.UTF_8))), output) }
                catch (error: Throwable) { response(400, "application/json", "{\"error\":\"${jsonEscape(error.message ?: "invalid configuration")}\"}".toByteArray(), output) }
            }
            method == "POST" && path == "/api/masks" -> {
                try {
                    val facing = activeFacing()
                    val masks = maskStore.saveJson(facing, body.toString(Charsets.UTF_8))
                    onMasksChanged(masks)
                    json(maskStore.toJson(masks), output)
                } catch (error: Throwable) {
                    response(400, "application/json", "{\"error\":\"invalid masks\"}".toByteArray(), output)
                }
            }
            method == "POST" && path == "/api/webrtc/offer" -> {
                try {
                    val answer = createWebRtcAnswer(body.toString(Charsets.UTF_8), remoteAddress)
                    response(200, "application/sdp; charset=utf-8", answer.toByteArray(), output)
                } catch (error: Throwable) {
                    Log.e(TAG, "WebRTC offer failed", error)
                    response(400, "text/plain; charset=utf-8", (error.message ?: "WebRTC failed").toByteArray(), output)
                }
            }
            method == "GET" && path.startsWith("/media/event/") -> serveFile(store.eventSnapshot(path.substringAfterLast('/').toLongOrNull() ?: -1), headers, output)
            method == "GET" && path.startsWith("/media/recording-thumbnail/") -> serveRecordingThumbnail(store.recordingPath(path.substringAfterLast('/').toLongOrNull() ?: -1), output)
            method == "GET" && path.startsWith("/media/recording/") -> serveFile(store.recordingPath(path.substringAfterLast('/').toLongOrNull() ?: -1), headers, output)
            method == "GET" && serveAsset(path, output) -> Unit
            else -> response(404, "text/plain; charset=utf-8", "Not found".toByteArray(), output)
        }
    }

    private fun parseQuery(value: String): Map<String, String> = value.split('&').mapNotNull { part ->
        if (part.isBlank()) null else part.substringBefore('=').let { key -> URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(part.substringAfter('=', ""), "UTF-8") }
    }.toMap()

    private fun serveRecordingThumbnail(path: String?, output: BufferedOutputStream) {
        if (path == null || !File(path).isFile) return response(404, "text/plain", "Not found".toByteArray(), output)
        try {
            val source = File(path)
            val cacheDir = File(context.cacheDir, "recording_thumbnails").apply { mkdirs() }
            val cache = File(cacheDir, "${source.nameWithoutExtension}-${source.lastModified()}-${source.length()}.jpg")
            if (cache.isFile) return serveFile(cache.absolutePath, emptyMap(), output)
            val retriever = MediaMetadataRetriever()
            val frame = try { retriever.setDataSource(path); retriever.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) } finally { retriever.release() }
            if (frame == null) return response(404, "text/plain", "No thumbnail".toByteArray(), output)
            val scaled = if (frame.width > 320) Bitmap.createScaledBitmap(frame, 320, frame.height * 320 / frame.width, true) else frame
            val bytes = ByteArrayOutputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 72, it); it.toByteArray() }
            cache.outputStream().use { it.write(bytes) }
            if (scaled !== frame) scaled.recycle(); frame.recycle()
            response(200, "image/jpeg", bytes, output)
        } catch (_: Throwable) { response(404, "text/plain", "No thumbnail".toByteArray(), output) }
    }

    private fun serveAsset(path: String, output: BufferedOutputStream): Boolean {
        val sanitized = path.removePrefix("/").substringBefore('?')
        val assetPath = "web/" + (if (sanitized.isEmpty() || sanitized == "/") "index.html" else sanitized)
        val contentType = when {
            assetPath.endsWith(".html", true) -> "text/html; charset=utf-8"
            assetPath.endsWith(".js", true) || assetPath.endsWith(".mjs", true) -> "application/javascript; charset=utf-8"
            assetPath.endsWith(".css", true) -> "text/css; charset=utf-8"
            assetPath.endsWith(".json", true) -> "application/json; charset=utf-8"
            assetPath.endsWith(".woff2", true) -> "font/woff2"
            assetPath.endsWith(".woff", true) -> "font/woff"
            assetPath.endsWith(".ttf", true) -> "font/ttf"
            assetPath.endsWith(".svg", true) -> "image/svg+xml"
            assetPath.endsWith(".png", true) -> "image/png"
            assetPath.endsWith(".jpg", true) || assetPath.endsWith(".jpeg", true) -> "image/jpeg"
            assetPath.endsWith(".ico", true) -> "image/x-icon"
            else -> "application/octet-stream"
        }
        return try {
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            writeHeaders(200, contentType, bytes.size.toLong(), output, mapOf("Cache-Control" to "no-cache, must-revalidate"))
            output.write(bytes)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun json(value: String, output: BufferedOutputStream) = response(200, "application/json; charset=utf-8", value.toByteArray(), output)

    private fun serveFile(path: String?, headers: Map<String, String>, output: BufferedOutputStream) {
        val file = path?.let(::File)
        if (file == null || !file.isFile) {
            response(404, "text/plain", "Not found".toByteArray(), output)
            return
        }
        val total = file.length()
        val requested = headers["range"]?.removePrefix("bytes=")?.substringBefore(',')
        val start = requested?.substringBefore('-')?.toLongOrNull()?.coerceIn(0, (total - 1).coerceAtLeast(0)) ?: 0
        val end = requested?.substringAfter('-', "")?.toLongOrNull()?.coerceIn(start, total - 1) ?: (total - 1)
        val partial = requested != null
        val contentLength = end - start + 1
        writeHeaders(if (partial) 206 else 200, if (file.extension.equals("mp4", true)) "video/mp4" else "image/jpeg", contentLength, output,
            if (partial) mapOf("Content-Range" to "bytes $start-$end/$total", "Accept-Ranges" to "bytes") else mapOf("Accept-Ranges" to "bytes"))
        file.inputStream().use { stream ->
            stream.skip(start)
            val buffer = ByteArray(32 * 1024)
            var remaining = contentLength
            while (remaining > 0) {
                val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (count < 0) break
                output.write(buffer, 0, count)
                remaining -= count
            }
        }
    }

    private fun response(code: Int, contentType: String, bytes: ByteArray, output: BufferedOutputStream) {
        writeHeaders(code, contentType, bytes.size.toLong(), output)
        output.write(bytes)
    }

    private fun writeHeaders(code: Int, contentType: String, length: Long, output: BufferedOutputStream, extra: Map<String, String> = emptyMap()) {
        val reason = when (code) { 200 -> "OK"; 206 -> "Partial Content"; 400 -> "Bad Request"; else -> "Not Found" }
        val text = buildString {
            append("HTTP/1.1 $code $reason\r\nContent-Type: $contentType\r\nContent-Length: $length\r\nConnection: close\r\n")
            extra.forEach { (key, value) -> append("$key: $value\r\n") }
            append("\r\n")
        }
        output.write(text.toByteArray(Charsets.US_ASCII))
    }

    private fun readLine(input: BufferedInputStream): String? {
        val bytes = ArrayList<Byte>()
        while (bytes.size < MAX_LINE) {
            val value = input.read()
            if (value < 0) return if (bytes.isEmpty()) null else bytes.toByteArray().toString(Charsets.UTF_8)
            if (value == 10) break
            if (value != 13) bytes.add(value.toByte())
        }
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }

    private fun parseVideoConfig(json: String): VideoConfig {
        fun string(name: String) = Regex("\\\"$name\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"").find(json)?.groupValues?.get(1) ?: error("Missing $name")
        fun number(name: String) = Regex("\\\"$name\\\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toInt() ?: error("Missing $name")
        val facing = if (string("camera") == "front") android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT else android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
        return VideoConfig(facing, number("width"), number("height"), number("fps"), string("encoder"))
    }

    private fun parseMotionSettings(json: String): MotionSettings {
        fun number(name: String) = Regex("\\\"$name\\\"\\s*:\\s*([0-9.]+)").find(json)?.groupValues?.get(1)?.toDouble() ?: error("Missing $name")
        return MotionSettings(number("pixelDelta").toInt(), number("scorePercent"), number("verifyMs").toLong(), number("quietMs").toLong())
    }

    private fun jsonEscape(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")

    companion object {
        private const val MAX_BODY = 64 * 1024
        private const val MAX_LINE = 8 * 1024
        private const val TAG = "NexusHawk"
    }
}
