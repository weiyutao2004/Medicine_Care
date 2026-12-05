package com.medicinecare.app

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime

internal sealed interface StockForecast {
    data object UnknownStock : StockForecast
    data object Empty : StockForecast
    data object NoSchedule : StockForecast
    data object EnoughForPlan : StockForecast
    data object BeyondCalendar : StockForecast
    data class Ends(val date: LocalDate, val insufficient: Boolean, val startsOn: LocalDate) : StockForecast {
        val days get() = date.toEpochDay() - startsOn.toEpochDay()
    }
}

internal fun StockForecast.runsOutBefore(nextDate: LocalDate, today: LocalDate): Boolean = when (this) {
    StockForecast.Empty -> today < nextDate
    is StockForecast.Ends -> date < nextDate
    else -> false
}

internal fun Medicine.forecastStock(today: LocalDate, records: List<DoseRecord>): StockForecast {
    var remaining = stock ?: return StockForecast.UnknownStock
    if (remaining.signum() == 0) return StockForecast.Empty
    val schedule = plan?.takeUnless { it.paused || archived } ?: return StockForecast.NoSchedule
    val dailyDoses = schedule.times.distinct().sorted().map { time -> time to schedule.amountAt(time) }
        .filter { (_, amount) -> amount.signum() > 0 }
    val dailyTotal = dailyDoses.fold(BigDecimal.ZERO) { total, (_, amount) -> total + amount }
    val weeklyTotal = dailyTotal * BigDecimal(schedule.days.size)
    val scheduledRecords = records.filterNot { it.manual }
    val recorded = scheduledRecords.filter { it.task.scheduled.toLocalDate() >= today }
        .groupBy({ it.task.scheduled.toLocalDate() }, { it.task.scheduled.toLocalTime() })
    val postponed = scheduledRecords.mapNotNull { record ->
        val at = record.snoozedUntil?.takeIf { record.status == DoseStatus.SNOOZED } ?: return@mapNotNull null
        val date = at.toLocalDate().coerceAtLeast(today)
        val time = if (date == at.toLocalDate()) at.toLocalTime() else LocalTime.MIN
        date to (time to record.task.amount)
    }.groupBy({ it.first }, { it.second })
    var firstDoseDate: LocalDate? = null

    fun consumeDay(date: LocalDate, amount: BigDecimal): StockForecast? {
        if (amount.signum() == 0) return null
        val startsOn = firstDoseDate ?: date.also { firstDoseDate = it }
        if (remaining < amount) return StockForecast.Ends(date, insufficient = true, startsOn = startsOn)
        remaining -= amount
        if (remaining.signum() != 0) return null
        return if (date == LocalDate.MAX) StockForecast.BeyondCalendar
        else StockForecast.Ends(date.plusDays(1), insufficient = false, startsOn = startsOn)
    }

    var firstDay = today.toEpochDay()
    val lastPlanDay = (schedule.end ?: LocalDate.MAX).toEpochDay()
    fun consumeRegularDays(through: Long): StockForecast? {
        var day = maxOf(firstDay, schedule.start.toEpochDay())
        val end = minOf(through, lastPlanDay)
        if (day > end || weeklyTotal.signum() == 0) return null

        // Skip complete weeks but inspect the week that contains the last full dose.
        val (wholeWeeks, remainder) = remaining.divideAndRemainder(weeklyTotal)
        val safeWeeks = if (remainder.signum() == 0) wholeWeeks - BigDecimal.ONE else wholeWeeks
        val skipped = minOf(safeWeeks, BigDecimal((end - day + 1) / 7)).toLong()
        if (skipped > 0) {
            if (firstDoseDate == null) {
                firstDoseDate = (day..(day + 6)).asSequence().map(LocalDate::ofEpochDay).first(schedule::occursOn)
            }
            remaining -= weeklyTotal * BigDecimal(skipped)
            day += skipped * 7
        }
        while (day <= end) {
            val date = LocalDate.ofEpochDay(day)
            if (schedule.occursOn(date)) {
                consumeDay(date, dailyTotal)?.let { return it }
            }
            day++
        }
        return null
    }

    val specialDates = (recorded.keys + postponed.keys).sorted()
    for (date in specialDates) {
        val day = date.toEpochDay()
        consumeRegularDays(day - 1)?.let { return it }
        val planned = if (schedule.occursOn(date)) dailyDoses.filterNot { (time, _) -> time in recorded[date].orEmpty() }
            else emptyList()
        val amount = (planned + postponed[date].orEmpty()).fold(BigDecimal.ZERO) { total, (_, dose) -> total + dose }
        consumeDay(date, amount)?.let { return it }
        firstDay = day + 1
    }
    consumeRegularDays(lastPlanDay)?.let { return it }
    return when {
        firstDoseDate == null -> StockForecast.NoSchedule
        schedule.end != null -> StockForecast.EnoughForPlan
        else -> StockForecast.BeyondCalendar
    }
}
