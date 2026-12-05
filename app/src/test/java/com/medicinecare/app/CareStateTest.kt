package com.medicinecare.app

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

class CareStateTest {
    private val now = LocalDateTime.of(2026, 12, 3, 8, 10)
    private val day = now.toLocalDate()
    private val medicine = Medicine(
        name = "示例药品",
        unit = "片",
        threshold = BigDecimal("2"),
        plan = Plan(dose = BigDecimal.ONE, times = listOf(LocalTime.of(8, 0)), start = day),
    )
    private val initial = CareState(medicines = listOf(medicine)).countStock(medicine.id, BigDecimal("3"), now)
    private val task = initial.tasksOn(day).single()

    @Test
    fun takingTwiceDeductsOnceAndUndoRestoresStock() {
        val amount = BigDecimal("1.5")
        val first = initial.take(task, amount, now, now)
        val duplicate = first.take(task, amount, now, now)
        assertSame(first, duplicate)
        assertEquals("1.5", duplicate.medicine(medicine.id).stock?.label())
        assertEquals(listOf(medicine.id), duplicate.lowStock.map { it.id })
        val undone = duplicate.undo(task.id, now)
        assertEquals("3", undone.medicine(medicine.id).stock?.label())
        assertTrue(undone.doses.isEmpty())
        assertTrue(undone.lowStock.isEmpty())
        assertEquals(listOf("盘点", "服药扣减", "撤销服药"), undone.stockChanges.map { it.reason })
    }

    @Test
    fun editingActualDoseAppliesOnlyTheDifferenceAndPreservesTime() {
        val first = initial.take(task, BigDecimal.ONE, now.minusMinutes(3), now)
        val edit = first.take(task, BigDecimal("0.5"), now.minusMinutes(2), now, edit = true)
        assertEquals("2.5", edit.medicine(medicine.id).stock?.label())
        assertEquals(now.minusMinutes(2), edit.doses.getValue(task.id).actual)
        assertEquals("0.5", edit.stockChanges.last().delta.label())
    }

    @Test
    fun snoozingKeepsSameTaskAndDoesNotDeductStock() {
        val snoozed = initial.snooze(task, now)
        assertEquals(task.id, snoozed.tasksOn(day).single().id)
        assertEquals(now.plusMinutes(10), snoozed.nextTask(now)?.second)
        assertEquals("3", snoozed.medicine(medicine.id).stock?.label())
        val skipped = snoozed.skip(task)
        assertEquals(DoseStatus.SKIPPED, skipped.doses.getValue(task.id).status)
        assertNotEquals(task.id, skipped.nextTask(now)?.first?.id)
    }

    @Test
    fun aDoseCannotBeSnoozedBeforeItsCurrentDueTime() {
        assertSame(initial, initial.snooze(task, task.scheduled.minusMinutes(1)))
        val postponed = initial.snooze(task, task.scheduled)
        val due = task.scheduled.plusMinutes(initial.snoozeMinutes.toLong())
        assertSame(postponed, postponed.snooze(task, due.minusSeconds(1)))
        assertEquals(due.plusMinutes(initial.snoozeMinutes.toLong()), postponed.snooze(task, due).doses[task.id]?.snoozedUntil)
        val early = initial.copy(doses = mapOf(task.id to DoseRecord(task, DoseStatus.SNOOZED,
            snoozedUntil = task.scheduled.minusMinutes(10))))
        assertEquals(initial, early.discardEarlySnoozes())
        assertSame(postponed, postponed.discardEarlySnoozes())
    }

    @Test
    fun pausingAndReplacingAPlanPreservePreviouslyRecordedSlots() {
        val taken = initial.take(task, BigDecimal.ONE, now, now)
        val pause = taken.saveMedicine(taken.medicine(medicine.id).copy(plan = medicine.plan!!.copy(paused = true)))
        assertNull(pause.nextTask(now))
        assertEquals(task.id, pause.tasksOn(day).single().id)
        val resumed = pause.saveMedicine(pause.medicine(medicine.id).copy(
            plan = medicine.plan.copy(version = id(), dose = BigDecimal("2")),
        ))
        assertEquals(task.id, resumed.tasksOn(day).single().id)
        assertEquals("2", resumed.medicine(medicine.id).stock?.label())
    }

    @Test
    fun recurrenceHonorsSelectedWeekdaysAndCourseEnd() {
        val monday = day.plusDays(4)
        val updated = initial.saveMedicine(initial.medicine(medicine.id).copy(
            plan = medicine.plan!!.copy(days = setOf(DayOfWeek.MONDAY), end = monday),
        ))
        assertTrue(updated.tasksOn(day).isEmpty())
        assertEquals(monday.atTime(8, 0), updated.nextTask(now)?.second)
        assertTrue(updated.tasksOn(monday.plusWeeks(1)).isEmpty())
    }

    @Test
    fun recordingWithoutAnInventoryLeavesItUnset() {
        val unset = CareState(medicines = listOf(medicine))
        val taken = unset.take(task, BigDecimal.ONE, now, now)
        assertNull(taken.medicine(medicine.id).stock)
        assertTrue(taken.stockChanges.isEmpty())
        val counted = taken.countStock(medicine.id, BigDecimal("4"), now)
        assertEquals("4", counted.undo(task.id, now).medicine(medicine.id).stock?.label())
    }

    @Test
    fun pickupReminderNeverAddsInventoryAndReceiptIsIdempotent() {
        val event = CareEvent(kind = EventKind.PICKUP, title = "取药", at = now.plusDays(1), leadDays = 1)
        val scheduled = initial.saveEvent(event)
        assertEquals(now, scheduled.events.single().reminderAt)
        assertEquals("3", scheduled.medicine(medicine.id).stock?.label())
        val pickup = Pickup(date = day, location = "药房", lines = listOf(PickupLine(medicine.id, BigDecimal("5"))))
        val received = scheduled.receive(pickup, now)
        assertEquals("8", received.medicine(medicine.id).stock?.label())
        assertSame(received, received.receive(pickup, now))
    }

    @Test
    fun insufficientStockDoesNotCreateAPartialRecord() {
        assertThrows(IllegalArgumentException::class.java) {
            initial.take(task, BigDecimal("4"), now, now)
        }
        assertTrue(initial.doses.isEmpty())
        assertEquals("3", initial.medicine(medicine.id).stock?.label())
    }

    @Test
    fun customMedicineOrderPreservesHistoryAndPutsNewMedicineAtTheEnd() {
        val second = Medicine(name = "第二种药", unit = "粒")
        val deleted = Medicine(name = "已删除药品", unit = "片", archived = true, deleted = true)
        val state = initial.copy(medicines = initial.medicines + listOf(deleted, second))
        val reordered = state.reorderMedicines(listOf(deleted.id, second.id, "missing", second.id))
        assertEquals(listOf(second.id, deleted.id, medicine.id), reordered.medicines.map { it.id })
        assertEquals(state.stockChanges, reordered.stockChanges)
        assertEquals(state.tasksOn(day), reordered.tasksOn(day))
        val added = Medicine(name = "新药", unit = "粒")
        val withNew = reordered.saveMedicine(added)
        val restored = careJson.decodeFromString(CareState.serializer(), careJson.encodeToString(CareState.serializer(), withNew))
        assertEquals(listOf(second.id, deleted.id, medicine.id, added.id), restored.medicines.map { it.id })
    }
}
