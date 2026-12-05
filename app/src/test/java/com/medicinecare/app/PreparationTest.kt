package com.medicinecare.app

import java.io.StringWriter
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class PreparationTest {
    private val day = LocalDate.of(2026, 12, 6)
    private val morning = LocalTime.of(8, 0)
    private val evening = LocalTime.of(20, 0)
    private val plan = Plan(dose = BigDecimal("0.25"), times = listOf(morning, evening), start = day,
        dosesByTime = mapOf(morning to BigDecimal("0.5")))
    private val medicine = Medicine(name = "=示例药", unit = "片", stock = BigDecimal("35"), plan = plan)

    @Test
    fun tableGroupsMatchingTimesAndExportsDecimalDoses() {
        val second = medicine.copy(id = id(), name = "药,乙", unit = "粒",
            plan = plan.copy(times = listOf(morning), dosesByTime = emptyMap(), dose = BigDecimal.ONE))
        val paused = medicine.copy(id = id(), plan = plan.copy(paused = true))
        val archived = medicine.copy(id = id(), archived = true)
        val state = CareState(medicines = listOf(medicine, second, paused, archived))
        val table = state.preparationTable(day)
        assertEquals(listOf(morning, evening), table.times)
        assertEquals(listOf("=示例药 · 1/2 片", "药,乙 · 1 粒"), table.groupAt(morning))
        assertEquals(listOf("=示例药 · 1/4 片"), table.groupAt(evening))
        val writer = StringWriter().also { it.writePreparationCsv(table) }
        assertTrue(writer.toString().startsWith("\uFEFF\"日期\",\"药品\",\"单位\",\"08:00\",\"20:00\"\r\n"))
        assertTrue(writer.toString().contains("\"$day\",\"'=示例药\",\"片\",\"0.5\",\"0.25\""))
        assertTrue(writer.toString().contains("\"$day\",\"药,乙\",\"粒\",\"1\",\"\""))
        assertTrue(state.preparationTable(day.minusDays(1)).rows.isEmpty())
    }

    @Test
    fun finishedDosesDisappearAndPostponedDosesMoveToTheirEffectiveDate() {
        val state = CareState(medicines = listOf(medicine))
        val (first, last) = state.tasksOn(day)
        val at = first.scheduled
        val changed = state.take(first, first.amount, at, at).snooze(last, day.atTime(23, 56, 30))
        assertTrue(changed.preparationTable(day).rows.isEmpty())
        assertEquals(listOf(LocalTime.of(0, 6), morning, evening), changed.preparationTable(day.plusDays(1)).times)
    }

    @Test
    fun optionalFieldsPhotoPathsAndProtectedLogRemovalUseTheExistingState() {
        val box = PillBox(name = "早晚药盒", rows = 1, columns = 2, slots = listOf(PillBoxSlot("早", morning)))
        val photo = Attachment(name = "参考", kind = AttachmentKind.PHOTO, path = "sample.jpg")
        val record = PreparationRecord(at = day.atTime(evening))
        val state = CareState(medicines = listOf(medicine)).savePillBox(box).copy(
            preparationPhotos = listOf(PreparationPhoto(photo, box.id)),
        ).savePreparation(record)
        assertEquals(state, careJson.decodeFromString(CareState.serializer(), careJson.encodeToString(CareState.serializer(), state)))
        assertEquals(state, state.savePreparation(record))
        assertEquals(listOf(LogKind.PREPARATION), state.logItems().map { it.kind })
        assertEquals(listOf(photo.copy(path = "restored.jpg")), state.mapAttachments { it.copy(path = "restored.jpg") }.attachments())
        val withoutBox = state.removePillBox(box.id)
        assertNull(withoutBox.preparationPhotos.single().boxId)
        assertEquals(record, withoutBox.preparations.single())
        val deleted = withoutBox.removeLogRecords(setOf(LogTarget(LogKind.PREPARATION, record.id)), record.at)
        assertTrue(deleted.preparations.isEmpty())
        assertEquals(listOf(medicine), deleted.medicines)
        assertTrue(deleted.stockChanges.isEmpty())
        assertTrue(careJson.decodeFromString(CareState.serializer(), "{}").pillBoxes.isEmpty())
    }

    @Test
    fun legacyBoxesAreFilledOnceAndTheirContentsStayStaticWhenThePlanChanges() {
        val legacyBox = PillBox(name = "早格", rows = 1, columns = 1, slots = listOf(PillBoxSlot("早", morning)))
        val old = CareState(medicines = listOf(medicine), pillBoxes = listOf(legacyBox))
        val migrated = old.freezeLegacyPillBoxes(day)
        assertEquals(listOf("=示例药 · 1/2 片"), migrated.pillBoxes.single().slots.single().contents)
        val changed = migrated.saveMedicine(medicine.copy(plan = plan.copy(dosesByTime = emptyMap())))
        assertEquals(listOf("=示例药 · 1/4 片"), changed.preparationTable(day).groupAt(morning))
        assertEquals(migrated.pillBoxes, changed.freezeLegacyPillBoxes(day).pillBoxes)
    }
}
