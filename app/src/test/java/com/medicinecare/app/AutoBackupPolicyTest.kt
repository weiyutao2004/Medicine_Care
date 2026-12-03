package com.medicinecare.app

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class AutoBackupPolicyTest {
    private val policy = AutoBackupPolicy("localowner")
    private val now = LocalDateTime.of(2026, 12, 3, 22, 30)
    private val newest = policy.name(now, "01234567")

    @Test
    fun dailyKeepsTodayAndThePreviousFourCalendarDays() {
        val files = (1L..9).map { policy.name(now.minusDays(it).withHour(23), "01234567") } + newest
        val kept = files.filterNot { policy.shouldRemove(it, newest, now.toLocalDate(), AutoBackupConfig()) }
        assertEquals(5, kept.size)
        assertTrue(kept.any { it.contains("2026-11-29") })
        assertFalse(kept.any { it.contains("2026-11-28") })
    }

    @Test
    fun dailyRefreshReplacesOnlyThePreviousArchiveFromTheSameDay() {
        val morning = policy.name(now.withHour(5), "12345678")
        val yesterday = policy.name(now.minusDays(1), "12345678")
        assertTrue(policy.shouldRemove(morning, newest, now.toLocalDate(), AutoBackupConfig()))
        assertFalse(policy.shouldRemove(yesterday, newest, now.toLocalDate(), AutoBackupConfig()))
        assertFalse(policy.shouldRemove(newest, newest, now.toLocalDate(), AutoBackupConfig()))
    }

    @Test
    fun frequentSchedulingKeepsMultipleArchivesInsideTheRetentionWindow() {
        val config = AutoBackupConfig(interval = BackupInterval.SIX_HOURS, keepDays = 2)
        val prior = policy.name(now.minusHours(6), "23456789")
        val expired = policy.name(now.minusDays(2), "23456789")
        assertFalse(policy.shouldRemove(prior, newest, now.toLocalDate(), config))
        assertTrue(policy.shouldRemove(expired, newest, now.toLocalDate(), config))
    }

    @Test
    fun cleanupIgnoresManualBackupsAndBackupsFromOtherInstallations() {
        val foreign = AutoBackupPolicy("otherowner").name(now.minusDays(30), "23456789")
        assertFalse(policy.shouldRemove(foreign, newest, now.toLocalDate(), AutoBackupConfig()))
        assertFalse(policy.shouldRemove("MedicineCare-2026-01-01.zip", newest, now.toLocalDate(), AutoBackupConfig()))
        assertFalse(policy.isArchive(foreign))
        assertTrue(policy.isArchive(newest))
    }
}
