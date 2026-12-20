package com.yourflow.music

import android.content.ContentResolver
import android.net.Uri
import fi.iki.elonen.NanoHTTPD
import java.io.FilterInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

class LocalVideoHttpServer(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val mimeType: String
) : NanoHTTPD(0) {

    fun startStreaming(): String {
        start(SOCKET_READ_TIMEOUT, false)
        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { it.isUp && !it.isLoopback }
            val addresses = interfaces
                .sortedBy { if (it.name.startsWith("wlan", ignoreCase = true) || it.name.startsWith("wifi", ignoreCase = true)) 0 else 1 }
                .asSequence()
                .flatMap { Collections.list(it.inetAddresses).asSequence() }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            val address = addresses.firstOrNull()
                ?: throw IllegalStateException("Não foi possível identificar o IP do celular na rede Wi-Fi.")
            return "http://${address.hostAddress}:$listeningPort/video"
        } catch (error: Exception) {
            stop()
            throw error
        }
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.method != Method.GET && session.method != Method.HEAD) {
            return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "Método não permitido")
        }
        val descriptor = resolver.openAssetFileDescriptor(uri, "r")
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Vídeo não encontrado")
        val total = descriptor.length
        val range = session.headers["range"]
        var start = 0L
        var end = if (total > 0) total - 1 else -1L
        if (!range.isNullOrBlank() && total > 0) {
            val match = Regex("bytes=(\\d*)-(\\d*)").find(range)
            if (match != null) {
                start = match.groupValues[1].toLongOrNull() ?: 0L
                end = match.groupValues[2].toLongOrNull() ?: end
                if (start >= total || end < start) {
                    descriptor.close()
                    return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "")
                }
                end = end.coerceAtMost(total - 1)
            }
        }
        val length = if (total > 0) end - start + 1 else -1L
        val stream = descriptor.createInputStream()
        var remaining = start
        while (remaining > 0) {
            val skipped = stream.skip(remaining)
            if (skipped <= 0) break
            remaining -= skipped
        }
        val safeStream = object : FilterInputStream(stream) {
            override fun close() {
                try { super.close() } finally { descriptor.close() }
            }
        }
        if (session.method == Method.HEAD) {
            safeStream.close()
            return newFixedLengthResponse(Response.Status.OK, mimeType, "")
        }
        val response = if (length > 0) {
            newFixedLengthResponse(
                if (range.isNullOrBlank()) Response.Status.OK else Response.Status.PARTIAL_CONTENT,
                mimeType,
                safeStream,
                length
            )
        } else {
            newChunkedResponse(Response.Status.OK, mimeType, safeStream)
        }
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("Access-Control-Allow-Origin", "*")
        if (length > 0) response.addHeader("Content-Range", "bytes $start-$end/$total")
        return response
    }
}
