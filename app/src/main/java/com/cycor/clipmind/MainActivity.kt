package com.cycor.clipmind

import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF111923)
private val Panel = Color(0xFF1B2734)
private val Blue = Color(0xFF8FA9C2)
private val Pink = Color(0xFFD65A9E)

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
    var topic by remember { mutableStateOf("") }
    var duration by remember { mutableStateOf("5 minutos") }
    var status by remember { mutableStateOf("Pronto para receber seu vídeo") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { activity.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            videoUri = uri
            videoName = uri.lastPathSegment ?: "Vídeo selecionado"
            status = "Vídeo selecionado. Pronto para criar um primeiro corte local."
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
                    Text("Primeiro motor local de corte. Sem cadastro e sem envio para a nuvem.", color = Color(0xFFAFBAC5), fontSize = 14.sp)
                }

                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.VideoLibrary, null, tint = Blue)
                            Spacer(Modifier.width(8.dp))
                            Text("1. Adicionar vídeo", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedTextField(value = youtubeUrl, onValueChange = { youtubeUrl = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Link do YouTube (em desenvolvimento)") }, placeholder = { Text("https://youtube.com/...") }, singleLine = true)
                        OutlinedButton(onClick = { picker.launch(arrayOf("video/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Rounded.VideoLibrary, null); Spacer(Modifier.width(8.dp)); Text("Escolher vídeo do celular")
                        }
                        Text(videoName, color = Blue, fontSize = 12.sp)
                    }
                }

                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("2. Assunto (próxima versão)", fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(value = topic, onValueChange = { topic = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Assunto (deixe vazio para a IA decidir)") }, placeholder = { Text("Disponível na versão inteligente futura") }, singleLine = true)
                        Text("Duração do primeiro corte local", color = Blue, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("1 minuto", "5 minutos", "10 minutos").forEach { option ->
                                FilterChip(selected = duration == option, onClick = { duration = option }, label = { Text(option) })
                            }
                        }
                    }
                }

                Button(onClick = {
                    val selected = videoUri
                    if (selected == null) { status = "Selecione um arquivo de vídeo primeiro." }
                    else {
                        val durationMs = when (duration) { "1 minuto" -> 60_000L; "10 minutos" -> 600_000L; else -> 300_000L }
                        val request = OneTimeWorkRequestBuilder<VideoCutWorker>()
                            .setInputData(workDataOf(VideoCutWorker.KEY_URI to selected.toString(), VideoCutWorker.KEY_DURATION_MS to durationMs))
                            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 20, TimeUnit.SECONDS).build()
                        WorkManager.getInstance(activity).enqueue(request)
                        status = "Corte local iniciado em segundo plano. Você receberá uma notificação quando terminar."
                    }
                }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(16.dp)) {
                    Icon(Icons.Rounded.AutoAwesome, null); Spacer(Modifier.width(9.dp)); Text("GERAR CORTES", fontWeight = FontWeight.Bold)
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF202C38)), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("STATUS", color = Blue, fontSize = 10.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Bold)
                        Text(status, fontSize = 13.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Image, tint = Pink, contentDescription = null)
                    Text("Primeiro corte local • processamento em segundo plano", color = Color(0xFFAFBAC5), fontSize = 12.sp)
                }
                Text("ClipMind 0.2 • motor local experimental", color = Color(0xFF738292), fontSize = 10.sp)
            }
        }
    }
}
