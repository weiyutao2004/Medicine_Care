package com.medicinecare.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringWriter
import java.math.BigDecimal
import java.time.LocalDateTime

class LogManagementTest {
    @Test
    fun dateRangeAndMedicineFilterIncludePickupAndStockHistory() {
        val now = LocalDateTime.of(2026, 12, 4, 9, 0)
        val example = exampleState(now)
        val medicine = example.medicines.first()
        val other = example.medicines.last()
        val pickup = Pickup(date = now.toLocalDate(), location = "诊所",
            lines = listOf(PickupLine(medicine.id, BigDecimal.ONE), PickupLine(other.id, BigDecimal.TEN)))
        val items = example.receive(pickup, now).logItems()
        val day = now.toLocalDate()
        val matched = items.filterLogs(null, medicine.id, day, day)
        assertTrue(matched.any { it.kind == LogKind.PICKUPS })
        assertTrue(matched.any { it.kind == LogKind.STOCK })
        assertTrue(matched.all { medicine.id in it.medicineIds && it.at.toLocalDate() == day })
        assertEquals(1, items.filterLogs(LogKind.PICKUPS, other.id, day, day).size)
        assertTrue(items.filterLogs(LogKind.PICKUPS, other.id, null, day.minusDays(1)).isEmpty())
    }

    @Test
    fun csvQuotesChineseNotesAndNeutralizesSpreadsheetFormulas() {
        val output = StringWriter()
        val item = LogItem(LocalDateTime.of(2026, 12, 4, 9, 0), LogKind.VISITS,
            "=A1", "复诊,医生说\"继续观察\"\n下周复查")
        writeLogCsv(output, listOf(item), emptyMap())
        val csv = output.toString()
        assertTrue(csv.contains("\"'=A1\""))
        assertTrue(csv.contains("\"复诊,医生说\"\"继续观察\"\"\n下周复查\""))
        assertFalse(csv.contains("\",\"=A1\","))
    }
}
