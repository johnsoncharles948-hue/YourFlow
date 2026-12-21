package com.yourflow.music

import android.content.ContentResolver
import android.net.Uri
import fi.iki.elonen.NanoHTTPD
import java.io.FilterInputStream
import java.io.InputStream
import java.net.NetworkInterface
import java.util.Collections

class HttpVideoServer(
    private val resolver: ContentResolver,
    private val videoUri: Uri,
    fileName: String
) : NanoHTTPD(8080) {

    private val originalFileName = fileName.substringAfterLast('/').ifBlank { "video" }
        .replace(Regex("[\\r\\n\\\"\\\\]"), "_")
    private val extension = originalFileName.substringAfterLast('.', "").lowercase()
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

    private companion object {
        const val DLNA_FEATURES =
            "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.uri != "/video.$extension") {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        }
        return try {
            serveVideo(session)
        } catch (error: Exception) {
            newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR,
                "text/plain",
                error.message ?: "Stream error"
            )
        }
    }

    private fun serveVideo(session: IHTTPSession): Response {
        val descriptor = resolver.openAssetFileDescriptor(videoUri, "r")
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Video unavailable")
        val total = descriptor.length.takeIf { it > 0L }
            ?: resolver.openFileDescriptor(videoUri, "r")?.use { it.statSize }?.takeIf { it > 0L }
            ?: -1L
        if (total <= 0L) {
            descriptor.close()
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", "Não foi possível obter o tamanho real do arquivo (AssetFileDescriptor e statSize indisponíveis).")
        }

        // DLNA renderers commonly probe media resources with HEAD before GET.
        // Return the same metadata as GET without opening or streaming the file body.
        if (session.method == Method.HEAD) {
            descriptor.close()
            val head = newFixedLengthResponse(Response.Status.OK, mediaMimeType, "")
            head.addHeader("Accept-Ranges", "bytes")
            head.addHeader("Content-Length", total.toString())
            head.addHeader("Content-Disposition", "inline; filename=\\\"$originalFileName\\\"")
            head.addHeader("Cache-Control", "no-store")
            head.addHeader("contentFeatures.dlna.org", DLNA_FEATURES)
            head.addHeader("TransferMode.DLNA.ORG", "Streaming")
            head.addHeader("RealTimeInfo.DLNA.ORG", "DLNA.ORG_TLAG=*")
            return head
        }

        val range = session.headers.entries.firstOrNull { it.key.equals("range", true) }?.value
        var start = 0L
        var end = total - 1L
        if (!range.isNullOrBlank()) {
            val match = Regex("^bytes=(\\d*)-(\\d*)$", RegexOption.IGNORE_CASE)
                .matchEntire(range.trim())
            if (match == null) {
                descriptor.close()
                return rangeNotSatisfiable(total)
            }
            val first = match.groupValues[1]
            val last = match.groupValues[2]
            if (first.isBlank()) {
                val suffixLength = last.toLongOrNull() ?: 0L
                if (suffixLength <= 0L) {
                    descriptor.close()
                    return rangeNotSatisfiable(total)
                }
                start = (total - suffixLength).coerceAtLeast(0L)
            } else {
                start = first.toLongOrNull() ?: total
                end = last.toLongOrNull() ?: end
            }
            if (start >= total || end < start) {
                descriptor.close()
                return rangeNotSatisfiable(total)
            }
            end = end.coerceAtMost(total - 1L)
        }

        val length = end - start + 1L
        val source = descriptor.createInputStream()
        try {
            skipFully(source, start)
        } catch (error: Exception) {
            source.close()
            descriptor.close()
            throw error
        }
        val managedStream = object : FilterInputStream(source) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    runCatching { descriptor.close() }
                }
            }
        }

        val response = newFixedLengthResponse(
            if (range.isNullOrBlank()) Response.Status.OK else Response.Status.PARTIAL_CONTENT,
            mediaMimeType,
            managedStream,
            length
        )
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("Content-Length", length.toString())
        response.addHeader("Content-Disposition", "inline; filename=\"$originalFileName\"")
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("Connection", "close")

        // DLNA renderer capability/streaming headers used by XCast's local media server.
        response.addHeader("contentFeatures.dlna.org", DLNA_FEATURES)
        response.addHeader("TransferMode.DLNA.ORG", "Streaming")
        response.addHeader("RealTimeInfo.DLNA.ORG", "DLNA.ORG_TLAG=*")

        if (!range.isNullOrBlank()) {
            response.addHeader("Content-Range", "bytes $start-$end/$total")
        }
        return response
    }

    private fun rangeNotSatisfiable(total: Long): Response {
        val response = newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "")
        response.addHeader("Content-Range", "bytes */$total")
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("contentFeatures.dlna.org", DLNA_FEATURES)
        response.addHeader("TransferMode.DLNA.ORG", "Streaming")
        response.addHeader("RealTimeInfo.DLNA.ORG", "DLNA.ORG_TLAG=*")
        return response
    }

    private fun skipFully(input: InputStream, amount: Long) {
        var remaining = amount
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) throw IllegalStateException("Não foi possível posicionar o vídeo no trecho solicitado.")
                remaining--
            }
        }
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