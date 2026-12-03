package com.medicinecare.app

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class PackagedStockTest {
    private val now = LocalDateTime.of(2026, 12, 3, 8, 5)
    private val original = exampleState(now)
    private val medicine = original.medicines.first()
    private val task = original.tasksOn(now.toLocalDate()).first()

    @Test
    fun usesLooseMedicationBeforeOpeningBlistersAndPreservesUndoAsLoose() {
        val after = original.take(task, BigDecimal("0.25"), now, now)
        assertEquals(SealedStock(1, 0), after.medicine(medicine.id).sealed)
        assertEquals("5.75", after.medicine(medicine.id).loose?.label())
        val undone = after.undo(task.id, now).medicine(medicine.id)
        assertEquals(SealedStock(1, 0), undone.sealed)
        assertEquals("6", undone.loose?.label())
        assertEquals("18", undone.stock?.label())
    }

    @Test
    fun opensOneBoxWhenThereAreNoBlistersOrLooseUnits() {
        val boxed = original.countStock(medicine.id, StockCount(SealedStock(1, 0)), now)
        val after = boxed.take(task, BigDecimal("0.5"), now, now).medicine(medicine.id)
        assertEquals(SealedStock(0, 1), after.sealed)
        assertEquals("5.5", after.loose?.label())
    }

    @Test
    fun physicalCountAndPickupKeepUnopenedPackagesSeparate() {
        val counted = original.countStock(medicine.id, StockCount(SealedStock(1, 2), BigDecimal("0.25")), now)
        val received = StockCount(SealedStock(1, 0), BigDecimal("0.5"))
        val line = PickupLine(medicine.id, received.total(medicine.packaging), received)
        val updated = counted.receive(Pickup(date = now.toLocalDate(), location = "诊所", lines = listOf(line)), now)
        val item = updated.medicine(medicine.id)
        assertEquals(SealedStock(2, 2), item.sealed)
        assertEquals("3/4", item.loose?.doseLabel())
        assertEquals("36.75", item.stock?.label())
    }

    @Test
    fun parsesCommonFractionsWithoutRounding() {
        assertEquals("0.5", parseQuantity("1/2")?.label())
        assertEquals("0.25", parseQuantity("1／4")?.label())
        assertEquals("1.25", parseQuantity("1,25")?.label())
        assertNull(parseQuantity("1/3"))
        assertNull(parseQuantity("1/0"))
        assertNull(parseQuantity("1E200"))
    }

    @Test
    fun restoresAllDataTypesFromTheStoredSnapshot() {
        val adjusted = original.take(task, BigDecimal("0.25"), now, now)
        val encoded = careJson.encodeToString(CareState.serializer(), adjusted)
        assertEquals(adjusted, careJson.decodeFromString(CareState.serializer(), encoded))
    }

    @Test
    fun schedulesSnoozedDoseAndAppointmentTogether() {
        val postponed = original.snooze(task, now)
        val at = now.plusMinutes(10)
        val event = CareEvent(kind = EventKind.VISIT, title = "复诊", at = at.plusDays(1), leadDays = 1)
        val state = postponed.saveEvent(event)
        assertEquals(at, state.nextReminderAt(now))
        assertEquals(setOf(task.id, event.id), state.remindersBetween(now, at).map { it.id }.toSet())
        assertTrue(state.skip(task).remindersBetween(now, at).none { it.id == task.id })
        assertNull(state.copy(remindersEnabled = false).nextReminderAt(now))
    }
}
