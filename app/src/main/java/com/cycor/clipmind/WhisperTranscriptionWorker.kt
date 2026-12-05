package com.cycor.clipmind

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.io.File
import java.nio.ByteOrder
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Offline Portuguese transcription for a user-imported local video. */
class WhisperTranscriptionWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val uriText = inputData.getString(KEY_URI) ?: return Result.failure()
        val modelDir = File(applicationContext.filesDir, "models/whisper-tiny")
        val encoder = File(modelDir, "tiny-encoder.int8.onnx")
        val decoder = File(modelDir, "tiny-decoder.int8.onnx")
        val tokens = File(modelDir, "tiny-tokens.txt")
        if (!encoder.exists() || !decoder.exists() || !tokens.exists()) {
            return Result.failure(androidx.work.workDataOf("error" to "Prepare primeiro o modelo de voz offline."))
        }

        var recognizer: OfflineRecognizer? = null
        var normalizedFile: File? = null
        var keepNormalizedFile = false
        return try {
            val staleLimit = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
            applicationContext.cacheDir.listFiles()
                ?.filter { it.name.startsWith("clipmind_normalized_") && it.lastModified() < staleLimit }
                ?.forEach { it.delete() }
            val sourceUri = Uri.parse(uriText)
            if (VideoNormalizer.requiresNormalization(applicationContext, sourceUri)) {
                setProgress(androidx.work.workDataOf("stage" to "Preparando formato de vídeo", "percent" to 2))
                normalizedFile = VideoNormalizer.normalize(applicationContext, sourceUri)
            }
            val processingUri = normalizedFile?.let { Uri.fromFile(it) } ?: sourceUri
            setProgress(androidx.work.workDataOf("stage" to "Lendo áudio do vídeo", "percent" to 3))
            val audio = decodeAudio(processingUri)
            if (audio.isEmpty()) throw IllegalStateException("Não foi possível extrair áudio deste vídeo.")

            setProgress(androidx.work.workDataOf("stage" to "Carregando Whisper"))
            val modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = encoder.absolutePath,
                    decoder = decoder.absolutePath,
                    language = "pt",
                    task = "transcribe",
                    enableTokenTimestamps = true
                ),
                tokens = tokens.absolutePath,
                modelType = "whisper",
                numThreads = 4,
                provider = "cpu"
            )
            val engine = OfflineRecognizer(
                config = OfflineRecognizerConfig(modelConfig = modelConfig)
            )
            recognizer = engine

            val result = StringBuilder()
            val subtitleCues = mutableListOf<SubtitleCue>()
            val chunkSize = 30 * 16000
            val chunks = ceil(audio.size.toDouble() / chunkSize).toInt()
            for (index in 0 until chunks) {
                if (isStopped) throw InterruptedException("Transcrição cancelada.")
                val start = index * chunkSize
                val end = min(audio.size, start + chunkSize)
                val samples = audio.copyOfRange(start, end)
                val stream = engine.createStream()
                try {
                    stream.acceptWaveform(samples, sampleRate = 16000)
                    engine.decode(stream)
                    val decoded = engine.getResult(stream)
                    val text = decoded.text.trim()
                    if (text.isNotBlank()) result.append(text).append("\n\n")
                    subtitleCues.addAll(buildCues(decoded.tokens, decoded.timestamps, start / 16000f))
                } finally {
                    stream.release()
                }
                setProgress(androidx.work.workDataOf(
                    "stage" to "Transcrevendo áudio",
                    "percent" to ((index + 1) * 100 / chunks)
                ))
            }

            val transcript = result.toString().trim()
            if (transcript.isBlank()) throw IllegalStateException("O Whisper não identificou fala neste vídeo.")
            val requestedDuration = inputData.getLong(KEY_DURATION_MS, 300_000L).coerceIn(60_000L, 600_000L)
            val topic = inputData.getString(KEY_TOPIC).orEmpty().trim()
            val starts = chooseHighlightStarts(subtitleCues, requestedDuration / 1000f, topic, 10)
            setProgress(workDataOf("stage" to "Preparando 10 opções de corte", "percent" to 100))
            val jobTag = inputData.getString(KEY_JOB_TAG)
            val requests = starts.mapIndexed { index, startSeconds ->
                val builder = OneTimeWorkRequestBuilder<VideoCutWorker>()
                    .setInputData(workDataOf(
                        VideoCutWorker.KEY_URI to processingUri.toString(),
                        VideoCutWorker.KEY_START_MS to (startSeconds * 1000L),
                        VideoCutWorker.KEY_DURATION_MS to requestedDuration,
                        VideoCutWorker.KEY_OPTION_NUMBER to (index + 1)
                    ))
                jobTag?.takeIf { it.isNotBlank() }?.let { builder.addTag(it) }
                builder.build()
            }
            WorkManager.getInstance(applicationContext).enqueue(requests)
            keepNormalizedFile = normalizedFile != null
            val fileName = "transcricao-${System.currentTimeMillis()}.txt"
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/ClipMind")
            }
            val outputUri = applicationContext.contentResolver.insert(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: throw IllegalStateException("Não foi possível criar o arquivo de transcrição.")
            applicationContext.contentResolver.openOutputStream(outputUri)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(transcript)
            } ?: throw IllegalStateException("Não foi possível salvar a transcrição.")
            val srtName = fileName.removeSuffix(".txt") + ".srt"
            val srtValues = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, srtName)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/x-subrip")
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/ClipMind")
            }
            val srtUri = applicationContext.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, srtValues)
                ?: throw IllegalStateException("Não foi possível criar o arquivo SRT.")
            applicationContext.contentResolver.openOutputStream(srtUri)?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
                subtitleCues.forEachIndexed { index, cue ->
                    writer.write("${index + 1}\n${formatSrtTime(cue.start)} --> ${formatSrtTime(cue.end)}\n${cue.text}\n\n")
                }
            } ?: throw IllegalStateException("Não foi possível salvar as legendas.")
            notifyDone()
            Result.success(androidx.work.workDataOf("transcript_uri" to outputUri.toString(), "srt_uri" to srtUri.toString()))
        } catch (t: Throwable) {
            if (t is InterruptedException) Result.failure()
            else Result.failure(androidx.work.workDataOf("error" to (t.message ?: "Falha na transcrição local.")))
        } finally {
            try { recognizer?.release() } catch (_: Exception) {}
            if (!keepNormalizedFile) normalizedFile?.delete()
        }
    }

    private data class SubtitleCue(val start: Float, val end: Float, val text: String)

    private fun chooseHighlightStarts(cues: List<SubtitleCue>, requestedSeconds: Float, topic: String, count: Int): List<Float> {
        if (cues.isEmpty()) return listOf(0f)
        val totalSeconds = cues.maxOf { it.end }.coerceAtLeast(1f)
        val window = min(requestedSeconds, totalSeconds)
        if (totalSeconds <= window) return listOf(0f)
        val topicTerms = topic.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.toSet()
        val step = max(15f, window * 0.35f)
        val candidates = generateSequence(0f) { it + step }.takeWhile { it + window <= totalSeconds }.toList()
        val ranked = candidates.map { start ->
            val selected = cues.filter { it.start < start + window && it.end > start }
            val words = Regex("[\\p{L}\\p{N}]{3,}").findAll(selected.joinToString(" ") { it.text }.lowercase()).map { it.value }.toList()
            val uniqueRatio = if (words.isEmpty()) 0.0 else words.toSet().size.toDouble() / words.size
            val density = words.size.toDouble() / window
            val emphasis = selected.sumOf { cue -> cue.text.count { it == '?' || it == '!' }.toDouble() }
            val topicHits = if (topicTerms.isEmpty()) 0 else words.count { it in topicTerms }
            val score = density * 2.0 + uniqueRatio * 8.0 + emphasis * 0.35 + topicHits * (if (topicTerms.isEmpty()) 0.0 else 3.0)
            start to score
        }.sortedByDescending { it.second }
        val selected = mutableListOf<Float>()
        for ((start, _) in ranked) {
            if (selected.none { kotlin.math.abs(it - start) < window * 0.65f }) selected += start
            if (selected.size == count) break
        }
        return selected.ifEmpty { listOf(0f) }.sorted()
    }

    private fun buildCues(tokens: Array<String>, timestamps: FloatArray, offsetSeconds: Float): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        var text = StringBuilder()
        var cueStart = -1f
        var lastTime = 0f
        var cueEnd = 0f
        fun flush() {
            val value = text.toString().trim()
            if (value.isNotBlank() && cueStart >= 0f) cues += SubtitleCue(offsetSeconds + cueStart, offsetSeconds + max(cueStart + 0.35f, cueEnd), value)
            text = StringBuilder()
            cueStart = -1f
        }
        for (i in tokens.indices) {
            val time = timestamps.getOrNull(i) ?: continue
            val token = tokens[i].replace("▁", " ")
            if (token.isBlank()) continue
            if (cueStart >= 0f && (time - lastTime > 1.25f || text.length + token.length > 46 || time - cueStart > 4.5f)) flush()
            if (cueStart < 0f) cueStart = time
            text.append(token)
            lastTime = time
            cueEnd = timestamps.getOrNull(i + 1) ?: (time + 0.45f)
        }
        flush()
        return cues
    }

    private fun formatSrtTime(seconds: Float): String {
        val millis = (seconds.coerceAtLeast(0f) * 1000).toLong()
        return "%02d:%02d:%02d,%03d".format(millis / 3600000, (millis % 3600000) / 60000, (millis % 60000) / 1000, millis % 1000)
    }
    /** Decode the first audio track to mono 16 kHz float PCM using Android codecs. */
    private fun decodeAudio(uri: Uri): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (uri.scheme == "file") extractor.setDataSource(uri.path!!) else extractor.setDataSource(applicationContext, uri, null)
            var track = -1
            var sourceRate = 0
            var channels = 1
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    track = i
                    sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    break
                }
            }
            if (track < 0 || sourceRate <= 0) throw IllegalStateException("O arquivo não contém uma faixa de áudio compatível.")
            extractor.selectTrack(track)
            val inputFormat = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(inputFormat.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val accumulator = FloatAccumulator()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var outputRate = sourceRate
            var outputChannels = channels
            var pcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT
            while (!outputDone && !isStopped) {
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10000)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)!!
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10000)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val format = codec.outputFormat
                        outputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        outputChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outputIndex >= 0 -> {
                        val buffer = codec.getOutputBuffer(outputIndex)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val pcm = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
                            val mono = if (pcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
                                FloatArray(info.size / 4) { pcm.getFloat() }
                            } else {
                                FloatArray(info.size / 2) { pcm.getShort() / 32768.0f }
                            }
                            val frames = mono.size / max(1, outputChannels)
                            val downmixed = FloatArray(frames)
                            for (frame in 0 until frames) {
                                var sum = 0f
                                for (channel in 0 until outputChannels) sum += mono[frame * outputChannels + channel]
                                downmixed[frame] = sum / outputChannels
                            }
                            accumulator.append(resample(downmixed, outputRate, 16000))
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            if (isStopped) throw InterruptedException("Transcrição cancelada.")
            return accumulator.toArray()
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }

    private fun resample(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (input.isEmpty()) return input
        if (fromRate == toRate) return input
        val outputSize = (input.size.toDouble() * toRate / fromRate).toInt().coerceAtLeast(1)
        return FloatArray(outputSize) { i ->
            val position = i.toDouble() * fromRate / toRate
            val left = position.toInt().coerceIn(0, input.lastIndex)
            val right = min(input.lastIndex, left + 1)
            val fraction = (position - left).toFloat()
            input[left] * (1f - fraction) + input[right] * fraction
        }
    }

    private fun notifyDone() {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val channel = "clipmind_transcription"
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(android.app.NotificationChannel(channel, "Transcrição ClipMind", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        }
        manager.notify(503, androidx.core.app.NotificationCompat.Builder(applicationContext, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("ClipMind: transcrição concluída")
            .setContentText("Arquivo salvo em Download/ClipMind.")
            .setAutoCancel(true).build())
    }

    private class FloatAccumulator {
        private var values = FloatArray(32768)
        private var count = 0
        fun append(chunk: FloatArray) {
            if (count + chunk.size > values.size) values = values.copyOf(max(values.size * 2, count + chunk.size))
            chunk.copyInto(values, count)
            count += chunk.size
        }
        fun toArray() = values.copyOf(count)
    }

    companion object {
        const val KEY_URI = "video_uri"
        const val KEY_DURATION_MS = "duration_ms"
        const val KEY_TOPIC = "topic"
        const val KEY_JOB_TAG = "job_tag"
    }
}
