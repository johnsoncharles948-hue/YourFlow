package com.yourflow.music

import android.content.ContentResolver
import android.net.Uri
import fi.iki.elonen.NanoHTTPD
import java.io.InputStream
import java.net.NetworkInterface
import java.util.Collections

class HttpVideoServer(
    private val resolver: ContentResolver,
    private val videoUri: Uri
) : NanoHTTPD(8080) {

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != "/video") {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        }
        return try {
            serveVideo(session)
        } catch (error: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", error.message ?: "Stream error")
        }
    }

    private fun serveVideo(session: IHTTPSession): Response {
        val descriptor = resolver.openAssetFileDescriptor(videoUri, "r")
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Video unavailable")
        val total = descriptor.length
        if (total <= 0L) {
            descriptor.close()
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Video size unavailable")
        }
        val range = session.headers["range"]
        var start = 0L
        var end = total - 1
        if (!range.isNullOrBlank()) {
            val match = Regex("bytes=(\\d*)-(\\d*)").find(range)
            if (match != null) {
                start = match.groupValues[1].toLongOrNull() ?: 0L
                end = match.groupValues[2].toLongOrNull() ?: end
                if (start >= total || end < start) {
                    descriptor.close()
                    return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "")
                }
                end = end.coerceAtMost(total - 1)
            }
        }
        val length = end - start + 1
        val input: InputStream = descriptor.createInputStream()
        var remaining = start
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) break
            remaining -= skipped
        }
        val mime = resolver.getType(videoUri) ?: "video/mp4"
        val response = newFixedLengthResponse(
            if (range.isNullOrBlank()) Response.Status.OK else Response.Status.PARTIAL_CONTENT,
            mime,
            input,
            length
        )
        response.addHeader("Accept-Ranges", "bytes")
        if (!range.isNullOrBlank()) response.addHeader("Content-Range", "bytes $start-$end/$total")
        response.addHeader("Cache-Control", "no-store")
        return response
    }

    fun mediaUrl(): String {
        val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan", true)) 0 else 1 }
        val ip = interfaces.asSequence()
            .flatMap { Collections.list(it.inetAddresses).asSequence() }
            .firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress ?: throw IllegalStateException("Não foi possível identificar o IP do Wi-Fi.")
        return "http://$ip:$listeningPort/video"
    }
}
