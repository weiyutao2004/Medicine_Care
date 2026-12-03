package com.medicinecare.app

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal class VisitRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var output: File? = null

    @Suppress("DEPRECATION")
    fun start(onLimit: () -> Unit) {
        check(recorder == null)
        val file = File.createTempFile("recording-", ".m4a", attachmentDirectory(context))
        val media = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            media.setAudioSource(MediaRecorder.AudioSource.MIC)
            media.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            media.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            media.setAudioEncodingBitRate(64_000)
            media.setMaxDuration(30 * 60 * 1000)
            media.setMaxFileSize(MAX_ATTACHMENT_BYTES)
            media.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) onLimit()
            }
            media.setOutputFile(file.absolutePath)
            media.prepare()
            media.start()
            recorder = media
            output = file
        } catch (failure: Exception) {
            media.release()
            file.delete()
            throw failure
        }
    }

    fun stop(): Attachment? {
        val media = recorder ?: return null
        val file = requireNotNull(output)
        recorder = null
        output = null
        val completed = runCatching { media.stop() }.isSuccess
        media.release()
        if (!completed || file.length() <= 0) {
            file.delete()
            return null
        }
        val date = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        return Attachment(name = "就诊录音 $date", kind = AttachmentKind.AUDIO, path = file.name)
    }
}
