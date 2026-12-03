package com.medicinecare.app

import android.app.NotificationManager
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.LocalDateTime

class CareReminderTest {
    @Test
    fun scheduledVisitTriggersAnAndroidNotification() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(ReminderScheduler.canNotify(context))
        val store = CareStore.get(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val original = store.load()
        val reminder = CareEvent(kind = EventKind.VISIT, title = "自动化测试复诊", at = LocalDateTime.now().plusSeconds(5))
        val key = "${ReminderKind.EVENT}:${reminder.id}"
        try {
            store.update { CareState(events = listOf(reminder)) }
            withTimeout(30_000) {
                while (manager.activeNotifications.none { it.tag == key }) delay(200)
            }
        } finally {
            manager.cancel(key, 1)
            store.update { original }
        }
        Unit
    }
}
