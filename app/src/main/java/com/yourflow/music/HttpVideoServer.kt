package com.yourflow.music

import android.content.ContentResolver
import android.net.Uri
import fi.iki.elonen.NanoHTTPD
import java.io.InputStream
import java.net.NetworkInterface
import java.net.URLEncoder
import java.util.Collections

class HttpVideoServer(
    private val resolver: ContentResolver,
    private val videoUri: Uri,
    fileName: String
) : NanoHTTPD(8080) {

    private val extension = fileName.substringAfterLast('.', "").lowercase()
        .takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "mp4"

    private val mediaMimeType = when (extension) {
        "mkv" -> "video/x-matroska"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "webm" -> "video/webm"
        "ts", "mts", "m2ts" -> "video/mp2t"
        "mpg", "mpeg" -> "video/mpeg"
        "3gp" -> "video/3gpp"
        else -> resolver.getType(videoUri)?.takeIf { it.startsWith("video/") } ?: "application/octet-stream"
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != "/video.$extension") {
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
        var end = total - 1L
        if (!range.isNullOrBlank()) {
            val match = Regex("^bytes=(\\d*)-(\\d*)$").matchEntire(range.trim())
            if (match == null) {
                descriptor.close()
                return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "")
            }
            val first = match.groupValues[1]
            val last = match.groupValues[2]
            if (first.isBlank()) {
                val suffixLength = last.toLongOrNull() ?: 0L
                if (suffixLength <= 0L) {
                    descriptor.close()
                    return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "")
                }
                start = (total - suffixLength).coerceAtLeast(0L)
            } else {
                start = first.toLongOrNull() ?: total
                end = last.toLongOrNull() ?: end
            }
            if (start >= total || end < start) {
                descriptor.close()
                return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "")
            }
            end = end.coerceAtMost(total - 1L)
        }

        val length = end - start + 1L
        val input: InputStream = descriptor.createInputStream()
        var remaining = start
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped <= 0L) {
                val consumed = input.read()
                if (consumed < 0) break
                remaining--
            } else {
                remaining -= skipped
            }
        }

        val response = newFixedLengthResponse(
            if (range.isNullOrBlank()) Response.Status.OK else Response.Status.PARTIAL_CONTENT,
            mediaMimeType,
            input,
            length
        )
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("Content-Length", length.toString())
        response.addHeader("Content-Disposition", "inline; filename=\"video.$extension\"")
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("Connection", "close")
        if (!range.isNullOrBlank()) response.addHeader("Content-Range", "bytes $start-$end/$total")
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
        return "http://$ip:$listeningPort/video.$extension"
    }

    fun mimeType(): String = mediaMimeType
}
