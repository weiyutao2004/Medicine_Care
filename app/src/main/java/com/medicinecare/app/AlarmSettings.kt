package com.medicinecare.app

import android.app.NotificationManager
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal data class AlarmSettings(val enabled: Boolean, val soundName: String?, val confirmOnDismiss: Boolean)

internal object AlarmPreferences {
    private const val ENABLED = "enabled"
    private const val SOUND = "sound"
    private const val NAME = "sound-name"
    private const val CONFIRM_ON_DISMISS = "confirm-on-dismiss"
    private val soundFilename = Regex("alarm-[0-9]+\\.audio")

    private fun preferences(context: Context) =
        context.getSharedPreferences("medication-alarm", Context.MODE_PRIVATE)

    fun read(context: Context): AlarmSettings = preferences(context).let {
        AlarmSettings(it.getBoolean(ENABLED, true), it.getString(NAME, null), it.getBoolean(CONFIRM_ON_DISMISS, false))
    }

    fun setConfirmOnDismiss(context: Context, enabled: Boolean) {
        preferences(context).edit { putBoolean(CONFIRM_ON_DISMISS, enabled) }
    }

    fun enable(context: Context, enabled: Boolean) {
        preferences(context).edit { putBoolean(ENABLED, enabled) }
        if (!enabled) MedicationAlarm.stop(context)
    }

    fun canShowOnLockScreen(context: Context): Boolean =
        Build.VERSION.SDK_INT < 34 ||
            context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    private fun sounds(context: Context) =
        File(context.filesDir, "alarm-sounds").also { check(it.isDirectory || it.mkdirs()) }

    fun customSound(context: Context): File? = preferences(context).getString(SOUND, null)
        ?.takeIf(soundFilename::matches)?.let { File(sounds(context), it) }?.takeIf(File::isFile)

    suspend fun chooseSound(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val displayName = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()?.take(100) ?: "本地音频"
        val file = File.createTempFile("alarm-", ".audio", sounds(context))
        try {
            val source = requireNotNull(resolver.openInputStream(uri)) { "无法读取选中的音频。" }
            source.use { input ->
                file.outputStream().use { output ->
                    require(input.copyLimited(output, MAX_ATTACHMENT_BYTES) > 0) { "选中的音频为空。" }
                }
            }
            val detector = MediaMetadataRetriever()
            val hasAudio = try {
                detector.setDataSource(file.absolutePath)
                detector.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            } catch (_: RuntimeException) {
                false
            } finally {
                detector.release()
            }
            require(hasAudio) { "无法播放此音频，请选择手机能播放的音频文件。" }
            val previous = customSound(context)
            preferences(context).edit { putString(SOUND, file.name); putString(NAME, displayName) }
            previous?.delete()
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
    }

    fun resetSound(context: Context) {
        val previous = customSound(context)
        preferences(context).edit { remove(SOUND); remove(NAME) }
        previous?.delete()
    }
}
