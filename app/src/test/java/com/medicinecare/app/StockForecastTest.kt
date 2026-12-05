package com.medicinecare.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

class StockForecastTest {
    private val friday = LocalDate.of(2026, 12, 4)
    private val morning = LocalTime.of(8, 0)
    private val evening = LocalTime.of(20, 0)
    private val plan = Plan(
        dose = BigDecimal.ONE, times = listOf(morning, evening), start = friday,
        days = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
        dosesByTime = mapOf(morning to BigDecimal("0.5")),
    )
    private val medicine = Medicine(name = "测试药", unit = "片", plan = plan, stock = BigDecimal("2"))

    @Test
    fun estimatesFromDifferentDosesAndOnlyCountsScheduledDays() {
        val state = CareState(medicines = listOf(medicine))
        val morningDose = state.tasksOn(friday).first()
        val at = friday.atTime(morning)
        val taken = state.take(morningDose, morningDose.amount, at, at)
        val monday = StockForecast.Ends(friday.plusDays(3), insufficient = true, startsOn = friday)
        assertEquals(monday, medicine.forecastStock(friday, emptyList()))
        assertEquals(monday, taken.medicine(medicine.id).forecastStock(friday, taken.doses.values.toList()))
        assertEquals(3L, monday.days)
        assertEquals(StockForecast.Ends(friday.plusDays(3), insufficient = true, startsOn = friday),
            medicine.copy(stock = BigDecimal("1.75")).forecastStock(friday, emptyList()))
    }

    @Test
    fun thirtyFiveUnitsAtThreeDailyCoverElevenDaysAndPartialDaysAreExcluded() {
        val daily = plan.copy(dose = BigDecimal("2"), days = DayOfWeek.entries.toSet(),
            dosesByTime = mapOf(morning to BigDecimal.ONE))
        val current = medicine.copy(plan = daily, stock = BigDecimal("35"))
        val forecast = current.forecastStock(friday, emptyList()) as StockForecast.Ends
        assertEquals(11L, forecast.days)
        assertEquals(friday.plusDays(11), forecast.date)
        assertTrue(forecast.insufficient)

        val exact = current.copy(stock = BigDecimal("33")).forecastStock(friday, emptyList()) as StockForecast.Ends
        assertEquals(11L, exact.days)
        assertEquals(forecast.date, exact.date)
        val partial = current.copy(stock = BigDecimal("2")).forecastStock(friday, emptyList()) as StockForecast.Ends
        assertEquals(0L, partial.days)
        assertEquals(friday, partial.date)
    }

    @Test
    fun forecastStopsCountingTodayAfterItsOnlyDoseIsRecordedOrSkipped() {
        val daily = plan.copy(times = listOf(evening), days = DayOfWeek.entries.toSet())
        val current = medicine.copy(plan = daily, stock = BigDecimal("120"))
        val state = CareState(medicines = listOf(current))
        val dose = state.tasksOn(friday).single()
        val at = friday.atTime(evening)
        val before = current.forecastStock(friday, emptyList()) as StockForecast.Ends
        val taken = state.take(dose, dose.amount, at, at)
        val afterTaking = taken.medicine(current.id).forecastStock(friday, taken.doses.values.toList()) as StockForecast.Ends
        val afterSkipping = current.forecastStock(friday, state.skip(dose).doses.values.toList()) as StockForecast.Ends

        assertEquals(120L, before.days)
        assertEquals(BigDecimal("119"), taken.medicine(current.id).stock)
        assertEquals(friday.plusDays(1), afterTaking.startsOn)
        assertEquals(119L, afterTaking.days)
        assertEquals(before.date, afterTaking.date)
        assertEquals(120L, afterSkipping.days)
        assertEquals(before.date.plusDays(1), afterSkipping.date)
    }

    @Test
    fun theFirstScheduledDayIsFoundEvenWhenTheForecastSkipsWholeWeeks() {
        val weekly = plan.copy(times = listOf(evening), days = setOf(DayOfWeek.MONDAY))
        val current = medicine.copy(plan = weekly, stock = BigDecimal("20"))
        val firstMonday = friday.plusDays(3)
        val forecast = current.forecastStock(friday, emptyList()) as StockForecast.Ends
        assertEquals(firstMonday, forecast.startsOn)
        assertEquals(firstMonday.plusWeeks(19).plusDays(1), forecast.date)
        assertEquals(134L, forecast.days)

        val shortage = current.copy(stock = BigDecimal("0.5")).forecastStock(friday, emptyList()) as StockForecast.Ends
        assertEquals(StockForecast.Ends(firstMonday, insufficient = true, startsOn = firstMonday), shortage)
        assertEquals(0L, shortage.days)
    }

