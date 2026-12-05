package com.medicinecare.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

internal object ReminderScheduler {
    private const val CHANNEL = "medicine-care-reminders"
    const val ACTION_ALARM = "com.medicinecare.app.REMINDER"
    const val EXTRA_TIME = "time"
    const val EXTRA_KIND = "reminder_kind"
    const val EXTRA_ID = "reminder_id"

    fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun refresh(context: Context, state: CareState, now: LocalDateTime = LocalDateTime.now(), replaceOverdue: Boolean = false) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val preferences = context.getSharedPreferences("reminder-schedule", Context.MODE_PRIVATE)
        val zone = ZoneId.systemDefault()
        val currentMillis = now.atZone(zone).toInstant().toEpochMilli()
        val existing = preferences.getLong(EXTRA_TIME, 0)
        val nextReminder = state.nextReminderAt(now)
        val next = nextReminder?.atZone(zone)?.toInstant()?.toEpochMilli()
        val overdue = existing > 0 && existing < currentMillis
        if (state.remindersEnabled && overdue && !replaceOverdue) return
        if (next == null) {
            manager.cancel(alarm(context, 0))
            preferences.edit { remove(EXTRA_TIME) }
            return
        }
        val alarm = alarm(context, next)
        if (canScheduleExact(context)) {
            try {
                if (AlarmPreferences.read(context).enabled && state.nextTask(now)?.second == nextReminder) {
                    val show = PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                    manager.setAlarmClock(AlarmManager.AlarmClockInfo(next, show), alarm)
                } else {
                    manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm)
                }
            } catch (_: SecurityException) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm)
            }
        } else {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm)
        }
        preferences.edit { putLong(EXTRA_TIME, next) }
    }

    fun resume(context: Context, state: CareState) {
        DoseReminderDelivery.removeOld(context, state, LocalDateTime.now().toLocalDate())
        val scheduled = context.getSharedPreferences("reminder-schedule", Context.MODE_PRIVATE).getLong(EXTRA_TIME, 0)
        if (scheduled in 1..System.currentTimeMillis()) fire(context, state, scheduled)
        else refresh(context, state, replaceOverdue = true)
    }

    fun fire(context: Context, state: CareState, scheduled: Long) {
        val preferences = context.getSharedPreferences("reminder-schedule", Context.MODE_PRIVATE)
        if (scheduled <= 0 || preferences.getLong(EXTRA_TIME, 0) != scheduled) return
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.now()
        DoseReminderDelivery.removeOld(context, state, now.toLocalDate())
        val due = Instant.ofEpochMilli(scheduled).atZone(zone).toLocalDateTime()
        val through = maxOf(now, due)
        val reminders = state.remindersBetween(maxOf(due, through.minusHours(12)), through)
        val settings = AlarmPreferences.read(context)
        val ringing = if (settings.enabled) reminders.filter {
            it.kind == ReminderKind.DOSE && it.at >= through.minusMinutes(15)
        } else emptyList()
        val started = ringing.firstOrNull()?.let {
            MedicationAlarm.start(context, AlarmSession(it.detail, state.deviceLockEnabled, test = false,
                doses = ringing.mapNotNull(Reminder::dose), confirmOnDismiss = settings.confirmOnDismiss))
        } ?: false
        reminders.filterNot { started && it in ringing }.forEach { show(context, it) }
        refresh(context, state, through.plusSeconds(1), replaceOverdue = true)
    }

    fun notifyLowStock(context: Context, before: CareState, after: CareState) {
        if (!after.remindersEnabled) return
        val previousIds = before.lowStock.map { it.id }.toSet()
        after.lowStock.filterNot { it.id in previousIds }.forEach {
            show(context, Reminder(it.id, ReminderKind.LOW_STOCK, LocalDateTime.now(), "库存偏低", "${it.name} · ${it.stockLabel()}"))
        }
    }

    @SuppressLint("MissingPermission")
    fun show(context: Context, reminder: Reminder): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "用药与就医提醒", NotificationManager.IMPORTANCE_HIGH))
        if (!canNotify(context) || manager.getNotificationChannel(CHANNEL).importance == NotificationManager.IMPORTANCE_NONE) return false
        val key = "${reminder.kind}:${reminder.id}"
        val intent = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_KIND, reminder.kind.name)
            .putExtra(EXTRA_ID, reminder.id)
        val pending = PendingIntent.getActivity(context, key.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(reminder.title)
            .setContentText(reminder.detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reminder.detail))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        return try {
            manager.notify(key, 1, notification)
            reminder.dose?.let { DoseReminderDelivery.record(context, listOf(it)) }
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun alarm(context: Context, at: Long): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java)
            .setAction(ACTION_ALARM)
            .putExtra(EXTRA_TIME, at)
        return PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val dismissed = if (intent.action == MedicationAlarm.DISMISS) {
            val token = intent.getStringExtra(MedicationAlarm.SESSION_TOKEN)
            val session = MedicationAlarm.active.value?.takeIf { it.token == token } ?: return
            if (!MedicationAlarm.stop(context, session.token) || !session.confirmsDose ||
                !AlarmPreferences.read(context).confirmOnDismiss) return
            session
        } else null
        val expired = if (intent.action == MedicationAlarm.TIMEOUT) {
            MedicationAlarm.read(intent)?.takeUnless(AlarmSession::test) ?: return
        } else null
        val stoppedAt = if (expired != null) {
            runCatching { LocalDateTime.parse(intent.getStringExtra(MedicationAlarm.STOPPED_AT)) }.getOrNull() ?: return
        } else null
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = CareStore.get(context)
                if (dismissed != null) {
                    confirmDoses(context, store, dismissed)
                } else if (expired != null && stoppedAt != null) {
                    expireDoses(context, store, expired, stoppedAt)
                } else if (intent.action == ReminderScheduler.ACTION_ALARM) {
                    store.deliverReminders(intent.getLongExtra(ReminderScheduler.EXTRA_TIME, 0))
                } else {
                    store.resetReminders()
                }
            } catch (failure: Exception) {
                android.util.Log.e("MedicineCare", "Could not process medication reminder", failure)
                if (dismissed != null) toast(context, "服药记录保存失败，请在「今天」手动确认。")
                if (expired != null && expired.doses.isNotEmpty()) {
                    ReminderScheduler.show(context, Reminder(expired.id, ReminderKind.DOSE, LocalDateTime.now(),
                        "服药提醒", "未能处理闹钟超时，请在「今天」核对服药任务。"))
                }
            } finally {
                result.finish()
            }
        }
    }

    private suspend fun expireDoses(context: Context, store: CareStore, session: AlarmSession, stoppedAt: LocalDateTime) {
        var expiration: AlarmExpiration? = null
        store.update { state ->
            val settings = AlarmPreferences.read(context)
            val auto = if (settings.enabled) settings.autoSnooze else settings.autoSnooze.copy(enabled = false)
            state.expireAlarm(session.doses, stoppedAt, LocalDateTime.now(), auto).also { expiration = it }.state
        }
        val pending = requireNotNull(expiration).unconfirmed
        val first = pending.firstOrNull() ?: return
        val posted = ReminderScheduler.show(context, Reminder(first.id, ReminderKind.DOSE, stoppedAt,
            "服药提醒", "闹钟已停止，有 ${pending.size} 项服药待确认。"))
        if (posted) DoseReminderDelivery.record(context, pending)
    }

    private suspend fun confirmDoses(context: Context, store: CareStore, session: AlarmSession) {
        val now = LocalDateTime.now()
        var confirmation: AlarmConfirmation? = null
        val saved = store.update { state ->
            state.confirmAlarmDoses(session.doses, now).also { confirmation = it }.state
        }
        val outcome = requireNotNull(confirmation)
        for (task in outcome.insufficient) {
            ReminderScheduler.show(context, Reminder(task.id, ReminderKind.DOSE, now, "服药待确认",
                "${saved.medicine(task.medicineId).name}库存不足，请核对数量后手动确认。"))
        }
        val message = when {
            outcome.insufficient.isNotEmpty() && outcome.confirmed > 0 ->
                "已确认 ${outcome.confirmed} 项服药，另有 ${outcome.insufficient.size} 项库存不足。"
            outcome.insufficient.isNotEmpty() -> "库存不足，请核对数量后手动确认。"
            outcome.confirmed > 0 -> "已确认 ${outcome.confirmed} 项服药"
            else -> "本次闹钟没有待确认的服药任务。"
        }
        toast(context, message)
    }

    private fun toast(context: Context, message: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
    }
}
