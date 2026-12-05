package com.medicinecare.app

import java.math.BigDecimal
import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class AlarmAutoSnoozeTest {
    private val at = LocalDateTime.of(2026, 12, 5, 8, 0)
    private val stopped = at.plusMinutes(2)
    private val plan = Plan(dose = BigDecimal.ONE, times = listOf(at.toLocalTime()), start = at.toLocalDate())
    private val first = Medicine(name = "测试甲", unit = "片", stock = BigDecimal.TEN, plan = plan)
    private val second = Medicine(name = "测试乙", unit = "片", stock = BigDecimal.TEN, plan = plan)
    private val initial = CareState(medicines = listOf(first, second))
    private val doses = initial.remindersBetween(at, at).mapNotNull(Reminder::dose)
    private val auto = AlarmAutoSnooze(enabled = true)

    @Test
    fun timeoutUsesTheStopTimeAndSchedulesOnlyTheStillPendingDose() {
        val takenTask = initial.doseTask(doses.first().id)!!
        val taken = initial.take(takenTask, takenTask.amount, at, at)
        val delayed = taken.expireAlarm(doses, stopped, stopped.plusSeconds(3), auto)
        val retry = stopped.plusMinutes(10)
        val postponed = delayed.state.doses.getValue(doses.last().id)
        assertEquals(retry, postponed.snoozedUntil)
        assertEquals(1, postponed.autoSnoozes)
        assertEquals(retry, delayed.state.nextReminderAt(stopped))
        assertEquals(listOf(doses.last().id), delayed.state.remindersBetween(retry, retry).map { it.id })
        assertEquals(taken.medicines, delayed.state.medicines)
        assertTrue(delayed.unconfirmed.isEmpty())
        assertEquals(delayed.state, delayed.state.expireAlarm(doses, stopped, stopped, auto).state)
    }

    @Test
    fun manualSnoozingAndRestoringTheStateDoNotResetPerDoseRetries() {
        val delayed = initial.expireAlarm(doses, stopped, stopped, auto).state
        val next = stopped.plusMinutes(10)
        val task = delayed.doseTask(doses.first().id)!!
        val manual = delayed.snooze(task, next)
        val restored = careJson.decodeFromString(CareState.serializer(), careJson.encodeToString(CareState.serializer(), manual))
        val manualRetry = next.plusMinutes(manual.snoozeMinutes.toLong())
        val later = restored.remindersBetween(manualRetry, manualRetry).mapNotNull(Reminder::dose)
        val ended = restored.expireAlarm(later, manualRetry.plusMinutes(2), manualRetry.plusMinutes(2), auto)
        assertEquals(1, restored.doses.getValue(task.id).autoSnoozes)
        assertEquals(restored, ended.state)
        assertEquals(listOf(task.id), ended.unconfirmed.map { it.id })
    }

    @Test
    fun configurationCanAllowMoreRetriesAndDisabledDefaultsKeepTasksPending() {
        val defaults = AlarmAutoSnooze()
        assertFalse(defaults.enabled)
        assertEquals(1, defaults.limit)
        assertEquals(10, defaults.minutes)
        val off = initial.expireAlarm(doses, stopped, stopped, defaults)
        assertEquals(initial, off.state)
        assertEquals(doses, off.unconfirmed)

        val twice = auto.copy(minutes = 5, limit = 2)
        val once = initial.expireAlarm(doses, stopped, stopped, twice).state
        val next = stopped.plusMinutes(5)
        val again = once.expireAlarm(once.remindersBetween(next, next).mapNotNull(Reminder::dose),
            next.plusMinutes(2), next.plusMinutes(2), twice)
        assertTrue(again.state.doses.values.all { it.autoSnoozes == 2 && it.snoozedUntil == next.plusMinutes(7) })
        assertEquals(listOf(first.stock, second.stock), again.state.medicines.map { it.stock })
        val paused = initial.copy(remindersEnabled = false)
        assertEquals(paused, paused.expireAlarm(doses, stopped, stopped, twice).state)
    }
}
