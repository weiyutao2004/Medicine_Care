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
        val monday = StockForecast.Ends(friday.plusDays(3), insufficient = false)
        assertEquals(monday, medicine.forecastStock(friday, emptyList()))
        assertEquals(monday, taken.medicine(medicine.id).forecastStock(friday, taken.doses.values.toList()))
        assertEquals(StockForecast.Ends(friday.plusDays(3), insufficient = true),
            medicine.copy(stock = BigDecimal("1.75")).forecastStock(friday, emptyList()))
    }

    @Test
    fun skipsDismissedSlotsAndCountsSnoozedDosesOnTheirNewDate() {
        val current = medicine.copy(stock = BigDecimal.ONE)
        val state = CareState(medicines = listOf(current))
        val (first, last) = state.tasksOn(friday)
        val snoozed = state.skip(first).snooze(last, friday.plusDays(1).atTime(evening))
        assertEquals(StockForecast.Ends(friday.plusDays(1), insufficient = false),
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
        assertEquals(StockForecast.Ends(friday.plusDays(9_999_999_999), insufficient = false),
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
        assertTrue(StockForecast.Ends(eligible.minusDays(1), insufficient = false).runsOutBefore(eligible, friday))
        assertTrue(StockForecast.Ends(eligible.minusDays(1), insufficient = true).runsOutBefore(eligible, friday))
        assertFalse(StockForecast.Ends(eligible, insufficient = false).runsOutBefore(eligible, friday))
        assertFalse(StockForecast.Ends(eligible.plusDays(1), insufficient = false).runsOutBefore(eligible, friday))
        assertTrue(StockForecast.Empty.runsOutBefore(eligible, friday))
        assertFalse(StockForecast.UnknownStock.runsOutBefore(eligible, friday))
    }
}
