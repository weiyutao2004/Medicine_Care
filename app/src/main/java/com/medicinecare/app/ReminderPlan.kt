@file:UseContextualSerialization(BigDecimal::class, LocalDateTime::class)

package com.medicinecare.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseContextualSerialization
import java.math.BigDecimal
import java.time.LocalDateTime

internal enum class ReminderKind { DOSE, EVENT, LOW_STOCK, TEST }

internal data class Reminder(
    val id: String,
    val kind: ReminderKind,
    val at: LocalDateTime,
    val title: String,
    val detail: String,
    val dose: AlarmDose? = null,
)

@Serializable
internal data class AlarmDose(val id: String, val at: LocalDateTime, val amount: BigDecimal)

internal data class AlarmConfirmation(val state: CareState, val confirmed: Int, val insufficient: List<DoseTask>)

internal fun CareState.confirmAlarmDoses(doses: List<AlarmDose>, now: LocalDateTime): AlarmConfirmation {
    var updated = this
    var confirmed = 0
    val insufficient = mutableListOf<DoseTask>()
    for (dose in doses) {
        val record = updated.doses[dose.id]
        if (record != null && record.status != DoseStatus.SNOOZED) continue
        val task = updated.doseTask(dose.id) ?: continue
        val medicine = updated.medicine(task.medicineId)
        val due = record?.snoozedUntil ?: task.scheduled
        if (medicine.archived || medicine.plan?.paused != false || due != dose.at || due > now ||
            task.amount.compareTo(dose.amount) != 0) continue
        if (medicine.stock != null && medicine.stock < dose.amount) {
            insufficient.add(task)
        } else {
            updated = updated.take(task, dose.amount, now, now)
            confirmed++
        }
    }
    return AlarmConfirmation(updated, confirmed, insufficient)
}

internal fun CareState.remindersBetween(from: LocalDateTime, through: LocalDateTime): List<Reminder> {
    if (!remindersEnabled || through < from) return emptyList()
    val eventsDue = events.filter { !it.finished && it.reminderAt in from..through }.map {
        Reminder(it.id, ReminderKind.EVENT, it.reminderAt, "${it.kind.label}提醒", "${it.title} · ${it.at.readable()}")
    }
    val active = medicines.filter { !it.archived && it.plan?.paused == false }.associateBy { it.id }
    val scheduled = generateSequence(from.toLocalDate()) { it.plusDays(1) }
        .takeWhile { it <= through.toLocalDate() }
        .flatMap { tasksOn(it).asSequence() }
        .filter { it.id !in doses && it.medicineId in active && it.scheduled in from..through }
        .map { it.doseReminder(active.getValue(it.medicineId), it.scheduled) }
    val snoozed = doses.values.mapNotNull { record ->
        val medicine = active[record.task.medicineId] ?: return@mapNotNull null
        val at = record.snoozedUntil ?: return@mapNotNull null
        if (record.status == DoseStatus.SNOOZED && at in from..through) record.task.doseReminder(medicine, at) else null
    }
    return (eventsDue + scheduled.toList() + snoozed).sortedBy { it.at }
}

internal fun CareState.nextReminderAt(now: LocalDateTime): LocalDateTime? {
    if (!remindersEnabled) return null
    val nextDose = nextTask(now)?.second
    val nextEvent = events.asSequence().filter { !it.finished && it.reminderAt >= now }.minOfOrNull { it.reminderAt }
    return listOfNotNull(nextDose, nextEvent).minOrNull()
}

private fun DoseTask.doseReminder(medicine: Medicine, at: LocalDateTime) =
    Reminder(id, ReminderKind.DOSE, at, "用药提醒", "${medicine.name} · ${amount.doseLabel()} ${medicine.unit}",
        AlarmDose(id, at, amount))
