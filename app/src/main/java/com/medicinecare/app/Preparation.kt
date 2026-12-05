@file:UseContextualSerialization(LocalTime::class, LocalDateTime::class)

package com.medicinecare.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseContextualSerialization
import java.io.Writer
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

internal const val MAX_PILL_BOX_DIMENSION = 12

@Serializable
internal data class PillBoxSlot(
    val label: String = "",
    val time: LocalTime? = null,
    val contents: List<String>? = null,
)

@Serializable
internal data class PillBox(
    val id: String = id(),
    val name: String,
    val rows: Int,
    val columns: Int,
    val slots: List<PillBoxSlot> = emptyList(),
) {
    init {
        require(name.isNotBlank())
        require(rows in 1..MAX_PILL_BOX_DIMENSION && columns in 1..MAX_PILL_BOX_DIMENSION)
        require(slots.size <= rows * columns)
    }

    fun slotLabel(index: Int): String = slots.getOrNull(index)?.label.orEmpty().ifBlank {
        "${index / columns + 1} 行 ${index % columns + 1} 列"
    }
}

@Serializable
internal data class PreparationPhoto(val attachment: Attachment, val boxId: String? = null) {
    init { require(attachment.kind == AttachmentKind.PHOTO) }
}

@Serializable
internal data class PreparationRecord(
    val id: String = id(),
    val at: LocalDateTime,
    val days: Int? = null,
    val notes: String = "",
    val attachments: List<Attachment> = emptyList(),
) {
    init {
        require(days == null || days > 0)
        require(attachments.all { it.kind == AttachmentKind.PHOTO })
    }
}

internal data class PreparationRow(val medicine: Medicine, val amounts: Map<LocalTime, BigDecimal>)
internal data class PreparationTable(val date: LocalDate, val rows: List<PreparationRow>) {
    val times = rows.flatMap { it.amounts.keys }.distinct().sorted()

    fun groupAt(time: LocalTime): List<String> = rows.mapNotNull { row ->
        row.amounts[time]?.let { "${row.medicine.name} · ${it.doseLabel()} ${row.medicine.unit}" }
    }
}

internal fun CareState.preparationTable(date: LocalDate): PreparationTable {
    val pending = tasksOn(date).filterNot { it.id in doses }.distinctBy { it.id }.map { it to it.scheduled }
    val postponed = doses.values.mapNotNull { record ->
        val next = record.snoozedUntil
        if (record.status == DoseStatus.SNOOZED && !record.manual && next?.toLocalDate() == date) {
            record.task to next
        } else null
    }
    val byMedicine = (pending + postponed).groupBy { (task, _) -> task.medicineId }
    val rows = medicines.mapNotNull { medicine ->
        if (medicine.archived || medicine.plan?.paused != false) return@mapNotNull null
        val tasks = byMedicine[medicine.id] ?: return@mapNotNull null
        val amounts = tasks.groupingBy { (_, at) -> at.toLocalTime().truncatedTo(ChronoUnit.MINUTES) }
            .fold(BigDecimal.ZERO) { sum, (task, _) -> sum + task.amount }
        PreparationRow(medicine, amounts)
    }
    return PreparationTable(date, rows)
}

internal fun CareState.freezeLegacyPillBoxes(referenceDate: LocalDate): CareState {
    if (pillBoxes.none { box -> box.slots.any { it.contents == null } }) return this
    val table = preparationTable(referenceDate)
    return copy(pillBoxes = pillBoxes.map { box ->
        box.copy(slots = box.slots.map { slot ->
            if (slot.contents != null) slot else slot.copy(contents = slot.time?.let(table::groupAt).orEmpty())
        })
    })
}

internal fun Writer.writePreparationCsv(table: PreparationTable) {
    append('\uFEFF')
    writeCsvRow(listOf("日期", "药品", "单位") + table.times.map { it.format(hourMinute) })
    for ((medicine, amounts) in table.rows) {
        writeCsvRow(listOf(table.date.toString(), medicine.name, medicine.unit) +
            table.times.map { amounts[it]?.label().orEmpty() })
    }
}
