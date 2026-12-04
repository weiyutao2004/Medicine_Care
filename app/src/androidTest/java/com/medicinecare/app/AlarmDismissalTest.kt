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

class AlarmDismissalTest {
    @get:Rule val compose = createEmptyComposeRule()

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
