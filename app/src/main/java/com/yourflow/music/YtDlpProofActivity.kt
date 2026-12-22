package com.yourflow.music

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class YtDlpProofActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var running by remember { mutableStateOf(false) }
                var result by remember {
                    mutableStateOf("Este teste baixa um áudio CC0 real com yt-dlp e converte para MP3 com FFmpeg.")
                }
                val scope = rememberCoroutineScope()
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text("Diagnóstico yt-dlp + FFmpeg", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(16.dp))
                        Text(result, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(24.dp))
                        Button(
                            onClick = {
                                scope.launch {
                                    running = true
                                    result = "Iniciando Python e yt-dlp..."
                                    val outcome = withContext(Dispatchers.IO) {
                                        runCatching {
                                            if (!Python.isStarted()) {
                                                Python.start(AndroidPlatform(this@YtDlpProofActivity))
                                            }
                                            val python = Python.getInstance()
                                            val module = python.getModule("yt_dlp_probe")
                                            val sourcePath = module.callAttr(
                                                "download_sample",
                                                cacheDir.absolutePath
                                            ).toString()
                                            val source = File(sourcePath)
                                            check(source.exists() && source.length() > 1024L) {
                                                "yt-dlp não gerou o arquivo de áudio."
                                            }

                                            val output = File(cacheDir, "yt-dlp-proof.mp3")
                                            val session = FFmpegKit.executeWithArguments(
                                                arrayOf(
                                                    "-y", "-i", source.absolutePath,
                                                    "-vn", "-codec:a", "libmp3lame",
                                                    "-b:a", "192k", output.absolutePath
                                                )
                                            )
                                            check(ReturnCode.isSuccess(session.returnCode)) {
                                                "FFmpeg não conseguiu converter o áudio para MP3."
                                            }
                                            check(output.exists() && output.length() > 1024L) {
                                                "O MP3 não foi criado corretamente."
                                            }

                                            val verify = FFmpegKit.executeWithArguments(
                                                arrayOf("-v", "error", "-i", output.absolutePath, "-f", "null", "-")
                                            )
                                            check(ReturnCode.isSuccess(verify.returnCode)) {
                                                "O MP3 foi criado, mas falhou na verificação de leitura."
                                            }
                                            "APROVADO: yt-dlp baixou " + source.length() +
                                                " bytes; FFmpeg gerou e verificou um MP3 de " +
                                                output.length() + " bytes em " + output.absolutePath
                                        }.getOrElse { error ->
                                            "FALHOU: " + (error.message ?: error.javaClass.simpleName)
                                        }
                                    }
                                    result = outcome
                                    running = false
                                }
                            },
                            enabled = !running,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (running) "Testando..." else "Executar teste real")
                        }
                    }
                }
            }
        }
    }
}
