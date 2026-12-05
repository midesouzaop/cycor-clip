package com.cycor.clipmind

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.File
import java.nio.ByteBuffer

/** Local, offline first-pass cutter. It remuxes the opening segment without re-encoding. */
class VideoCutWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val uriText = inputData.getString(KEY_URI) ?: return Result.failure()
        val durationMs = inputData.getLong(KEY_DURATION_MS, 300_000L).coerceIn(60_000L, 600_000L)
        val outputDir = File(applicationContext.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "ClipMind")
        if (!outputDir.exists() && !outputDir.mkdirs()) return Result.failure()
        val output = File(outputDir, "ClipMind_${System.currentTimeMillis()}.mp4")
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(applicationContext, Uri.parse(uriText), null)
            val selected = mutableMapOf<Int, Int>()
            var videoFound = false
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    selected[i] = i
                    if (mime.startsWith("video/")) videoFound = true
                }
            }
            if (!videoFound || selected.isEmpty()) return Result.failure()
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outputTracks = mutableMapOf<Int, Int>()
            selected.keys.forEach { inputTrack -> outputTracks[inputTrack] = muxer.addTrack(extractor.getTrackFormat(inputTrack)) }
            muxer.start()
            val startUs = 0L
            val endUs = durationMs * 1000L
            val maxBuffer = selected.keys.maxOf { track ->
                val f = extractor.getTrackFormat(track)
                if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(256 * 1024) else 2 * 1024 * 1024
            }.coerceAtMost(16 * 1024 * 1024)
            val buffer = ByteBuffer.allocate(maxBuffer)
            val info = MediaCodec.BufferInfo()
            var writtenSamples = 0
            while (!isStopped) {
                buffer.clear()
                val track = extractor.sampleTrackIndex
                if (track < 0) break
                val time = extractor.sampleTime
                if (time < 0 || time >= endUs) break
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.set(0, size, (time - startUs).coerceAtLeast(0L), extractor.sampleFlags)
                val outTrack = outputTracks[track]
                if (outTrack != null) { muxer.writeSampleData(outTrack, buffer, info); writtenSamples++ }
                extractor.advance()
            }
            if (writtenSamples == 0) throw IllegalStateException("Nenhum quadro de vídeo pôde ser exportado")
            muxer.stop()
            showFinishedNotification(output)
            Result.success(androidx.work.Data.Builder().putString(KEY_OUTPUT, output.absolutePath).build())
        } catch (t: Throwable) {
            output.delete()
            Result.failure(androidx.work.Data.Builder().putString("error", t.message ?: "Falha ao processar vídeo").build())
        } finally {
            try { muxer?.release() } catch (_: Throwable) {}
            extractor.release()
        }
    }

    private fun showFinishedNotification(file: File) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "clipmind_jobs"
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(channelId, "Processamento ClipMind", NotificationManager.IMPORTANCE_DEFAULT))
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("ClipMind: vídeo pronto")
            .setContentText("Arquivo salvo na pasta privada de mídia do ClipMind")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Seu primeiro corte local foi salvo em ${file.name}. Abra a pasta de mídia do ClipMind para acessar o arquivo."))
            .setAutoCancel(true).build()
        manager.notify(file.name.hashCode(), notification)
    }

    companion object {
        const val KEY_URI = "video_uri"
        const val KEY_DURATION_MS = "duration_ms"
        const val KEY_OUTPUT = "output_path"
    }
}
