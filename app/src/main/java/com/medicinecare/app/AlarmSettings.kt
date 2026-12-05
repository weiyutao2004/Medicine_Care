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

internal data class AlarmSettings(
    val enabled: Boolean,
    val soundName: String?,
    val confirmOnDismiss: Boolean,
    val autoSnooze: AlarmAutoSnooze,
    val volumePercent: Int,
)

internal object AlarmPreferences {
    private const val ENABLED = "enabled"
    private const val SOUND = "sound"
    private const val NAME = "sound-name"
    private const val CONFIRM_ON_DISMISS = "confirm-on-dismiss"
    private const val AUTO_SNOOZE_ENABLED = "auto-snooze-enabled"
    private const val AUTO_SNOOZE_MINUTES = "auto-snooze-minutes"
    private const val AUTO_SNOOZE_LIMIT = "auto-snooze-limit"
    private const val VOLUME = "volume-percent"
    private val soundFilename = Regex("alarm-[0-9]+\\.audio")

    private fun preferences(context: Context) =
        context.getSharedPreferences("medication-alarm", Context.MODE_PRIVATE)

    fun read(context: Context): AlarmSettings = preferences(context).let {
        AlarmSettings(
            enabled = it.getBoolean(ENABLED, true),
            soundName = it.getString(NAME, null),
            confirmOnDismiss = it.getBoolean(CONFIRM_ON_DISMISS, false),
            autoSnooze = AlarmAutoSnooze(
                enabled = it.getBoolean(AUTO_SNOOZE_ENABLED, false),
                minutes = it.getInt(AUTO_SNOOZE_MINUTES, 10).takeIf(AlarmAutoSnooze.intervals::contains) ?: 10,
                limit = it.getInt(AUTO_SNOOZE_LIMIT, 1).coerceAtLeast(1),
            ),
            volumePercent = it.getInt(VOLUME, 100).coerceIn(0, 100),
        )
    }

    fun setAutoSnooze(context: Context, auto: AlarmAutoSnooze) {
        preferences(context).edit {
            putBoolean(AUTO_SNOOZE_ENABLED, auto.enabled)
            putInt(AUTO_SNOOZE_MINUTES, auto.minutes)
            putInt(AUTO_SNOOZE_LIMIT, auto.limit)
        }
    }

    fun setVolume(context: Context, percent: Int) {
        preferences(context).edit { putInt(VOLUME, percent.coerceIn(0, 100)) }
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
