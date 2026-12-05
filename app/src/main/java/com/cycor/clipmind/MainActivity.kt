package com.cycor.clipmind

import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.compose.runtime.livedata.observeAsState
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import androidx.work.OneTimeWorkRequest
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF111923)
private val Panel = Color(0xFF1B2734)
private val Blue = Color(0xFF8FA9C2)
private val Pink = Color(0xFFD65A9E)

private data class YoutubePreview(val id: String, val title: String, val author: String, val thumbnail: Bitmap?)

private fun youtubeVideoId(raw: String): String? {
    return try {
        val uri = Uri.parse(raw.trim())
        val host = (uri.host ?: "").lowercase()
        when {
            host == "youtu.be" || host == "www.youtu.be" -> uri.lastPathSegment?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
            host.endsWith("youtube.com") || host == "youtube-nocookie.com" -> {
                val candidate = when {
                    uri.path == "/watch" -> uri.getQueryParameter("v")
                    uri.pathSegments.firstOrNull() in listOf("shorts", "embed", "live") -> uri.pathSegments.getOrNull(1)
                    else -> null
                }
                candidate?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
            }
            else -> null
        }
    } catch (_: Exception) { null }
}

private suspend fun loadYoutubePreview(raw: String): YoutubePreview = withContext(Dispatchers.IO) {
    val id = youtubeVideoId(raw) ?: throw IllegalArgumentException("Link do YouTube inválido.")
    val encoded = URLEncoder.encode(raw.trim(), "UTF-8")
    val metadataConnection = (URL("https://www.youtube.com/oembed?url=$encoded&format=json").openConnection() as HttpURLConnection).apply {
        connectTimeout = 10000
        readTimeout = 10000
        setRequestProperty("User-Agent", "ClipMind/0.2 Android")
    }
    val metadata = try {
        metadataConnection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
    } finally { metadataConnection.disconnect() }

    val bitmapConnection = (URL("https://img.youtube.com/vi/$id/hqdefault.jpg").openConnection() as HttpURLConnection).apply {
        connectTimeout = 10000
        readTimeout = 10000
    }
    val bitmap = try {
        bitmapConnection.inputStream.use { BitmapFactory.decodeStream(it) }
    } catch (_: Exception) { null } finally { bitmapConnection.disconnect() }

    YoutubePreview(id, metadata.optString("title", "Vídeo do YouTube"), metadata.optString("author_name", "Canal do YouTube"), bitmap)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 410)
        }
        setContent { ClipMindScreen(this) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClipMindScreen(activity: ComponentActivity) {
    var videoUri by remember { mutableStateOf<Uri?>(null) }
    var videoName by remember { mutableStateOf("Nenhum vídeo selecionado") }
    var youtubeUrl by remember { mutableStateOf("") }
    var youtubePreview by remember { mutableStateOf<YoutubePreview?>(null) }
    var previewMessage by remember { mutableStateOf("Cole um link do YouTube para identificar o vídeo.") }
    var previewLoading by remember { mutableStateOf(false) }
    var topic by remember { mutableStateOf("") }
    var duration by remember { mutableStateOf("5 minutos") }
    var status by remember { mutableStateOf("Pronto para receber seu vídeo") }
    var generationTag by remember { mutableStateOf("clipmind_generation_idle") }
    val generationInfos by WorkManager.getInstance(activity).getWorkInfosByTagLiveData(generationTag).observeAsState(emptyList())
    val activeInfo = generationInfos.firstOrNull { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
    val generationStatus = when {
        generationInfos.any { it.state == WorkInfo.State.FAILED } -> "Falha: " + (generationInfos.firstOrNull { it.state == WorkInfo.State.FAILED }?.outputData?.getString("error") ?: "não foi possível processar o vídeo.")
        generationInfos.isNotEmpty() && generationInfos.all { it.state == WorkInfo.State.SUCCEEDED } -> "Corte concluído! Procure o arquivo em Filmes/ClipMind."
        activeInfo != null -> activeInfo.progress.getString("stage") ?: if (activeInfo.state == WorkInfo.State.ENQUEUED) "Na fila de processamento..." else "Processando vídeo..."
        else -> status
    }
    val generationPercent = activeInfo?.progress?.getInt("percent", 0) ?: 0
    var whisperModelReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            val dir = java.io.File(activity.filesDir, "models/whisper-tiny")
            whisperModelReady = listOf("tiny-encoder.int8.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt").all { java.io.File(dir, it).exists() }
            delay(1000)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { activity.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            videoUri = uri
            videoName = uri.lastPathSegment ?: "Vídeo selecionado"
            status = "Arquivo importado. Pronto para processamento local."
        }
    }

    LaunchedEffect(youtubeUrl) {
        youtubePreview = null
        val candidate = youtubeUrl.trim()
        if (candidate.isBlank()) {
            previewMessage = "Cole um link do YouTube para identificar o vídeo."
        } else if (youtubeVideoId(candidate) == null) {
            previewMessage = "Aguardando um link válido do YouTube."
        } else {
            delay(650)
            previewLoading = true
            previewMessage = "Identificando vídeo..."
            try {
                youtubePreview = loadYoutubePreview(candidate)
                previewMessage = "Vídeo identificado. Importe o arquivo original para liberar a edição."
            } catch (error: Exception) {
                previewMessage = error.message ?: "Não foi possível carregar a prévia. Verifique a conexão."
            } finally { previewLoading = false }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Pink, secondary = Blue, background = Ink, surface = Panel,
        onPrimary = Color.White, onBackground = Color(0xFFF1F4F7), onSurface = Color(0xFFF1F4F7)
    )) {
        Scaffold(containerColor = Ink) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(54.dp).background(Brush.linearGradient(listOf(Color(0xFF34495C), Ink)), RoundedCornerShape(16.dp)).border(1.dp, Blue.copy(alpha=.45f), RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.ContentCut, null, tint = Color.White, modifier = Modifier.size(27.dp))
                    }
                    Column {
                        Text("ClipMind", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                        Text("INTELLIGENT VIDEO CLIPPER", color = Blue, fontSize = 10.sp, letterSpacing = 1.5.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    Icon(Icons.Rounded.AutoAwesome, null, tint = Pink)
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Transforme vídeos em conteúdo.", fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
                    Text("Processamento local, sem cadastro e sem envio do vídeo para a nuvem.", color = Color(0xFFAFBAC5), fontSize = 14.sp)
                }

                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.VideoLibrary, null, tint = Blue)
                            Spacer(Modifier.width(8.dp))
                            Text("1. Adicionar vídeo", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedTextField(
                            value = youtubeUrl,
                            onValueChange = { youtubeUrl = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Link do YouTube") },
                            placeholder = { Text("https://youtube.com/...") },
                            singleLine = true
                        )
                        if (previewLoading) {
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Pink)
                        }
                        youtubePreview?.let { preview ->
                            preview.thumbnail?.let { bitmap ->
                                Image(bitmap.asImageBitmap(), contentDescription = "Miniatura do vídeo", modifier = Modifier.fillMaxWidth().height(170.dp), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                            }
                            Text(preview.title, fontWeight = FontWeight.SemiBold)
                            Text(preview.author, color = Blue, fontSize = 12.sp)
                        }
                        Text(previewMessage, color = Color(0xFFAFBAC5), fontSize = 12.sp)
                        OutlinedButton(onClick = { picker.launch(arrayOf("video/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Rounded.VideoLibrary, null); Spacer(Modifier.width(8.dp)); Text("Importar arquivo original do celular")
                        }
                        Text(videoName, color = Blue, fontSize = 12.sp)
                    }
                }

                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("2. Personalizar cortes", fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(value = topic, onValueChange = { topic = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Assunto (opcional)") }, placeholder = { Text("Deixe vazio para seleção automática") }, singleLine = true)
                        Text("Duração do corte", color = Blue, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("1 minuto", "5 minutos", "10 minutos").forEach { option ->
                                FilterChip(selected = duration == option, onClick = { duration = option }, label = { Text(option) })
                            }
                        }
                    }
                }

                OutlinedButton(onClick = {
                    val request = OneTimeWorkRequestBuilder<WhisperModelWorker>().build()
                    WorkManager.getInstance(activity).enqueueUniqueWork("clipmind_whisper_model", ExistingWorkPolicy.KEEP, request)
                    status = "Preparando o modelo Whisper multilíngue. O download é feito uma única vez; a inferência será local."
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text(if (whisperModelReady) "MODELO DE VOZ INSTALADO" else "PREPARAR IA OFFLINE (MODELO DE VOZ)")
                }
                Text(if (whisperModelReady) "Modelo multilíngue disponível neste aparelho." else "Modelo Whisper multilíngue: download inicial aproximado de 104 MB.", color = Blue, fontSize = 11.sp)

                OutlinedButton(onClick = {
                    val selected = videoUri
                    if (selected == null) {
                        status = "Importe primeiro o arquivo original do vídeo."
                    } else if (!whisperModelReady) {
                        status = "Prepare primeiro o modelo de voz offline."
                    } else {
                        val request = OneTimeWorkRequestBuilder<WhisperTranscriptionWorker>()
                            .setInputData(workDataOf(WhisperTranscriptionWorker.KEY_URI to selected.toString()))
                            .build()
                        WorkManager.getInstance(activity).enqueue(request)
                        status = "Transcrição em português iniciada. O processamento acontece no aparelho."
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text("TRANSCRIBIR ÁUDIO OFFLINE")
                }

                Button(onClick = {
                    val selected = videoUri
                    if (selected == null) {
                        status = if (youtubePreview != null) "Link identificado. Importe o arquivo original para iniciar a edição." else "Cole um link válido ou selecione um arquivo de vídeo."
                    } else if (!whisperModelReady) {
                        status = "Prepare primeiro o modelo Whisper offline."
                    } else {
                        val durationMs = when (duration) { "1 minuto" -> 60_000L; "10 minutos" -> 600_000L; else -> 300_000L }
                        val jobTag = "clipmind_generation_${java.util.UUID.randomUUID()}"
                        generationTag = jobTag
                        val request = OneTimeWorkRequestBuilder<WhisperTranscriptionWorker>()
                            .addTag(jobTag)
                            .setInputData(workDataOf(
                                WhisperTranscriptionWorker.KEY_URI to selected.toString(),
                                WhisperTranscriptionWorker.KEY_DURATION_MS to durationMs,
                                WhisperTranscriptionWorker.KEY_TOPIC to topic,
                                WhisperTranscriptionWorker.KEY_JOB_TAG to jobTag
                            ))
                            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 20, TimeUnit.SECONDS).build()
                        WorkManager.getInstance(activity).enqueue(request)
                        status = "Analisando a fala e selecionando o melhor trecho. A exportação será automática."
                    }
                }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(16.dp)) {
                    Icon(Icons.Rounded.AutoAwesome, null); Spacer(Modifier.width(9.dp)); Text("GERAR CORTES", fontWeight = FontWeight.Bold)
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF202C38)), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("STATUS", color = Blue, fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Bold)
                        Text(generationStatus, fontSize = 13.sp)
                        if (activeInfo != null) {
                            if (generationPercent > 0) LinearProgressIndicator(progress = { generationPercent / 100f }, modifier = Modifier.fillMaxWidth(), color = Pink)
                            else LinearProgressIndicator(Modifier.fillMaxWidth(), color = Pink)
                            if (generationPercent > 0) Text("$generationPercent%", color = Blue, fontSize = 11.sp)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Image, tint = Pink, contentDescription = null)
                    Text("Identificação por link • importação e processamento local", color = Color(0xFFAFBAC5), fontSize = 12.sp)
                }
                Text("ClipMind 0.7 • seleção automática de trechos offline", color = Color(0xFF738292), fontSize = 10.sp)
            }
        }
    }
}
