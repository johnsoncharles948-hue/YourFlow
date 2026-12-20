package com.yourflow.music

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.yinnho.upnpcast.DLNACast
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import androidx.mediarouter.app.MediaRouteButton
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private data class LocalVideo(
    val id: Long,
    val title: String,
    val uri: android.net.Uri,
    val duration: Long,
    val path: String,
    val category: String,
    val displayTitle: String = title,
    val posterUrl: String? = null,
    val filePath: String? = null
)

class VideosActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(10, 11, 15)
        window.navigationBarColor = android.graphics.Color.rgb(10, 11, 15)
        // A falha ao inicializar o DLNA não pode impedir a abertura da seção Vídeo.
        runCatching { DLNACast.init(applicationContext) }
        setContent { VideosHome(onBack = { finish() }) }
    }

    override fun onDestroy() {
        runCatching { DLNACast.cleanup() }
        super.onDestroy()
    }

    @Composable
    private fun VideosHome(onBack: () -> Unit) {
        val context = LocalContext.current
        var videos by remember { mutableStateOf(emptyList<LocalVideo>()) }
        var selectedCategory by remember { mutableStateOf("Início") }
        var selectedVideo by remember { mutableStateOf<LocalVideo?>(null) }
        var query by remember { mutableStateOf("") }
        var permissionGranted by remember { mutableStateOf(false) }
        var loading by remember { mutableStateOf(true) }
        var refreshVersion by remember { mutableIntStateOf(0) }
        var tmdbApiKey by remember { mutableStateOf(TmdbTokenStorage.load(context).orEmpty()) }
        var showTmdbSettings by remember { mutableStateOf(false) }
        var tmdbKeyInput by remember { mutableStateOf(tmdbApiKey) }
        var tmdbStatus by remember { mutableStateOf("TMDB não configurado") }
        BackHandler(enabled = selectedVideo != null) { selectedVideo = null }
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
        val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
        }

        LaunchedEffect(Unit) {
            permissionGranted = ContextCompat.checkSelfPermission(this@VideosActivity, permission) == PackageManager.PERMISSION_GRANTED
        }
        LaunchedEffect(permissionGranted, refreshVersion, tmdbApiKey) {
            if (permissionGranted) {
                loading = true
                try {
                    val local = withContext(Dispatchers.IO) { loadLocalVideos() }
                    if (tmdbApiKey.isBlank()) {
                        videos = local
                        tmdbStatus = "Adicione seu token do TMDB nas configurações para identificar filmes automaticamente."
                    } else {
                        val result = withContext(Dispatchers.IO) { enrichMoviesWithTmdb(local, tmdbApiKey, context) }
                        videos = result.first
                        tmdbStatus = result.second
                    }
                } catch (error: Exception) {
                    tmdbStatus = "Falha ao consultar o TMDB: " + (error.message ?: "erro inesperado")
                } finally { loading = false }
            } else {
                loading = false
            }
        }

        val visibleVideos = remember(videos, selectedCategory, query) {
            val byCategory = when (selectedCategory) {
                "Filmes" -> videos.filter { it.category == "Filmes" }
                "Séries" -> videos.filter { it.category == "Séries" }
                "Animes" -> videos.filter { it.category == "Animes" }
                "Meus vídeos" -> videos.filter { it.category == "Meus vídeos" }
                "Não identificados" -> videos.filter { it.category == "Não identificados" }
                "Início" -> videos.filter { it.category == "Filmes" }
                else -> videos
            }
            byCategory.filter { it.displayTitle.contains(query, true) || it.title.contains(query, true) }.sortedBy { it.displayTitle.lowercase(Locale.ROOT) }
        }

        MaterialTheme(colorScheme = darkColorScheme(
            primary = Color(0xFFB58CFF),
            secondary = Color(0xFF9D70F5),
            background = Color(0xFF090A0F),
            surface = Color(0xFF171922)
        )) {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF090A0F)) {
                if (selectedVideo != null) {
                    VideoPlayback(video = selectedVideo!!, onBack = { selectedVideo = null })
                } else {
                    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                        Spacer(Modifier.height(18.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.Default.ArrowBack, "Voltar para música", tint = Color.White)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("YourFlow", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Light)
                                Text("SUA CENTRAL DE VÍDEOS", color = Color(0xFF9EA4B5), fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.8.sp)
                            }
                            IconButton(onClick = { tmdbKeyInput = tmdbApiKey; showTmdbSettings = true }) {
                                Icon(Icons.Default.Settings, "Configurar identificação de filmes", tint = Color(0xFFB7C8F5), modifier = Modifier.size(25.dp))
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                                .background(Color(0xFF1B2030)).padding(17.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("SUA BIBLIOTECA", color = Color(0xFFB7C8F5), fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
                                Spacer(Modifier.height(5.dp))
                                Text("O que vamos assistir?", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                                Text("${videos.size} vídeos encontrados", color = Color(0xFFADB4C5), fontSize = 11.sp)
                                Text(tmdbStatus, color = Color(0xFFB7C8F5), fontSize = 10.sp, maxLines = 2)
                                if (tmdbApiKey.isNotBlank()) TextButton(onClick = {
                                    context.getSharedPreferences("yourflow_tmdb_cache", android.content.Context.MODE_PRIVATE).edit().clear().apply()
                                    refreshVersion++
                                }, contentPadding = PaddingValues(0.dp)) { Text("Reidentificar biblioteca", fontSize = 11.sp) }
                            }
                            Icon(Icons.Default.Movie, null, tint = Color(0xFFB7C8F5), modifier = Modifier.size(42.dp))
                        }
                        Spacer(Modifier.height(18.dp))
                        OutlinedTextField(
                            value = query, onValueChange = { query = it },
                            modifier = Modifier.fillMaxWidth(), singleLine = true,
                            placeholder = { Text("Buscar na biblioteca") },
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            shape = RoundedCornerShape(15.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                                focusedBorderColor = Color(0xFF9FB9F0), unfocusedBorderColor = Color(0xFF343A49)
                            )
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            listOf("Início", "Filmes", "Séries", "Animes", "Meus vídeos", "Não identificados").forEach { category ->
                                FilterChip(
                                    selected = selectedCategory == category,
                                    onClick = { selectedCategory = category },
                                    label = { Text(category, maxLines = 1, softWrap = false) }
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        if (!permissionGranted) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.VideoLibrary, null, tint = Color(0xFFB7C8F5), modifier = Modifier.size(58.dp))
                                    Spacer(Modifier.height(12.dp))
                                    Text("Sua biblioteca de vídeos", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Permita acesso aos vídeos do dispositivo.", color = Color.Gray, fontSize = 12.sp)
                                    Spacer(Modifier.height(14.dp))
                                    Button(onClick = { permissionLauncher.launch(permission) }) { Text("Permitir acesso") }
                                }
                            }
                        } else if (loading) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        } else if (videos.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.Movie, null, tint = Color(0xFF7F8799), modifier = Modifier.size(54.dp))
                                    Text("Nenhum vídeo encontrado", color = Color.White, fontWeight = FontWeight.SemiBold)
                                    Text("Os vídeos do seu celular aparecerão aqui.", color = Color.Gray, fontSize = 12.sp)
                                    Spacer(Modifier.height(12.dp))
                                    OutlinedButton(onClick = { refreshVersion++ }) { Text("Atualizar biblioteca") }
                                }
                            }
                        } else if (visibleVideos.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(if (selectedCategory == "Início") "Nenhum filme identificado ainda. Seus vídeos pessoais ficam em Meus vídeos." else "Nenhum vídeo nesta categoria.", color = Color.Gray)
                            }
                        } else {
                            Text(
                                if (selectedCategory == "Início") "Sua coleção" else selectedCategory,
                                color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold
                            )
                            Text("${visibleVideos.size} itens", color = Color.Gray, fontSize = 11.sp)
                            Spacer(Modifier.height(8.dp))
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = 24.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(15.dp)
                            ) {
                                items(visibleVideos, key = { it.id }) { video ->
                                    Column(Modifier.clickable { selectedVideo = video }) {
                                        Box {
                                            val posterFailed = remember(video.id, video.posterUrl) { mutableStateOf(false) }
                                            if (video.posterUrl != null && !posterFailed.value) {
                                                AsyncImage(
                                                    model = video.posterUrl,
                                                    contentDescription = video.displayTitle,
                                                    modifier = Modifier.fillMaxWidth().aspectRatio(0.72f).clip(RoundedCornerShape(13.dp)),
                                                    contentScale = ContentScale.Crop,
                                                    onError = { posterFailed.value = true }
                                                )
                                            } else {
                                                VideoThumbnail(video, Modifier.fillMaxWidth().aspectRatio(0.72f))
                                            }
                                            Box(
                                                Modifier.align(Alignment.BottomEnd).padding(8.dp).size(34.dp)
                                                    .background(Color(0xCC11141D), RoundedCornerShape(50)),
                                                contentAlignment = Alignment.Center
                                            ) { Icon(Icons.Default.PlayArrow, "Reproduzir", tint = Color.White) }
                                            Text(
                                                formatVideoDuration(video.duration),
                                                Modifier.align(Alignment.BottomStart).padding(7.dp)
                                                    .background(Color(0xCC080A10), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 3.dp),
                                                color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Spacer(Modifier.height(7.dp))
                                        Text(video.displayTitle, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
                                        Text(video.category, color = Color(0xFF929AAA), fontSize = 10.sp, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
                if (showTmdbSettings) {
                    AlertDialog(
                        onDismissRequest = { showTmdbSettings = false },
                        title = { Text("Identificação automática de filmes") },
                        text = {
                            Column {
                                Text("Cole seu Token de leitura da API (API Read Access Token) do TMDB. Ele será armazenado criptografado neste aparelho. A identificação altera apenas o título e a capa exibidos no YourFlow; o arquivo original não será renomeado.")
                                Spacer(Modifier.height(12.dp))
                                OutlinedTextField(value = tmdbKeyInput, onValueChange = { tmdbKeyInput = it }, label = { Text("Token de leitura da API do TMDB") }, singleLine = true)
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                val input = tmdbKeyInput.trim()
                                if (input.isBlank()) TmdbTokenStorage.clear(context) else TmdbTokenStorage.save(context, input)
                                tmdbApiKey = input
                                showTmdbSettings = false
                                refreshVersion++
                            }) { Text("Salvar") }
                        },
                        dismissButton = { TextButton(onClick = { showTmdbSettings = false }) { Text("Cancelar") } }
                    )
                }
            }
        }
    }

    @Composable
    private fun VideoThumbnail(video: LocalVideo, modifier: Modifier = Modifier) {
        var bitmap by remember(video.id) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(video.id) {
            bitmap = withContext(Dispatchers.IO) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= 29) this@VideosActivity.contentResolver.loadThumbnail(video.uri, android.util.Size(480, 640), null)
                    else {
                        @Suppress("DEPRECATION")
                        MediaStore.Video.Thumbnails.getThumbnail(this@VideosActivity.contentResolver, video.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
                    }
                }.getOrNull()
            }
        }
        Box(modifier.clip(RoundedCornerShape(13.dp)).background(Color(0xFF202431)), contentAlignment = Alignment.Center) {
            if (bitmap != null) Image(bitmap!!.asImageBitmap(), null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Default.Movie, null, tint = Color(0xFF778198), modifier = Modifier.size(38.dp))
        }
    }

    @Composable
    private fun VideoPlayback(video: LocalVideo, onBack: () -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var showCastDialog by remember { mutableStateOf(false) }
        var searchingDevices by remember { mutableStateOf(false) }
        var castDevices by remember { mutableStateOf(emptyList<DLNACast.Device>()) }
        var castMessage by remember { mutableStateOf("") }
        var castingDevice by remember { mutableStateOf<DLNACast.Device?>(null) }
        var castBusy by remember { mutableStateOf(false) }
        var googleCastDevice by remember { mutableStateOf<String?>(null) }
        var googleCastMessage by remember { mutableStateOf("") }
        var castServer by remember { mutableStateOf<LocalVideoHttpServer?>(null) }
        val castContext = remember(context) { runCatching { CastContext.getSharedInstance(context) }.getOrNull() }
        var playbackError by remember(video.id) { mutableStateOf<String?>(null) }
        val player = remember(video.id) {
            runCatching {
                ExoPlayer.Builder(context).build().apply {
                    addListener(object : androidx.media3.common.Player.Listener {
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            playbackError = error.message ?: "O Android não conseguiu reproduzir este arquivo."
                        }
                    })
                    setMediaItem(MediaItem.fromUri(video.uri))
                    prepare()
                    playWhenReady = true
                }
            }.onFailure { error ->
                playbackError = error.message ?: error.javaClass.simpleName
            }.getOrNull()
        }
        DisposableEffect(player, castContext) {
            val listener = object : SessionManagerListener<CastSession> {
                override fun onSessionStarting(session: CastSession) {}
                override fun onSessionStarted(session: CastSession, sessionId: String) {
                    scope.launch {
                        try {
                            googleCastMessage = "Preparando vídeo para o Google Cast..."
                            val (server, url) = withContext(Dispatchers.IO) {
                                val created = LocalVideoHttpServer(
                                    context.contentResolver,
                                    video.uri,
                                    context.contentResolver.getType(video.uri) ?: "video/mp4"
                                )
                                val address = created.startStreaming()
                                created to address
                            }
                            castServer?.stop()
                            castServer = server
                            val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
                                putString(MediaMetadata.KEY_TITLE, video.displayTitle)
                            }
                            val mediaInfo = MediaInfo.Builder(url)
                                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                                .setContentType(context.contentResolver.getType(video.uri) ?: "video/mp4")
                                .setMetadata(metadata)
                                .build()
                            val remoteClient = session.remoteMediaClient
                                ?: throw IllegalStateException("O dispositivo conectou, mas não disponibilizou um player de mídia.")
                            remoteClient.load(mediaInfo, true)
                            player?.pause()
                            googleCastDevice = session.castDevice?.friendlyName ?: "Google Cast"
                            googleCastMessage = "Transmitindo para ${googleCastDevice}."
                        } catch (error: Exception) {
                            googleCastMessage = "Falha no Google Cast: ${error.message ?: "erro desconhecido"}"
                            castServer?.stop()
                            castServer = null
                        }
                    }
                }
                override fun onSessionStartFailed(session: CastSession, error: Int) {
                    googleCastMessage = "Não foi possível iniciar o Google Cast (código $error)."
                }
                override fun onSessionEnding(session: CastSession) {}
                override fun onSessionEnded(session: CastSession, error: Int) {
                    castServer?.stop()
                    castServer = null
                    googleCastDevice = null
                    player?.play()
                    googleCastMessage = "Transmissão Google Cast encerrada."
                }
                override fun onSessionResuming(session: CastSession, sessionId: String) {}
                override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {}
                override fun onSessionResumeFailed(session: CastSession, error: Int) {
                    googleCastMessage = "Não foi possível retomar o Google Cast (código $error)."
                }
                override fun onSessionSuspended(session: CastSession, reason: Int) {}
            }
            castContext?.sessionManager?.addSessionManagerListener(listener, CastSession::class.java)
            onDispose {
                castContext?.sessionManager?.removeSessionManagerListener(listener, CastSession::class.java)
                castServer?.stop()
                castServer = null
                runCatching { player?.release() }
            }
        }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (player != null) {
                AndroidView(
                    factory = { ctx -> PlayerView(ctx).apply { this.player = player; useController = true } },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Não foi possível iniciar o reprodutor", color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(playbackError ?: "O player não foi inicializado.", color = Color.LightGray, fontSize = 12.sp)
                    TextButton(onClick = onBack) { Text("Voltar à biblioteca") }
                }
            }
            if (playbackError != null && player != null) {
                Text(
                    "Erro ao reproduzir: $playbackError",
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Color(0xDD171922)).padding(12.dp),
                    color = Color.White,
                    fontSize = 12.sp
                )
            }
            Row(
                Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .background(Color(0x66000000)).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Voltar", tint = Color.White) }
                Text(video.displayTitle, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f))
                AndroidView(
                    factory = { ctx ->
                        MediaRouteButton(ctx).apply {
                            contentDescription = "Google Cast"
                            runCatching { CastButtonFactory.setUpMediaRouteButton(ctx, ContextCompat.getMainExecutor(ctx), this) }
                        }
                    },
                    modifier = Modifier.size(48.dp)
                )
                IconButton(onClick = {
                    showCastDialog = true
                    searchingDevices = true
                    castMessage = "Procurando TVs e dispositivos compatíveis na mesma rede Wi-Fi..."
                    scope.launch {
                        try {
                            castDevices = DLNACast.search(timeout = 6000L)
                            castMessage = if (castDevices.isEmpty()) "Nenhuma TV compatível encontrada. Confira se o celular e a TV estão no mesmo Wi-Fi e se o recurso DLNA/Media Renderer está ativado na televisão." else "Selecione onde deseja reproduzir."
                        } catch (error: Exception) {
                            castMessage = "Não foi possível procurar dispositivos: ${error.message ?: "erro de rede"}"
                        } finally { searchingDevices = false }
                    }
                }) { Icon(Icons.Default.Cast, "Transmitir para TV", tint = Color.White) }
            }
            if (googleCastDevice != null) {
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Color(0xDD171922)).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Transmitindo via Google Cast", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        Text(googleCastDevice ?: "TV", color = Color(0xFFB7C8F5), fontSize = 10.sp)
                    }
                    TextButton(onClick = { castContext?.sessionManager?.endCurrentSession(true) }) { Text("Desconectar") }
                }
            } else if (googleCastMessage.isNotBlank()) {
                Text(
                    googleCastMessage,
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Color(0xDD171922)).padding(10.dp),
                    color = Color.White,
                    fontSize = 11.sp
                )
            }
            if (castingDevice != null) {
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Color(0xDD171922)).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Transmitindo para ${castingDevice!!.name}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        Text("O celular está funcionando como controle.", color = Color(0xFFB7C8F5), fontSize = 10.sp)
                    }
                    IconButton(enabled = !castBusy, onClick = {
                        castBusy = true
                        scope.launch { runCatching { DLNACast.pause() }; castBusy = false }
                    }) { Icon(Icons.Default.Pause, "Pausar na TV", tint = Color.White) }
                    IconButton(enabled = !castBusy, onClick = {
                        castBusy = true
                        scope.launch { runCatching { DLNACast.play() }; castBusy = false }
                    }) { Icon(Icons.Default.PlayArrow, "Continuar na TV", tint = Color.White) }
                    IconButton(enabled = !castBusy, onClick = {
                        castBusy = true
                        scope.launch {
                            runCatching { DLNACast.stop() }
                            castingDevice = null
                            castBusy = false
                        }
                    }) { Icon(Icons.Default.Stop, "Parar na TV", tint = Color.White) }
                }
            }
        }
        if (showCastDialog) {
            AlertDialog(
                onDismissRequest = { if (!searchingDevices && !castBusy) showCastDialog = false },
                title = { Text("Transmitir para TV") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(castMessage, fontSize = 13.sp)
                        if (searchingDevices) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                Text("Buscando dispositivos...")
                            }
                        }
                        castDevices.forEach { device ->
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !castBusy,
                                onClick = {
                                    castBusy = true
                                    castMessage = "Conectando a ${device.name}..."
                                    scope.launch {
                                        try {
                                            val scannedPath = if (video.filePath.isNullOrBlank()) {
                                                DLNACast.scanLocalVideos(context).firstOrNull { it.id == video.id.toString() }?.path
                                            } else null
                                            val path = video.filePath ?: scannedPath
                                            if (path.isNullOrBlank() || !File(path).isFile || !File(path).canRead()) {
                                                throw IllegalStateException("O Android não forneceu um caminho de arquivo acessível para este vídeo.")
                                            }
                                            DLNACast.castLocalFile(path, device, video.displayTitle)
                                            player?.pause()
                                            castingDevice = device
                                            showCastDialog = false
                                        } catch (error: Exception) {
                                            castMessage = "Falha ao transmitir: ${error.message ?: "a TV recusou o vídeo ou o formato não é compatível."}"
                                        } finally { castBusy = false }
                                    }
                                }
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(device.name, fontWeight = FontWeight.SemiBold)
                                    Text(device.address, fontSize = 11.sp, color = Color.Gray)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = !searchingDevices && !castBusy, onClick = {
                        searchingDevices = true
                        castMessage = "Procurando dispositivos..."
                        scope.launch {
                            try {
                                castDevices = DLNACast.search(timeout = 6000L)
                                castMessage = if (castDevices.isEmpty()) "Nenhum dispositivo compatível encontrado." else "Selecione sua TV."
                            } catch (error: Exception) {
                                castMessage = "Erro na busca: ${error.message}"
                            } finally { searchingDevices = false }
                        }
                    }) { Text("Buscar novamente") }
                },
                dismissButton = { TextButton(enabled = !searchingDevices && !castBusy, onClick = { showCastDialog = false }) { Text("Fechar") } }
            )
        }
    }

    private fun enrichMoviesWithTmdb(localVideos: List<LocalVideo>, apiKey: String, context: android.content.Context): Pair<List<LocalVideo>, String> {
        val prefs = context.getSharedPreferences("yourflow_tmdb_cache", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val negativeCacheDuration = 6L * 60L * 60L * 1000L
        val artworkRefreshDuration = 7L * 24L * 60L * 60L * 1000L
        var checked = 0
        var identified = 0
        var withPoster = 0
        var firstError: String? = null

        val enriched = localVideos.map { video ->
            if (video.category == "Meus vídeos" || video.category == "Séries" || video.category == "Animes") return@map video
            checked++

            val cacheKey = "movie_v3_${video.id}_${apiKey.trim().hashCode()}"
            val cachedTitle = prefs.getString("${cacheKey}_title", null)
            val cachedPoster = prefs.getString("${cacheKey}_poster", null)
            val checkedAt = prefs.getLong("${cacheKey}_checked_at", 0L)
            val cacheAge = if (checkedAt > 0L) (now - checkedAt).coerceAtLeast(0L) else Long.MAX_VALUE

            if (!cachedTitle.isNullOrBlank() && !cachedPoster.isNullOrBlank() && cacheAge < artworkRefreshDuration) {
                identified++
                withPoster++
                video.copy(category = "Filmes", displayTitle = cachedTitle, posterUrl = cachedPoster)
            } else if (cachedTitle.isNullOrBlank() && cacheAge < negativeCacheDuration) {
                video
            } else {
                try {
                    val match = TmdbService.findMovie(apiKey, video.title)
                    prefs.edit().putLong("${cacheKey}_checked_at", now).apply()
                    if (match != null) {
                        identified++
                        if (!match.posterUrl.isNullOrBlank()) withPoster++
                        prefs.edit()
                            .putString("${cacheKey}_title", match.title)
                            .putString("${cacheKey}_poster", match.posterUrl)
                            .apply()
                        video.copy(category = "Filmes", displayTitle = match.title, posterUrl = match.posterUrl)
                    } else {
                        prefs.edit().remove("${cacheKey}_title").remove("${cacheKey}_poster").apply()
                        video
                    }
                } catch (error: Exception) {
                    if (firstError == null) firstError = error.message ?: error.javaClass.simpleName
                    video
                }
            }
        }

        val status = if (firstError != null && identified == 0) {
            "TMDB não conseguiu responder: " + firstError + ". Confira o token e a conexão."
        } else {
            "${identified} filme(s) identificado(s), ${withPoster} com capa; ${checked} vídeo(s) analisado(s)." +
                if (firstError != null) " Algumas buscas falharam: " + firstError else ""
        }
        return enriched to status
    }

    private fun loadLocalVideos(): List<LocalVideo> {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = mutableListOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION
        )
        projection += if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.RELATIVE_PATH else MediaStore.Video.Media.DATA
        if (Build.VERSION.SDK_INT >= 29) projection += MediaStore.Video.Media.DATA
        val result = mutableListOf<LocalVideo>()
        this@VideosActivity.contentResolver.query(collection, projection.toTypedArray(), null, null, "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val pathCol = cursor.getColumnIndexOrThrow(if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.RELATIVE_PATH else MediaStore.Video.Media.DATA)
            val dataCol = cursor.getColumnIndex(MediaStore.Video.Media.DATA)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol).orEmpty().substringBeforeLast('.').ifBlank { "Vídeo sem nome" }
                val path = cursor.getString(pathCol).orEmpty().replace('\\', '/')
                val uri = ContentUris.withAppendedId(collection, id)
                val absolutePath = if (dataCol >= 0) cursor.getString(dataCol) else null
                result += LocalVideo(id, name, uri, cursor.getLong(durationCol), path, classifyVideo(name, path), filePath = absolutePath)
            }
        }
        return result
    }

    private fun classifyVideo(name: String, path: String): String {
        val normalized = (name + " " + path).lowercase(Locale.ROOT)
        val personalPath = listOf("/dcim/", "dcim/camera", "camera/", "pictures/", "whatsapp/", "telegram/", "screenrecord", "screen recordings")
        if (personalPath.any { normalized.contains(it) } || Regex("^(vid|mov|pxl|rec)[-_ ]?\\d", RegexOption.IGNORE_CASE).containsMatchIn(name)) return "Meus vídeos"
        if (Regex("(?i)(?:s\\d{1,2}\\s*e\\d{1,3}|\\d{1,2}x\\d{1,3}|temporada\\s*\\d+|season\\s*\\d+)").containsMatchIn(name)) {
            return if (normalized.contains("anime")) "Animes" else "Séries"
        }
        if (normalized.contains("anime")) return "Animes"
        if (path.contains("Movies", true) || Regex("(19|20)\\d{2}").containsMatchIn(name) ||
            Regex("(?i)(1080p|720p|2160p|4k|bluray|blu[ -]?ray|web[ -]?dl|webrip|hdrip)").containsMatchIn(name)) return "Filmes"
        return "Não identificados"
    }

    private fun formatVideoDuration(durationMs: Long): String {
        val total = (durationMs / 1000).coerceAtLeast(0)
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return if (hours > 0) String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
    }
}
