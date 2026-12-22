package com.yourflow.music

import android.content.ContentValues
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private data class PlaylistTrack(
    val id: String,
    val title: String,
    val artist: String,
    val duration: Int,
    val url: String,
    val thumbnail: String
)

class YtDlpImportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFC6A7FF),
                secondary = Color(0xFF9D70F5),
                background = Color(0xFF08080D),
                surface = Color(0xFF17141F)
            )) {
                var playlistUrl by remember { mutableStateOf("") }
                var playlistTitle by remember { mutableStateOf("") }
                var playlistOwner by remember { mutableStateOf("") }
                var playlistCover by remember { mutableStateOf("") }
                var tracks by remember { mutableStateOf(emptyList<PlaylistTrack>()) }
                var selectedIds by remember { mutableStateOf(emptySet<String>()) }
                var busy by remember { mutableStateOf(false) }
                var status by remember { mutableStateOf("Cole o link de uma playlist do YouTube para carregar as faixas.") }
                var currentTask by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()

                Surface(Modifier.fillMaxSize(), color = Color(0xFF08080D)) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                        Spacer(Modifier.height(18.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { finish() }) {
                                Icon(Icons.Default.ArrowBack, "Voltar", tint = Color.White)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("Importar playlist", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                                Text("yt-dlp • YourFlow", color = Color(0xFFBFA2EF), fontSize = 11.sp)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        OutlinedTextField(
                            value = playlistUrl,
                            onValueChange = { playlistUrl = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = { Text("Cole o link da playlist do YouTube") },
                            leadingIcon = { Icon(Icons.Default.Link, null) },
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = Color(0xFFC6A7FF),
                                unfocusedBorderColor = Color(0xFF393342)
                            )
                        )
                        Spacer(Modifier.height(9.dp))
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    status = "Lendo informações da playlist..."
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            if (!Python.isStarted()) Python.start(AndroidPlatform(this@YtDlpImportActivity))
                                            val raw = Python.getInstance().getModule("yt_dlp_playlist")
                                                .callAttr("read_playlist", playlistUrl.trim()).toString()
                                            JSONObject(raw)
                                        }
                                    }
                                    result.onSuccess { data ->
                                        playlistTitle = data.optString("title", "Playlist do YouTube")
                                        playlistOwner = data.optString("uploader", "")
                                        playlistCover = data.optString("thumbnail", "")
                                        val array = data.optJSONArray("entries")
                                        val loaded = mutableListOf<PlaylistTrack>()
                                        if (array != null) {
                                            for (i in 0 until array.length()) {
                                                val item = array.optJSONObject(i) ?: continue
                                                loaded += PlaylistTrack(
                                                    id = item.optString("id"),
                                                    title = item.optString("title", "Faixa sem título"),
                                                    artist = item.optString("artist", "Artista desconhecido"),
                                                    duration = item.optInt("duration", 0),
                                                    url = item.optString("url"),
                                                    thumbnail = item.optString("thumbnail")
                                                )
                                            }
                                        }
                                        tracks = loaded
                                        selectedIds = loaded.map { it.id }.toSet()
                                        status = if (loaded.isEmpty()) "A playlist foi lida, mas não retornou faixas disponíveis." else "${loaded.size} faixas carregadas. Selecione o que deseja importar."
                                    }.onFailure {
                                        status = "Não foi possível ler a playlist: ${it.message ?: it.javaClass.simpleName}"
                                        tracks = emptyList()
                                    }
                                    busy = false
                                }
                            },
                            enabled = !busy && playlistUrl.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (busy) "Aguarde..." else "Carregar playlist") }

                        if (tracks.isNotEmpty()) {
                            Spacer(Modifier.height(14.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (playlistCover.isNotBlank()) {
                                    AsyncImage(
                                        model = playlistCover,
                                        contentDescription = "Capa da playlist",
                                        modifier = Modifier.size(76.dp).clip(RoundedCornerShape(13.dp))
                                    )
                                } else {
                                    Box(Modifier.size(76.dp).clip(RoundedCornerShape(13.dp)).background(Color(0xFF34234F)), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.MusicNote, null, tint = Color(0xFFC6A7FF), modifier = Modifier.size(32.dp))
                                    }
                                }
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(playlistTitle, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 2)
                                    if (playlistOwner.isNotBlank()) Text(playlistOwner, color = Color.Gray, fontSize = 11.sp)
                                    Text("${tracks.size} faixas", color = Color(0xFFBFA2EF), fontSize = 11.sp)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${selectedIds.size} selecionadas", color = Color.White, modifier = Modifier.weight(1f))
                                TextButton(onClick = {
                                    selectedIds = if (selectedIds.size == tracks.size) emptySet() else tracks.map { it.id }.toSet()
                                }, enabled = !busy) {
                                    Text(if (selectedIds.size == tracks.size) "Desmarcar todas" else "Selecionar todas")
                                }
                            }
                            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                items(tracks, key = { it.id }) { track ->
                                    Row(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                            .background(Color(0xFF15131C)).padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = track.id in selectedIds,
                                            onCheckedChange = { checked ->
                                                selectedIds = if (checked) selectedIds + track.id else selectedIds - track.id
                                            },
                                            enabled = !busy
                                        )
                                        if (track.thumbnail.isNotBlank()) {
                                            AsyncImage(
                                                model = track.thumbnail,
                                                contentDescription = "Capa de ${track.title}",
                                                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)),
                                                contentScale = ContentScale.Crop
                                            )
                                        } else {
                                            Box(
                                                Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF30263D)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.MusicNote, null, tint = Color(0xFFBFA2EF))
                                            }
                                        }
                                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                            Text(track.title, color = Color.White, fontSize = 13.sp, maxLines = 2)
                                            Text(
                                                track.artist + if (track.duration > 0) " • ${track.duration / 60}:${(track.duration % 60).toString().padStart(2, '0')}" else "",
                                                color = Color.Gray, fontSize = 10.sp, maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                            Button(
                                onClick = {
                                    val chosen = tracks.filter { it.id in selectedIds }
                                    scope.launch {
                                        busy = true
                                        var completed = 0
                                        val errors = mutableListOf<String>()
                                        chosen.forEachIndexed { index, track ->
                                            currentTask = "Baixando ${index + 1}/${chosen.size}: ${track.title}"
                                            status = currentTask
                                            val outcome = withContext(Dispatchers.IO) {
                                                runCatching { downloadAndImport(track, playlistTitle) }
                                            }
                                            outcome.onSuccess { completed++ }.onFailure {
                                                errors += "${track.title}: ${it.message ?: "falha"}"
                                            }
                                            status = "Concluídas: $completed de ${chosen.size} • Falhas: ${errors.size}"
                                        }
                                        status = if (errors.isEmpty()) {
                                            "Concluído: $completed arquivo(s) MP3 salvo(s) em Música/YourFlow."
                                        } else {
                                            "Concluído: $completed • Falhas: ${errors.size}. " + errors.take(2).joinToString(" | ")
                                        }
                                        currentTask = ""
                                        busy = false
                                    }
                                },
                                enabled = !busy && selectedIds.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Download, null)
                                Spacer(Modifier.width(8.dp))
                                Text(if (busy) "Importando..." else "Importar ${selectedIds.size} selecionadas")
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (busy) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (currentTask.isNotBlank()) Text(currentTask, color = Color(0xFFBFA2EF), fontSize = 11.sp)
                        }
                        Text(status, color = Color(0xFFBEB7C9), fontSize = 12.sp, modifier = Modifier.padding(vertical = 10.dp))
                        Text(
                            "Use somente faixas próprias ou cujo download você tenha autorização para realizar. A disponibilidade depende do YouTube e do conteúdo.",
                            color = Color(0xFF817A8C), fontSize = 10.sp, modifier = Modifier.padding(bottom = 12.dp)
                        )
                    }
                }
            }
        }
    }

    private fun downloadAndImport(track: PlaylistTrack, album: String) {
        if (track.url.isBlank()) throw IllegalStateException("Link da faixa indisponível.")
        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        val raw = Python.getInstance().getModule("yt_dlp_playlist")
            .callAttr("download_audio", track.url, cacheDir.absolutePath).toString()
        val metadata = JSONObject(raw)
        val source = File(metadata.getString("path"))
        val artwork = metadata.optString("thumbnail_path").takeIf { it.isNotBlank() }?.let { File(it) }
        val title = metadata.optString("title", track.title).ifBlank { track.title }
        val artist = metadata.optString("artist", track.artist).ifBlank { track.artist }
        val albumName = metadata.optString("album", album).ifBlank { album }
        check(source.exists() && source.length() > 1024L) { "Arquivo de áudio não encontrado." }
        val output = File(cacheDir, "yourflow_${track.id}.mp3")
        val args = mutableListOf("-y", "-i", source.absolutePath)
        val hasArtwork = artwork?.exists() == true && artwork.length() > 0L
        if (hasArtwork) args.addAll(listOf("-i", artwork!!.absolutePath))
        args.addAll(listOf("-map", "0:a:0", "-c:a", "libmp3lame", "-b:a", "192k"))
        if (hasArtwork) {
            args.addAll(listOf("-map", "1:v:0", "-c:v", "mjpeg", "-disposition:v:0", "attached_pic"))
        }
        args.addAll(listOf(
            "-metadata", "title=$title",
            "-metadata", "artist=$artist",
            "-metadata", "album=$albumName",
            "-id3v2_version", "3",
            output.absolutePath
        ))
        val session = FFmpegKit.executeWithArguments(args.toTypedArray())
        check(ReturnCode.isSuccess(session.returnCode) && output.exists() && output.length() > 1024L) {
            "Falha ao converter a faixa ou incorporar a capa."
        }

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, safeFileName(title) + ".mp3")
            put(MediaStore.Audio.Media.TITLE, title)
            put(MediaStore.Audio.Media.ARTIST, artist)
            put(MediaStore.Audio.Media.ALBUM, albumName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/YourFlow")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            } else {
                val folder = File(getExternalFilesDir(Environment.DIRECTORY_MUSIC), "YourFlow")
                folder.mkdirs()
                @Suppress("DEPRECATION")
                put(MediaStore.Audio.Media.DATA, File(folder, safeFileName(title) + ".mp3").absolutePath)
            }
        }
        val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Não foi possível criar o arquivo na biblioteca.")
        try {
            contentResolver.openOutputStream(uri, "w")?.use { outputStream ->
                output.inputStream().use { input -> input.copyTo(outputStream) }
            } ?: throw IllegalStateException("Não foi possível gravar o MP3.")
            if (Build.VERSION.SDK_INT >= 29) {
                contentResolver.update(uri, ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }, null, null)
            }
        } catch (error: Throwable) {
            contentResolver.delete(uri, null, null)
            throw error
        } finally {
            source.delete()
            artwork?.delete()
            output.delete()
        }
    }

    private fun safeFileName(value: String): String =
        value.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(100).ifBlank { "Faixa" }
}
