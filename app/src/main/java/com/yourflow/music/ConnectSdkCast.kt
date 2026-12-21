package com.yourflow.music

import android.content.Context
import com.connectsdk.core.MediaInfo
import com.connectsdk.device.ConnectableDevice
import com.connectsdk.discovery.DiscoveryManager
import com.connectsdk.discovery.DiscoveryManagerListener
import com.connectsdk.service.capability.MediaPlayer
import com.connectsdk.service.command.ServiceCommandError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicReference

/**
 * TV discovery/playback adapter based on Connect SDK.
 *
 * DiscoveryManager is a process-wide singleton. Keep discovery running after the
 * first start instead of repeatedly stopping its providers after each scan.
 */
data class ConnectSdkTv(val device: ConnectableDevice) {
    val name: String get() = device.friendlyName?.takeIf { it.isNotBlank() } ?: "TV / dispositivo"
    val ip: String get() = device.ipAddress.orEmpty()
}

object ConnectSdkCast {
    @Volatile private var initialized = false
    @Volatile private var discoveryStarted = false

    @Synchronized
    private fun manager(context: Context): DiscoveryManager {
        if (!initialized) {
            DiscoveryManager.init(context.applicationContext)
            val discovery = DiscoveryManager.getInstance()
            discovery.setPairingLevel(DiscoveryManager.PairingLevel.ON)
            initialized = true
        }
        return DiscoveryManager.getInstance()
    }

    suspend fun discover(context: Context): List<ConnectSdkTv> {
        val discovery = withContext(Dispatchers.Main.immediate) {
            manager(context)
        }
        val discoveryError = AtomicReference<String?>(null)
        val listener = object : DiscoveryManagerListener {
            override fun onDeviceAdded(manager: DiscoveryManager, device: ConnectableDevice) = Unit
            override fun onDeviceUpdated(manager: DiscoveryManager, device: ConnectableDevice) = Unit
            override fun onDeviceRemoved(manager: DiscoveryManager, device: ConnectableDevice) = Unit
            override fun onDiscoveryFailed(manager: DiscoveryManager, error: ServiceCommandError) {
                discoveryError.compareAndSet(null, error.message ?: "Falha na descoberta de dispositivos.")
            }
        }

        // Connect SDK dispatches provider startup through its UI-thread utility.
        // Register/start on Main, but keep the scan wait and snapshot off the UI.
        withContext(Dispatchers.Main.immediate) {
            discovery.addListener(listener)
            if (!discoveryStarted) {
                discovery.start()
                discoveryStarted = true
            }
        }

        return try {
            withContext(Dispatchers.IO) { delay(6000L) }
            withContext(Dispatchers.IO) {
                discovery.compatibleDevices.values
                    .filter { it.hasCapability(MediaPlayer.Play_Video) || it.hasCapability(MediaPlayer.Display_Video) }
                    .distinctBy { (it.ipAddress ?: it.friendlyName ?: it.hashCode().toString()).lowercase() }
                    .map { ConnectSdkTv(it) }
                    .sortedBy { it.name.lowercase() }
            }
        } catch (error: Exception) {
            throw error
        } finally {
            // Do not call DiscoveryManager.stop() here: it is a shared singleton,
            // and stopping its providers during every picker close can stall other
            // discovery work. Only detach this screen's listener.
            withContext(Dispatchers.Main.immediate) {
                discovery.removeListener(listener)
            }
        }
    }

    suspend fun play(
        device: ConnectSdkTv,
        mediaUrl: String,
        mimeType: String,
        title: String,
        posterUrl: String? = null
    ) = withContext(Dispatchers.Main) {
        val mediaPlayer = device.device.getMediaPlayer()
            ?: throw IllegalStateException("A TV foi encontrada, mas não anunciou suporte à reprodução de vídeo.")
        val builder = MediaInfo.Builder(mediaUrl, mimeType)
            .setTitle(title)
            .setDescription("Transmitido pelo YourFlow")
        posterUrl?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { builder.setIcon(it) }
        val mediaInfo = builder.build()

        device.device.connect()
        withTimeout(60000L) {
            kotlinx.coroutines.suspendCancellableCoroutine<Unit> { continuation ->
                mediaPlayer.playMedia(mediaInfo, false, object : MediaPlayer.LaunchListener {
                    override fun onSuccess(result: MediaPlayer.MediaLaunchObject?) {
                        if (continuation.isActive) continuation.resumeWith(Result.success(Unit))
                    }

                    override fun onError(error: ServiceCommandError) {
                        if (continuation.isActive) {
                            continuation.resumeWith(Result.failure(
                                IllegalStateException(error.message ?: "A TV recusou a reprodução pelo Connect SDK.")
                            ))
                        }
                    }
                })
            }
        }
    }
}
