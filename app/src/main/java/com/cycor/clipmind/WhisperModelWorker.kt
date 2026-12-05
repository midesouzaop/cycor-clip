package com.cycor.clipmind

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Downloads a quantized multilingual Whisper tiny model once. */
class WhisperModelWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val modelDir = File(applicationContext.filesDir, "models/whisper-tiny")
        if (!modelDir.exists() && !modelDir.mkdirs()) return Result.failure()
        val files = listOf(
            "tiny-encoder.int8.onnx" to "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-encoder.int8.onnx",
            "tiny-decoder.int8.onnx" to "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-decoder.int8.onnx",
            "tiny-tokens.txt" to "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-tokens.txt"
        )
        return try {
            files.forEachIndexed { index, item ->
                if (isStopped) throw InterruptedException("Download cancelado")
                val target = File(modelDir, item.first)
                if (!target.exists() || target.length() < 1024) {
                    val temp = File(modelDir, item.first + ".part")
                    download(item.second, temp, index)
                    if (!temp.renameTo(target)) throw IllegalStateException("Não foi possível finalizar " + item.first)
                }
                setProgress(androidx.work.workDataOf("percent" to ((index + 1) * 100 / files.size)))
            }
            notifyFinished()
            Result.success(androidx.work.workDataOf("model_dir" to modelDir.absolutePath))
        } catch (t: Throwable) {
            modelDir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            if (t is InterruptedException) Result.failure()
            else Result.failure(androidx.work.workDataOf("error" to (t.message ?: "Falha ao baixar o modelo")))
        }
    }

    private suspend fun download(url: String, target: File, fileIndex: Int) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 60000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ClipMind/0.5 Android")
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) throw IllegalStateException("Servidor respondeu HTTP " + connection.responseCode)
            val total = connection.contentLengthLong
            var copied = 0L
            connection.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (isStopped) throw InterruptedException("Download cancelado")
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        if (total > 0) {
                            val withinFile = (copied * 100 / total).toInt().coerceIn(0, 100)
                            setProgress(androidx.work.workDataOf("percent" to ((fileIndex * 100 + withinFile) / 3)))
                        }
                    }
                    output.fd.sync()
                }
            }
            if (copied < 1024) throw IllegalStateException("Arquivo de modelo incompleto")
        } finally { connection.disconnect() }
    }

    private fun notifyFinished() {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = "clipmind_model"
        if (android.os.Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(channel, "Modelo de IA ClipMind", NotificationManager.IMPORTANCE_DEFAULT))
        manager.notify(502, NotificationCompat.Builder(applicationContext, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("ClipMind: modelo preparado")
            .setContentText("Whisper multilíngue instalado. Os arquivos permanecem no aparelho.")
            .setAutoCancel(true).build())
    }
}