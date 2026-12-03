package com.medicinecare.app

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class BackupInterval(val hours: Long, val label: String) {
    SIX_HOURS(6, "每 6 小时"),
    TWELVE_HOURS(12, "每 12 小时"),
    DAILY(24, "每天"),
    TWO_DAYS(48, "每 2 天"),
    WEEKLY(168, "每 7 天"),
}

internal data class AutoBackupConfig(
    val folder: String? = null,
    val folderName: String? = null,
    val enabled: Boolean = false,
    val interval: BackupInterval = BackupInterval.DAILY,
    val keepDays: Int = 5,
) {
    init { require(keepDays in 1..365) }
}

internal class AutoBackupPolicy(owner: String) {
    private val prefix = "MedicineCare-auto-$owner-"
    private val stamp = DateTimeFormatter.ofPattern("uuuu-MM-dd-HHmmss", Locale.ROOT)
    private val owned = Regex("^" + Regex.escape(prefix) + "(\\d{4}-\\d{2}-\\d{2})-\\d{6}-[a-f0-9]{8}\\.(zip|part)$")

    fun name(at: LocalDateTime, nonce: String): String {
        require(Regex("[a-f0-9]{8}").matches(nonce))
        return "$prefix${at.format(stamp)}-$nonce.zip"
    }

    fun isArchive(name: String): Boolean = name.endsWith(".zip") && day(name) != null

    fun shouldRemove(name: String, newest: String, today: LocalDate, config: AutoBackupConfig): Boolean {
        if (name == newest) return false
        val date = day(name) ?: return false
        val oldestKept = today.minusDays(config.keepDays.toLong() - 1)
        if (name.endsWith(".part")) return date < today
        return date < oldestKept || (config.interval.hours >= 24 && date == today)
    }

    private fun day(name: String): LocalDate? = owned.matchEntire(name)?.groupValues?.get(1)?.let {
        runCatching { LocalDate.parse(it) }.getOrNull()
    }
}
