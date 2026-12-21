package com.yourflow.music

import android.content.ContentResolver
import android.net.Uri
import fi.iki.elonen.NanoHTTPD
import java.io.InputStream
import java.net.NetworkInterface
import java.util.Collections

class HttpVideoServer(
    private val resolver: ContentResolver,
    private val videoUri: Uri,
    private val title: String
) : NanoHTTPD(8080) {

    override fun serve(session: IHTTPSession): Response {
        return try {
            when (session.uri) {
                "/" -> newFixedLengthResponse(
                    Response.Status.OK,
                    "text/html; charset=utf-8",
                    htmlPage()
                )
                "/video" -> serveVideo(session)
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
            }
        } catch (error: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain", error.message ?: "Stream error")
        }
    }

    private fun htmlPage(): String {
        val safeTitle = title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        return """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"><title>$safeTitle</title><style>html,body{margin:0;background:#000;color:#fff;height:100%;font-family:Arial}main{height:100%;display:flex;flex-direction:column;justify-content:center}h3{text-align:center;font-size:16px}video{width:100%;max-height:90vh;background:#000}</style></head><body><main><h3>$safeTitle</h3><video controls autoplay playsinline src="/video"></video></main></body></html>"""
    }

    private fun serveVideo(session: IHTTPSession): Response {
        val descriptor = resolver.openAssetFileDescriptor(videoUri, "r")
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Video unavailable")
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
                    return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "")
                }
                end = end.coerceAtMost(total - 1)
            }
        }
        val length = if (total > 0) end - start + 1 else descriptor.length
        val input: InputStream = descriptor.createInputStream()
        var remaining = start
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) break
            remaining -= skipped
        }
        val response = newFixedLengthResponse(
            if (range.isNullOrBlank()) Response.Status.OK else Response.Status.PARTIAL_CONTENT,
            "video/mp4",
            input,
            length
        )
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("Content-Range", "bytes $start-$end/$total")
        response.addHeader("Cache-Control", "no-store")
        return response
    }

    fun shareUrl(): String {
        val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan", true)) 0 else 1 }
        val ip = interfaces.asSequence()
            .flatMap { Collections.list(it.inetAddresses).asSequence() }
            .firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress ?: throw IllegalStateException("Não foi possível identificar o IP do Wi-Fi.")
        return "http://$ip:$listeningPort/"
    }
}
