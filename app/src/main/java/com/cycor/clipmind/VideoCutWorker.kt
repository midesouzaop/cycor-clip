package com.cycor.clipmind

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * First local export pipeline.
 * Copies the opening segment without re-encoding and publishes it to the user's Movies folder.
 * This is a deterministic trim, not AI-selected highlights yet.
 */
class VideoCutWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val uriText = inputData.getString(KEY_URI) ?: return Result.failure()
        val durationMs = inputData.getLong(KEY_DURATION_MS, 300_000L).coerceIn(60_000L, 600_000L)
        val startMs = inputData.getLong(KEY_START_MS, 0L).coerceAtLeast(0L)
        val optionNumber = inputData.getInt(KEY_OPTION_NUMBER, 1).coerceIn(1, 10)
        val fileName = "ClipMind_Op${optionNumber.toString().padStart(2, '0')}_${System.currentTimeMillis()}.mp4"
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var outputUri: Uri? = null
        var outputFile: File? = null
        var pendingPublished = false
        var coverUri: Uri? = null
        var coverPath: String? = null

        return try {
            setProgress(androidx.work.workDataOf("stage" to "Preparando exportação do corte", "percent" to 0))
            extractor.setDataSource(applicationContext, Uri.parse(uriText), null)
            val selectedTracks = mutableListOf<Int>()
            var videoTrack = -1
            var videoDurationUs = 0L
            var hasVideo = false
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    selectedTracks += i
                    if (mime.startsWith("video/")) {
                        hasVideo = true
                        if (videoTrack < 0) videoTrack = i
                        if (format.containsKey(MediaFormat.KEY_DURATION)) {
                            videoDurationUs = maxOf(videoDurationUs, format.getLong(MediaFormat.KEY_DURATION))
                        }
                    }
                }
            }
            if (!hasVideo || videoTrack < 0 || selectedTracks.isEmpty()) {
                throw IllegalArgumentException("O arquivo não contém uma faixa de vídeo compatível.")
            }
            if (videoDurationUs <= 0L) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(applicationContext, Uri.parse(uriText))
                    videoDurationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
                } finally { retriever.release() }
            }
            if (videoDurationUs <= 0L) throw IllegalStateException("Não foi possível identificar a duração do vídeo.")
            // O áudio pode ser mais longo que o vídeo; limite o trecho aos quadros existentes.
            val safeDurationMs = minOf(durationMs, (videoDurationUs / 1000L).coerceAtLeast(1L))
            val safeStartMs = startMs.coerceAtMost((videoDurationUs / 1000L - safeDurationMs).coerceAtLeast(0L))

            val outputDescriptor = if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ClipMind")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                outputUri = applicationContext.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Não foi possível criar o arquivo de saída.")
                applicationContext.contentResolver.openFileDescriptor(outputUri!!, "w")
                    ?: throw IllegalStateException("Não foi possível abrir o arquivo de saída.")
            } else {
                val dir = File(applicationContext.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "ClipMind")
                if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Não foi possível criar a pasta de saída.")
                outputFile = File(dir, fileName)
                null
            }

            muxer = if (outputDescriptor != null) {
                MediaMuxer(outputDescriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            } else {
                MediaMuxer(outputFile!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            }

            val trackMap = mutableMapOf<Int, Int>()
            selectedTracks.forEach { index -> trackMap[index] = muxer.addTrack(extractor.getTrackFormat(index)) }
            muxer.start()

            // MediaExtractor não entrega amostras até que as faixas sejam explicitamente selecionadas.
            selectedTracks.forEach { extractor.selectTrack(it) }

            val maxBuffer = selectedTracks.maxOf { index ->
                val format = extractor.getTrackFormat(index)
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(256 * 1024)
                } else 2 * 1024 * 1024
            }.coerceAtMost(8 * 1024 * 1024)
            val buffer = ByteBuffer.allocateDirect(maxBuffer)
            val info = android.media.MediaCodec.BufferInfo()
            val requestedStartUs = safeStartMs * 1000L
            val endUs = minOf(videoDurationUs, requestedStartUs + safeDurationMs * 1000L)
            var samples = 0
            var firstVideoPtsUs: Long? = null

            extractor.seekTo(requestedStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            setProgress(androidx.work.workDataOf("stage" to "Exportando arquivo de vídeo", "percent" to 5))
            var lastProgress = 5
            while (!isStopped) {
                buffer.clear()
                val inputTrack = extractor.sampleTrackIndex
                if (inputTrack < 0) break
                val sampleTime = extractor.sampleTime
                if (sampleTime < 0 || sampleTime >= endUs) break
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val outTrack = trackMap[inputTrack]
                if (outTrack != null) {
                    val trackMime = extractor.getTrackFormat(inputTrack).getString(MediaFormat.KEY_MIME).orEmpty()
                    if (trackMime.startsWith("video/") && firstVideoPtsUs == null) firstVideoPtsUs = sampleTime
                    val adjustedPts = (sampleTime - (firstVideoPtsUs ?: requestedStartUs)).coerceAtLeast(0L)
                    info.set(0, size, adjustedPts, extractor.sampleFlags)
                    muxer.writeSampleData(outTrack, buffer, info)
                    samples++
                }
                extractor.advance()
            }

            if (isStopped) throw InterruptedException("Processamento cancelado.")
            if (samples == 0) throw IllegalStateException("O leitor não encontrou amostras no trecho solicitado. Tente outro arquivo MP4 ou converta o vídeo para H.264/AAC.")
            muxer.stop()
            muxer.release()
            muxer = null
            outputDescriptor?.close()

            if (Build.VERSION.SDK_INT >= 29 && outputUri != null) {
                val publish = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                applicationContext.contentResolver.update(outputUri!!, publish, null, null)
                pendingPublished = true
            }

            setProgress(androidx.work.workDataOf("stage" to "Gerando capa e finalizando", "percent" to 98))
            val sourceUri = Uri.parse(uriText)
            val coverTimes = listOf(safeStartMs + 1000L, safeStartMs + safeDurationMs / 2L, safeStartMs + (safeDurationMs * 0.85f).toLong())
            val coverRefs = mutableListOf<String>()
            coverTimes.forEachIndexed { index, time ->
                val cover = try { createCover(sourceUri, fileName.removeSuffix(".mp4") + "_capa" + (index + 1) + ".jpg", time) } catch (_: Throwable) { Pair(null, null) }
                
                coverRefs += (cover.first?.toString() ?: cover.second.orEmpty())
                if (index == 0) { coverUri = cover.first; coverPath = cover.second }
            }
            showFinishedNotification(fileName)
            val result = androidx.work.Data.Builder()
                .putString(KEY_OUTPUT, outputUri?.toString() ?: outputFile?.absolutePath)
                .putString(KEY_FILE_NAME, fileName)
                .putInt(KEY_OPTION_NUMBER, optionNumber)
                .putString(KEY_COVER, coverUri?.toString() ?: coverPath)
                .putStringArray("cover_paths", coverRefs.toTypedArray())
                .build()
            Result.success(result)
        } catch (t: Throwable) {
            if (outputUri != null && !pendingPublished) {
                try { applicationContext.contentResolver.delete(outputUri!!, null, null) } catch (_: Throwable) {}
            }
            outputFile?.delete()
            if (coverUri != null) try { applicationContext.contentResolver.delete(coverUri!!, null, null) } catch (_: Throwable) {}
            if (coverPath != null) try { File(coverPath!!).delete() } catch (_: Throwable) {}
            if (t is InterruptedException) Result.failure()
            else Result.failure(androidx.work.Data.Builder().putString("error", t.message ?: "Falha ao processar vídeo").build())
        } finally {
            try { muxer?.release() } catch (_: Throwable) {}
            extractor.release()
        }
    }


    private fun createCover(source: Uri, fileName: String, frameTimeMs: Long): Pair<Uri?, String?> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(applicationContext, source)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frameTimeUs = frameTimeMs.coerceIn(0L, duration.coerceAtLeast(1L) - 1L) * 1000L
            val bitmap = retriever.getFrameAtTime(frameTimeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: throw IllegalStateException("Não foi possível gerar a capa deste vídeo.")
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ClipMind")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val uri = applicationContext.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("Não foi possível criar a imagem de capa.")
                    try {
                        applicationContext.contentResolver.openOutputStream(uri)?.use { stream ->
                            if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, stream)) {
                                throw IllegalStateException("Falha ao gravar a imagem de capa.")
                            }
                        } ?: throw IllegalStateException("Não foi possível gravar a imagem de capa.")
                        val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                        applicationContext.contentResolver.update(uri, publish, null, null)
                        Pair(uri, null)
                    } catch (t: Throwable) {
                        applicationContext.contentResolver.delete(uri, null, null)
                        throw t
                    }
                } else {
                    val dir = File(applicationContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "ClipMind")
                    if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Não foi possível criar a pasta de capas.")
                    val file = File(dir, fileName)
                    file.outputStream().use { stream ->
                        if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, stream)) {
                            throw IllegalStateException("Falha ao gravar a imagem de capa.")
                        }
                    }
                    Pair(null, file.absolutePath)
                }
            } finally { bitmap.recycle() }
        } finally { retriever.release() }
    }

    private fun showFinishedNotification(fileName: String) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "clipmind_jobs"
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channelId, "Processamento ClipMind", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("ClipMind: corte exportado")
            .setContentText("Salvo em Filmes/ClipMind/$fileName")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Seu vídeo foi exportado para a pasta Filmes/ClipMind e está disponível na galeria."))
            .setAutoCancel(true)
            .build()
        manager.notify(fileName.hashCode(), notification)
    }

    companion object {
        const val KEY_URI = "video_uri"
        const val KEY_DURATION_MS = "duration_ms"
        const val KEY_START_MS = "start_ms"
        const val KEY_OUTPUT = "output_path"
        const val KEY_FILE_NAME = "output_file_name"
        const val KEY_COVER = "cover_path"
        const val KEY_OPTION_NUMBER = "option_number"
        const val KEY_JOB_TAG = "job_tag"
    }
}
