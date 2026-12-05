package com.cycor.clipmind

import android.content.Context
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Converts common Android-decodable source formats into one predictable MP4
 * profile (H.264 video + AAC audio) for transcription and clipping.
 */
object VideoNormalizer {
    /** Avoid full re-encoding for common MP4 files already using H.264 + AAC. */
    fun requiresNormalization(context: Context, source: Uri): Boolean {
        val extractor = MediaExtractor()
        return try {
            if (source.scheme == "file") extractor.setDataSource(source.path!!)
            else extractor.setDataSource(context, source, null)
            var hasVideo = false
            var hasAudio = false
            var compatible = true
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ?: continue
                when {
                    mime.startsWith("video/") -> {
                        hasVideo = true
                        if (mime != MimeTypes.VIDEO_H264) compatible = false
                    }
                    mime.startsWith("audio/") -> {
                        hasAudio = true
                        if (mime != MimeTypes.AUDIO_AAC) compatible = false
                    }
                }
            }
            !(hasVideo && hasAudio && compatible)
        } catch (_: Throwable) {
            true
        } finally {
            extractor.release()
        }
    }

    suspend fun normalize(context: Context, source: Uri): File =
        suspendCancellableCoroutine { continuation ->
            val output = File(context.cacheDir, "clipmind_normalized_${System.currentTimeMillis()}_${java.util.UUID.randomUUID()}.mp4")
            val mainHandler = Handler(Looper.getMainLooper())
            var transformer: Transformer? = null
            continuation.invokeOnCancellation {
                mainHandler.post { try { transformer?.cancel() } catch (_: Throwable) {} }
                output.delete()
            }
            mainHandler.post {
                if (!continuation.isActive) return@post
                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) {
                        if (continuation.isActive) continuation.resume(output)
                    }
                    override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                        if (continuation.isActive) {
                            val detail = exception.cause?.message ?: exception.message ?: "formato ou codec não suportado"
                            continuation.resumeWith(Result.failure(IllegalArgumentException(
                                "Não consegui preparar este vídeo para edição. O arquivo pode usar um formato ou codec que o Android não consegue decodificar. Detalhe: $detail",
                                exception
                            )))
                        }
                    }
                }
                try {
                    transformer = Transformer.Builder(context)
                        .setVideoMimeType(MimeTypes.VIDEO_H264)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .addListener(listener)
                        .build()
                    transformer!!.start(EditedMediaItem.Builder(MediaItem.fromUri(source)).build(), output.absolutePath)
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWith(Result.failure(error))
                }
            }
        }
}