    @Test
    fun skipsDismissedSlotsAndCountsSnoozedDosesOnTheirNewDate() {
        val current = medicine.copy(stock = BigDecimal.ONE)
        val state = CareState(medicines = listOf(current))
        val (first, last) = state.tasksOn(friday)
        val snoozed = state.skip(first).snooze(last, friday.plusDays(1).atTime(evening))
        assertEquals(StockForecast.Ends(friday.plusDays(2), insufficient = false, startsOn = friday.plusDays(1)),
            current.forecastStock(friday, snoozed.doses.values.toList()))
    }

    @Test
    fun absenceOfStockOrAContinuingScheduleDoesNotInventADate() {
        assertEquals(StockForecast.UnknownStock, medicine.copy(stock = null).forecastStock(friday, emptyList()))
        assertEquals(StockForecast.Empty, medicine.copy(stock = BigDecimal.ZERO).forecastStock(friday, emptyList()))
        assertEquals(StockForecast.NoSchedule, medicine.copy(plan = null).forecastStock(friday, emptyList()))
        assertEquals(StockForecast.NoSchedule, medicine.copy(plan = plan.copy(paused = true)).forecastStock(friday, emptyList()))
        assertEquals(StockForecast.EnoughForPlan,
            medicine.copy(plan = plan.copy(end = friday)).forecastStock(friday, emptyList()))
    }

    @Test
    fun longForecastsSkipWholeWeeksWithoutShiftingTheLastDose() {
        val daily = plan.copy(times = listOf(evening), days = DayOfWeek.entries.toSet(), dose = BigDecimal("0.01"))
        val large = medicine.copy(plan = daily, stock = BigDecimal("100000000"))
        assertEquals(StockForecast.Ends(friday.plusDays(10_000_000_000), insufficient = false, startsOn = friday),
            large.forecastStock(friday, emptyList()))
    }

    @Test
    fun refillDateUsesTheLatestActualPickupForEachDrug() {
        val firstDrug = PickupLine("first", BigDecimal.ONE)
        val otherDrug = PickupLine("other", BigDecimal.ONE)
        val common = Pickup(date = friday.minusDays(2), location = "药房", lines = listOf(firstDrug, otherDrug),
            intervalDays = 30)
        val morningPickup = Pickup(date = friday, location = "门诊", lines = listOf(firstDrug),
            createdAt = friday.atTime(morning), intervalDays = 20)
        val latest = morningPickup.copy(id = id(), createdAt = friday.atTime(evening), intervalDays = null)
        val olderEnteredLast = common.copy(id = id(), date = friday.minusDays(6), createdAt = friday.plusDays(1).atTime(morning))
        val byMedicine = listOf(latest, morningPickup, common, olderEnteredLast).latestByMedicine()
        assertEquals(latest, byMedicine["first"])
        assertNull(byMedicine["first"]?.nextEligibleDate)
        assertEquals(friday.plusDays(28), byMedicine["other"]?.nextEligibleDate)
        val legacy = careJson.decodeFromString(Pickup.serializer(), """{"date":"2026-12-04","location":"药房","lines":[]}""")
        assertNull(legacy.intervalDays)
        assertNull(legacy.nextEligibleDate)
    }

    @Test
    fun refillWarningRequiresAnExactOrEstimatedShortageBeforeTheEligibleDate() {
        val eligible = friday.plusDays(7)
        assertTrue(StockForecast.Ends(eligible.minusDays(1), insufficient = false, startsOn = friday).runsOutBefore(eligible, friday))
        assertTrue(StockForecast.Ends(eligible.minusDays(1), insufficient = true, startsOn = friday).runsOutBefore(eligible, friday))
        assertFalse(StockForecast.Ends(eligible, insufficient = false, startsOn = friday).runsOutBefore(eligible, friday))
        assertFalse(StockForecast.Ends(eligible.plusDays(1), insufficient = false, startsOn = friday).runsOutBefore(eligible, friday))
        assertTrue(StockForecast.Empty.runsOutBefore(eligible, friday))
        assertFalse(StockForecast.UnknownStock.runsOutBefore(eligible, friday))
    }
}
