package com.medicinecare.app

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.LocalTime

class DailyCareTest {
    private val now = LocalDateTime.of(2026, 12, 4, 9, 0)
    private val example = exampleState(now)
    private val medicine = example.medicines.first()
    private val plan = requireNotNull(medicine.plan)

    @Test
    fun legacyPlanRepeatsTheOriginalDosageAtEveryScheduledTime() {
        val json = careJson.encodeToString(Plan.serializer(), plan)
        val restored = careJson.decodeFromString(Plan.serializer(), json)
        assertTrue(restored.dosesByTime.isEmpty())
        assertEquals(listOf(BigDecimal.ONE, BigDecimal.ONE), restored.times.map(restored::amountAt))
        assertEquals(TextSize.LARGE, careJson.decodeFromString(CareState.serializer(), "{}").textSize)
    }

    @Test
    fun scheduledTasksAndNotificationsUseTheirOwnAmountsAndPreserveHistory() {
        val morning = LocalTime.of(8, 0)
        val evening = LocalTime.of(20, 0)
        val updated = medicine.copy(plan = plan.copy(
            dosesByTime = mapOf(morning to BigDecimal("0.5"), evening to BigDecimal("0.25")),
        ))
        val state = example.saveMedicine(updated)
        val tasks = state.tasksOn(now.toLocalDate())
        assertEquals(listOf(BigDecimal("0.5"), BigDecimal("0.25")), tasks.map { it.amount })
        assertTrue(state.remindersBetween(now, now.plusHours(12)).single().detail.contains("1/4"))
        val taken = state.take(tasks.first(), tasks.first().amount, now, now)
        val edited = taken.saveMedicine(updated.copy(plan = plan.copy(dosesByTime = mapOf(morning to BigDecimal.ONE))))
        assertEquals(BigDecimal("0.5"), edited.tasksOn(now.toLocalDate()).first().amount)
        val serialized = careJson.decodeFromString(CareState.serializer(), careJson.encodeToString(CareState.serializer(), state))
        assertEquals(tasks.map { it.amount }, serialized.tasksOn(now.toLocalDate()).map { it.amount })
    }

    @Test
    fun archivingStopsFutureAlarmsWhileRetainingRecordedDoses() {
        val task = example.tasksOn(now.toLocalDate()).first()
        val taken = example.take(task, BigDecimal.ONE, now, now)
        val archived = taken.saveMedicine(taken.medicine(medicine.id).copy(archived = true))
        assertNull(archived.nextTask(now))
        assertEquals(listOf(task.id), archived.tasksOn(now.toLocalDate()).map { it.id })
    }

    @Test
    fun deletionRetainsReferencesForHistoryAndDropsUnusedMedicines() {
        val task = example.tasksOn(now.toLocalDate()).first()
        val pickup = Pickup(date = now.toLocalDate(), location = "药房",
            lines = listOf(PickupLine(medicine.id, BigDecimal.TEN)))
        val withHistory = example.take(task, task.amount, now, now).receive(pickup, now)
        val deleted = withHistory.deleteMedicine(medicine.id)
        assertTrue(deleted.medicine(medicine.id).deleted)
        assertTrue(deleted.medicine(medicine.id).archived)
        assertEquals(withHistory.doses, deleted.doses)
        assertEquals(withHistory.stockChanges, deleted.stockChanges)
        assertEquals(withHistory.pickups, deleted.pickups)
        assertNull(deleted.nextTask(now))
        assertEquals(deleted, deleted.deleteMedicine(medicine.id))
        val restored = careJson.decodeFromString(CareState.serializer(), careJson.encodeToString(CareState.serializer(), deleted))
        assertEquals(deleted, restored)

        val unused = Medicine(name = "未使用的药品", unit = "片")
        assertEquals(example, example.saveMedicine(unused).deleteMedicine(unused.id))
        assertFalse(careJson.decodeFromString(Medicine.serializer(), """{"name":"旧版药品","unit":"片"}""").deleted)
    }

    @Test
    fun correctingPickupOnlyAppliesTheStockDifference() {
        val pickup = Pickup(date = now.toLocalDate(), location = "药房",
            lines = listOf(PickupLine(medicine.id, BigDecimal("4"))))
        val state = example.receive(pickup, now)
        val corrected = state.correctPickup(pickup.copy(lines = listOf(PickupLine(medicine.id, BigDecimal("2")))), now)
        assertEquals("20", corrected.medicine(medicine.id).stock?.label())
        assertEquals("18", corrected.deletePickup(pickup.id, now).medicine(medicine.id).stock?.label())
    }

    @Test
    fun alarmConfirmsOnlyItsDueDosesAndDeductsEachOnce() {
        val morning = LocalTime.of(8, 0)
        val at = now.toLocalDate().atTime(morning)
        val half = BigDecimal("0.5")
        val scheduled = medicine.copy(plan = plan.copy(dosesByTime = mapOf(morning to half)))
        val shortage = Medicine(name = "库存不足", unit = "片", stock = BigDecimal.ZERO, plan = plan)
        val state = example.saveMedicine(scheduled).saveMedicine(shortage)
        val doses = state.remindersBetween(at, at).mapNotNull(Reminder::dose)
        val result = state.confirmAlarmDoses(doses, at.plusMinutes(1))
        val confirmed = result.state.doses.values.single()
        assertEquals(1, result.confirmed)
        assertEquals(shortage.id, result.insufficient.single().medicineId)
        assertEquals(half, confirmed.amount)
        assertEquals(at.plusMinutes(1), confirmed.actual)
        assertEquals("17.5", result.state.medicine(medicine.id).stock?.label())
        assertEquals(result.state, result.state.confirmAlarmDoses(doses, now).state)

        val target = doses.single { it.id == confirmed.task.id }
        val delayed = state.snooze(confirmed.task, at)
        assertEquals(delayed, delayed.confirmAlarmDoses(listOf(target), now).state)
        val edited = state.saveMedicine(medicine)
        assertEquals(edited, edited.confirmAlarmDoses(listOf(target), now).state)
    }
}
