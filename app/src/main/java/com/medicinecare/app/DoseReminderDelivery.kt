package com.medicinecare.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import java.time.LocalDate
import java.time.LocalDateTime

// Keep delivery receipts on this device. A shared or restored record does not prove that its alarm rang here.
internal object DoseReminderDelivery {
    private fun preferences(context: Context) =
        context.getSharedPreferences("dose-reminder-delivery", Context.MODE_PRIVATE)

    private fun SharedPreferences.receipts(): Map<String, String> = all.mapNotNull { (id, value) ->
        (value as? String)?.let { id to it }
    }.toMap()

    fun observe(context: Context) = callbackFlow {
        val prefs = preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(prefs.receipts()) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(prefs.receipts())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun wasDelivered(context: Context, task: DoseTask, due: LocalDateTime): Boolean =
        preferences(context).getString(task.id, null) == due.toString()

    @Synchronized
    fun record(context: Context, doses: List<AlarmDose>) {
        if (doses.isEmpty()) return
        preferences(context).edit { doses.forEach { putString(it.id, it.at.toString()) } }
    }

    @Synchronized
    fun removeOld(context: Context, state: CareState, today: LocalDate) {
        val pending = state.doses.values.filter { it.status == DoseStatus.SNOOZED }.mapTo(hashSetOf()) { it.task.id }
        val prefs = preferences(context)
        val expired = prefs.receipts().filter { (id, at) ->
            id !in pending && runCatching { LocalDateTime.parse(at).toLocalDate() < today }.getOrDefault(true)
        }
        if (expired.isNotEmpty()) prefs.edit { expired.keys.forEach(::remove) }
    }
}
