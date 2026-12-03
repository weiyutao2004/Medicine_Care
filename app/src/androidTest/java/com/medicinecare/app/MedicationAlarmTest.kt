package com.medicinecare.app

import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.PowerManager
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class MedicationAlarmTest {
    @Test
    fun scheduledMedicationStartsAudioAndWakesTheScreen() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(ReminderScheduler.canNotify(context))
        assumeTrue(ReminderScheduler.canScheduleExact(context))
        assumeTrue(AlarmPreferences.canShowOnLockScreen(context))
        val power = context.getSystemService(PowerManager::class.java)
        val audio = context.getSystemService(AudioManager::class.java)
        val store = CareStore.get(context)
        val original = store.load()
        val originalAlarm = AlarmPreferences.read(context)
        assumeTrue(originalAlarm.soundName == null)
        val source = File.createTempFile("test-alarm-", ".wav", context.cacheDir)
        context.resources.openRawResource(R.raw.medication_alarm).use { input ->
            source.outputStream().use { input.copyTo(it) }
        }
        try {
            AlarmPreferences.chooseSound(context, Uri.fromFile(source))
            assertNotNull(AlarmPreferences.customSound(context))
            source.delete()
            assertNotNull(AlarmPreferences.customSound(context))
            AlarmPreferences.enable(context, true)
            val now = LocalDateTime.now()
            val at = now.plusSeconds(18).withNano(0)
            val state = exampleState(now).let {
                val medication = it.medicines.first()
                it.copy(
                    medicines = listOf(medication.copy(plan = medication.plan!!.copy(times = listOf(at.toLocalTime()),
                        start = at.toLocalDate(), end = at.toLocalDate()))),
                    events = emptyList(),
                )
            }
            store.update { state }
            instrumentation.uiAutomation.executeShellCommand("input keyevent 223").close()
            withTimeout(9_000) { while (power.isInteractive) delay(250) }
            withTimeout(35_000) { while (MedicationAlarm.active.value == null) delay(250) }
            assertEquals(state.nextTask(now)?.first?.id, MedicationAlarm.active.value?.id)
            withTimeout(18_000) {
                while (audio.activePlaybackConfigurations.none { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }) {
                    delay(250)
                }
            }
            withTimeout(18_000) { while (!power.isInteractive) delay(250) }
        } finally {
            MedicationAlarm.stop(context)
            AlarmPreferences.resetSound(context)
            AlarmPreferences.enable(context, originalAlarm.enabled)
            store.update { original }
            source.delete()
            instrumentation.uiAutomation.executeShellCommand("input keyevent 224").close()
        }
        Unit
    }
}
