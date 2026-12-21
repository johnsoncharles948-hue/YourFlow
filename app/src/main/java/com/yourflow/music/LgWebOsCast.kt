package com.yourflow.music

import android.content.Context
import android.net.wifi.WifiManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CompletableDeferred
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.security.cert.X509Certificate

data class WebOsCastDevice(val ip: String, val name: String)

object LgWebOsCast {
    private const val SSDP_ADDRESS = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val LG_SERVICE = "urn:lge-com:service:webos-second-screen:1"

    private fun bindToWifi(context: Context, socket: DatagramSocket) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val wifiNetwork: Network? = manager.allNetworks.firstOrNull { network ->
            manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        wifiNetwork?.bindSocket(socket)
    }

    suspend fun discover(context: Context): List<WebOsCastDevice> = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("YourFlowWebOsDiscovery")
        lock.setReferenceCounted(false)
        try {
            lock.acquire()
            val found = linkedMapOf<String, String>()
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.soTimeout = 350
                socket.bind(InetSocketAddress(0))
                bindToWifi(context, socket)
                val target = InetAddress.getByName(SSDP_ADDRESS)
                listOf(LG_SERVICE, "ssdp:all").forEach { searchTarget ->
                    val search = "M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "MX: 2\r\n" +
                        "ST: $searchTarget\r\n\r\n"
                    val packetBytes = search.toByteArray(Charsets.UTF_8)
                    socket.send(DatagramPacket(packetBytes, packetBytes.size, target, SSDP_PORT))
                }
                val deadline = System.currentTimeMillis() + 6500L
                val buffer = ByteArray(8192)
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val message = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val ip = packet.address.hostAddress ?: continue
                        if (message.contains("webos", true) || message.contains("lge", true)) {
                            val location = Regex("(?im)^LOCATION:\\s*(.+)$").find(message)?.groupValues?.get(1)?.trim()
                            val name = location?.let { fetchFriendlyName(it) } ?: "LG webOS TV"
                            found[ip] = name
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                    }
                }
            }
            found.map { WebOsCastDevice(it.key, it.value) }
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private fun fetchFriendlyName(location: String): String? {
        return try {
            val client = OkHttpClient.Builder().callTimeout(1800, TimeUnit.MILLISECONDS).build()
            client.newCall(Request.Builder().url(location).build()).execute().use { response ->
                val xml = response.body?.string().orEmpty()
                Regex("<friendlyName>(.*?)</friendlyName>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(xml)?.groupValues?.get(1)?.trim()
                    ?.replace("&amp;", "&")?.replace("&lt;", "<")?.replace("&gt;", ">")
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun play(
        context: Context,
        device: WebOsCastDevice,
        mediaUrl: String,
        title: String,
        mimeType: String,
        onStatus: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("yourflow_webos_pairing", Context.MODE_PRIVATE)
        val clientKey = prefs.getString(device.ip, null)
        val trustManager = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), java.security.SecureRandom())
        }
        val client = OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        val result = CompletableDeferred<Unit>()
        var registered = false
        var pairingPromptShown = false
        var webSocket: WebSocket? = null

        val manifest = JSONObject().apply {
            put("manifestVersion", 1)
            put("appVersion", "1.0")
            put("permissions", org.json.JSONArray().put("LAUNCH").put("LAUNCH_WEBAPP")
                .put("CONTROL_INPUT_MEDIA_PLAYBACK").put("READ_RUNNING_APPS").put("READ_INSTALLED_APPS"))
        }
        val registerPayload = JSONObject().apply {
            put("forcePairing", false)
            put("pairingType", "PROMPT")
            put("manifest", manifest)
            if (!clientKey.isNullOrBlank()) put("client-key", clientKey)
        }
        val listener = object : WebSocketListener() {
            override fun onOpen(socket: WebSocket, response: Response) {
                socket.send(JSONObject().put("type", "register").put("id", "register_0")
                    .put("payload", registerPayload).toString())
            }

            override fun onMessage(socket: WebSocket, text: String) {
                try {
                    val message = JSONObject(text)
                    val type = message.optString("type")
                    val payload = message.optJSONObject("payload") ?: JSONObject()
                    if (type == "response" && payload.optString("pairingType") == "PROMPT" && !pairingPromptShown) {
                        pairingPromptShown = true
                        onStatus("Aceite a solicitação de conexão que apareceu na televisão.")
                    }
                    if (type == "registered" && !registered) {
                        registered = true
                        val newKey = payload.optString("client-key")
                        if (newKey.isNotBlank()) prefs.edit().putString(device.ip, newKey).apply()
                        onStatus("Conectado à TV. Enviando o vídeo...")
                        val playPayload = JSONObject()
                            .put("target", mediaUrl)
                            .put("title", title)
                            .put("description", "Transmitido pelo YourFlow")
                            .put("mimeType", mimeType)
                        socket.send(JSONObject().put("type", "request").put("id", "play_video")
                            .put("uri", "ssap://media.viewer/open").put("payload", playPayload).toString())
                    } else if (message.optString("id") == "play_video") {
                        if (payload.optBoolean("returnValue", false)) {
                            result.complete(Unit)
                        } else {
                            val details = buildList {
                                val errorText = payload.optString("errorText")
                                val error = payload.optString("error")
                                val errorCode = payload.opt("errorCode")?.toString().orEmpty()
                                if (errorText.isNotBlank() && errorText != "null") add(errorText)
                                if (error.isNotBlank() && error != "null" && error != errorText) add(error)
                                if (errorCode.isNotBlank() && errorCode != "null") add("código $errorCode")
                            }.distinct().joinToString(" — ")
                            val diagnostic = if (details.isBlank()) payload.toString() else details
                            result.completeExceptionally(
                                IllegalStateException("A TV recusou a reprodução. Detalhe da LG: $diagnostic")
                            )
                        }
                    } else if (type == "error") {
                        val payloadError = payload.optString("errorText")
                        val messageError = message.optString("error")
                        val detail = listOf(payloadError, messageError)
                            .firstOrNull { it.isNotBlank() && it != "null" }
                            ?: message.toString()
                        result.completeExceptionally(IllegalStateException("Falha na comunicação com a TV: $detail"))
                    }
                } catch (error: Exception) {
                    result.completeExceptionally(error)
                }
            }

            override fun onMessage(socket: WebSocket, bytes: ByteString) {
                onMessage(socket, bytes.utf8())
            }

            override fun onFailure(socket: WebSocket, t: Throwable, response: Response?) {
                result.completeExceptionally(t)
            }

            override fun onClosed(socket: WebSocket, code: Int, reason: String) {
                if (!result.isCompleted) result.completeExceptionally(IllegalStateException("A TV encerrou a conexão."))
            }
        }

        try {
            onStatus("Conectando à ${device.name}...")
            webSocket = client.newWebSocket(
                Request.Builder().url("wss://${device.ip}:3001/").build(),
                listener
            )
            withTimeout(60000L) { result.await() }
        } finally {
            webSocket?.close(1000, "YourFlow cast complete")
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
