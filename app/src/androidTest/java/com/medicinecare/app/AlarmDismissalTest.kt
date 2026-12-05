package com.medicinecare.app

import android.app.PendingIntent
import android.content.Context
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.ZoneId

class AlarmDismissalTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun onlyNaturalTimeoutQueuesAnotherReminderAtTheConfiguredTime() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originalSettings = AlarmPreferences.read(context)
        val store = CareStore.get(context)
        val original = store.load()
        check(original.attachments().isEmpty()) { "Run this test on an installation without personal attachments." }
        val stoppedAt = LocalDateTime.now().withNano(0)
        val firstAt = stoppedAt.minusMinutes(2).withSecond(0)
        val medicine = Medicine(name = "超时延后测试药", unit = "片", stock = BigDecimal.TEN,
            plan = Plan(dose = BigDecimal.ONE, times = listOf(firstAt.toLocalTime()), start = firstAt.toLocalDate()))
        val state = CareState(medicines = listOf(medicine))
        val task = state.tasksOn(firstAt.toLocalDate()).single()
        val session = AlarmSession(medicine.name, privateDetails = false, test = false,
            doses = listOf(AlarmDose(task.id, firstAt, task.amount)))
        try {
            AlarmPreferences.enable(context, true)
            AlarmPreferences.setAutoSnooze(context, AlarmAutoSnooze(enabled = true, minutes = 5))
            AlarmPreferences.setVolume(context, 35)
            assertEquals(35, AlarmPreferences.read(context).volumePercent)
            store.update { state }
            store.resetReminders()

            MedicationAlarm.publish(session)
            send(context, dismissalAction(context, session))
            MedicationAlarm.finishByTimeout(context, session.token, stoppedAt)
            assertEquals(state, store.load())

            val trial = session.copy(test = true, token = id())
            MedicationAlarm.publish(trial)
            MedicationAlarm.finishByTimeout(context, trial.token, stoppedAt)
            assertNull(MedicationAlarm.active.value)
            assertEquals(state, store.load())

            val ringing = session.copy(token = id())
            MedicationAlarm.publish(ringing)
            MedicationAlarm.finishByTimeout(context, ringing.token, stoppedAt)
            val retry = stoppedAt.plusMinutes(5)
            val scheduled = retry.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val prefs = context.getSharedPreferences("reminder-schedule", Context.MODE_PRIVATE)
            withTimeout(15_000) {
                while (store.state.value?.doses?.get(task.id)?.snoozedUntil != retry ||
                    prefs.getLong(ReminderScheduler.EXTRA_TIME, 0L) != scheduled) delay(50)
            }
            assertNull(MedicationAlarm.active.value)
            val saved = store.load()
            assertEquals(1, saved.doses.getValue(task.id).autoSnoozes)
            assertEquals(DoseStatus.SNOOZED, saved.doses.getValue(task.id).status)
            assertEquals(medicine.stock, saved.medicine(medicine.id).stock)
        } finally {
            MedicationAlarm.stop(context)
            AlarmPreferences.setAutoSnooze(context, originalSettings.autoSnooze)
            AlarmPreferences.setVolume(context, originalSettings.volumePercent)
            AlarmPreferences.enable(context, originalSettings.enabled)
            store.update { original }
            store.resetReminders()
        }
    }

    @Test
    fun onlyExplicitDismissalOfTheCurrentMedicationAlarmCanConfirmADose() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val originalSetting = AlarmPreferences.read(context).confirmOnDismiss
        val store = CareStore.get(context)
        val original = store.load()
        check(original.attachments().isEmpty()) { "Run this test on an installation without personal attachments." }
        val at = LocalDateTime.now().minusMinutes(1).withSecond(0).withNano(0)
        val amount = BigDecimal("0.25")
        val medicine = Medicine(name = "闹钟测试药", unit = "片", stock = BigDecimal.TEN,
            plan = Plan(dose = amount, times = listOf(at.toLocalTime()), start = at.toLocalDate()))
        val state = CareState(medicines = listOf(medicine), remindersEnabled = false)
        val alarm = AlarmSession(medicine.name, privateDetails = false, test = false,
            doses = listOf(AlarmDose(state.tasksOn(at.toLocalDate()).single().id, at, amount)))
        try {
            store.update { state }
            assertTrue(!originalSetting)
            MedicationAlarm.publish(alarm)
            val oldDismissal = dismissalAction(context, alarm)
            send(context, oldDismissal)
            assertNull(MedicationAlarm.active.value)
            assertEquals(state, store.load())

            AlarmPreferences.setConfirmOnDismiss(context, true)
            val trial = alarm.copy(test = true, confirmOnDismiss = true, token = id())
            MedicationAlarm.publish(trial)
            send(context, dismissalAction(context, trial))
            assertEquals(state, store.load())

            val active = alarm.copy(confirmOnDismiss = true, token = id())
            MedicationAlarm.publish(active)
            send(context, oldDismissal)
            assertEquals(active, MedicationAlarm.active.value)
            assertEquals(state, store.load())

            val currentDismissal = dismissalAction(context, active)
            ActivityScenario.launch(MedicationAlarmActivity::class.java).use {
                compose.onNodeWithText("关闭并确认服药").performClick()
                withTimeout(15_000) {
                    while (store.state.value?.doses?.isEmpty() != false) delay(50)
                }
            }
            val saved = store.load()
            assertEquals(amount, saved.doses.values.single().amount)
            assertEquals(BigDecimal("9.75"), saved.medicine(medicine.id).stock)
            send(context, currentDismissal)
            assertEquals(saved, store.load())
        } finally {
            MedicationAlarm.stop(context)
            AlarmPreferences.setConfirmOnDismiss(context, originalSetting)
            store.update { original }
        }
    }

    private fun dismissalAction(context: Context, session: AlarmSession): PendingIntent =
        MedicationAlarm.notification(context, session).actions.single().actionIntent

    private suspend fun send(context: Context, dismissal: PendingIntent) {
        val finished = CompletableDeferred<Unit>()
        dismissal.send(context, 0, null, { _, _, _, _, _ -> finished.complete(Unit) }, null)
        withTimeout(15_000) { finished.await() }
    }
}
