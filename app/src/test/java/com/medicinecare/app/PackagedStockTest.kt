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
    fun bottledStockUsesLooseUnitsBeforeOpeningABottle() {
        val bottled = medicine.copy(packaging = Packaging(unitsPerBottle = 30), stock = null, sealed = SealedStock())
        val count = StockCount(SealedStock(bottles = 2), BigDecimal("3"), bottled = true)
        val state = CareState(medicines = listOf(bottled)).countStock(bottled.id, count, now)
        val fromLoose = state.take(task, BigDecimal("2"), now, now).medicine(bottled.id)
        assertEquals("2 瓶 · 散装 1 片", fromLoose.countedStock().label(bottled.unit))

        val opened = state.take(task, BigDecimal("4.5"), now, now)
        assertEquals("1 瓶 · 散装 28.5 片", opened.medicine(bottled.id).countedStock().label(bottled.unit))
        assertEquals("58.5", opened.medicine(bottled.id).stock?.label())
        val undone = opened.undo(task.id, now).medicine(bottled.id)
        assertEquals("1 瓶 · 散装 33 片", undone.countedStock().label(bottled.unit))
        assertEquals("63", undone.stock?.label())
    }

    @Test
    fun bottledPickupAndHistoricalCountsRoundTrip() {
        val packaging = Packaging(unitsPerBottle = 30)
        val bottled = Medicine(name = "瓶装药", unit = "粒", packaging = packaging)
        val received = StockCount(SealedStock(bottles = 2), BigDecimal("3"), bottled = true)
        val line = PickupLine(bottled.id, received.total(packaging), received)
        val pickup = Pickup(date = now.toLocalDate(), location = "药房", lines = listOf(line))
        val state = CareState(medicines = listOf(bottled)).receive(pickup, now)
        assertEquals("63", state.medicine(bottled.id).stock?.label())
        assertEquals(state, state.receive(pickup, now))
        assertFalse(state.medicine(bottled.id).canUsePackaging(Packaging(6, 2)))

        val counted = state.countStock(bottled.id, BigDecimal("63"), now)
        assertTrue(counted.medicine(bottled.id).canUsePackaging(Packaging(6, 2)))
        val changed = counted.saveMedicine(counted.medicine(bottled.id).copy(packaging = Packaging(6, 2)))
        val restored = careJson.decodeFromString(CareState.serializer(), careJson.encodeToString(CareState.serializer(), changed))
        assertEquals(changed, restored)
        assertEquals("0 瓶 · 散装 63 粒", restored.stockChanges.last().packages?.label(bottled.unit))
        assertEquals("2 瓶 · 散装 3 粒", restored.pickups.single().lines.single().packages?.label(bottled.unit))

        val legacy = careJson.decodeFromString(Packaging.serializer(), """{"unitsPerBlister":6,"blistersPerBox":2}""")
        assertFalse(legacy.isBottle)
        assertEquals(BigDecimal("18"), legacy.total(SealedStock(1, 1)))
    }

    @Test
    fun blisterlessBoxOpensOnlyWhenNeededAndCountingClearsTheLooseEstimate() {
        val packaging = Packaging(unitsPerBox = 20)
        val boxed = medicine.copy(packaging = packaging, stock = null, sealed = SealedStock())
        val estimated = StockCount(SealedStock(boxes = 2), BigDecimal("3"), looseEstimated = true)
        val state = CareState(medicines = listOf(boxed)).countStock(boxed.id, estimated, now)
        assertEquals("2 盒 · 散装约 3 片", state.medicine(boxed.id).countedStock().label(boxed.unit))
        assertEquals("43", state.medicine(boxed.id).stock?.label())
        assertFalse(state.medicine(boxed.id).canUsePackaging(Packaging(unitsPerBox = 10)))
        assertEquals(2L, state.take(task, BigDecimal("2"), now, now).medicine(boxed.id).sealed.boxes)

        val opened = state.take(task, BigDecimal("4"), now, now)
        assertEquals("1 盒 · 散装约 19 片", opened.medicine(boxed.id).countedStock().label(boxed.unit))
        assertEquals("39", opened.medicine(boxed.id).stock?.label())
        val pickedUp = StockCount(SealedStock(boxes = 1), directBox = true)
        val pickup = Pickup(date = now.toLocalDate(), location = "药房",
            lines = listOf(PickupLine(boxed.id, pickedUp.total(packaging), pickedUp)))
        val received = opened.receive(pickup, now)
        assertEquals("2 盒 · 散装约 19 片", received.medicine(boxed.id).countedStock().label(boxed.unit))
        val counted = received.countStock(boxed.id, StockCount(SealedStock(boxes = 2), BigDecimal("19")), now)
        assertFalse(counted.medicine(boxed.id).looseEstimated)
        assertEquals("59", counted.medicine(boxed.id).stock?.label())
        assertEquals("2 盒 · 散装 19 片", counted.stockChanges.last().packages?.label(boxed.unit))
        assertEquals("1 盒 · 散装 0 片", counted.pickups.single().lines.single().packages?.label(boxed.unit))
        val reloaded = careJson.decodeFromString(CareState.serializer(), careJson.encodeToString(CareState.serializer(), counted))
        assertEquals(counted, reloaded)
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
