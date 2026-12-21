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

/**
 * TV discovery/playback adapter based on the same Connect SDK architecture used by XCast.
 * Connect SDK combines protocols discovered for one physical TV and selects the
 * appropriate MediaPlayer service (including DLNA delegation on supported LG webOS TVs).
 */
data class ConnectSdkTv(val device: ConnectableDevice) {
    val name: String get() = device.friendlyName?.takeIf { it.isNotBlank() } ?: "TV / dispositivo"
    val ip: String get() = device.ipAddress.orEmpty()
}

object ConnectSdkCast {
    @Volatile private var initialized = false

    @Synchronized
    private fun manager(context: Context): DiscoveryManager {
        if (!initialized) {
            DiscoveryManager.init(context.applicationContext)
            val discovery = DiscoveryManager.getInstance()
            // Essential: merge webOS and DLNA services discovered at the same TV/IP.
            discovery.setServiceIntegration(true)
            discovery.setPairingLevel(DiscoveryManager.PairingLevel.ON)
            initialized = true
        }
        return DiscoveryManager.getInstance()
    }

    suspend fun discover(context: Context): List<ConnectSdkTv> = withContext(Dispatchers.IO) {
        val discovery = manager(context)
        val listener = object : DiscoveryManagerListener {
            override fun onDeviceAdded(manager: DiscoveryManager, device: ConnectableDevice) = Unit
            override fun onDeviceUpdated(manager: DiscoveryManager, device: ConnectableDevice) = Unit
            override fun onDeviceRemoved(manager: DiscoveryManager, device: ConnectableDevice) = Unit
            override fun onDiscoveryFailed(manager: DiscoveryManager, error: ServiceCommandError) = Unit
        }
        discovery.addListener(listener)
        try {
            discovery.start()
            // Allow SSDP, webOS and other registered discovery providers to report devices.
            delay(8000)
            discovery.compatibleDevices.values
                .filter { it.hasCapability(MediaPlayer.Play_Video) || it.hasCapability(MediaPlayer.Display_Video) }
                .distinctBy { (it.ipAddress ?: it.friendlyName ?: it.hashCode().toString()).lowercase() }
                .map { ConnectSdkTv(it) }
                .sortedBy { it.name.lowercase() }
        } finally {
            discovery.removeListener(listener)
            discovery.stop()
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
                continuation.invokeOnCancellation { runCatching { mediaPlayer } }
            }
        }
    }
}
