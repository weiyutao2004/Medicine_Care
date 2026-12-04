package com.medicinecare.app

import java.time.LocalDateTime

internal enum class ReminderKind { DOSE, EVENT, LOW_STOCK, TEST }

internal data class Reminder(
    val id: String,
    val kind: ReminderKind,
    val at: LocalDateTime,
    val title: String,
    val detail: String,
)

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
    Reminder(id, ReminderKind.DOSE, at, "用药提醒", "${medicine.name} · ${amount.doseLabel()} ${medicine.unit}")
