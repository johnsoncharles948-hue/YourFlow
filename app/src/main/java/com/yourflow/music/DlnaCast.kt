package com.yourflow.music

import android.content.Context
import android.net.wifi.WifiManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.net.HttpURLConnection
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

data class DlnaCastDevice(val ip: String, val name: String, val controlUrl: String, val serviceType: String)

object DlnaCast {
    private const val SSDP_GROUP = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
    private const val DLNA_FLAGS = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"

    suspend fun discover(context: Context): List<DlnaCastDevice> = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("YourFlowDlnaDiscovery")
        lock.setReferenceCounted(false)
        val found = linkedMapOf<String, DlnaCastDevice>()
        try {
            lock.acquire()
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.soTimeout = 500
                socket.bind(InetSocketAddress(0))
                val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val wifiNetwork = connectivity.allNetworks.firstOrNull { network ->
                    connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                }
                wifiNetwork?.bindSocket(socket)
                val group = InetAddress.getByName(SSDP_GROUP)
                listOf("ssdp:all", MEDIA_RENDERER, AV_TRANSPORT).forEach { target ->
                    val message = "M-SEARCH * HTTP/1.1\r\nHOST: $SSDP_GROUP:$SSDP_PORT\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $target\r\n\r\n"
                    val bytes = message.toByteArray(Charsets.UTF_8)
                    socket.send(DatagramPacket(bytes, bytes.size, group, SSDP_PORT))
                }
                val deadline = System.currentTimeMillis() + 6500L
                val buffer = ByteArray(16 * 1024)
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val response = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val location = Regex("(?im)^LOCATION:\\s*(.+)$").find(response)?.groupValues?.get(1)?.trim() ?: continue
                        val ip = packet.address.hostAddress ?: continue
                        if (!found.containsKey(ip)) parseRenderer(location, ip)?.let { found[ip] = it }
                    } catch (_: java.net.SocketTimeoutException) {
                    } catch (_: Exception) {
                    }
                }
            }
        } finally {
            if (lock.isHeld) lock.release()
        }
        found.values.toList()
    }

    private fun parseRenderer(location: String, ip: String): DlnaCastDevice? {
        val connection = URL(location).openConnection() as HttpURLConnection
        connection.connectTimeout = 2500
        connection.readTimeout = 2500
        val xml = try { connection.inputStream.bufferedReader().use { it.readText() } } finally { connection.disconnect() }
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        val services = document.getElementsByTagNameNS("*", "service")
        var serviceType: String? = null
        var control: String? = null
        for (i in 0 until services.length) {
            val service = services.item(i) as? Element ?: continue
            val type = service.getElementsByTagNameNS("*", "serviceType").item(0)?.textContent?.trim()
            if (type == AV_TRANSPORT || type?.startsWith("urn:schemas-upnp-org:service:AVTransport:") == true) {
                serviceType = type
                control = service.getElementsByTagNameNS("*", "controlURL").item(0)?.textContent?.trim()
                break
            }
        }
        if (serviceType.isNullOrBlank() || control.isNullOrBlank()) return null
        val name = document.getElementsByTagNameNS("*", "friendlyName").item(0)?.textContent?.trim()?.takeIf { it.isNotBlank() } ?: "TV / Media Renderer"
        val base = document.getElementsByTagNameNS("*", "URLBase").item(0)?.textContent?.trim()
        val controlUrl = URL(URL(if (!base.isNullOrBlank()) base else location), control).toString()
        return DlnaCastDevice(ip, name, controlUrl, serviceType)
    }

    suspend fun play(context: Context, device: DlnaCastDevice, mediaUri: Uri, mediaUrl: String, title: String, mimeType: String) = withContext(Dispatchers.IO) {
        val size = context.contentResolver.openAssetFileDescriptor(mediaUri, "r")?.use { afd ->
            afd.length.takeIf { it > 0L }
        } ?: context.contentResolver.openFileDescriptor(mediaUri, "r")?.use { pfd ->
            pfd.statSize.takeIf { it > 0L }
        } ?: -1L
        val protocolInfo = "http-get:*:$mimeType:$DLNA_FLAGS"
        val didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:sec=\"http://www.sec.co.kr/\" xmlns:pv=\"http://www.pv.com/pvns/\">" +
            "<item id=\"1000\" parentID=\"0\" restricted=\"1\"><dc:title>${xmlEscape(title)}</dc:title><dc:description>${xmlEscape(title)}</dc:description><upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"$protocolInfo\"${if (size > 0) " size=\"$size\"" else ""}>${xmlEscape(mediaUrl)}</res></item></DIDL-Lite>"
        val metadata = xmlEscape(didl)
        val setUriBody = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:SetAVTransportURI xmlns:u=\"${device.serviceType}\"><InstanceID>0</InstanceID><CurrentURI>${xmlEscape(mediaUrl)}</CurrentURI><CurrentURIMetaData>$metadata</CurrentURIMetaData></u:SetAVTransportURI></s:Body></s:Envelope>"
        soap(device, "SetAVTransportURI", setUriBody)
        val playBody = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:Play xmlns:u=\"${device.serviceType}\"><InstanceID>0</InstanceID><Speed>1</Speed></u:Play></s:Body></s:Envelope>"
        soap(device, "Play", playBody)
    }

    private fun soap(device: DlnaCastDevice, action: String, body: String) {
        val connection = URL(device.controlUrl).openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 12000
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        connection.setRequestProperty("SOAPAction", "\"${device.serviceType}#$action\"")
        connection.setRequestProperty("Connection", "close")
        try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val description = Regex("<(?:\\w+:)?errorDescription>(.*?)</(?:\\w+:)?errorDescription>", RegexOption.DOT_MATCHES_ALL).find(response)?.groupValues?.get(1)
                    ?.replace(Regex("<[^>]+>"), "")?.trim()
                val upnpCode = Regex("<(?:\\w+:)?errorCode>(.*?)</(?:\\w+:)?errorCode>", RegexOption.DOT_MATCHES_ALL).find(response)?.groupValues?.get(1)
                val detail = buildList {
                    add("ação $action")
                    add("HTTP $code")
                    if (!upnpCode.isNullOrBlank()) add("UPnP $upnpCode")
                    if (!description.isNullOrBlank()) add(description)
                    if (description.isNullOrBlank() && response.isNotBlank()) add(response.take(700).replace(Regex("\\s+"), " "))
                }.joinToString(" — ")
                throw IllegalStateException("Falha no envio DLNA: $detail")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun xmlEscape(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
}
