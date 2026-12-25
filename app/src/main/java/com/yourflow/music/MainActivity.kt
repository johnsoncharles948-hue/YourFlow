package com.yourflow.music

import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.util.LruCache
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import kotlin.math.abs
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.random.Random
import androidx.compose.runtime.produceState

private const val PREFS = "yourflow_data"
private val artworkCache = LruCache<Long, Bitmap>(48)
data class PlaybackHistory(val songId: Long, val lastPlayed: Long, val positionMs: Long, val durationMs: Long)
data class Song(val id: Long, val title: String, val artist: String, val album: String, val uri: Uri, val albumId: Long, val albumArtist: String = "")
data class LyricLine(val timeMs: Long, val text: String)
data class ListeningEvent(val songId: Long, val timestamp: Long)
data class NewsItem(val title:String,val link:String,val summary:String,val date:String)

private fun primaryArtistName(rawArtist: String): String {
    val cleaned = rawArtist.trim()
    if (cleaned.isBlank()) return "Artista desconhecido"
    val primary = cleaned.split(
        Regex("(?i)\\s+(?:feat(?:uring)?\\.?|ft\\.?)\\s+|\\s+with\\s+|\\s*[,;]\\s*")
    ).firstOrNull()?.trim().orEmpty()
    return primary.ifBlank { cleaned }
}

class MainActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private var libraryRefreshToken by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        libraryRefreshToken++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = SessionToken(this, ComponentName(this, MusicService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener({ runCatching { controller = future.get() } }, MoreExecutors.directExecutor())
        setContent { YourFlowApp() }
    }
    override fun onDestroy() { controller?.release(); controller = null; super.onDestroy() }

    @Composable
    private fun YourFlowApp() {
        var songs by remember { mutableStateOf(emptyList<Song>()) }
        var history by remember { mutableStateOf(readHistory()) }
        val continueSongs = remember(songs, history) { buildContinueListening(songs, history) }
        val artistGroups = remember(songs) { songs.groupBy { primaryArtistName(it.albumArtist.ifBlank { it.artist }) }.toSortedMap(String.CASE_INSENSITIVE_ORDER) }
        var selected by remember { mutableStateOf<Song?>(null) }
        var miniPlayerDismissed by remember { mutableStateOf(false) }
        var showQuickMenu by remember { mutableStateOf(false) }
        var tab by remember { mutableStateOf("Músicas") }
        var selectedArtist by remember { mutableStateOf<String?>(null) }
        var hasPermission by remember { mutableStateOf(false) }
        var playlists by remember { mutableStateOf(readPlaylists()) }
        var showCreate by remember { mutableStateOf(false) }
        var playlistName by remember { mutableStateOf("") }
        var showRenamePlaylist by remember { mutableStateOf(false) }
        var renamePlaylistName by remember { mutableStateOf("") }
        var showDeletePlaylist by remember { mutableStateOf(false) }
        var addSongTarget by remember { mutableStateOf<Song?>(null) }
        var selectedPlaylist by remember { mutableStateOf<String?>(null) }
        var playlistSearch by remember { mutableStateOf("") }
        var showPlaylistSearch by remember { mutableStateOf(false) }
        var playlistSort by remember { mutableStateOf("Personalizada") }
        var showAddSongs by remember { mutableStateOf(false) }
        var pendingPlaylistSongs by remember { mutableStateOf(setOf<Long>()) }
        var playCounts by remember { mutableStateOf(readPlayCounts()) }
        var favorites by remember { mutableStateOf(readFavorites()) }
        val toggleFavorite: (Long) -> Unit = { id ->
            val updatedFavorites = if (id in favorites) favorites - id else favorites + id
            favorites = updatedFavorites
            saveFavorites(updatedFavorites)
            val updatedPlaylists = playlists.toMutableMap()
            updatedPlaylists["Favoritos"] = if (id in updatedFavorites) {
                (updatedPlaylists["Favoritos"].orEmpty() + id).distinct()
            } else {
                updatedPlaylists["Favoritos"].orEmpty().filterNot { it == id }
            }
            playlists = updatedPlaylists
            savePlaylists(updatedPlaylists)
        }
        var listeningEvents by remember { mutableStateOf(readListeningEvents()) }
        var newsItems by remember { mutableStateOf(emptyList<NewsItem>()) }
        var newsLoading by remember { mutableStateOf(false) }
        var newsRefresh by remember { mutableIntStateOf(0) }
        var showSleepDialog by remember { mutableStateOf(false) }
        var sleepMinutes by remember { mutableIntStateOf(30) }
        var customSleep by remember { mutableStateOf(false) }
        var sleepHours by remember { mutableIntStateOf(1) }
        var sleepExtraMinutes by remember { mutableIntStateOf(0) }
        var showDeleteDuplicates by remember { mutableStateOf(false) }
        var pendingDeleteIds by remember { mutableStateOf(emptyList<Long>()) }
        val duplicateGroups = remember(songs) { songs.groupBy { normalizeDuplicateKey(it.title,it.artist,it.album) }.values.filter { it.size>1 } }
        var showLyrics by remember { mutableStateOf(false) }
        var lyricText by remember { mutableStateOf("Buscando letra automaticamente...") }
        var lyricsLoading by remember { mutableStateOf(false) }
        var showFullLyrics by remember { mutableStateOf(false) }
        var showPasteLyrics by remember { mutableStateOf(false) }
        var showLyricsBrowser by remember { mutableStateOf(false) }
        var pastedLyrics by remember { mutableStateOf("") }
        var lyricLines by remember { mutableStateOf(emptyList<LyricLine>()) }
        var currentLyric by remember { mutableStateOf(0) }
        var position by remember { mutableLongStateOf(0L) }
        var showEq by remember { mutableStateOf(false) }
        var eqBands by remember { mutableStateOf(listOf(0,0,0,0,0)) }
        var playing by remember { mutableStateOf(false) }
        var showNowPlaying by remember { mutableStateOf(false) }
        var searchQuery by remember { mutableStateOf("") }
        val filteredSongs = remember(songs, searchQuery) { songs.filter { it.title.contains(searchQuery,true) || it.artist.contains(searchQuery,true) || it.album.contains(searchQuery,true) } }
        var selectedFolders by remember { mutableStateOf(readMusicFolders()) }
        val deleteRequestLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result -> if (result.resultCode == android.app.Activity.RESULT_OK) songs = loadSongs(selectedFolders.keys) }
        var duration by remember { mutableLongStateOf(0L) }
        var shuffle by remember { mutableStateOf(false) }
        var repeatMode by remember { mutableIntStateOf(0) }
        val skipNextTrack = {
            controller?.let { c -> if (c.hasNextMediaItem()) c.seekToNextMediaItem() }
        }
        val skipPreviousTrack = {
            controller?.let { c ->
                val index = c.currentMediaItemIndex
                if (index > 0) c.seekTo(index - 1, 0L) else c.seekTo(0L)
            }
        }
        val startSong: (Song) -> Unit = { song ->
            playSong(song, songs); selected = song; history = readHistory(); playCounts = readPlayCounts(); playing = true; miniPlayerDismissed = false; showNowPlaying = true
        }
        val startPlaylist: (String, List<Long>) -> Unit = { name, ids ->
            val first = ids.firstNotNullOfOrNull { id -> songs.firstOrNull { it.id == id } }
            if (first != null) { playPlaylist(name, ids, songs); selected = first; history = readHistory(); playCounts = readPlayCounts(); playing = true; miniPlayerDismissed = false; showNowPlaying = true }
        }
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasPermission = granted
        }
        val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                val documentId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
                if (documentId != null) {
                    val relativePath = documentId.substringAfter(':', "").trim('/').let { if (it.isEmpty()) "" else "$it/" }
                    val updated = selectedFolders + (relativePath to uri.toString())
                    selectedFolders = updated
                    saveMusicFolders(updated)
                }
            }
        }
        val lrcLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                val raw = runCatching { contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: "" }.getOrDefault("")
                lyricLines = parseLrc(raw); lyricText = if (lyricLines.isEmpty()) raw else ""; showFullLyrics = true
                selected?.let { song -> getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("lyrics_cache_${song.id}", JSONObject().put("syncedLyrics",raw).put("plainLyrics",if(lyricLines.isEmpty()) raw else "").toString()).apply() }
            }
        }
        LaunchedEffect(Unit) {
            hasPermission = ContextCompat.checkSelfPermission(this@MainActivity, permission) == PackageManager.PERMISSION_GRANTED
        }
        LaunchedEffect(tab, newsRefresh) {
            if (tab == "News") {
                newsLoading = true
                newsItems = withContext(Dispatchers.IO) { fetchMusicNews() }
                newsLoading = false
            }
        }
        LaunchedEffect(selectedFolders, hasPermission, libraryRefreshToken) {
            if (hasPermission) {
                val loaded = withContext(Dispatchers.IO) { loadSongs(selectedFolders.keys) }
                songs = loaded
            }
        }
        DisposableEffect(controller, songs) {
            val c = controller
            val listener = object : androidx.media3.common.Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val mediaId = mediaItem?.mediaId?.toLongOrNull()
                    val uri = mediaItem?.localConfiguration?.uri
                    val title = mediaItem?.mediaMetadata?.title?.toString()
                    val artist = mediaItem?.mediaMetadata?.artist?.toString()
                    val current = mediaId?.let { id -> songs.firstOrNull { it.id == id } }
                        ?: songs.firstOrNull { it.uri == uri }
                        ?: songs.firstOrNull { it.title == title && it.artist == artist }
                    if (current != null) {
                        selected = current
                        recordHistoryStart(current)
                        incrementPlayCount(current)
                        recordListeningEvent(current)
                        listeningEvents = readListeningEvents()
                        history = readHistory()
                        playCounts = readPlayCounts()
                        miniPlayerDismissed = false
                    }
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            }
            c?.addListener(listener)
            c?.currentMediaItem?.let { item ->
                val mediaId = item.mediaId.toLongOrNull()
                val uri = item.localConfiguration?.uri
                val title = item.mediaMetadata.title?.toString()
                val artist = item.mediaMetadata.artist?.toString()
                (mediaId?.let { id -> songs.firstOrNull { it.id == id } }
                    ?: songs.firstOrNull { it.uri == uri }
                    ?: songs.firstOrNull { it.title == title && it.artist == artist })?.let { selected = it }
            }
            onDispose { c?.removeListener(listener) }
        }
        LaunchedEffect(miniPlayerDismissed) {
            if (miniPlayerDismissed) {
                delay(300)
                selected = null
                position = 0L
                duration = 0L
            }
        }
        LaunchedEffect(selected?.id) {
            val track = selected
            if (track != null) {
                lyricsLoading = true
                lyricText = "Buscando letra automaticamente..."
                lyricLines = emptyList()
                currentLyric = 0
                val cacheKey = "lyrics_cache_" + track.id
                val cached = getSharedPreferences(PREFS, MODE_PRIVATE).getString(cacheKey, null)
                val result = if (cached != null) {
                    withContext(Dispatchers.IO) { runCatching { JSONObject(cached) }.getOrNull() }
                } else {
                    delay(250)
                    fetchLyrics(track, controller?.duration?.coerceAtLeast(0L) ?: 0L)
                }
                if (selected?.id == track.id) {
                    val synced = result?.optString("syncedLyrics").orEmpty()
                    val plain = result?.optString("plainLyrics").orEmpty()
                    lyricLines = parseLrc(synced)
                    lyricText = when {
                        lyricLines.isNotEmpty() -> ""
                        plain.isNotBlank() -> plain
                        result?.optBoolean("instrumental", false) == true -> "Esta faixa é instrumental."
                        else -> "Letra não encontrada. Verifique sua conexão e tente novamente."
                    }
                    if (cached == null && result != null) {
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(cacheKey, result.toString()).apply()
                    }
                }
                lyricsLoading = false
            } else {
                lyricLines = emptyList()
                lyricText = "Nenhuma música selecionada."
                lyricsLoading = false
            }
        }
        LaunchedEffect(selected, playing) {
            var lastHistorySave = System.currentTimeMillis()
            while (selected != null) {
                val c = controller
                if (c != null) {
                    position = c.currentPosition.coerceAtLeast(0L)
                    duration = c.duration.coerceAtLeast(0L)
                    playing = c.isPlaying
                    val index = lyricLines.indexOfLast { it.timeMs <= position }
                    if (index >= 0) currentLyric = index
                    val now = System.currentTimeMillis()
                    if (now - lastHistorySave >= 15000L) {
                        updateHistoryProgress(selected!!, position, duration)
                        if (c.isPlaying) addListeningTime(15000L)
                        lastHistorySave = now
                    }
                }
                delay(800)
            }
        }
        MaterialTheme(colorScheme = darkColorScheme(primary=Color(0xFFB58CFF), secondary=Color(0xFF9D70F5), background=Color(0xFF08080D), surface=Color(0xFF15151E))) {
            Surface(Modifier.fillMaxSize(), color=Color(0xFF08080D)) {
                Column(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=18.dp)) {
                    Spacer(Modifier.height(22.dp))
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Column {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("Your", color=Color.White, fontSize=31.sp, fontWeight=FontWeight.Light, letterSpacing=(-1).sp)
                                Text("Flow", color=Color(0xFFB58CFF), fontSize=31.sp, fontWeight=FontWeight.Bold, letterSpacing=(-1).sp)
                            }
                            Text("SUA MÚSICA. SEU RITMO.", color=Color(0xFF888394), fontSize=9.sp, fontWeight=FontWeight.SemiBold, letterSpacing=2.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick={startActivity(Intent(this@MainActivity, YtDlpImportActivity::class.java))}) {
                            Icon(Icons.Default.Download,"Importar playlist",tint=Color(0xFFC6A7FF))
                        }
                        IconButton(onClick={libraryRefreshToken++}) {
                            Icon(Icons.Default.Refresh,"Atualizar biblioteca",tint=Color(0xFFC6A7FF))
                        }
                        Box {
                            IconButton(onClick={showQuickMenu=true}) {
                                Icon(Icons.Default.MoreVert,"Mais opções",tint=Color(0xFFC6A7FF))
                            }
                            DropdownMenu(expanded=showQuickMenu,onDismissRequest={showQuickMenu=false}) {
                                DropdownMenuItem(
                                    text={Text("Temporizador para dormir")},
                                    leadingIcon={Icon(Icons.Default.Bedtime,null)},
                                    onClick={showQuickMenu=false;showSleepDialog=true}
                                )
                                DropdownMenuItem(
                                    text={Text("Limpeza da biblioteca")},
                                    leadingIcon={Icon(Icons.Default.DeleteOutline,null)},
                                    onClick={showQuickMenu=false;tab="Limpeza"}
                                )
                                DropdownMenuItem(
                                    text={Text("Biblioteca de vídeos")},
                                    leadingIcon={Icon(Icons.Default.VideoLibrary,null)},
                                    onClick={showQuickMenu=false;startActivity(Intent(this@MainActivity, VideosActivity::class.java))}
                                )
                            }
                        }
                        Box(Modifier.size(44.dp).background(Color(0xFF211A30), RoundedCornerShape(15.dp)), contentAlignment=Alignment.Center) {
                            Icon(Icons.Default.GraphicEq, null, tint=Color(0xFFC6A7FF), modifier=Modifier.size(25.dp))
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Box(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xFF34234F),Color(0xFF17131F),Color(0xFF111017))), RoundedCornerShape(22.dp)).padding(horizontal=18.dp, vertical=17.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("SUA BIBLIOTECA", color=Color(0xFFC6A7FF), fontSize=9.sp, fontWeight=FontWeight.Bold, letterSpacing=1.8.sp)
                                Spacer(Modifier.height(5.dp))
                                Text("Tudo no seu ritmo.", color=Color.White, fontSize=20.sp, fontWeight=FontWeight.SemiBold)
                                Text(if (songs.isEmpty()) "Sua coleção começa aqui" else "${songs.size} faixas prontas para tocar", color=Color(0xFFB5AFBF), fontSize=11.sp)
                            }
                            Box(Modifier.size(54.dp).background(Color(0xFF5A3A83).copy(alpha=0.45f), RoundedCornerShape(18.dp)), contentAlignment=Alignment.Center) {
                                Icon(Icons.Default.Headphones, null, tint=Color(0xFFD9C4FF), modifier=Modifier.size(30.dp))
                            }
                        }
                    }
                    if (songs.isNotEmpty() && tab == "Músicas") {
                        Spacer(Modifier.height(20.dp))
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("ESCOLHIDAS PARA VOCÊ", color=Color(0xFFBFA2EF), fontSize=9.sp, fontWeight=FontWeight.Bold, letterSpacing=1.6.sp)
                                Text("Continue ouvindo", color=Color.White, fontSize=19.sp, fontWeight=FontWeight.SemiBold)
                            }
                            Text("${songs.size} faixas", color=Color(0xFF898394), fontSize=11.sp)
                        }
                        Spacer(Modifier.height(10.dp))
                        androidx.compose.foundation.lazy.LazyRow(
                            horizontalArrangement=Arrangement.spacedBy(11.dp),
                            contentPadding=PaddingValues(end=4.dp)
                        ) {
                            items(continueSongs, key={ it.id }) { song ->
                                Column(Modifier.width(116.dp).clickable { startSong(song) }) {
                                    Box {
                                        Artwork(song, Modifier.fillMaxWidth().height(116.dp), 17)
                                        Box(Modifier.align(Alignment.BottomEnd).padding(7.dp).size(32.dp).background(Color(0xFFB58CFF), RoundedCornerShape(50)), contentAlignment=Alignment.Center) {
                                            Icon(Icons.Default.PlayArrow, "Tocar ${song.title}", tint=Color(0xFF171020))
                                        }
                                    }
                                    Spacer(Modifier.height(7.dp))
                                    Text(song.title, color=Color.White, fontSize=12.sp, fontWeight=FontWeight.SemiBold, maxLines=1)
                                    Text(song.artist, color=Color(0xFF96909F), fontSize=10.sp, maxLines=1)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        listOf("Músicas","Artistas","Pastas","Playlists").forEach { label ->
                            FilterChip(selected=tab==label, onClick={tab=label; if(label != "Artistas") selectedArtist=null}, label={Text(label, maxLines=1, softWrap=false)})
                        }
                    }
                    if (hasPermission && tab == "Músicas") {
                        OutlinedTextField(value=searchQuery,onValueChange={searchQuery=it},modifier=Modifier.fillMaxWidth(),singleLine=true,placeholder={Text("Buscar música, artista ou álbum")},leadingIcon={Icon(Icons.Default.Search,null)},shape=RoundedCornerShape(16.dp),colors=OutlinedTextFieldDefaults.colors(focusedTextColor=Color.White,unfocusedTextColor=Color.White,focusedBorderColor=Color(0xFFB58CFF),unfocusedBorderColor=Color(0xFF393342)))
                        Spacer(Modifier.height(8.dp))
                    }
                    if (!hasPermission) {
                        Box(Modifier.fillMaxWidth(), contentAlignment=Alignment.Center) {
                            Column(horizontalAlignment=Alignment.CenterHorizontally) {
                                Icon(Icons.Default.LibraryMusic,null,tint=Color(0xFFB58CFF),modifier=Modifier.size(54.dp))
                                Text("Sua biblioteca musical",color=Color.White,fontSize=20.sp,fontWeight=FontWeight.SemiBold)
                                Text("Permita acesso aos arquivos de áudio.",color=Color.Gray); Spacer(Modifier.height(12.dp))
                                Button(onClick={permissionLauncher.launch(permission)}) { Text("Permitir acesso") }
                            }
                        }
                    } else {
                        when(tab) {
                            "Rank" -> {
                                val topTracks = songs.sortedByDescending { playCounts[it.id] ?: 0 }.filter { (playCounts[it.id] ?: 0) > 0 }.take(10)
                                val topArtist = songs.groupBy { primaryArtistName(it.albumArtist.ifBlank { it.artist }) }.maxByOrNull { e -> e.value.sumOf { playCounts[it.id] ?: 0 } }
                                Text("Seu Rank musical",color=Color.White,fontSize=22.sp,fontWeight=FontWeight.Bold)
                                Text("Estatísticas registradas pelo YourFlow",color=Color.Gray,fontSize=12.sp)
                                Spacer(Modifier.height(12.dp))
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                    StatTile("REPRODUÇÕES",playCounts.values.sum().toString(),Modifier.weight(1f))
                                    StatTile("TEMPO OUVINDO",formatLongDuration(readTotalListeningMs()),Modifier.weight(1f))
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                    StatTile("ARTISTA MAIS OUVIDO",topArtist?.key ?: "Sem dados",Modifier.weight(1f))
                                    StatTile("MÚSICAS NA BIBLIOTECA",songs.size.toString(),Modifier.weight(1f))
                                }
                                Spacer(Modifier.height(18.dp)); Text("TOP 10 MÚSICAS",color=Color(0xFFC6A7FF),fontWeight=FontWeight.Bold)
                                if(topTracks.isEmpty()) Text("O ranking será preenchido conforme você ouvir músicas.",color=Color.Gray,fontSize=12.sp)
                                topTracks.forEachIndexed { index,song -> Row(Modifier.fillMaxWidth().padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
                                    Text("${index+1}",color=Color(0xFFB58CFF),fontWeight=FontWeight.Bold,modifier=Modifier.width(24.dp)); Artwork(song,Modifier.size(42.dp),9)
                                    Column(Modifier.weight(1f).padding(start=9.dp)) { Text(song.title,color=Color.White,maxLines=1); Text(song.artist,color=Color.Gray,fontSize=11.sp,maxLines=1) }
                                    Text("${playCounts[song.id] ?: 0}x",color=Color(0xFFC6A7FF),fontSize=12.sp)
                                } }
                                Text("Os dados refletem apenas reproduções registradas pelo aplicativo. Recordes contínuos serão adicionados em uma próxima etapa.",color=Color.Gray,fontSize=10.sp)
                            }
                            "News" -> {
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) { Text("News",color=Color.White,fontSize=22.sp,fontWeight=FontWeight.Bold); Text("Notícias do mundo da música",color=Color.Gray,fontSize=12.sp) }
                                    IconButton(onClick={newsRefresh++}) { Icon(Icons.Default.Refresh,"Atualizar notícias",tint=Color(0xFFC6A7FF)) }
                                }
                                if(newsLoading) CircularProgressIndicator(color=Color(0xFFB58CFF),modifier=Modifier.align(Alignment.CenterHorizontally))
                                else if(newsItems.isEmpty()) {
                                    Column(Modifier.fillMaxWidth().padding(top=12.dp).background(Color(0xFF15131D),RoundedCornerShape(18.dp)).padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                        Icon(Icons.Default.Newspaper,null,tint=Color(0xFFB58CFF),modifier=Modifier.size(30.dp))
                                        Spacer(Modifier.height(8.dp))
                                        Text("As notícias não chegaram ainda",color=Color.White,fontWeight=FontWeight.SemiBold)
                                        Text("Confira sua conexão ou tente atualizar novamente.",color=Color(0xFFAAA3B5),fontSize=11.sp)
                                    }
                                } else newsItems.forEachIndexed { index,item ->
                                    Column(
                                        Modifier.fillMaxWidth().padding(vertical=6.dp)
                                            .background(Brush.linearGradient(listOf(Color(0xFF1B1724),Color(0xFF121019))),RoundedCornerShape(17.dp))
                                            .clickable { runCatching { startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(item.link))) } }
                                            .padding(15.dp)
                                    ) {
                                        Row(verticalAlignment=Alignment.CenterVertically) {
                                            Text("MÚSICA • DESTAQUE",color=Color(0xFFC6A7FF),fontSize=9.sp,fontWeight=FontWeight.Bold,letterSpacing=1.2.sp)
                                            Spacer(Modifier.weight(1f))
                                            Text("#${index+1}",color=Color(0xFF756A85),fontSize=10.sp)
                                        }
                                        Spacer(Modifier.height(9.dp))
                                        Text(item.title,color=Color(0xFFF7F3FC),fontWeight=FontWeight.SemiBold,fontSize=15.sp,lineHeight=21.sp)
                                        if(item.summary.isNotBlank()) {
                                            Spacer(Modifier.height(7.dp))
                                            Text(item.summary,color=Color(0xFFB8B1C2),fontSize=12.sp,lineHeight=19.sp,maxLines=3)
                                        }
                                        Spacer(Modifier.height(12.dp))
                                        Text(item.date.ifBlank { "Tenho Mais Discos Que Amigos" },color=Color(0xFFB58CFF),fontSize=10.sp,fontWeight=FontWeight.Medium)
                                    }
                                }
                            }
                            "Limpeza" -> {
                                val duplicates=songs.groupBy { normalizeDuplicateKey(it.title,it.artist,it.album) }.values.filter { it.size>1 }
                                Text("Limpeza da biblioteca",color=Color.White,fontSize=22.sp,fontWeight=FontWeight.Bold)
                                Text("Encontre arquivos repetidos sem apagar nada automaticamente.",color=Color(0xFFAAA3B5),fontSize=12.sp)
                                Spacer(Modifier.height(12.dp))
                                Row(Modifier.fillMaxWidth().background(Color(0xFF191620),RoundedCornerShape(16.dp)).padding(15.dp),verticalAlignment=Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Possíveis duplicatas",color=Color(0xFFAAA3B5),fontSize=11.sp)
                                        Text(duplicates.size.toString(),color=Color(0xFFC6A7FF),fontSize=26.sp,fontWeight=FontWeight.Bold)
                                    }
                                    Icon(Icons.Default.LibraryMusic,null,tint=Color(0xFFC6A7FF),modifier=Modifier.size(30.dp))
                                }
                                Spacer(Modifier.height(8.dp))
                                if(duplicates.isEmpty()) {
                                    Column(Modifier.fillMaxWidth().padding(top=8.dp).background(Color(0xFF15131D),RoundedCornerShape(16.dp)).padding(18.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                        Icon(Icons.Default.CheckCircle,null,tint=Color(0xFFB58CFF),modifier=Modifier.size(30.dp))
                                        Spacer(Modifier.height(8.dp))
                                        Text("Sua biblioteca está organizada",color=Color.White,fontWeight=FontWeight.SemiBold)
                                        Text("Nenhum grupo de possíveis duplicatas foi encontrado.",color=Color(0xFFAAA3B5),fontSize=11.sp)
                                    }
                                }
                                duplicates.forEach { group ->
                                    Column(Modifier.fillMaxWidth().padding(6.dp).background(Color(0xFF15131C),RoundedCornerShape(12.dp)).padding(10.dp)) {
                                        group.forEach { song ->
                                            Row(verticalAlignment=Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) { Text(song.title,color=Color.White); Text(song.artist+" • "+song.album,color=Color.Gray,fontSize=10.sp) }
                                                TextButton(onClick={pendingDeleteIds=listOf(song.id);showDeleteDuplicates=true}) { Text("Excluir") }
                                            }
                                        }
                                    }
                                }
                                Text("Confira versões ao vivo, remixes e acústicas. Nada é removido automaticamente.",color=Color.Gray,fontSize=10.sp)
                            }
                            "Músicas" -> {
                                Text("${songs.size} faixas encontradas",color=Color.Gray,fontSize=12.sp)
                                androidx.compose.foundation.lazy.LazyColumn(
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).padding(vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    items(filteredSongs, key = { it.id }) { song ->
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .padding(vertical = 2.dp)
                                                .background(Color(0xFF121119), RoundedCornerShape(13.dp))
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Artwork(song, Modifier.size(42.dp), 11)
                                            Column(
                                                Modifier.weight(1f).clickable { startSong(song) }
                                                    .padding(start = 9.dp, end = 4.dp)
                                            ) {
                                                Text(
                                                    song.title,
                                                    color = Color.White,
                                                    fontSize = 14.sp,
                                                    lineHeight = 17.sp,
                                                    maxLines = 2,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Text(song.artist, color = Color(0xFF96909F), fontSize = 10.sp, maxLines = 1)
                                            }
                                            Box(
                                                Modifier.size(34.dp).clickable { toggleFavorite(song.id) },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    if (song.id in favorites) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                                    "Favoritar", tint=Color(0xFFE58AA7), modifier=Modifier.size(19.dp)
                                                )
                                            }
                                            Box(
                                                Modifier.size(34.dp).clickable { addSongTarget = song },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.PlaylistAdd, "Adicionar à playlist", tint=Color(0xFFB58CFF), modifier=Modifier.size(19.dp))
                                            }
                                            Box(
                                                Modifier.size(34.dp).clickable { startSong(song) },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.PlayArrow, "Tocar", tint=Color.White, modifier=Modifier.size(22.dp))
                                            }
                                        }
                                    }
                                }
                            }
                            "Artistas" -> {
                                val artist = selectedArtist
                                if (artist == null) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Seus artistas", color=Color.White, fontSize=19.sp, fontWeight=FontWeight.SemiBold)
                                            Text("${artistGroups.size} artistas na biblioteca", color=Color.Gray, fontSize=11.sp)
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    if (artistGroups.isEmpty()) {
                                        Box(Modifier.fillMaxWidth(), contentAlignment=Alignment.Center) {
                                            Column(horizontalAlignment=Alignment.CenterHorizontally) {
                                                Icon(Icons.Default.People, null, tint=Color(0xFFB58CFF), modifier=Modifier.size(50.dp))
                                                Spacer(Modifier.height(10.dp))
                                                Text("Nenhum artista encontrado", color=Color.White, fontWeight=FontWeight.SemiBold)
                                                Text("Adicione pastas com suas músicas para começar.", color=Color.Gray, fontSize=12.sp)
                                            }
                                        }
                                    } else {
                                        Column(Modifier.fillMaxWidth().padding(bottom=8.dp)) {
                                            artistGroups.keys.toList().forEach { name ->
                                                val tracks = artistGroups[name].orEmpty()
                                                val representative = tracks.first()
                                                Row(Modifier.fillMaxWidth().padding(vertical=4.dp)
                                                    .background(Color(0xFF121119), RoundedCornerShape(16.dp))
                                                    .clickable { selectedArtist=name }
                                                    .padding(horizontal=10.dp, vertical=9.dp),
                                                    verticalAlignment=Alignment.CenterVertically) {
                                                    Artwork(representative, Modifier.size(58.dp), 29)
                                                    Column(Modifier.weight(1f).padding(start=12.dp)) {
                                                        Text(name, color=Color.White, fontWeight=FontWeight.SemiBold, maxLines=1)
                                                        Text("${tracks.size} ${if(tracks.size == 1) "música" else "músicas"}", color=Color.Gray, fontSize=12.sp)
                                                    }
                                                    IconButton(onClick={ startPlaylist(name, tracks.map { it.id }) }) {
                                                        Icon(Icons.Default.PlayArrow, "Tocar músicas de $name", tint=Color(0xFFB58CFF))
                                                    }
                                                    Icon(Icons.Default.ChevronRight, null, tint=Color.Gray)
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    val tracks = artistGroups[artist].orEmpty()
                                    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                                        IconButton(onClick={selectedArtist=null}) { Icon(Icons.Default.ArrowBack, "Voltar", tint=Color.White) }
                                        Column(Modifier.weight(1f)) {
                                            Text(artist, color=Color.White, fontSize=18.sp, fontWeight=FontWeight.SemiBold, maxLines=1)
                                            Text("${tracks.size} músicas", color=Color.Gray, fontSize=11.sp)
                                        }
                                        FilledTonalIconButton(onClick={ playPlaylist(artist, tracks.map { it.id }, songs); selected=tracks.firstOrNull(); playing=true }) {
                                            Icon(Icons.Default.PlayArrow, "Tocar artista")
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Column(Modifier.fillMaxWidth().padding(bottom=8.dp)) {
                                        tracks.forEach { song ->
                                            Row(Modifier.fillMaxWidth().padding(vertical=4.dp)
                                                .background(Color(0xFF121119), RoundedCornerShape(15.dp))
                                                .padding(horizontal=9.dp, vertical=8.dp), verticalAlignment=Alignment.CenterVertically) {
                                                Artwork(song, Modifier.size(48.dp), 12)
                                                Column(Modifier.weight(1f).clickable { startSong(song) }.padding(start=11.dp)) {
                                                    Text(song.title, color=Color.White, maxLines=1, fontWeight=FontWeight.Medium)
                                                    Text(song.album, color=Color.Gray, fontSize=11.sp, maxLines=1)
                                                }
                                                IconButton(onClick={startSong(song)}) {
                                                    Icon(Icons.Default.PlayArrow, "Tocar", tint=Color.White)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            "Pastas" -> {
                                Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Pastas da biblioteca", color=Color.White, fontSize=19.sp, fontWeight=FontWeight.SemiBold)
                                        Text("Somente os locais escolhidos aparecem em Músicas.", color=Color.Gray, fontSize=11.sp)
                                    }
                                    FilledTonalIconButton(onClick = { folderLauncher.launch(null) }) { Icon(Icons.Default.CreateNewFolder, "Adicionar pasta") }
                                }
                                Spacer(Modifier.height(10.dp))
                                if (selectedFolders.isEmpty()) {
                                    Box(Modifier.fillMaxWidth(), contentAlignment=Alignment.Center) {
                                        Column(horizontalAlignment=Alignment.CenterHorizontally) {
                                            Icon(Icons.Default.FolderOpen, null, tint=Color(0xFFB58CFF), modifier=Modifier.size(52.dp))
                                            Spacer(Modifier.height(10.dp))
                                            Text("Escolha suas pastas de música", color=Color.White, fontWeight=FontWeight.SemiBold)
                                            Text("O YourFlow não vai importar todos os áudios do celular.", color=Color.Gray, fontSize=12.sp)
                                            Spacer(Modifier.height(14.dp))
                                            Button(onClick = { folderLauncher.launch(null) }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Selecionar pasta") }
                                        }
                                    }
                                } else {
                                    Column(Modifier.fillMaxWidth()) {
                                        selectedFolders.entries.toList().forEach { folder ->
                                            Row(Modifier.fillMaxWidth().padding(vertical=5.dp).background(Color(0xFF121119), RoundedCornerShape(15.dp)).padding(horizontal=12.dp, vertical=12.dp), verticalAlignment=Alignment.CenterVertically) {
                                                Icon(Icons.Default.Folder, null, tint=Color(0xFFB58CFF), modifier=Modifier.size(25.dp))
                                                Column(Modifier.weight(1f).padding(start=11.dp)) {
                                                    Text(folder.key.ifEmpty { "Armazenamento inteiro" }.trimEnd('/'), color=Color.White, maxLines=1)
                                                    Text("${songs.size} músicas na biblioteca", color=Color.Gray, fontSize=11.sp)
                                                }
                                                IconButton(onClick={
                                                    val updated = selectedFolders - folder.key
                                                    selectedFolders = updated
                                                    saveMusicFolders(updated)
                                                }) { Icon(Icons.Default.DeleteOutline, "Remover pasta", tint=Color(0xFFE49A9A)) }
                                            }
                                        }
                                        OutlinedButton(onClick = { folderLauncher.launch(null) }, modifier=Modifier.fillMaxWidth()) {
                                            Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Adicionar outra pasta")
                                        }
                                    }
                                }
                            }
                            else -> {
                                val openedName = selectedPlaylist
                                if (openedName == null) {
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Suas playlists",color=Color.White,fontSize=21.sp,fontWeight=FontWeight.Bold)
                                            Text("${playlists.size} coleções para o seu momento",color=Color.Gray,fontSize=11.sp)
                                        }
                                        FilledTonalIconButton(onClick={showCreate=true}) { Icon(Icons.Default.Add,"Criar playlist") }
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    if (playlists.isEmpty()) {
                                        Box(Modifier.fillMaxWidth().padding(vertical=42.dp),contentAlignment=Alignment.Center) {
                                            Column(horizontalAlignment=Alignment.CenterHorizontally) {
                                                Icon(Icons.Default.QueueMusic,null,tint=Color(0xFFB58CFF),modifier=Modifier.size(58.dp))
                                                Spacer(Modifier.height(10.dp))
                                                Text("Sua próxima trilha começa aqui",color=Color.White,fontWeight=FontWeight.SemiBold)
                                                Text("Crie uma playlist e organize suas músicas.",color=Color.Gray,fontSize=12.sp)
                                                Spacer(Modifier.height(12.dp))
                                                Button(onClick={showCreate=true}) { Icon(Icons.Default.Add,null); Spacer(Modifier.width(6.dp)); Text("Nova playlist") }
                                            }
                                        }
                                    } else {
                                        playlists.keys.sortedBy { it.lowercase() }.forEach { name ->
                                            val ids=playlists[name].orEmpty()
                                            val tracks=ids.mapNotNull { id -> songs.firstOrNull { it.id==id } }
                                            Row(
                                                Modifier.fillMaxWidth().padding(vertical=5.dp)
                                                    .background(Brush.linearGradient(listOf(Color(0xFF282033),Color(0xFF15131C))),RoundedCornerShape(19.dp))
                                                    .clickable { selectedPlaylist=name; playlistSearch=""; showPlaylistSearch=false; playlistSort="Personalizada" }
                                                    .padding(11.dp),
                                                verticalAlignment=Alignment.CenterVertically
                                            ) {
                                                Box(Modifier.size(76.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF34234F))) {
                                                    when {
                                                        tracks.isEmpty() -> Icon(Icons.Default.MusicNote,null,tint=Color(0xFFC6A7FF),modifier=Modifier.align(Alignment.Center).size(30.dp))
                                                        tracks.size==1 -> Artwork(tracks[0],Modifier.fillMaxSize(),12)
                                                        else -> Column(Modifier.fillMaxSize()) {
                                                            Row(Modifier.weight(1f)) { Artwork(tracks[0],Modifier.weight(1f).fillMaxHeight(),0); Artwork(tracks.getOrNull(1) ?: tracks[0],Modifier.weight(1f).fillMaxHeight(),0) }
                                                            Row(Modifier.weight(1f)) { Artwork(tracks.getOrNull(2) ?: tracks[0],Modifier.weight(1f).fillMaxHeight(),0); Artwork(tracks.getOrNull(3) ?: tracks[0],Modifier.weight(1f).fillMaxHeight(),0) }
                                                        }
                                                    }
                                                }
                                                Column(Modifier.weight(1f).padding(start=12.dp)) {
                                                    Text(name,color=Color.White,fontWeight=FontWeight.SemiBold,maxLines=1)
                                                    Text("${ids.size} ${if(ids.size==1) "música" else "músicas"}",color=Color.Gray,fontSize=11.sp)
                                                    Text(if(ids.isEmpty()) "Adicione suas primeiras faixas" else tracks.take(2).joinToString(" • "){it.artist},color=Color(0xFFBFA2EF),fontSize=10.sp,maxLines=1)
                                                }
                                                IconButton(onClick={startPlaylist(name,ids)}) { Icon(Icons.Default.PlayArrow,"Tocar playlist",tint=Color(0xFFC6A7FF)) }
                                                Icon(Icons.Default.ChevronRight,null,tint=Color.Gray)
                                            }
                                        }
                                    }
                                } else {
                                    val ids=playlists[openedName].orEmpty()
                                    val tracks=ids.mapNotNull { id -> songs.firstOrNull { it.id==id } }
                                    val visibleTracks=remember(openedName,ids,songs,playlistSearch,playlistSort,playCounts) {
                                        val base=tracks.filter { it.title.contains(playlistSearch,true) || it.artist.contains(playlistSearch,true) || it.album.contains(playlistSearch,true) }
                                        when(playlistSort) {
                                            "Artista A–Z" -> base.sortedWith(compareBy<Song,String>(String.CASE_INSENSITIVE_ORDER){it.artist}.thenBy(String.CASE_INSENSITIVE_ORDER){it.title})
                                            "Mais ouvidas" -> base.sortedByDescending { playCounts[it.id] ?: 0 }
                                            "Título A–Z" -> base.sortedBy { it.title.lowercase() }
                                            "Título Z–A" -> base.sortedByDescending { it.title.lowercase() }
                                            "Adicionadas recentemente" -> base.reversed()
                                            else -> base
                                        }
                                    }
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        IconButton(onClick={selectedPlaylist=null}) { Icon(Icons.Default.ArrowBack,"Voltar às playlists",tint=Color.White) }
                                        Column(Modifier.weight(1f)) {
                                            Text(openedName,color=Color.White,fontSize=20.sp,fontWeight=FontWeight.Bold,maxLines=1)
                                            Text("${ids.size} faixas • Sua coleção",color=Color.Gray,fontSize=11.sp)
                                        }
                                        IconButton(onClick={startPlaylist(openedName,ids)}) { Icon(Icons.Default.PlayArrow,"Tocar playlist",tint=Color(0xFFC6A7FF)) }
                                        if(openedName != "Favoritos") {
                                            IconButton(onClick={showAddSongs=true;pendingPlaylistSongs=emptySet()}) { Icon(Icons.Default.PlaylistAdd,"Adicionar músicas",tint=Color(0xFFC6A7FF)) }
                                            IconButton(onClick={renamePlaylistName=openedName;showRenamePlaylist=true}) { Icon(Icons.Default.Edit,"Renomear playlist",tint=Color(0xFFC6A7FF)) }
                                            IconButton(onClick={showDeletePlaylist=true}) { Icon(Icons.Default.DeleteOutline,"Excluir playlist",tint=Color(0xFFE49A9A)) }
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    if(tracks.isNotEmpty()) {
                                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Brush.linearGradient(listOf(Color(0xFF493363),Color(0xFF1A1722)))).padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                                            Box(Modifier.size(88.dp).clip(RoundedCornerShape(15.dp)).background(Color(0xFF34234F))) {
                                                if(tracks.size==1) Artwork(tracks[0],Modifier.fillMaxSize(),14) else Column(Modifier.fillMaxSize()) {
                                                    Row(Modifier.weight(1f)) { Artwork(tracks[0],Modifier.weight(1f).fillMaxHeight(),0); Artwork(tracks.getOrNull(1) ?: tracks[0],Modifier.weight(1f).fillMaxHeight(),0) }
                                                    Row(Modifier.weight(1f)) { Artwork(tracks.getOrNull(2) ?: tracks[0],Modifier.weight(1f).fillMaxHeight(),0); Artwork(tracks.getOrNull(3) ?: tracks[0],Modifier.weight(1f).fillMaxHeight(),0) }
                                                }
                                            }
                                            Column(Modifier.weight(1f).padding(start=13.dp)) {
                                                Text("PLAYLIST",color=Color(0xFFC6A7FF),fontSize=9.sp,fontWeight=FontWeight.Bold,letterSpacing=1.5.sp)
                                                Text(openedName,color=Color.White,fontSize=17.sp,fontWeight=FontWeight.Bold,maxLines=2)
                                                Text("${tracks.size} músicas disponíveis",color=Color(0xFFB8B0C3),fontSize=11.sp)
                                                Spacer(Modifier.height(7.dp))
                                                Button(onClick={startPlaylist(openedName,ids)},contentPadding=PaddingValues(horizontal=16.dp,vertical=5.dp)) { Icon(Icons.Default.PlayArrow,null); Spacer(Modifier.width(5.dp)); Text("Reproduzir") }
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    var sortMenu by remember { mutableStateOf(false) }
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        Text("${visibleTracks.size} faixas",color=Color.Gray,fontSize=11.sp)
                                        Spacer(Modifier.weight(1f))
                                        IconButton(onClick={
                                            showPlaylistSearch=!showPlaylistSearch
                                            if(!showPlaylistSearch) playlistSearch=""
                                        }) {
                                            Icon(if(showPlaylistSearch) Icons.Default.Close else Icons.Default.Search,
                                                if(showPlaylistSearch) "Fechar busca" else "Pesquisar nesta playlist",
                                                tint=Color(0xFFC6A7FF))
                                        }
                                        Box {
                                            TextButton(onClick={sortMenu=true}) { Icon(Icons.Default.Sort,null); Spacer(Modifier.width(5.dp)); Text(playlistSort) }
                                            DropdownMenu(expanded=sortMenu,onDismissRequest={sortMenu=false}) {
                                                listOf("Personalizada","Artista A–Z","Mais ouvidas","Título A–Z","Título Z–A","Adicionadas recentemente").forEach { option ->
                                                    DropdownMenuItem(text={Text(option)},onClick={playlistSort=option;sortMenu=false})
                                                }
                                            }
                                        }
                                    }
                                    AnimatedVisibility(visible=showPlaylistSearch) {
                                        Column {
                                            Spacer(Modifier.height(4.dp))
                                            OutlinedTextField(value=playlistSearch,onValueChange={playlistSearch=it},modifier=Modifier.fillMaxWidth(),singleLine=true,placeholder={Text("Pesquisar música")},leadingIcon={Icon(Icons.Default.Search,null)},shape=RoundedCornerShape(15.dp),colors=OutlinedTextFieldDefaults.colors(focusedTextColor=Color.White,unfocusedTextColor=Color.White,focusedBorderColor=Color(0xFFB58CFF),unfocusedBorderColor=Color(0xFF393342)))
                                            Spacer(Modifier.height(7.dp))
                                        }
                                    }
                                    if(visibleTracks.isEmpty()) {
                                        Box(Modifier.fillMaxWidth().padding(vertical=28.dp),contentAlignment=Alignment.Center) {
                                            Text(if(ids.isEmpty()) "Esta playlist ainda está vazia." else "Nenhuma faixa encontrada.",color=Color.Gray)
                                        }
                                    } else {
                                        androidx.compose.foundation.lazy.LazyColumn(
                                            modifier=Modifier.fillMaxWidth().heightIn(max=470.dp),
                                            verticalArrangement=Arrangement.spacedBy(5.dp)
                                        ) {
                                            items(visibleTracks,key={it.id}) { song ->
                                                val latestIds by rememberUpdatedState(ids)
                                                Row(
                                                    Modifier.fillMaxWidth().background(Color(0xFF15131C),RoundedCornerShape(15.dp)).padding(horizontal=7.dp,vertical=5.dp),
                                                    verticalAlignment=Alignment.CenterVertically
                                                ) {
                                                    Icon(Icons.Default.DragHandle,null,tint=if(playlistSort=="Personalizada") Color(0xFFBFA2EF) else Color(0xFF514B59),modifier=Modifier.pointerInput(song.id,playlistSort,openedName) {
                                                        if(playlistSort=="Personalizada") {
                                                            var accumulated=0f
                                                            detectDragGesturesAfterLongPress(onDrag={change,amount->
                                                                change.consume()
                                                                accumulated+=amount.y
                                                                val step=140f
                                                                if(kotlin.math.abs(accumulated)>=step) {
                                                                    val delta=if(accumulated>0) 1 else -1
                                                                    val currentOrder=latestIds; val from=currentOrder.indexOf(song.id); val to=(from+delta).coerceIn(0,currentOrder.lastIndex)
                                                                    if(from>=0 && to!=from) {
                                                                        val updated=currentOrder.toMutableList()
                                                                        val moved=updated.removeAt(from);updated.add(to,moved)
                                                                        playlists=playlists+(openedName to updated);savePlaylists(playlists)
                                                                    }
                                                                    accumulated=0f
                                                                }
                                                            })
                                                        }
                                                    }.size(30.dp))
                                                    Artwork(song,Modifier.size(46.dp),11)
                                                    Column(Modifier.weight(1f).clickable { startSong(song) }.padding(start=9.dp)) {
                                                        Text(song.title,color=Color.White,maxLines=1,fontWeight=FontWeight.Medium,fontSize=13.sp)
                                                        Text(song.artist,color=Color.Gray,maxLines=1,fontSize=11.sp)
                                                    }
                                                    if(playlistSort=="Mais ouvidas") Text("${playCounts[song.id] ?: 0}×",color=Color(0xFFBFA2EF),fontSize=10.sp)
                                                    if(openedName == "Favoritos") {
                                                        IconButton(onClick={toggleFavorite(song.id)}) { Icon(Icons.Default.Favorite,"Desfavoritar",tint=Color(0xFFE58AA7)) }
                                                    } else {
                                                        IconButton(onClick={val updated=ids.filterNot{it==song.id};playlists=playlists+(openedName to updated);savePlaylists(playlists)}) { Icon(Icons.Default.RemoveCircleOutline,"Remover da playlist",tint=Color(0xFFD99B9B)) }
                                                    }
                                                    IconButton(onClick={startSong(song)}) { Icon(Icons.Default.PlayArrow,"Tocar",tint=Color.White) }
                                                }
                                            }
                                        }
                                        if(playlistSort=="Personalizada") Text("Segure e arraste pelo ícone para mudar a ordem.",color=Color.Gray,fontSize=10.sp)
                                    }
                                    if(openedName != "Favoritos") {
                                        OutlinedButton(onClick={showAddSongs=true;pendingPlaylistSongs=emptySet()},modifier=Modifier.fillMaxWidth()) { Icon(Icons.Default.Add,null); Spacer(Modifier.width(7.dp)); Text("Adicionar músicas") }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    }
                    AnimatedVisibility(
                        visible = tab == "Músicas" && selected != null && !miniPlayerDismissed && !showNowPlaying,
                        enter = slideInVertically(initialOffsetY = { it }, animationSpec = tween(320)) + fadeIn(tween(220)),
                        exit = slideOutHorizontally(targetOffsetX = { it }, animationSpec = tween(260)) + fadeOut(tween(180))
                    ) {
                      selected?.let { song ->
                        Row(
                            Modifier.fillMaxWidth()
                                .pointerInput(song.id) {
                                    var dragX = 0f
                                    var dragY = 0f
                                    detectDragGestures(
                                        onDrag = { change, amount -> dragX += amount.x; dragY += amount.y; change.consume() },
                                        onDragEnd = {
                                            when {
                                                dragY < -70f && abs(dragY) > abs(dragX) -> showNowPlaying = true
                                                abs(dragX) > 90f -> {
                                                    miniPlayerDismissed = true
                                                    playing = false
                                                    controller?.stop()
                                                    controller?.clearMediaItems()
                                                }
                                            }
                                            dragX = 0f; dragY = 0f
                                        },
                                        onDragCancel = { dragX = 0f; dragY = 0f }
                                    )
                                }
                                .clickable { showNowPlaying = true }
                                .background(Brush.linearGradient(listOf(Color(0xFF34264A),Color(0xFF191720),Color(0xFF121119))),RoundedCornerShape(20.dp))
                                .padding(horizontal=11.dp, vertical=10.dp),
                            verticalAlignment=Alignment.CenterVertically
                        ) {
                            Artwork(song, Modifier.size(48.dp), 12)
                            Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                                Text("TOCANDO AGORA",color=Color(0xFFBFA2EF),fontSize=8.sp,fontWeight=FontWeight.Bold,letterSpacing=1.2.sp)
                                Text(song.title,color=Color.White,maxLines=1,fontWeight=FontWeight.SemiBold,fontSize=13.sp)
                                Text(song.artist,color=Color(0xFFAAA3B5),fontSize=10.sp,maxLines=1)
                                Spacer(Modifier.height(5.dp))
                                LinearProgressIndicator(progress=if(duration>0) (position.toFloat()/duration).coerceIn(0f,1f) else 0f,modifier=Modifier.fillMaxWidth().height(2.dp),color=Color(0xFFB58CFF),trackColor=Color(0xFF51475E))
                            }
                            IconButton(onClick={toggleFavorite(song.id)}) { Icon(if(song.id in favorites) Icons.Default.Favorite else Icons.Default.FavoriteBorder,"Favoritar",tint=Color(0xFFE58AA7)) }
                            IconButton(onClick={if(controller?.isPlaying==true){controller?.pause();playing=false}else{controller?.play();playing=true}}) { Icon(if(playing) Icons.Default.Pause else Icons.Default.PlayArrow,"Play/Pause",tint=Color.White) }
                        }
                      }
                    }
                    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=18.dp, vertical=8.dp)
                        .background(Color(0xFF121119),RoundedCornerShape(18.dp)).padding(vertical=11.dp),
                        horizontalArrangement=Arrangement.SpaceAround) {
                        NavIcon(Icons.Default.LibraryMusic,"Músicas"){tab="Músicas"}
                        NavIcon(Icons.Default.Folder,"Pastas"){tab="Pastas"}
                        NavIcon(Icons.Default.QueueMusic,"Playlists"){tab="Playlists"}
                        NavIcon(Icons.Default.EmojiEvents,"Rank"){tab="Rank"}
                        NavIcon(Icons.Default.Newspaper,"News"){tab="News"}
                        NavIcon(Icons.Default.Equalizer,"Equalizador"){showEq=true}
                    }
                }
            }
        }
        if (showNowPlaying && selected != null) {
            key(selected!!.id) {
                NowPlayingDialog(selected!!, selected!!.id in favorites, { toggleFavorite(selected!!.id) }, position, duration, playing, shuffle, repeatMode, lyricLines, lyricText, currentLyric, lyricsLoading, onPositionChange = { position = it }, onPlayingChange = { playing = it }, onShuffleChange = { shuffle = it }, onRepeatChange = { repeatMode = it }, onSkipPrevious = { skipPreviousTrack() }, onSkipNext = { skipNextTrack() }, onClose = { showNowPlaying = false }, onOpenFullLyrics = { showFullLyrics = true }, onEqualizer = { showEq = true }, onShare = { val share=Intent(Intent.ACTION_SEND).apply { type="audio/*"; putExtra(Intent.EXTRA_STREAM,selected!!.uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }; startActivity(Intent.createChooser(share,"Compartilhar música")) }, onSetRingtone = { if(android.os.Build.VERSION.SDK_INT>=23 && !android.provider.Settings.System.canWrite(this@MainActivity)) startActivity(Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,Uri.parse("package:$packageName"))) else runCatching { android.media.RingtoneManager.setActualDefaultRingtoneUri(this@MainActivity,android.media.RingtoneManager.TYPE_RINGTONE,selected!!.uri) } })
            }
        }

        if(showSleepDialog) AlertDialog(
            onDismissRequest={showSleepDialog=false},
            title={Text("Temporizador para dormir",color=Color.White,fontWeight=FontWeight.SemiBold)},
            text={Column {
                Text("Escolha um tempo predefinido ou personalize a duração.",color=Color(0xFFBDB5CA),fontSize=13.sp)
                listOf(15,30,45,60).forEach { m ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        RadioButton(
                            selected=!customSleep && sleepMinutes==m,
                            onClick={customSleep=false;sleepMinutes=m},
                            colors=RadioButtonDefaults.colors(selectedColor=Color(0xFFB58CFF),unselectedColor=Color(0xFF91899E))
                        )
                        Text("$m minutos",color=Color(0xFFF4F0FA),fontSize=15.sp)
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    RadioButton(selected=customSleep,onClick={customSleep=true},colors=RadioButtonDefaults.colors(selectedColor=Color(0xFFB58CFF),unselectedColor=Color(0xFF91899E)))
                    Text("Personalizado",color=Color(0xFFF4F0FA),fontWeight=FontWeight.SemiBold,fontSize=15.sp)
                }
                if(customSleep) {
                    Text("Horas: $sleepHours",color=Color.White)
                    Slider(value=sleepHours.toFloat(),onValueChange={sleepHours=it.toInt()},valueRange=0f..12f,steps=11,colors=SliderDefaults.colors(thumbColor=Color(0xFFB58CFF),activeTrackColor=Color(0xFF9A6BE8),inactiveTrackColor=Color(0xFF51485F)))
                    Text("Minutos: $sleepExtraMinutes",color=Color.White)
                    Slider(value=sleepExtraMinutes.toFloat(),onValueChange={sleepExtraMinutes=it.toInt()},valueRange=0f..55f,steps=10,colors=SliderDefaults.colors(thumbColor=Color(0xFFB58CFF),activeTrackColor=Color(0xFF9A6BE8),inactiveTrackColor=Color(0xFF51485F)))
                }
            }},
            confirmButton={TextButton(onClick={sendBroadcast(Intent("com.yourflow.music.START_SLEEP_TIMER").setPackage(packageName).putExtra("duration_ms",(if(customSleep) sleepHours*60+sleepExtraMinutes else sleepMinutes).coerceAtLeast(1)*60000L));showSleepDialog=false},colors=ButtonDefaults.textButtonColors(contentColor=Color(0xFFC6A7FF))){Text("Iniciar")}},
            dismissButton={TextButton(onClick={sendBroadcast(Intent("com.yourflow.music.CANCEL_SLEEP_TIMER").setPackage(packageName));showSleepDialog=false},colors=ButtonDefaults.textButtonColors(contentColor=Color(0xFFC6A7FF))){Text("Cancelar timer")}},
            containerColor=Color(0xFF191620),
            titleContentColor=Color.White,
            textContentColor=Color(0xFFF4F0FA)
        )
        if(showDeleteDuplicates) AlertDialog(
            onDismissRequest={showDeleteDuplicates=false;pendingDeleteIds=emptyList()},
            title={Text("Excluir arquivo?")},
            text={Text("O Android solicitará confirmação para excluir este arquivo.")},
            confirmButton={TextButton(onClick={
                val uris=songs.filter { it.id in pendingDeleteIds }.map { it.uri }
                showDeleteDuplicates=false;pendingDeleteIds=emptyList()
                if(Build.VERSION.SDK_INT>=30 && uris.isNotEmpty()) runCatching {
                    val request=MediaStore.createDeleteRequest(contentResolver,uris)
                    deleteRequestLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(request.intentSender).build())
                } else { uris.forEach { runCatching { contentResolver.delete(it,null,null) } }; songs=loadSongs(selectedFolders.keys) }
            }){Text("Continuar")}},
            dismissButton={TextButton(onClick={showDeleteDuplicates=false;pendingDeleteIds=emptyList()}){Text("Cancelar")}}
        )
        if(showCreate) AlertDialog(onDismissRequest={showCreate=false},title={Text("Nova playlist")},text={OutlinedTextField(value=playlistName,onValueChange={playlistName=it},label={Text("Nome da playlist")},singleLine=true)},confirmButton={TextButton(onClick={
            val n=playlistName.trim(); if(n.isNotEmpty() && !playlists.containsKey(n)) { playlists=playlists+(n to emptyList()); savePlaylists(playlists) }
            playlistName="";showCreate=false
        }){Text("Criar")}},dismissButton={TextButton(onClick={showCreate=false}){Text("Cancelar")}})
        if(showRenamePlaylist && selectedPlaylist != null && selectedPlaylist != "Favoritos") AlertDialog(
            onDismissRequest={showRenamePlaylist=false},
            title={Text("Renomear playlist")},
            text={OutlinedTextField(value=renamePlaylistName,onValueChange={renamePlaylistName=it},label={Text("Novo nome")},singleLine=true)},
            confirmButton={TextButton(onClick={
                val oldName=selectedPlaylist!!
                val newName=renamePlaylistName.trim()
                if(newName.isNotEmpty() && (newName==oldName || !playlists.containsKey(newName))) {
                    if(newName!=oldName) {
                        val updated=playlists.toMutableMap()
                        val contents=updated.remove(oldName).orEmpty()
                        updated[newName]=contents
                        playlists=updated
                        savePlaylists(updated)
                        selectedPlaylist=newName
                    }
                    showRenamePlaylist=false
                }
            }){Text("Salvar")}},
            dismissButton={TextButton(onClick={showRenamePlaylist=false}){Text("Cancelar")}}
        )
        if(showDeletePlaylist && selectedPlaylist != null && selectedPlaylist != "Favoritos") AlertDialog(
            onDismissRequest={showDeletePlaylist=false},
            title={Text("Excluir playlist?")},
            text={Text("A playlist \"${selectedPlaylist}\" será removida. As músicas continuarão na sua biblioteca.")},
            confirmButton={TextButton(onClick={
                val name=selectedPlaylist!!
                val updated=playlists - name
                playlists=updated
                savePlaylists(updated)
                selectedPlaylist=null
                playlistSearch=""
                playlistSort="Personalizada"
                showDeletePlaylist=false
            }){Text("Excluir",color=Color(0xFFE49A9A))}},
            dismissButton={TextButton(onClick={showDeletePlaylist=false}){Text("Cancelar")}}
        )
        addSongTarget?.let { song ->
            AlertDialog(onDismissRequest={addSongTarget=null},title={Text("Adicionar à playlist")},text={
                if(playlists.keys.none { it != "Favoritos" }) Text("Crie uma playlist primeiro.") else Column { playlists.keys.filter { it != "Favoritos" }.forEach { name ->
                    TextButton(onClick={val updated=playlists.toMutableMap();updated[name]=(updated[name].orEmpty()+song.id).distinct();playlists=updated;savePlaylists(playlists);addSongTarget=null}) { Text(name) }
                } }
            },confirmButton={TextButton(onClick={addSongTarget=null}){Text("Fechar")}})
        }
        if(showAddSongs && selectedPlaylist != null && selectedPlaylist != "Favoritos") {
            val existing=playlists[selectedPlaylist].orEmpty().toSet()
            var addSearch by remember(selectedPlaylist) { mutableStateOf("") }
            val candidates=songs.filter { it.id !in existing && (it.title.contains(addSearch,true) || it.artist.contains(addSearch,true) || it.album.contains(addSearch,true)) }
            AlertDialog(
                onDismissRequest={showAddSongs=false},
                title={Text("Adicionar músicas")},
                text={
                    Column(Modifier.fillMaxWidth()) {
                        Text("${pendingPlaylistSongs.size} selecionadas",color=Color(0xFFBFA2EF),fontSize=12.sp)
                        OutlinedTextField(value=addSearch,onValueChange={addSearch=it},modifier=Modifier.fillMaxWidth(),singleLine=true,placeholder={Text("Buscar na biblioteca")},leadingIcon={Icon(Icons.Default.Search,null)})
                        Spacer(Modifier.height(6.dp))
                        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=340.dp)) {
                            items(candidates,key={it.id}) { song ->
                                Row(Modifier.fillMaxWidth().clickable { pendingPlaylistSongs=if(song.id in pendingPlaylistSongs) pendingPlaylistSongs-song.id else pendingPlaylistSongs+song.id }.padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
                                    Artwork(song,Modifier.size(40.dp),9)
                                    Column(Modifier.weight(1f).padding(start=9.dp)) { Text(song.title,color=Color.White,maxLines=1,fontSize=13.sp); Text(song.artist,color=Color.Gray,fontSize=10.sp,maxLines=1) }
                                    Checkbox(checked=song.id in pendingPlaylistSongs,onCheckedChange={checked->pendingPlaylistSongs=if(checked) pendingPlaylistSongs+song.id else pendingPlaylistSongs-song.id})
                                }
                            }
                        }
                    }
                },
                confirmButton={TextButton(onClick={
                    val name=selectedPlaylist!!
                    val updated=playlists.toMutableMap()
                    updated[name]=(updated[name].orEmpty()+pendingPlaylistSongs).distinct()
                    playlists=updated;savePlaylists(playlists);pendingPlaylistSongs=emptySet();showAddSongs=false
                }){Text("Adicionar")}},
                dismissButton={TextButton(onClick={showAddSongs=false;pendingPlaylistSongs=emptySet()}){Text("Cancelar")}}
            )
        }
        if(showEq) AlertDialog(
            onDismissRequest={showEq=false},
            title={Text("Equalizador",color=Color.White,fontWeight=FontWeight.SemiBold)},
            text={
                Column {
                    Text("Ajuste as bandas de frequência do áudio.",fontSize=13.sp,color=Color(0xFFBDB5CA))
                    Spacer(Modifier.height(8.dp))
                    listOf("60 Hz","230 Hz","910 Hz","3,6 kHz","14 kHz").forEachIndexed { i,label ->
                        Text(label,color=Color(0xFFEDE8F5),fontSize=12.sp,fontWeight=FontWeight.Medium)
                        Slider(
                            value=eqBands[i].toFloat(),
                            onValueChange={v->val new=eqBands.toMutableList();new[i]=v.toInt();eqBands=new;sendEq(i,new[i])},
                            valueRange=-1500f..1500f,
                            colors=SliderDefaults.colors(
                                thumbColor=Color(0xFFC6A7FF),
                                activeTrackColor=Color(0xFF9D72E8),
                                inactiveTrackColor=Color(0xFF3C3349),
                                activeTickColor=Color(0xFFE1D2FF),
                                inactiveTickColor=Color(0xFF766A86)
                            )
                        )
                    }
                }
            },
            confirmButton={TextButton(onClick={showEq=false},colors=ButtonDefaults.textButtonColors(contentColor=Color(0xFFC6A7FF))){Text("Concluir")}},
            containerColor=Color(0xFF191620),
            titleContentColor=Color.White,
            textContentColor=Color(0xFFF4F0FA)
        )
        if(showLyricsBrowser && selected != null) androidx.compose.ui.window.Dialog(onDismissRequest={showLyricsBrowser=false},properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)) {
            Column(Modifier.fillMaxSize().background(Color(0xFF09080F)).padding(12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    IconButton(onClick={showLyricsBrowser=false}) { Icon(Icons.Default.Close,"Fechar navegador",tint=Color.White) }
                    Text("Pesquisar letra: ${selected!!.title}",color=Color.White,maxLines=1,modifier=Modifier.weight(1f))
                    TextButton(onClick={showLyricsBrowser=false;showPasteLyrics=true}) { Text("Colar",color=Color(0xFFB58CFF)) }
                }
                AndroidView(factory={ context -> android.webkit.WebView(context).apply {
                    settings.javaScriptEnabled=false
                    settings.domStorageEnabled=false
                    settings.loadsImagesAutomatically=true
                    settings.useWideViewPort=true
                    settings.loadWithOverviewMode=true
                    settings.allowFileAccess=false
                    settings.allowContentAccess=false
                    settings.allowFileAccessFromFileURLs=false
                    settings.allowUniversalAccessFromFileURLs=false
                    settings.mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.safeBrowsingEnabled=true
                    webViewClient=object : android.webkit.WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: android.webkit.WebView, request: android.webkit.WebResourceRequest): Boolean {
                            val target=request.url
                            val host=target.host?.lowercase().orEmpty()
                            val googleHost=host=="google.com" || host.endsWith(".google.com") || host=="google.com.br" || host.endsWith(".google.com.br")
                            if (target.scheme=="https" && googleHost) return false
                            if (target.scheme=="https") runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,target)) }
                            return true
                        }
                    }
                    loadUrl("https://www.google.com/search?q="+URLEncoder.encode("${selected!!.title} ${selected!!.artist} letra","UTF-8"))
                } },modifier=Modifier.weight(1f).fillMaxWidth())
            }
        }
        if(showPasteLyrics && selected != null) AlertDialog(
            onDismissRequest={showPasteLyrics=false},
            title={Text("Colar letra da música")},
            text={OutlinedTextField(value=pastedLyrics,onValueChange={pastedLyrics=it},modifier=Modifier.fillMaxWidth().heightIn(min=150.dp,max=320.dp),placeholder={Text("Cole aqui a letra copiada do navegador")},minLines=6,maxLines=12)},
            confirmButton={TextButton(onClick={
                val text=pastedLyrics.trim(); val song=selected
                if(text.isNotBlank() && song!=null) {
                    lyricLines=parseLrc(text); lyricText=if(lyricLines.isEmpty()) text else ""
                    val payload=JSONObject().put("syncedLyrics",if(lyricLines.isNotEmpty()) text else "").put("plainLyrics",if(lyricLines.isEmpty()) text else "")
                    getSharedPreferences(PREFS,MODE_PRIVATE).edit().putString("lyrics_cache_${song.id}",payload.toString()).apply()
                }
                pastedLyrics="";showPasteLyrics=false;showFullLyrics=true
            }){Text("Salvar letra")}},
            dismissButton={TextButton(onClick={showPasteLyrics=false}){Text("Cancelar")}}
        )
        if (showFullLyrics && selected != null) {
            FullLyricsDialog(selected!!, lyricLines, lyricText, currentLyric, lyricsLoading, position, duration, playing,
                onClose = { showFullLyrics = false },
                onSeek = { controller?.seekTo(it); position = it },
                onTogglePlayback = { if (controller?.isPlaying == true) controller?.pause() else controller?.play() },
                onPrevious = { skipPreviousTrack() }, onNext = { skipNextTrack() }, onImportLyrics = { lrcLauncher.launch("text/*") }, onPasteLyrics = { showPasteLyrics=true }, onBrowseLyrics = { showLyricsBrowser=true })
        }
    }

    @Composable
    private fun FullLyricsDialog(song: Song, lines: List<LyricLine>, plainText: String, currentLine: Int, loading: Boolean, position: Long, duration: Long, playing: Boolean, onClose: () -> Unit, onSeek: (Long) -> Unit, onTogglePlayback: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit, onImportLyrics: () -> Unit, onPasteLyrics: () -> Unit, onBrowseLyrics: () -> Unit) {
        val lyricsListState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(currentLine, lines.size) {
            if (lines.isNotEmpty() && !lyricsListState.isScrollInProgress) {
                lyricsListState.animateScrollToItem(currentLine.coerceIn(0, lines.lastIndex))
            }
        }
        androidx.compose.ui.window.Dialog(onDismissRequest=onClose, properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)) {
            Box(Modifier.fillMaxSize().background(Color(0xFF09080F))) {
                Column(Modifier.fillMaxSize().padding(horizontal=22.dp, vertical=20.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        IconButton(onClick=onClose) { Icon(Icons.Default.ArrowBack, "Voltar ao player", tint=Color.White) }
                        Column(Modifier.weight(1f), horizontalAlignment=Alignment.CenterHorizontally) {
                            Text("LETRA DA MÚSICA", color=Color.White, fontWeight=FontWeight.Bold, fontSize=14.sp)
                            Text(song.title, color=Color(0xFFB58CFF), fontSize=11.sp, maxLines=1)
                        }
                        Row {
                            IconButton(onClick=onImportLyrics) { Icon(Icons.Default.FileOpen,"Importar LRC",tint=Color.White) }
                            IconButton(onClick=onBrowseLyrics) { Icon(Icons.Default.Language,"Pesquisar letra",tint=Color.White) }
                            IconButton(onClick=onPasteLyrics) { Icon(Icons.Default.ContentPaste,"Colar letra",tint=Color.White) }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical=12.dp), verticalAlignment=Alignment.CenterVertically) {
                        Artwork(song, Modifier.size(58.dp), 12)
                        Column(Modifier.weight(1f).padding(start=12.dp)) {
                            Text(song.title, color=Color.White, fontWeight=FontWeight.Bold, maxLines=1)
                            Text(song.artist, color=Color.Gray, fontSize=12.sp, maxLines=1)
                        }
                        Text(if (lines.isNotEmpty()) "SYNC" else "LETRA", color=Color(0xFFB58CFF), fontSize=10.sp, fontWeight=FontWeight.Bold)
                    }
                    if (lines.isNotEmpty()) {
                        androidx.compose.foundation.lazy.LazyColumn(
                            state = lyricsListState,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentPadding = PaddingValues(vertical = 56.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            items(lines.size, key = { it }) { index ->
                                val line = lines[index]
                                Text(
                                    line.text,
                                    color = if(index==currentLine) Color.White else Color(0xFF8F879B),
                                    fontSize = if(index==currentLine) 22.sp else 17.sp,
                                    fontWeight = if(index==currentLine) FontWeight.Bold else FontWeight.Medium,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().clickable { onSeek(line.timeMs) }.padding(vertical=5.dp)
                                )
                            }
                        }
                    } else {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment=Alignment.Center) {
                            Text(if(loading) "Buscando letra na internet..." else plainText.ifBlank { "Letra não encontrada. Confira sua conexão e tente novamente mais tarde." }, color=Color.White, fontSize=17.sp, textAlign=androidx.compose.ui.text.style.TextAlign.Center, modifier=Modifier.verticalScroll(rememberScrollState()))
                        }
                    }
                    if (lines.isNotEmpty()) Text("Toque em um verso para ir até ele", color=Color.Gray, fontSize=10.sp, modifier=Modifier.align(Alignment.CenterHorizontally).padding(top=5.dp))
                    Slider(value=if(duration>0) position.coerceIn(0L,duration).toFloat() else 0f, onValueChange={onSeek(it.toLong())}, valueRange=0f..duration.coerceAtLeast(1L).toFloat())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceEvenly, verticalAlignment=Alignment.CenterVertically) {
                        IconButton(onClick=onPrevious) { Icon(Icons.Default.SkipPrevious, "Anterior", tint=Color.White) }
                        FilledIconButton(onClick=onTogglePlayback, colors=IconButtonDefaults.filledIconButtonColors(containerColor=Color(0xFF8C52D8))) { Icon(if(playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/Pause", tint=Color.White) }
                        IconButton(onClick=onNext) { Icon(Icons.Default.SkipNext, "Próxima", tint=Color.White) }
                    }
                }
            }
        }
    }

    @Composable
    private fun Artwork(song: Song, modifier: Modifier = Modifier, radius: Int = 16) {
        val bitmap by produceState<Bitmap?>(initialValue = artworkCache.get(song.albumId), song.id, song.albumId) {
            if (value == null) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        val artUri = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), song.albumId)
                        contentResolver.openInputStream(artUri)?.use { BitmapFactory.decodeStream(it) }?.also { artworkCache.put(song.albumId, it) }
                    }.getOrNull()
                }
            }
        }
        if (bitmap != null) {
            Image(bitmap!!.asImageBitmap(), contentDescription = "Capa de ${song.album}", modifier = modifier.clip(RoundedCornerShape(radius.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        } else {
            Box(modifier.background(Brush.linearGradient(listOf(Color(0xFF7650A8), Color(0xFF251B35))), RoundedCornerShape(radius.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Album, null, tint = Color(0xFFE0D0FF), modifier = Modifier.fillMaxSize(0.48f))
            }
        }
    }

    @Composable
    private fun NowPlayingDialog(song: Song, isFavorite: Boolean, onToggleFavorite: () -> Unit, position: Long, duration: Long, playing: Boolean, shuffle: Boolean, repeatMode: Int, lyrics: List<LyricLine>, plainLyrics: String, currentLine: Int, lyricsLoading: Boolean, onPositionChange: (Long) -> Unit, onPlayingChange: (Boolean) -> Unit, onShuffleChange: (Boolean) -> Unit, onRepeatChange: (Int) -> Unit, onSkipPrevious: () -> Unit, onSkipNext: () -> Unit, onClose: () -> Unit, onOpenFullLyrics: () -> Unit, onEqualizer: () -> Unit, onShare: () -> Unit, onSetRingtone: () -> Unit) {
        val ambientColor by produceState(initialValue = Color(0xFF34234F), song.id, song.albumId) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val bitmap = artworkCache.get(song.albumId) ?: run {
                        val artUri = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), song.albumId)
                        contentResolver.openInputStream(artUri)?.use { BitmapFactory.decodeStream(it) }
                    }
                    if (bitmap == null) Color(0xFF34234F) else {
                        var red = 0L; var green = 0L; var blue = 0L; var count = 0L
                        val stepX = (bitmap.width / 12).coerceAtLeast(1)
                        val stepY = (bitmap.height / 12).coerceAtLeast(1)
                        for (x in 0 until bitmap.width step stepX) for (y in 0 until bitmap.height step stepY) {
                            val pixel = bitmap.getPixel(x, y)
                            red += android.graphics.Color.red(pixel); green += android.graphics.Color.green(pixel); blue += android.graphics.Color.blue(pixel); count++
                        }
                        Color(android.graphics.Color.rgb((red / count).toInt(), (green / count).toInt(), (blue / count).toInt()))
                    }
                }.getOrDefault(Color(0xFF34234F))
            }
        }
        var showPlayerOptions by remember { mutableStateOf(false) }
        var showTrackDetails by remember { mutableStateOf(false) }
        val animatedAmbient by animateColorAsState(targetValue = ambientColor, animationSpec = tween(850), label = "ambientColor")
        if(showTrackDetails) AlertDialog(onDismissRequest={showTrackDetails=false},title={Text("Detalhes da música")},text={Column {
            Text("Título: ${song.title}",color=Color.White)
            Text("Artista: ${song.artist}",color=Color.White)
            Text("Álbum: ${song.album}",color=Color.White)
            Text("Duração: ${formatTime(duration)}",color=Color.White)
            Text("ID da mídia: ${song.id}",color=Color.Gray,fontSize=11.sp)
            Text("Origem: biblioteca local",color=Color.Gray,fontSize=11.sp)
        }},confirmButton={TextButton(onClick={showTrackDetails=false}){Text("Fechar")}})
        androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize()) {
                Artwork(song, Modifier.fillMaxSize().blur(42.dp), 0)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(animatedAmbient.copy(alpha = 0.72f), Color(0xFF0B0910).copy(alpha = 0.88f), Color(0xFF0B0910)))))
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.KeyboardArrowDown, "Fechar player", tint = Color.White) }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("TOCANDO AGORA", color = Color(0xFFBFA2EF), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Text("Da sua biblioteca", color = Color.Gray, fontSize = 11.sp)
                    }
                    Row {
                        IconButton(onClick = onEqualizer) { Icon(Icons.Default.Equalizer, "Equalizador", tint = Color.White) }
                        Box {
                            IconButton(onClick={showPlayerOptions=true}) { Icon(Icons.Default.MoreVert,"Opções da música",tint=Color.White) }
                            DropdownMenu(expanded=showPlayerOptions,onDismissRequest={showPlayerOptions=false}) {
                                DropdownMenuItem(text={Text("Definir como toque")},leadingIcon={Icon(Icons.Default.Notifications,null)},onClick={showPlayerOptions=false;onSetRingtone()})
                                DropdownMenuItem(text={Text("Compartilhar música")},leadingIcon={Icon(Icons.Default.Share,null)},onClick={showPlayerOptions=false;onShare()})
                                DropdownMenuItem(text={Text("Detalhes da música")},leadingIcon={Icon(Icons.Default.Info,null)},onClick={showPlayerOptions=false;showTrackDetails=true})
                            }
                        }
                    }
                }
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f).padding(horizontal = 4.dp)
                        .pointerInput(song.id) {
                            var dragX = 0f
                            var dragY = 0f
                            detectDragGestures(
                                onDrag = { change, amount -> dragX += amount.x; dragY += amount.y; change.consume() },
                                onDragEnd = {
                                    when {
                                        abs(dragX) > 90f && abs(dragX) > abs(dragY) -> {
                                            if (dragX < 0f) onSkipNext()
                                            else onSkipPrevious()
                                        }
                                        dragY > 90f && dragY > abs(dragX) -> onClose()
                                    }
                                    dragX = 0f; dragY = 0f
                                },
                                onDragCancel = { dragX = 0f; dragY = 0f }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Artwork(song, Modifier.fillMaxSize(), 24)
                }
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(song.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                            Text(song.artist, color = Color(0xFFAAA3B5), fontSize = 15.sp, maxLines = 1)
                        }
                        IconButton(onClick = onToggleFavorite) { Icon(if(isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Favoritar", tint = Color(0xFFE58AA7)) }
                        IconButton(onClick = onOpenFullLyrics) { Icon(Icons.Default.Lyrics, "Abrir letra", tint = Color(0xFFBE9BFF)) }
                    }
                    Slider(value = if (duration > 0) position.coerceIn(0L, duration).toFloat() else 0f, onValueChange = { onPositionChange(it.toLong()) }, onValueChangeFinished = { controller?.seekTo(position) }, valueRange = 0f..(duration.coerceAtLeast(1L).toFloat()), colors = SliderDefaults.colors(thumbColor = Color(0xFFC4A1FF), activeTrackColor = Color(0xFF9B6CE0), inactiveTrackColor = Color(0xFF39313F)))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatTime(position), color = Color.Gray, fontSize = 11.sp)
                        Text(formatTime(duration), color = Color.Gray, fontSize = 11.sp)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { onShuffleChange(!shuffle); controller?.shuffleModeEnabled = !shuffle }) { Icon(Icons.Default.Shuffle, "Aleatório", tint = if (shuffle) Color(0xFFC4A1FF) else Color.Gray) }
                        IconButton(onClick = { onSkipPrevious() }) { Icon(Icons.Default.SkipPrevious, "Anterior", tint = Color.White, modifier = Modifier.size(34.dp)) }
                        FilledIconButton(onClick = { if (controller?.isPlaying == true) { controller?.pause(); onPlayingChange(false) } else { controller?.play(); onPlayingChange(true) } }, modifier = Modifier.size(68.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFFB58CFF), contentColor = Color(0xFF160F20))) {
                            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/Pause", modifier = Modifier.size(38.dp))
                        }
                        IconButton(onClick = { onSkipNext() }) { Icon(Icons.Default.SkipNext, "Próxima", tint = Color.White, modifier = Modifier.size(34.dp)) }
                        IconButton(onClick = { onRepeatChange((repeatMode + 1) % 3); controller?.repeatMode = when((repeatMode + 1) % 3) { 1 -> androidx.media3.common.Player.REPEAT_MODE_ALL; 2 -> androidx.media3.common.Player.REPEAT_MODE_ONE; else -> androidx.media3.common.Player.REPEAT_MODE_OFF } }) { Icon(Icons.Default.Repeat, "Repetir", tint = if (repeatMode != 0) Color(0xFFC4A1FF) else Color.Gray) }
                    }
                }
            }
        }
    }
    }

    private suspend fun fetchLyrics(song: Song, durationMs: Long): JSONObject? = withContext(Dispatchers.IO) {
        val query = buildString {
            append("track_name=").append(URLEncoder.encode(song.title, "UTF-8"))
            append("&artist_name=").append(URLEncoder.encode(song.artist, "UTF-8"))
            if (song.album.isNotBlank() && song.album != "Álbum desconhecido") append("&album_name=").append(URLEncoder.encode(song.album, "UTF-8"))
            val seconds = durationMs / 1000L
            if (seconds in 1L..3600L) append("&duration=").append(seconds)
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("https://lrclib.net/api/get?$query").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 7000
                readTimeout = 7000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "YourFlow/1.0 (Android music player)")
            }
            if (connection.responseCode == HttpURLConnection.HTTP_OK) JSONObject(connection.inputStream.bufferedReader().use { it.readText() }) else null
        } catch (_: Exception) { null } finally { connection?.disconnect() }
    }

    private fun fetchMusicNews(): List<NewsItem> {
        val result=mutableListOf<NewsItem>()
        var connection:HttpURLConnection?=null
        try {
            connection=(URL("https://www.tenhomaisdiscosqueamigos.com/feed/").openConnection() as HttpURLConnection).apply { connectTimeout=9000;readTimeout=9000;setRequestProperty("User-Agent","YourFlow/1.0 Android") }
            if(connection.responseCode !in 200..299) return emptyList()
            val xml=connection.inputStream.bufferedReader().use { it.readText() }
            val items=Regex("<item\\b[^>]*>(.*?)</item>",setOf(RegexOption.IGNORE_CASE,RegexOption.DOT_MATCHES_ALL)).findAll(xml)
            fun tag(block:String,name:String):String {
                val raw=Regex("<"+name+"\\b[^>]*>(.*?)</"+name+">",setOf(RegexOption.IGNORE_CASE,RegexOption.DOT_MATCHES_ALL)).find(block)?.groupValues?.get(1).orEmpty()
                return raw.replace(Regex("<!\\[CDATA\\[(.*?)]]>",RegexOption.DOT_MATCHES_ALL),"$1").replace(Regex("<[^>]+>")," ").replace("&amp;","&").replace("&quot;","\"").replace("&#039;","'").replace("&lt;","<").replace("&gt;",">").trim()
            }
            items.forEach { match ->
                val block=match.groupValues[1]; val title=tag(block,"title"); val link=tag(block,"link")
                if(title.isNotBlank() && link.startsWith("https://", ignoreCase = true)) result.add(NewsItem(title,link,android.text.Html.fromHtml(tag(block,"description"),android.text.Html.FROM_HTML_MODE_COMPACT).toString().take(220),tag(block,"pubDate")))
            }
        } catch (_:Exception) { } finally { connection?.disconnect() }
        return result.distinctBy { it.link }.take(30)
    }
    private fun formatTime(ms:Long):String { val total=(ms/1000).coerceAtLeast(0); return "%d:%02d".format(total/60,total%60) }
    private fun playSong(song: Song, librarySongs: List<Song>) {
        val c = controller ?: return
        val queue = librarySongs.map { track ->
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setAlbumTitle(track.album)
                .build()
            MediaItem.Builder().setMediaId(track.id.toString()).setUri(track.uri).setMediaMetadata(metadata).build()
        }
        val startIndex = librarySongs.indexOfFirst { it.id == song.id }
        if (queue.isEmpty() || startIndex < 0) return
        c.setMediaItems(queue, startIndex, 0L)
        c.prepare()
        c.play()
    }
    private fun playPlaylist(name:String,ids:List<Long>,all:List<Song>) {
        val c=controller ?: return
        val queue=ids.mapNotNull { id -> all.find { it.id==id } }.map { song ->
            MediaItem.Builder().setMediaId(song.id.toString()).setUri(song.uri).setMediaMetadata(MediaMetadata.Builder().setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album).build()).build()
        }
        if(queue.isNotEmpty()) {
            c.setMediaItems(queue);c.prepare();c.play()
        }
    }
    private fun readHistory(): List<PlaybackHistory> {
        val raw = getSharedPreferences(PREFS, MODE_PRIVATE).getStringSet("play_history", emptySet()).orEmpty()
        return raw.mapNotNull { entry ->
            val parts = entry.split('|')
            if (parts.size != 4) null else runCatching {
                PlaybackHistory(parts[0].toLong(), parts[1].toLong(), parts[2].toLong(), parts[3].toLong())
            }.getOrNull()
        }
    }

    private fun saveHistory(entries: List<PlaybackHistory>) {
        val stored = entries.sortedByDescending { it.lastPlayed }.take(250)
            .map { "${it.songId}|${it.lastPlayed}|${it.positionMs}|${it.durationMs}" }.toSet()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putStringSet("play_history", stored).apply()
    }

    private fun recordHistoryStart(song: Song) {
        val now = System.currentTimeMillis()
        val updated = readHistory().filterNot { it.songId == song.id } +
            PlaybackHistory(song.id, now, 0L, 0L)
        saveHistory(updated)
    }

    private fun updateHistoryProgress(song: Song, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0L) return
        val current = readHistory()
        val existing = current.firstOrNull { it.songId == song.id }
        val updatedEntry = PlaybackHistory(
            song.id,
            existing?.lastPlayed ?: System.currentTimeMillis(),
            if (positionMs >= durationMs - 12000L) 0L else positionMs.coerceAtLeast(0L),
            durationMs
        )
        saveHistory(current.filterNot { it.songId == song.id } + updatedEntry)
    }

    private fun buildContinueListening(songs: List<Song>, history: List<PlaybackHistory>): List<Song> {
        if (songs.isEmpty()) return emptyList()
        val byId = songs.associateBy { it.id }
        val selected = mutableListOf<Song>()
        val unfinished = history.filter { it.positionMs > 0L && it.durationMs > it.positionMs + 12000L }
            .sortedByDescending { it.lastPlayed }.mapNotNull { byId[it.songId] }
        val recent = history.sortedByDescending { it.lastPlayed }.mapNotNull { byId[it.songId] }
        (unfinished + recent).distinctBy { it.id }.forEach { if (selected.size < 4) selected.add(it) }
        val remaining = songs.filterNot { song -> selected.any { it.id == song.id } }
            .shuffled(Random((System.currentTimeMillis() / 21600000L).toInt()))
        val pool = remaining.toMutableList()
        while (selected.size < 8 && pool.isNotEmpty()) {
            val recentArtists = selected.takeLast(2).map { it.artist.trim().lowercase() }.toSet()
            val nextIndex = pool.indexOfFirst { it.artist.trim().lowercase() !in recentArtists }
                .let { if (it < 0) 0 else it }
            selected.add(pool.removeAt(nextIndex))
        }
        return selected.take(8)
    }

    private fun sendEq(band:Int,level:Int) { sendBroadcast(Intent("com.yourflow.music.SET_EQ").setPackage(packageName).putExtra("band",band).putExtra("level",level)) }
    private fun readPlaylists():Map<String,List<Long>> {
        val prefs=getSharedPreferences(PREFS,MODE_PRIVATE)
        val names=prefs.getStringSet("playlist_names",emptySet()).orEmpty()
        val loaded = names.associateWith { name ->
            val ordered=prefs.getString("playlist_order_$name",null)
            if(ordered!=null) ordered.split(',').mapNotNull { it.toLongOrNull() }
            else prefs.getStringSet("playlist_$name",emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }
        }.toMutableMap()
        val savedFavorites = prefs.getStringSet("favorite_song_ids",emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }
        loaded["Favoritos"] = (loaded["Favoritos"].orEmpty() + savedFavorites).distinct()
        return loaded
    }
    private fun savePlaylists(data:Map<String,List<Long>>) {
        val prefs=getSharedPreferences(PREFS,MODE_PRIVATE); val editor=prefs.edit().putStringSet("playlist_names",data.keys)
        data.forEach { (name,ids) ->
            editor.putString("playlist_order_$name",ids.distinct().joinToString(","))
            editor.putStringSet("playlist_$name",ids.map { it.toString() }.toSet())
        }
        editor.apply()
    }
    private fun readFavorites():Set<Long> = getSharedPreferences(PREFS,MODE_PRIVATE).getStringSet("favorite_song_ids",emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
    private fun saveFavorites(ids:Set<Long>) { getSharedPreferences(PREFS,MODE_PRIVATE).edit().putStringSet("favorite_song_ids",ids.map { it.toString() }.toSet()).apply() }
    private fun readListeningEvents():List<ListeningEvent> = getSharedPreferences(PREFS,MODE_PRIVATE).getStringSet("listening_events",emptySet()).orEmpty().mapNotNull {
        val p=it.split('|'); if(p.size!=2) null else runCatching { ListeningEvent(p[0].toLong(),p[1].toLong()) }.getOrNull()
    }.sortedByDescending { it.timestamp }
    private fun recordListeningEvent(song:Song) {
        val prefs=getSharedPreferences(PREFS,MODE_PRIVATE)
        val set=prefs.getStringSet("listening_events",emptySet()).orEmpty().toMutableSet()
        set.add("${song.id}|${System.currentTimeMillis()}")
        prefs.edit().putStringSet("listening_events",set.sortedByDescending { it.substringAfter('|').toLongOrNull() ?: 0L }.take(10000).toSet()).apply()
    }
    private fun isSameMonth(a:Long,b:Long)=SimpleDateFormat("yyyy-MM",Locale.US).format(Date(a))==SimpleDateFormat("yyyy-MM",Locale.US).format(Date(b))
    private fun isSameYear(a:Long,b:Long)=SimpleDateFormat("yyyy",Locale.US).format(Date(a))==SimpleDateFormat("yyyy",Locale.US).format(Date(b))
    private fun readTotalListeningMs()=getSharedPreferences(PREFS,MODE_PRIVATE).getLong("total_listening_ms",0L)
    private fun addListeningTime(ms:Long) { val p=getSharedPreferences(PREFS,MODE_PRIVATE);p.edit().putLong("total_listening_ms",p.getLong("total_listening_ms",0L)+ms).apply() }
    private fun formatLongDuration(ms:Long):String { val mins=ms/60000L;return "${mins/60}h ${mins%60}min" }
    private fun normalizeDuplicateKey(t:String,a:String,b:String)=listOf(t,a,b).joinToString("|") { it.trim().lowercase(Locale.ROOT).replace(Regex("\\s+")," ") }
    private fun readPlayCounts():Map<Long,Int> {
        return getSharedPreferences(PREFS,MODE_PRIVATE).getStringSet("song_play_counts",emptySet()).orEmpty().mapNotNull { entry ->
            val parts=entry.split('|')
            if(parts.size!=2) null else runCatching { parts[0].toLong() to parts[1].toInt() }.getOrNull()
        }.toMap()
    }
    private fun incrementPlayCount(song:Song) {
        val updated=readPlayCounts().toMutableMap()
        updated[song.id]=(updated[song.id] ?: 0)+1
        getSharedPreferences(PREFS,MODE_PRIVATE).edit().putStringSet("song_play_counts",updated.map { "${it.key}|${it.value}" }.toSet()).apply()
    }
    private fun parseLrc(raw:String):List<LyricLine> {
        val regex=Regex("""\[(\d{2}):(\d{2})(?:\.(\d{1,3}))?](.*)""")
        return raw.lineSequence().mapNotNull { line ->
            val m=regex.matchEntire(line.trim()) ?: return@mapNotNull null
            val min=m.groupValues[1].toLong(); val sec=m.groupValues[2].toLong()
            val frac=m.groupValues[3].padEnd(3,'0').take(3).toLongOrNull() ?: 0L
            LyricLine((min*60+sec)*1000+frac,m.groupValues[4].trim())
        }.sortedBy { it.timeMs }.toList()
    }
    @Composable
    private fun StatTile(label:String,value:String,modifier:Modifier=Modifier) {
        Column(modifier.background(Color(0xFF17141F),RoundedCornerShape(14.dp)).padding(12.dp)) {
            Text(label,color=Color(0xFFBBA6D8),fontSize=9.sp,fontWeight=FontWeight.Bold)
            Text(value,color=Color.White,fontSize=16.sp,fontWeight=FontWeight.SemiBold,maxLines=2)
        }
    }
    @Composable
    private fun NavIcon(icon:androidx.compose.ui.graphics.vector.ImageVector,label:String,onClick:()->Unit) {
        Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.clickable(onClick=onClick).padding(4.dp)) {
            Icon(icon,null,tint=Color(0xFFB58CFF)); Text(label,color=Color.Gray,fontSize=10.sp)
        }
    }
    private fun readMusicFolders(): Map<String, String> {
        val saved = getSharedPreferences(PREFS, MODE_PRIVATE).getStringSet("music_folders", emptySet()).orEmpty()
        return saved.mapNotNull { entry ->
            val split = entry.indexOf('|')
            if (split < 0) null else entry.substring(0, split) to entry.substring(split + 1)
        }.toMap()
    }
    private fun saveMusicFolders(folders: Map<String, String>) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putStringSet("music_folders", folders.map { (folderPath, uri) -> "$folderPath|$uri" }.toSet()).apply()
    }

    private fun loadSongs(folderPaths: Set<String>): List<Song> {
        if (folderPaths.isEmpty()) return emptyList()
        val list = mutableListOf<Song>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = mutableListOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID)
        if (Build.VERSION.SDK_INT >= 29) projection += MediaStore.Audio.Media.ALBUM_ARTIST
        if (Build.VERSION.SDK_INT >= 29) projection += MediaStore.Audio.Media.RELATIVE_PATH else projection += MediaStore.Audio.Media.DATA
        contentResolver.query(collection, projection.toTypedArray(), "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC")?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumArtistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val pathCol = cursor.getColumnIndexOrThrow(if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.RELATIVE_PATH else MediaStore.Audio.Media.DATA)
            while (cursor.moveToNext()) {
                val mediaPath = cursor.getString(pathCol).orEmpty().replace('\\', '/')
                val relative = if (Build.VERSION.SDK_INT >= 29) mediaPath else mediaPath.substringAfter("/storage/emulated/0/", mediaPath)
                if (folderPaths.none { selected -> if (selected.isEmpty()) true else relative.startsWith(selected, ignoreCase = true) }) continue
                val id = cursor.getLong(idCol)
                list += Song(id, cursor.getString(titleCol) ?: "Sem título", cursor.getString(artistCol) ?: "Artista desconhecido", cursor.getString(albumCol) ?: "Álbum desconhecido", ContentUris.withAppendedId(collection, id), cursor.getLong(albumIdCol), if (albumArtistCol >= 0) cursor.getString(albumArtistCol).orEmpty() else "")
            }
        }
        return list
    }
}