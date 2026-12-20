package com.yourflow.music

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

class MusicService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var equalizer: Equalizer? = null
    private var player: ExoPlayer? = null
    private val widgetListener = object : androidx.media3.common.Player.Listener {
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) = notifyWidget()
        override fun onIsPlayingChanged(isPlaying: Boolean) = notifyWidget()
        override fun onPlaybackStateChanged(playbackState: Int) = notifyWidget()
    }
    private fun notifyWidget() {
        sendBroadcast(Intent("com.yourflow.music.WIDGET_REFRESH").setPackage(packageName))
    }
    private val sleepHandler = Handler(Looper.getMainLooper())
    private var sleepEndsAt = 0L
    private val sleepTick = object : Runnable { override fun run() { val p=player ?: return; val left=sleepEndsAt-System.currentTimeMillis(); if(left<=0L){p.pause();p.volume=1f;sleepEndsAt=0L}else{p.volume=if(left<=15000L)(left/15000f).coerceIn(0f,1f) else 1f;sleepHandler.postDelayed(this,250L)} } }

    private val eqReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when(intent?.action) {
                "com.yourflow.music.START_SLEEP_TIMER" -> { val ms=intent.getLongExtra("duration_ms",0L); sleepHandler.removeCallbacks(sleepTick); sleepEndsAt=System.currentTimeMillis()+ms; if(ms>0L) sleepHandler.post(sleepTick) }
                "com.yourflow.music.CANCEL_SLEEP_TIMER" -> { sleepHandler.removeCallbacks(sleepTick); sleepEndsAt=0L; player?.volume=1f }
                else -> { val band=intent?.getIntExtra("band",-1) ?: -1; val level=intent?.getIntExtra("level",0) ?: 0; val eq=equalizer ?: return; if(band in 0 until eq.numberOfBands.toInt()){val range=eq.bandLevelRange;eq.setBandLevel(band.toShort(),level.coerceIn(range[0].toInt(),range[1].toInt()).toShort())} }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this).build()
        mediaSession = MediaSession.Builder(this, player!!).build()
        player?.addListener(widgetListener)
        runCatching { equalizer = Equalizer(0, player!!.audioSessionId).apply { enabled = true } }
        val filter = IntentFilter("com.yourflow.music.SET_EQ").apply { addAction("com.yourflow.music.START_SLEEP_TIMER"); addAction("com.yourflow.music.CANCEL_SLEEP_TIMER") }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(eqReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(eqReceiver, filter)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onDestroy() {
        runCatching { unregisterReceiver(eqReceiver) }
        sleepHandler.removeCallbacks(sleepTick)
        player?.removeListener(widgetListener)
        equalizer?.release()
        equalizer = null
        mediaSession?.run {
            player?.release()
            release()
        }
        mediaSession = null
        player = null
        super.onDestroy()
    }
}
