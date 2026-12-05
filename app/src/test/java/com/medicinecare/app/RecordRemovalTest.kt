package com.medicinecare.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.time.LocalDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RecordRemovalTest {
    private val now = LocalDateTime.of(2026, 12, 5, 8, 0)
    private val medicine = Medicine("med", name = "测试药", unit = "片", stock = BigDecimal("6"))
    private val pickup = Pickup(date = now.toLocalDate(), location = "药房",
        lines = listOf(PickupLine(medicine.id, BigDecimal("4"))))
    private val visit = Visit(date = now.toLocalDate(), hospital = "门诊", department = "", notes = "", advice = "")
    private val symptom = Symptom(at = now, notes = "头痛")
    private val initial = CareState(medicines = listOf(medicine), visits = listOf(visit), symptoms = listOf(symptom))

    @Test
    fun bulkRemovalBalancesStockAndReopensLinkedArrangements() {
        val dose = DoseTask("dose", medicine.id, now, BigDecimal("2"))
        val linkedPickup = CareEvent(kind = EventKind.PICKUP, title = "配药", at = now,
            status = EventStatus.COMPLETED, resultId = pickup.id)
        val linkedVisit = CareEvent(kind = EventKind.VISIT, title = "复诊", at = now,
            status = EventStatus.COMPLETED, resultId = visit.id)
        val legacy = CareEvent(kind = EventKind.VISIT, title = "旧安排", at = now, status = EventStatus.COMPLETED)
        val withRecords = initial.receive(pickup, now).take(dose, dose.amount, now, now, manual = true)
            .copy(events = listOf(linkedPickup, linkedVisit, legacy))
        val removed = withRecords.removeLogRecords(setOf(
            LogTarget(LogKind.PICKUPS, pickup.id), LogTarget(LogKind.DOSES, dose.id), LogTarget(LogKind.VISITS, visit.id),
            LogTarget(LogKind.STOCK, withRecords.stockChanges.first().id),
        ), now)
        assertEquals(BigDecimal("6"), removed.medicine(medicine.id).stock)
        assertTrue(removed.doses.isEmpty() && removed.pickups.isEmpty() && removed.visits.isEmpty())
        assertEquals(listOf(EventStatus.PLANNED, EventStatus.PLANNED, EventStatus.COMPLETED), removed.events.map { it.status })
        assertEquals(listOf("服药扣减", "撤销服药", "撤销配药入库"), removed.stockChanges.map { it.reason })
        assertEquals(listOf(symptom), removed.symptoms)
    }

    @Test
    fun insufficientStockAndStaleSelectionsRejectTheWholeBatch() {
        val recorded = initial.receive(pickup, now).countStock(medicine.id, BigDecimal.ONE, now)
        val removal = setOf(LogTarget(LogKind.PICKUPS, pickup.id), LogTarget(LogKind.SYMPTOMS, symptom.id))
        assertThrows(IllegalArgumentException::class.java) { recorded.removeLogRecords(removal, now) }
        assertEquals(BigDecimal.ONE, recorded.medicine(medicine.id).stock)
        assertEquals(listOf(symptom), recorded.symptoms)
        assertThrows(IllegalArgumentException::class.java) {
            recorded.removeLogRecords(setOf(LogTarget(LogKind.SYMPTOMS, "unknown")), now)
        }
    }

    @Test
    fun archivedMedicineCanBePurgedOnlyAfterItsHistoryIsCleared() {
        val archived = initial.countStock(medicine.id, BigDecimal.ONE, now).deleteMedicine(medicine.id)
        assertThrows(IllegalArgumentException::class.java) { archived.purgeDeletedMedicine(medicine.id) }
        val clean = archived.removeLogRecords(setOf(LogTarget(LogKind.STOCK, archived.stockChanges.single().id)), now)
        assertEquals(BigDecimal.ONE, clean.medicine(medicine.id).stock)
        assertTrue(clean.purgeDeletedMedicine(medicine.id).medicines.isEmpty())
    }

    @Test
    fun recognizesCareBackupsButRejectsAnOrdinaryZip() {
        fun zip(name: String, value: String) = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use {
                it.putNextEntry(ZipEntry(name))
                it.write(value.toByteArray())
            }
        }.toByteArray().inputStream()
        assertTrue(CareBackup.canIdentifyBackup("MCARE\u0001payload".byteInputStream()))
        assertTrue(CareBackup.canIdentifyBackup(zip("records.json", """{"version":2,"state":{}}""")))
        assertFalse(CareBackup.canIdentifyBackup(zip("notes.txt", "example")))
    }
}
