package com.yourflow.music
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.widget.RemoteViews
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors

class YourFlowWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) { refresh(context) }
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == ACTION_REFRESH) { refresh(context); return }
        if (action != null && action in CONTROL_ACTIONS) {
            val pending = goAsync()
            val token = SessionToken(context, ComponentName(context, MusicService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            future.addListener({
                try {
                    val controller = future.get()
                    when (action) {
                        ACTION_PREVIOUS -> if (controller.mediaItemCount > 0) controller.seekToPreviousMediaItem()
                        ACTION_PLAY_PAUSE -> if (controller.isPlaying) controller.pause() else controller.play()
                        ACTION_NEXT -> if (controller.mediaItemCount > 0) controller.seekToNextMediaItem()
                        ACTION_FAVORITE -> toggleFavorite(context, controller.currentMediaItem?.mediaId)
                    }
                    controller.release()
                    refresh(context)
                } catch (_: Exception) { refresh(context) }
                finally { pending.finish() }
            }, MoreExecutors.directExecutor())
            return
        }
        super.onReceive(context, intent)
    }
    companion object {
        private const val ACTION_REFRESH = "com.yourflow.music.WIDGET_REFRESH"
        private const val ACTION_PREVIOUS = "com.yourflow.music.WIDGET_PREVIOUS"
        private const val ACTION_PLAY_PAUSE = "com.yourflow.music.WIDGET_PLAY_PAUSE"
        private const val ACTION_NEXT = "com.yourflow.music.WIDGET_NEXT"
        private const val ACTION_FAVORITE = "com.yourflow.music.WIDGET_FAVORITE"
        private const val PREFS = "yourflow_data"
        private val CONTROL_ACTIONS = setOf(ACTION_PREVIOUS, ACTION_PLAY_PAUSE, ACTION_NEXT, ACTION_FAVORITE)
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, YourFlowWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val token = SessionToken(context, ComponentName(context, MusicService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            future.addListener({
                try {
                    val controller = future.get()
                    val views = buildViews(context, controller)
                    ids.forEach { manager.updateAppWidget(it, views) }
                    controller.release()
                } catch (_: Exception) {
                    val views = emptyViews(context)
                    ids.forEach { manager.updateAppWidget(it, views) }
                }
            }, MoreExecutors.directExecutor())
        }
        private fun buildViews(context: Context, controller: MediaController): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_music_player)
            val item = controller.currentMediaItem
            views.setTextViewText(R.id.widget_title, item?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() } ?: "YourFlow")
            views.setTextViewText(R.id.widget_artist, item?.mediaMetadata?.artist?.toString()?.takeIf { it.isNotBlank() } ?: "Escolha uma música")
            views.setImageViewResource(R.id.widget_play_pause, if (controller.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
            val id = item?.mediaId?.toLongOrNull()
            val favorites = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("favorite_song_ids", emptySet()).orEmpty()
            views.setImageViewResource(R.id.widget_favorite, if (id != null && id.toString() in favorites) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off)
            val artwork = id?.let { loadArtwork(context, it) }
            if (artwork != null) views.setImageViewBitmap(R.id.widget_artwork, artwork)
            else views.setImageViewResource(R.id.widget_artwork, android.R.drawable.ic_menu_gallery)
            attachActions(context, views)
            return views
        }
        private fun emptyViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_music_player)
            views.setTextViewText(R.id.widget_title, "YourFlow")
            views.setTextViewText(R.id.widget_artist, "Abra o app para tocar")
            views.setImageViewResource(R.id.widget_play_pause, android.R.drawable.ic_media_play)
            views.setImageViewResource(R.id.widget_artwork, android.R.drawable.ic_menu_gallery)
            views.setImageViewResource(R.id.widget_favorite, android.R.drawable.btn_star_big_off)
            attachActions(context, views)
            return views
        }
        private fun attachActions(context: Context, views: RemoteViews) {
            views.setOnClickPendingIntent(R.id.widget_previous, actionPendingIntent(context, ACTION_PREVIOUS, 1))
            views.setOnClickPendingIntent(R.id.widget_play_pause, actionPendingIntent(context, ACTION_PLAY_PAUSE, 2))
            views.setOnClickPendingIntent(R.id.widget_next, actionPendingIntent(context, ACTION_NEXT, 3))
            views.setOnClickPendingIntent(R.id.widget_favorite, actionPendingIntent(context, ACTION_FAVORITE, 4))
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
                val open = PendingIntent.getActivity(context, 5, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                views.setOnClickPendingIntent(R.id.widget_artwork, open)
            }
        }
        private fun actionPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, YourFlowWidgetProvider::class.java).setAction(action)
            return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        private fun toggleFavorite(context: Context, rawId: String?) {
            val id = rawId?.toLongOrNull() ?: return
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val updated = prefs.getStringSet("favorite_song_ids", emptySet()).orEmpty().toMutableSet()
            if (!updated.add(id.toString())) updated.remove(id.toString())
            prefs.edit().putStringSet("favorite_song_ids", updated).apply()
        }
        private fun loadArtwork(context: Context, songId: Long) = runCatching {
            val songUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, songId)
            val albumId = context.contentResolver.query(songUri, arrayOf(MediaStore.Audio.Media.ALBUM_ID), null, null, null)?.use {
                if (it.moveToFirst()) it.getLong(0) else null
            } ?: return@runCatching null
            val artUri = Uri.parse("content://media/external/audio/albumart/$albumId")
            context.contentResolver.openInputStream(artUri)?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }
}